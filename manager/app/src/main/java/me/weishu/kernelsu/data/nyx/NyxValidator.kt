package me.weishu.kernelsu.data.nyx

/**
 * 管理器侧纯校验（不依赖 Android/内核）。所有“保存/发布/导入”路径必须调用；
 * 非法输入一律返回错误，调用方不得更改当前稳定策略/配置。
 *
 * package↔UID 绑定校验需要 PackageManager，由调用方传入 resolveUid；
 * 发布、恢复快照、本地动作执行前都必须再校验绑定（D-4：内核按 UID 匹配，发布时校验绑定）。
 */
object NyxValidator {

    private val policyPackageRegex = Regex("^[A-Za-z0-9_.]{1,255}$")
    private val templateIdRegex = Regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}$")
    private val androidPackageRegex = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun isValidPolicyPackage(value: String): Boolean = policyPackageRegex.matches(value)

    fun isValidAndroidPackage(value: String): Boolean =
        value.length <= 200 && androidPackageRegex.matches(value)

    fun validateConfig(config: NyxControlConfig): List<String> {
        val errors = mutableListOf<String>()
        if (config.schema != NYX_SCHEMA_VERSION) {
            errors += "配置 schema 必须为 $NYX_SCHEMA_VERSION（实际 ${config.schema}）"
        }

        // ---- 检测器 ----
        // 默认春秋检测器可移除；空列表合法（仅代表无检测器，不自动生成伪条目）。
        if (config.detectors.size > NYX_MAX_DETECTORS) {
            errors += "检测器数量超过上限 $NYX_MAX_DETECTORS"
        }
        val builtInDefault = config.detectors.filter { it.builtIn }
        val defaultEntry = config.detectors.firstOrNull { it.packageName == NYX_DEFAULT_DETECTOR_PACKAGE }
        if (defaultEntry != null && !defaultEntry.builtIn) {
            errors += "默认春秋检测器在列表中时必须保持 builtIn（不可被伪装为普通项）"
        }
        if (builtInDefault.any { it.packageName != NYX_DEFAULT_DETECTOR_PACKAGE }) {
            errors += "只有默认春秋检测器可以标记为内置"
        }
        addDuplicateErrors(
            errors,
            config.detectors.map { it.packageName },
            "检测器包名",
        )
        config.detectors.forEach { entry ->
            if (!isValidAndroidPackage(entry.packageName)) {
                errors += "检测器包名不合法：${entry.packageName}"
            }
            if (entry.label.length > 80) {
                errors += "检测器名称过长（>80）：${entry.packageName}"
            }
        }

        // ---- 包名清单 ----
        validatePackageList(errors, "瞬时快照触发包", config.transientTriggerPackages, NYX_MAX_PACKAGE_ENTRIES, required = config.transientSnapshotEnabled)
        validatePackageList(errors, "ptrace 黑名单检测器", config.ptraceBlacklistPackages, NYX_MAX_PACKAGE_ENTRIES, required = config.ptraceGuardEnabled)
        validatePackageList(errors, "受信任调试包", config.trustedDebugPackages, NYX_MAX_PACKAGE_ENTRIES, required = false)
        val ptraceOverlap = config.ptraceBlacklistPackages.intersect(config.trustedDebugPackages.toSet())
        if (ptraceOverlap.isNotEmpty()) {
            errors += "ptrace 黑名单与受信任调试包冲突：${ptraceOverlap.joinToString()}"
        }

        // ---- 数值范围 ----
        if (config.cleanTtlMs !in NYX_CLEAN_TTL_MIN_MS..NYX_CLEAN_TTL_MAX_MS) {
            errors += "clean TTL 必须在 ${NYX_CLEAN_TTL_MIN_MS}..${NYX_CLEAN_TTL_MAX_MS} ms"
        }
        if (config.transientSnapshotTtlMs !in NYX_SNAPSHOT_TTL_MIN_MS..NYX_SNAPSHOT_TTL_MAX_MS) {
            errors += "瞬时快照 TTL 必须在 ${NYX_SNAPSHOT_TTL_MIN_MS}..${NYX_SNAPSHOT_TTL_MAX_MS} ms"
        }
        if (config.mountinfoCacheTtlMs !in NYX_MOUNTINFO_TTL_MIN_MS..NYX_MOUNTINFO_TTL_MAX_MS) {
            errors += "mountinfo 缓存 TTL 必须在 ${NYX_MOUNTINFO_TTL_MIN_MS}..${NYX_MOUNTINFO_TTL_MAX_MS} ms"
        }
        if (config.gateOffRequestedAt != null && config.gateOffRequestedAt <= 0L) {
            errors += "关闭新增增强请求时间不合法"
        }

        // ---- sysfs 规则 ----
        if (config.sysfsRules.size > NYX_MAX_SYSFS_RULES) {
            errors += "sysfs 规则数量超过上限 $NYX_MAX_SYSFS_RULES"
        }
        addDuplicateErrors(errors, config.sysfsRules, "sysfs 规则")
        config.sysfsRules.forEach { rule ->
            when {
                rule.isBlank() -> errors += "sysfs 规则不能为空"
                !rule.startsWith("/") -> errors += "sysfs 规则必须是绝对路径：$rule"
                rule.length > 255 -> errors += "sysfs 规则过长（>255）：$rule"
                rule.contains("..") -> errors += "sysfs 规则不能包含 ..：$rule"
                rule.any { it.isWhitespace() || it.isISOControl() } -> errors += "sysfs 规则不能包含空白/控制字符：$rule"
                rule.any { it == '*' || it == '?' || it == '[' } -> errors += "sysfs 规则不支持通配符：$rule"
                else -> Unit
            }
        }
        if (config.sysfsRules.isNotEmpty() && config.sysfsRules.any { !it.startsWith("/sys/") && !it.startsWith("/proc/") }) {
            errors += "sysfs 规则只允许 /sys/ 或 /proc/ 下的绝对路径前缀（避免误伤其他内核面）"
        }

        // ---- printk 关键词 ----
        if (config.printkKeywords.size > NYX_MAX_PRINTK_KEYWORDS) {
            errors += "printk 关键词数量超过上限 $NYX_MAX_PRINTK_KEYWORDS"
        }
        addDuplicateErrors(errors, config.printkKeywords, "printk 关键词")
        if (config.printkFilterEnabled && config.printkKeywords.isEmpty()) {
            errors += "启用 printk 过滤时至少需要一个关键词"
        }
        config.printkKeywords.forEach { keyword ->
            if (keyword.isBlank()) errors += "printk 关键词不能为空"
            if (keyword.length > NYX_MAX_PRINTK_KEYWORD_LENGTH) {
                errors += "printk 关键词过长（>${NYX_MAX_PRINTK_KEYWORD_LENGTH}）：$keyword"
            }
            if (keyword.any { it.isWhitespace() || it.isISOControl() }) {
                errors += "printk 关键词不能包含空白/控制字符：$keyword"
            }
        }

        // ---- 管理器侧监测与本地执行必须可解释 ----
        if (config.localPolicyActionsEnabled && !config.policyHotReloadEnabled) {
            // 不强制热加载才能执行本地动作：本地执行是管理器真实动作，热加载只影响内核。
            // 但必须在 UI 明示两者独立；这里不加错误，避免误解为用户必须打开待内核项。
        }

        return errors.distinct()
    }

    fun validatePolicy(policy: PolicyDocument): List<String> {
        val errors = mutableListOf<String>()
        if (policy.schema != NYX_SCHEMA_VERSION) {
            errors += "策略 schema 必须为 $NYX_SCHEMA_VERSION（实际 ${policy.schema}）"
        }
        if (policy.version < 1) {
            errors += "策略 version 必须 >= 1（实际 ${policy.version}）"
        }
        if (policy.targets.size > NYX_MAX_TARGETS) {
            errors += "策略 target 数量超过上限 $NYX_MAX_TARGETS"
        }
        if (policy.templates.size > NYX_MAX_TEMPLATES) {
            errors += "策略模板数量超过上限 $NYX_MAX_TEMPLATES"
        }

        val templateIds = policy.templates.map { it.id }
        addDuplicateErrors(errors, templateIds, "模板 id")
        policy.templates.forEach { template ->
            if (!templateIdRegex.matches(template.id)) {
                errors += "模板 id 不合法（须为字母数字下划线开头，1..64，可含 . - _）：${template.id}"
            }
            if (template.actions.isEmpty()) {
                errors += "模板 ${template.id} 至少需要一个动作"
            }
            if (template.actions.size > NYX_MAX_ACTIONS_PER_TEMPLATE) {
                errors += "模板 ${template.id} 动作数量超过上限 $NYX_MAX_ACTIONS_PER_TEMPLATE"
            }
            if (template.actions.size != template.actions.distinct().size) {
                errors += "模板 ${template.id} 动作重复"
            }
            template.actions.filterNot { it.managerSideSupported }.forEach { action ->
                errors += "模板 ${template.id} 的动作 ${action.name.lowercase()} 当前没有可执行路径；本地策略只接受 revoke_su / umount_modules / audit_only，请删除该动作"
            }
            if (template.ttlMs != null && template.ttlMs !in NYX_CLEAN_TTL_MIN_MS..NYX_CLEAN_TTL_MAX_MS) {
                errors += "模板 ${template.id} ttl_ms 必须在 ${NYX_CLEAN_TTL_MIN_MS}..${NYX_CLEAN_TTL_MAX_MS}"
            }
            if (template.snapshotTtlMs != null && template.snapshotTtlMs !in NYX_SNAPSHOT_TTL_MIN_MS..NYX_SNAPSHOT_TTL_MAX_MS) {
                errors += "模板 ${template.id} snapshot_ttl_ms 必须在 ${NYX_SNAPSHOT_TTL_MIN_MS}..${NYX_SNAPSHOT_TTL_MAX_MS}"
            }
        }

        val seenPackages = mutableSetOf<String>()
        val seenUids = mutableMapOf<Int, String>()
        policy.targets.forEachIndexed { index, target ->
            val where = "target[$index](${target.packageName})"
            if (!isValidPolicyPackage(target.packageName)) {
                errors += "$where 包名不合法（契约允许 [A-Za-z0-9_.]，1..255）"
            }
            if (target.label.length > 128) {
                errors += "$where label 过长（>128）"
            }
            if (target.uids.isEmpty()) {
                errors += "$where 至少需要一个 UID"
            }
            if (target.uids.size > NYX_MAX_UIDS_PER_TARGET) {
                errors += "$where UID 数量超过上限 $NYX_MAX_UIDS_PER_TARGET"
            }
            target.uids.forEach { uid ->
                if (uid < 10_000) {
                    errors += "$where 只能指定普通 App UID（>=10000），实际 $uid"
                }
                if (uid in seenUids) {
                    errors += "$where UID $uid 已出现在其他 target"
                } else {
                    seenUids[uid] = where
                }
            }
            if (target.uids.size != target.uids.distinct().size) {
                errors += "$where UID 列表重复"
            }
            if (!seenPackages.add(target.packageName)) {
                errors += "$where 包名重复：同一 package 不能出现在多个 target"
            }
            // 同一 package/UID 同时 black+white：由 package 唯一 + uid 唯一共同保证。
            when (target.list) {
                PolicyList.BLACK -> {
                    if (target.template.isNullOrBlank()) {
                        errors += "$where 黑名单必须引用模板"
                    } else if (target.template !in templateIds) {
                        errors += "$where 引用了不存在的模板：${target.template}"
                    }
                }

                PolicyList.WHITE -> {
                    if (target.template != null && target.template !in templateIds) {
                        errors += "$where 引用了不存在的模板：${target.template}"
                    }
                }
            }
        }

        // 严格序列化大小限制（契约 payload <= 64 KiB）；未知字段/类型错误已在解码时拒绝。
        val encoded = runCatching { NyxJson.encodePolicy(policy) }.getOrNull()
        if (encoded != null) {
            if (encoded.length > NYX_MAX_POLICY_CHARS) {
                errors += "策略 JSON 超过 ${NYX_MAX_POLICY_CHARS} 字符上限"
            }
            val bytes = encoded.toByteArray(Charsets.UTF_8).size
            if (bytes > NYX_MAX_POLICY_BYTES) {
                errors += "策略 JSON 编码后 $bytes 字节，超过 ${NYX_MAX_POLICY_BYTES} 字节（64 KiB）上限"
            }
        }
        return errors.distinct()
    }

    /**
     * 发布/恢复/本地动作执行前的 package↔UID 绑定校验（D-4）。
     * 管理器仅解析当前用户、当前安装应用的主 UID；未安装/UID 变化/重装后必须重新解析并发布。
     */
    fun validateBindings(
        policy: PolicyDocument,
        resolve: (String) -> PackageResolution,
    ): List<String> {
        val errors = mutableListOf<String>()
        policy.targets.forEachIndexed { index, target ->
            val resolution = resolve(target.packageName)
            val where = "target[$index](${target.packageName})"
            val expected = resolution.uid
            if (expected == null) {
                val why = resolution.reason.ifBlank { "未安装或当前用户不可见" }
                errors += "$where 无法解析当前用户 UID：$why；请安装后重新解析并发布"
                return@forEachIndexed
            }
            target.uids.forEach { uid ->
                if (uid != expected) {
                    errors += "$where UID 绑定不匹配：策略中 $uid，当前 $expected（来源 ${resolution.source}）；重装/更新后需重新解析 UID 并重新发布"
                }
            }
        }
        return errors.distinct()
    }

    fun validateRescue(bundle: NyxRescueBundle): List<String> {
        val errors = mutableListOf<String>()
        if (bundle.schema != NYX_SCHEMA_VERSION) {
            errors += "救援快照 schema 必须为 $NYX_SCHEMA_VERSION（实际 ${bundle.schema}）"
        }
        if (bundle.exportedAt <= 0L) {
            errors += "救援快照时间不合法"
        }
        validateConfig(bundle.config).forEach { errors += "救援配置：$it" }
        validatePolicy(bundle.publishedPolicy).forEach { errors += "已发布策略：$it" }
        validatePolicy(bundle.draftPolicy).forEach { errors += "草稿策略：$it" }
        bundle.lastGoodPolicy?.let { validatePolicy(it).forEach { e -> errors += "上一稳定策略：$e" } }
        if (bundle.draftPolicy.version != bundle.publishedPolicy.version + 1) {
            errors += "救援快照版本不一致：草稿必须为已发布版本 + 1（${bundle.publishedPolicy.version} → ${bundle.draftPolicy.version}）"
        }
        bundle.lastGoodPolicy?.let {
            if (it.version >= bundle.publishedPolicy.version) {
                errors += "救援快照上一稳定版本必须早于已发布版本（${it.version} vs ${bundle.publishedPolicy.version}）"
            }
        }
        val encoded = runCatching { NyxJson.encodeRescue(bundle) }.getOrNull()
        if (encoded != null) {
            if (encoded.length > NYX_MAX_RESCUE_CHARS) {
                errors += "救援快照超过 ${NYX_MAX_RESCUE_CHARS} 字符上限"
            }
            val bytes = encoded.toByteArray(Charsets.UTF_8).size
            if (bytes > NYX_MAX_RESCUE_BYTES) {
                errors += "救援快照编码后 $bytes 字节，超过 ${NYX_MAX_RESCUE_BYTES} 字节（512 KiB）上限"
            }
        }
        return errors.distinct()
    }

    private fun validatePackageList(
        errors: MutableList<String>,
        label: String,
        packages: List<String>,
        max: Int,
        required: Boolean,
    ) {
        if (required && packages.isEmpty()) {
            errors += "$label 启用时不能为空"
        }
        if (packages.size > max) {
            errors += "$label 数量超过上限 $max"
        }
        addDuplicateErrors(errors, packages, label)
        packages.forEach { pkg ->
            if (!isValidAndroidPackage(pkg)) {
                errors += "$label 包含不合法包名：$pkg"
            }
        }
    }

    private fun addDuplicateErrors(errors: MutableList<String>, values: List<String>, label: String) {
        val dup = values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (dup.isNotEmpty()) {
            errors += "$label 重复：${dup.joinToString()}"
        }
    }
}
