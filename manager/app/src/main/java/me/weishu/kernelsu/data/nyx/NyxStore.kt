package me.weishu.kernelsu.data.nyx

import android.content.Context
import me.weishu.kernelsu.ui.util.getRootShell

/**
 * NYX 控制平面的管理器侧持久化。
 *
 * - 使用独立 SharedPreferences（nyx_control / nyx_audit），不读写 vNext 的 nyx_privacy/nyx_stealth。
 * - MODE_PRIVATE + manifest allowBackup=false；依赖系统存储加密。不引入新依赖/自造密钥，
 *   因此这里不宣称“应用层加密”，也不把救援快照/审计导出到媒体存储（仅用户主动 SAF 导出）。
 * - 所有写路径先做结构校验；非法输入不覆盖已发布/上一稳定策略。
 * - 内核 gate/feature 不在此写入；gateOffRequestedAt 只是“请求”时间戳，UI 必须显示待内核。
 */
class NyxStore(context: Context) {
    private val appContext = context.applicationContext
    private val controlPrefs = appContext.getSharedPreferences(PREFS_CONTROL, Context.MODE_PRIVATE)
    private val auditPrefs = appContext.getSharedPreferences(PREFS_AUDIT, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------------
    // 包↔UID（当前用户当前安装；D-4：发布/恢复前校验，内核运行时按 UID 匹配）
    // ---------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun resolveViaPackageManager(packageName: String): Int? = runCatching {
        appContext.packageManager.getPackageInfo(packageName, 0).applicationInfo?.uid
    }.getOrNull()

    /**
     * Android 11+ 包可见性会过滤未在 <queries> 声明的第三方包（尤其任意策略目标/新增检测器）。
     * 先用 PackageManager，失败后用 root `pm list packages -U` 拿全量包↔UID；两条路径都失败时返回原因。
     * 这仍是“当前用户”的主 UID；多用户/工作资料无法在这里可靠解析，应显式列出 UID 并由 ksud 再校验。
     */
    @Suppress("DEPRECATION")
    fun resolvePackage(packageName: String): PackageResolution {
        resolveViaPackageManager(packageName)?.let {
            return PackageResolution(uid = it, source = "PackageManager")
        }
        val rootResult = runCatching {
            val out = ArrayList<String>()
            val result = getRootShell().newJob()
                .add("pm list packages -U 2>/dev/null")
                .to(out, null)
                .exec()
            Triple(result.isSuccess, out, null as String?)
        }.getOrElse { error ->
            Triple(false, emptyList<String>(), error.message ?: error.javaClass.simpleName)
        }
        if (!rootResult.first) {
            return PackageResolution(
                uid = null,
                source = "未解析",
                reason = "PackageManager 不可见（未声明 queries 或未安装），且 root pm 列表不可用（${rootResult.third ?: "无 root 或命令失败"}）",
            )
        }
        val matches = rootResult.second.asSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .mapNotNull { line ->
                val tokens = line.removePrefix("package:").trim().split(Regex("\\s+"))
                val pkg = tokens.firstOrNull { it.isNotEmpty() && !it.startsWith("uid:") } ?: return@mapNotNull null
                val uid = tokens.firstOrNull { it.startsWith("uid:") }?.removePrefix("uid:")?.toIntOrNull()
                if (pkg == packageName && uid != null) uid else null
            }
            .distinct()
            .toList()
        return when (matches.size) {
            1 -> PackageResolution(uid = matches[0], source = "root pm list")
            0 -> PackageResolution(
                uid = null,
                source = "未解析",
                reason = "PackageManager 不可见，root pm 列表中也未找到该包（未安装或当前用户不可见）",
            )
            else -> PackageResolution(
                uid = null,
                source = "未解析",
                reason = "root pm 列表返回多个 UID（${matches.joinToString()}），v1 仅支持当前用户单 UID，需显式确认",
            )
        }
    }

    @Suppress("DEPRECATION")
    fun resolvePackageUid(packageName: String): Int? = resolvePackage(packageName).uid

    /**
     * 当前配置是否至少有一个“触发本地策略”检测器同时具备：
     * 已发布策略中的同包名 BLACK 目标、存在的模板、当前解析成功且匹配的 UID。
     * 监测服务与 ViewModel 共用此判断，避免只有模式却无有效目标时运行前台监测。
     */
    fun hasEligibleTriggerTarget(config: NyxControlConfig): Boolean {
        val triggers = config.localTriggerDetectors
        if (triggers.isEmpty()) return false
        val policy = loadPolicyState().published
        return triggers.any triggerLoop@{ detector ->
            val target = policy.targets.firstOrNull {
                it.packageName == detector.packageName && it.list == PolicyList.BLACK
            } ?: return@triggerLoop false
            if (target.template.isNullOrBlank() || policy.templates.none { it.id == target.template }) {
                return@triggerLoop false
            }
            val uid = resolvePackage(detector.packageName).uid ?: return@triggerLoop false
            uid in target.uids
        }
    }

    fun validatePolicyBindings(policy: PolicyDocument): List<String> =
        NyxValidator.validateBindings(policy) { resolvePackage(it) }

    /** 恢复/导入救援快照：已发布与上一稳定策略必须仍与当前安装 UID 一致；草稿允许未绑定，由发布再校验。 */
    fun validateRescueBindings(bundle: NyxRescueBundle): List<String> {
        val errors = mutableListOf<String>()
        validatePolicyBindings(bundle.publishedPolicy).forEach { errors += "已发布策略绑定：$it" }
        bundle.lastGoodPolicy?.let { validatePolicyBindings(it).forEach { e -> errors += "上一稳定策略绑定：$e" } }
        return errors.distinct()
    }

    // ---------------------------------------------------------------------
    // 配置
    // ---------------------------------------------------------------------

    fun loadConfig(): NyxControlConfig {
        val raw = controlPrefs.getString(KEY_CONFIG, null) ?: return NyxControlConfig()
        val decoded = runCatching {
            NyxJson.storage.decodeFromString(NyxControlConfig.serializer(), raw)
        }.getOrNull() ?: return NyxControlConfig()
        return if (NyxValidator.validateConfig(decoded).isEmpty()) decoded else NyxControlConfig()
    }

    fun saveConfig(config: NyxControlConfig): List<String> {
        val errors = NyxValidator.validateConfig(config)
        if (errors.isNotEmpty()) return errors
        controlPrefs.edit().putString(KEY_CONFIG, NyxJson.encodeConfig(config)).commit()
        return emptyList()
    }

    /** 管理器入口/标题的最小暴露文案（只影响管理器自身 UI；不等于内核 clean）。 */
    fun isMinimalExposureEnabled(): Boolean = loadConfig().minimalExposureEnabled

    // ---------------------------------------------------------------------
    // 策略：published / draft / lastGood
    // ---------------------------------------------------------------------

    private fun defaultPolicyState(): NyxPolicyState {
        // 解析走完整路径（PackageManager + root pm 回退）；解析失败时默认策略不生成目标，
        // 绝不以固定占位 UID（如 10223）冒充绑定成功。
        val uid = resolvePackage(NYX_DEFAULT_DETECTOR_PACKAGE).uid
        val published = defaultPolicyDocument(version = 1, chunqiuUid = uid)
        return NyxPolicyState(
            published = published,
            draft = published.copy(version = published.version + 1),
            lastGood = null,
        )
    }

    private fun readPolicy(key: String): PolicyDocument? {
        val raw = controlPrefs.getString(key, null) ?: return null
        return runCatching {
            NyxJson.wire.decodeFromString(PolicyDocument.serializer(), raw)
        }.getOrNull()
    }

    private fun writePolicy(key: String, policy: PolicyDocument?) {
        if (policy == null) {
            controlPrefs.edit().remove(key).commit()
        } else {
            controlPrefs.edit().putString(key, NyxJson.encodePolicy(policy)).commit()
        }
    }

    /**
     * 读取本地策略状态；损坏/非法部分回退到默认值或上一有效结构，绝不把非法内容当已发布。
     * 首次读取不落盘；由 [loadOrInitPolicyState] 或保存路径落盘。
     */
    fun loadPolicyState(): NyxPolicyState {
        val fallback = defaultPolicyState()
        val published = readPolicy(KEY_POLICY_PUBLISHED)
            ?.takeIf { NyxValidator.validatePolicy(it).isEmpty() }
            ?: fallback.published

        val storedDraft = readPolicy(KEY_POLICY_DRAFT)
            ?.takeIf { NyxValidator.validatePolicy(it).isEmpty() }
        val draft = when {
            storedDraft == null -> published.copy(version = published.version + 1)
            storedDraft.version == published.version + 1 -> storedDraft
            else -> storedDraft.copy(version = published.version + 1)
        }

        val lastGood = readPolicy(KEY_POLICY_LAST_GOOD)
            ?.takeIf { NyxValidator.validatePolicy(it).isEmpty() }
            ?.takeIf { it.version < published.version }
        return NyxPolicyState(
            published = published,
            draft = draft,
            lastGood = lastGood,
        )
    }

    fun loadOrInitPolicyState(): NyxPolicyState {
        val state = loadPolicyState()
        if (!controlPrefs.contains(KEY_POLICY_PUBLISHED)) {
            savePolicyState(state)
        }
        return state
    }

    fun validatePolicyState(state: NyxPolicyState): List<String> {
        val errors = mutableListOf<String>()
        NyxValidator.validatePolicy(state.published).forEach { errors += "已发布策略：$it" }
        NyxValidator.validatePolicy(state.draft).forEach { errors += "草稿策略：$it" }
        state.lastGood?.let { NyxValidator.validatePolicy(it).forEach { e -> errors += "上一稳定策略：$e" } }
        if (state.draft.version != state.published.version + 1) {
            errors += "草稿版本必须为已发布版本 + 1（${state.published.version} → ${state.draft.version}）"
        }
        state.lastGood?.let {
            if (it.version >= state.published.version) {
                errors += "上一稳定版本必须早于已发布版本（${it.version} vs ${state.published.version}）"
            }
        }
        return errors.distinct()
    }

    fun savePolicyState(state: NyxPolicyState): List<String> {
        val errors = validatePolicyState(state)
        if (errors.isNotEmpty()) return errors
        controlPrefs.edit()
            .putString(KEY_POLICY_PUBLISHED, NyxJson.encodePolicy(state.published))
            .putString(KEY_POLICY_DRAFT, NyxJson.encodePolicy(state.draft))
            .apply {
                if (state.lastGood != null) {
                    putString(KEY_POLICY_LAST_GOOD, NyxJson.encodePolicy(state.lastGood))
                } else {
                    remove(KEY_POLICY_LAST_GOOD)
                }
            }
            .commit()
        return emptyList()
    }

    /** 导入策略文件：严格解析（未知字段/schema 错误拒绝）并做结构校验；UID 绑定在发布时校验。 */
    fun decodePolicyJson(text: String): Pair<PolicyDocument?, List<String>> {
        if (text.length > NYX_MAX_POLICY_CHARS) {
            return null to listOf("策略 JSON 超过 ${NYX_MAX_POLICY_CHARS} 字符上限")
        }
        if (text.toByteArray(Charsets.UTF_8).size > NYX_MAX_POLICY_BYTES) {
            return null to listOf("策略 JSON 超过 ${NYX_MAX_POLICY_BYTES} 字节（64 KiB）上限")
        }
        val policy = runCatching {
            NyxJson.wire.decodeFromString(PolicyDocument.serializer(), text)
        }.getOrNull() ?: return null to listOf("策略 JSON 解析失败：未知字段、类型错误或语法错误")
        val errors = NyxValidator.validatePolicy(policy)
        return (if (errors.isEmpty()) policy else null) to errors
    }

    // ---------------------------------------------------------------------
    // 审计（仅管理器本地；内核触发记录待 feature 22）
    // ---------------------------------------------------------------------

    fun loadAudit(): List<AuditEntry> {
        val raw = auditPrefs.getString(KEY_AUDIT, null) ?: return emptyList()
        return runCatching {
            NyxJson.decodeAudit(raw)
        }.getOrDefault(emptyList()).distinctBy { it.id }.sortedByDescending { it.time }.take(NYX_MAX_AUDIT_ENTRIES)
    }

    fun appendAudit(entry: AuditEntry): List<AuditEntry> {
        val merged = (listOf(entry) + loadAudit())
            .distinctBy { it.id }
            .sortedByDescending { it.time }
            .take(NYX_MAX_AUDIT_ENTRIES)
        auditPrefs.edit().putString(KEY_AUDIT, NyxJson.encodeAudit(merged)).commit()
        return merged
    }

    fun clearAudit(): List<AuditEntry> {
        auditPrefs.edit().remove(KEY_AUDIT).commit()
        return emptyList()
    }

    // ---------------------------------------------------------------------
    // 救援快照 / 导入导出
    // ---------------------------------------------------------------------

    fun buildRescueBundle(now: Long = System.currentTimeMillis()): NyxRescueBundle {
        val policy = loadPolicyState()
        return NyxRescueBundle(
            schema = NYX_SCHEMA_VERSION,
            exportedAt = now,
            config = loadConfig(),
            publishedPolicy = policy.published,
            draftPolicy = policy.draft,
            lastGoodPolicy = policy.lastGood,
        )
    }

    fun encodeRescue(bundle: NyxRescueBundle): String = NyxJson.encodeRescue(bundle)

    /** 导入救援快照：严格解析 + 结构校验 + 已发布/上一稳定策略的 UID 绑定校验；全部通过才返回 bundle。 */
    fun decodeRescueJson(text: String): Pair<NyxRescueBundle?, List<String>> {
        if (text.length > NYX_MAX_RESCUE_CHARS) {
            return null to listOf("救援快照超过 ${NYX_MAX_RESCUE_CHARS} 字符上限")
        }
        if (text.toByteArray(Charsets.UTF_8).size > NYX_MAX_RESCUE_BYTES) {
            return null to listOf("救援快照超过 ${NYX_MAX_RESCUE_BYTES} 字节（512 KiB）上限")
        }
        val bundle = runCatching {
            NyxJson.wire.decodeFromString(NyxRescueBundle.serializer(), text)
        }.getOrNull() ?: return null to listOf("救援快照解析失败：未知字段、类型错误或语法错误")
        val errors = (NyxValidator.validateRescue(bundle) + validateRescueBindings(bundle)).distinct()
        return (if (errors.isEmpty()) bundle else null) to errors
    }

    /**
     * 应用救援快照：先完成全部校验，再用一次 SharedPreferences commit 同时写入配置与策略版本。
     * 校验失败时不改任何现有配置/策略。
     * 安全语义（Lead 明确要求）：
     * - 恢复不会自动重新开启 clean/快照/本地策略执行：强制 silentDegradeEnabled=false、
     *   transientSnapshotEnabled=false、localPolicyActionsEnabled=false；需要用户显式再次开启。
     * - 清空本地 gate-off 请求（gateOffRequestedAt=null），即“恢复 gate”；内核 gate 仍需重新请求（待内核）。
     * - 策略恢复为“待重新发布”：pendingKernelApply=true，UI 必须提示用户重新发布；不会伪称内核已应用。
     */
    fun applyRescueBundle(bundle: NyxRescueBundle): List<String> {
        val errors = (NyxValidator.validateRescue(bundle) + validateRescueBindings(bundle)).distinct()
        if (errors.isNotEmpty()) return errors
        // 切回仅观察模式：恢复快照不得自动触发本地动作（不开启自动增强/自动触发）。
        val safeConfig = bundle.config.copy(
            silentDegradeEnabled = false,
            minimalExposureEnabled = false,
            transientSnapshotEnabled = false,
            localPolicyActionsEnabled = false,
            gateOffRequestedAt = null,
            detectors = bundle.config.detectors.map { it.copy(mode = DetectorMode.OBSERVE) },
        )
        val configErrors = NyxValidator.validateConfig(safeConfig)
        if (configErrors.isNotEmpty()) return configErrors
        val policyState = NyxPolicyState(
            published = bundle.publishedPolicy,
            draft = bundle.draftPolicy,
            lastGood = bundle.lastGoodPolicy,
        )
        val stateErrors = validatePolicyState(policyState)
        if (stateErrors.isNotEmpty()) return stateErrors
        controlPrefs.edit()
            .putString(KEY_CONFIG, NyxJson.encodeConfig(safeConfig))
            .putString(KEY_POLICY_PUBLISHED, NyxJson.encodePolicy(policyState.published))
            .putString(KEY_POLICY_DRAFT, NyxJson.encodePolicy(policyState.draft))
            .apply {
                if (policyState.lastGood != null) {
                    putString(KEY_POLICY_LAST_GOOD, NyxJson.encodePolicy(policyState.lastGood))
                } else {
                    remove(KEY_POLICY_LAST_GOOD)
                }
            }
            .commit()
        return emptyList()
    }

    fun saveAutoRescueSnapshot(bundle: NyxRescueBundle): List<String> {
        val errors = NyxValidator.validateRescue(bundle)
        if (errors.isNotEmpty()) return errors
        controlPrefs.edit().putString(KEY_AUTO_RESCUE, NyxJson.encodeRescue(bundle)).commit()
        return emptyList()
    }

    fun saveAutoRescueSnapshot(): List<String> = saveAutoRescueSnapshot(buildRescueBundle())

    fun hasAutoRescueSnapshot(): Boolean = controlPrefs.contains(KEY_AUTO_RESCUE)

    /** 从自动救援快照恢复（gate 前的配置/策略；异常时拒绝覆盖现有状态）。 */
    fun restoreAutoRescueSnapshot(): List<String> {
        val bundle = loadAutoRescueSnapshot() ?: return listOf("没有可用的自动救援快照")
        return applyRescueBundle(bundle)
    }

    /**
     * 一键“关闭全部新增增强”请求：
     * 1) 先把当前 config/policy 保存为自动救援快照（失败则不继续，避免无救援路径）；
     * 2) 管理器本地立即关闭所有新增增强开关与自动触发、恢复默认入口（真实可做的本地部分）；
     * 3) gateOffRequestedAt=now 仅表示请求，feature 36/nyx_gate 待内核，不伪称内核已关闭；
     * 4) 保留既有 Nova 能力；不修改策略内容（下次仍需显式发布），不清除审计。
     */
    fun gateOffAll(now: Long = System.currentTimeMillis()): List<String> {
        val current = loadConfig()
        val snapshotErrors = saveAutoRescueSnapshot(buildRescueBundle(now))
        if (snapshotErrors.isNotEmpty()) return snapshotErrors
        val safeConfig = current.copy(
            silentDegradeEnabled = false,
            cleanScope = CleanScope.UID,
            cleanLevel = CleanDepth.NYX,
            minimalExposureEnabled = false,
            mode = NyxMode.NORMAL,
            launcherMode = LauncherMode.DEFAULT,
            chopinAutoConservative = false,
            policyHotReloadEnabled = false,
            localPolicyActionsEnabled = false,
            transientSnapshotEnabled = false,
            sysfsFilterEnabled = false,
            auditKernelLoggingEnabled = false,
            ptraceGuardEnabled = false,
            mountinfoCacheEnabled = false,
            dynamicHookUnloadEnabled = false,
            printkFilterEnabled = false,
            gateOffRequestedAt = now,
            detectors = current.detectors.map { it.copy(mode = DetectorMode.OBSERVE) },
        )
        val errors = NyxValidator.validateConfig(safeConfig)
        if (errors.isNotEmpty()) return errors
        controlPrefs.edit().putString(KEY_CONFIG, NyxJson.encodeConfig(safeConfig)).commit()
        return emptyList()
    }

    fun loadAutoRescueSnapshot(): NyxRescueBundle? {
        val raw = controlPrefs.getString(KEY_AUTO_RESCUE, null) ?: return null
        if (raw.length > NYX_MAX_RESCUE_CHARS) return null
        if (raw.toByteArray(Charsets.UTF_8).size > NYX_MAX_RESCUE_BYTES) return null
        val bundle = runCatching {
            NyxJson.wire.decodeFromString(NyxRescueBundle.serializer(), raw)
        }.getOrNull() ?: return null
        return bundle.takeIf { NyxValidator.validateRescue(it).isEmpty() }
    }

    // 策略发布/回滚、gate 请求、启动图标恢复等管理器动作由 NyxRepository / NyxControlViewModel 编排。
    // 这里只提供原子保存与强制校验，不伪造内核已应用。

    companion object {
        private const val PREFS_CONTROL = "nyx_control"
        private const val PREFS_AUDIT = "nyx_audit"
        private const val KEY_CONFIG = "config_schema1"
        private const val KEY_POLICY_PUBLISHED = "policy_published_schema1"
        private const val KEY_POLICY_DRAFT = "policy_draft_schema1"
        private const val KEY_POLICY_LAST_GOOD = "policy_last_good_schema1"
        private const val KEY_AUTO_RESCUE = "auto_rescue_schema1"
        private const val KEY_AUDIT = "audit_entries_schema1"
    }
}
