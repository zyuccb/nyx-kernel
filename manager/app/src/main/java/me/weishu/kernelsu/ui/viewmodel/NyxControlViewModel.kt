package me.weishu.kernelsu.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.weishu.kernelsu.data.nyx.AuditEntry
import me.weishu.kernelsu.data.nyx.AuditSource
import me.weishu.kernelsu.data.nyx.CleanDepth
import me.weishu.kernelsu.data.nyx.CleanScope
import me.weishu.kernelsu.data.nyx.LauncherApplyResult
import me.weishu.kernelsu.data.nyx.LauncherMode
import me.weishu.kernelsu.data.nyx.LauncherState
import me.weishu.kernelsu.data.nyx.NYX_SCHEMA_VERSION
import me.weishu.kernelsu.data.nyx.NyxControlConfig
import me.weishu.kernelsu.data.nyx.NyxJson
import me.weishu.kernelsu.data.nyx.NyxLauncherManager
import me.weishu.kernelsu.data.nyx.NyxMode
import me.weishu.kernelsu.data.nyx.NyxPolicyState
import me.weishu.kernelsu.data.nyx.NyxRepository
import me.weishu.kernelsu.data.nyx.NyxStore
import me.weishu.kernelsu.data.nyx.NyxValidator
import me.weishu.kernelsu.data.nyx.PolicyDocument
import me.weishu.kernelsu.data.nyx.PolicyList
import me.weishu.kernelsu.data.nyx.PolicyTarget
import me.weishu.kernelsu.data.nyx.SelfCheckFix
import me.weishu.kernelsu.data.nyx.SelfCheckResult
import me.weishu.kernelsu.data.nyx.NyxRuntimeInfo
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.util.NyxMonitorService
import java.util.UUID

data class BindingView(
    val packageName: String,
    val configuredUids: List<Int>,
    val resolvedUid: Int?,
    val source: String,
    val error: String?,
) {
    val ok: Boolean get() = error == null
}

data class NyxUiState(
    val loading: Boolean = true,
    val config: NyxControlConfig = NyxControlConfig(),
    val policyState: NyxPolicyState? = null,
    val draftJson: String = "",
    val draftJsonErrors: List<String> = emptyList(),
    val draftJsonDirty: Boolean = false,
    val publishedBindings: List<BindingView> = emptyList(),
    val draftBindings: List<BindingView> = emptyList(),
    val runtime: NyxRuntimeInfo? = null,
    val launcher: LauncherState? = null,
    val monitorRunning: Boolean = false,
    val monitorSummary: String = "",
    val selfCheck: SelfCheckResult? = null,
    val audit: List<AuditEntry> = emptyList(),
    val busy: Boolean = false,
    val busyLabel: String = "",
    val notice: String? = null,
    val error: String? = null,
    val autoSnapshotAvailable: Boolean = false,
)

/**
 * 安全与策略中心 ViewModel。
 * 管理器真实可做的（配置保存、真实本地策略动作入口、别名切换、审计、救援、监测服务）才执行；
 * 内核 clean/snapshot/policy gate 等仍只显示“待内核”，不伪称已应用。
 */
class NyxControlViewModel : ViewModel() {
    private val app = ksuApp
    private val store = NyxStore(app)
    private val repo = NyxRepository(app)
    private val launcher = NyxLauncherManager(app)
    private val _ui = MutableStateFlow(NyxUiState())
    val uiState: StateFlow<NyxUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { loadInitial() }
    }

    private suspend fun loadInitial() {
        val policyState = runCatching { store.loadOrInitPolicyState() }.getOrNull()
        val config = runCatching { store.loadConfig() }.getOrDefault(NyxControlConfig())
        val launcherState = runCatching { launcher.readState() }.getOrNull()
        val audit = runCatching { store.loadAudit() }.getOrDefault(emptyList())
        val draftBindings = policyState?.let { computeBindings(it.draft) } ?: emptyList()
        val publishedBindings = policyState?.let { computeBindings(it.published) } ?: emptyList()
        _ui.update {
            it.copy(
                loading = false,
                config = config,
                policyState = policyState,
                draftJson = policyState?.let { s -> NyxJson.encodePolicy(s.draft) } ?: "",
                draftBindings = draftBindings,
                publishedBindings = publishedBindings,
                launcher = launcherState,
                audit = audit,
                autoSnapshotAvailable = store.hasAutoRescueSnapshot(),
                monitorRunning = NyxMonitorService.isRunning,
                monitorSummary = NyxMonitorService.lastSummary,
            )
        }
        syncMonitor(config)
        delay(300)
        refreshMonitorState()
        refreshRuntimeInternal()
    }

    fun dismissMessages() {
        _ui.update { it.copy(error = null, notice = null) }
    }

    fun refreshRuntime() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在只读探测…", error = null) }
            refreshRuntimeInternal()
            _ui.update { it.copy(busy = false, busyLabel = "") }
        }
    }

    private suspend fun refreshRuntimeInternal() {
        val config = _ui.value.config
        val runtime = runCatching { repo.probeRuntime(config.detectors) }.getOrElse { error ->
            _ui.update { it.copy(error = "运行时探测失败：${error.message ?: error.javaClass.simpleName}") }
            return
        }
        val bindings = bindingsForCurrentPolicies()
        val audit = runCatching { store.loadAudit() }.getOrDefault(_ui.value.audit)
        _ui.update {
            it.copy(
                runtime = runtime,
                launcher = runCatching { launcher.readState() }.getOrNull() ?: it.launcher,
                audit = audit,
                publishedBindings = bindings.first,
                draftBindings = if (it.draftJsonDirty) it.draftBindings else bindings.second,
                autoSnapshotAvailable = store.hasAutoRescueSnapshot(),
                monitorRunning = NyxMonitorService.isRunning,
                monitorSummary = NyxMonitorService.lastSummary,
            )
        }
        _ui.update { it.copy(notice = "运行时状态已刷新（只读探测；内核增强项仍待内核）") }
    }

    private fun bindingsForCurrentPolicies(): Pair<List<BindingView>, List<BindingView>> {
        val policy = _ui.value.policyState ?: return emptyList<BindingView>() to emptyList()
        return computeBindings(policy.published) to computeBindings(policy.draft)
    }

    private fun computeBindings(policy: PolicyDocument): List<BindingView> =
        policy.targets.map { target ->
            val resolution = runCatching { store.resolvePackage(target.packageName) }.getOrElse { error ->
                me.weishu.kernelsu.data.nyx.PackageResolution(
                    uid = null,
                    source = "未解析",
                    reason = error.message ?: error.javaClass.simpleName,
                )
            }
            val currentUid = resolution.uid
            val error = when {
                target.uids.isEmpty() -> "策略未声明 UID"
                currentUid == null -> "无法解析 UID：${resolution.reason.ifBlank { "未安装或当前用户不可见" }}"
                target.uids.any { it != currentUid } ->
                    "UID 不匹配：策略 ${target.uids.joinToString()}，当前 $currentUid（来源 ${resolution.source}）；重装/更新后需重新解析并发布"
                else -> null
            }
            BindingView(
                packageName = target.packageName,
                configuredUids = target.uids,
                resolvedUid = currentUid,
                source = resolution.source,
                error = error,
            )
        }

    fun onDraftJsonChange(text: String) {
        _ui.update { it.copy(draftJson = text, draftJsonDirty = true, draftJsonErrors = emptyList(), error = null, notice = null) }
    }

    private fun validateDraftPolicy(text: String, policyState: NyxPolicyState): Pair<PolicyDocument?, List<String>> {
        val (parsed, structuralErrors) = store.decodePolicyJson(text)
        if (parsed == null) return null to structuralErrors
        val errors = mutableListOf<String>()
        if (parsed.version != policyState.published.version + 1) {
            errors += "草稿版本必须为已发布版本 + 1（${policyState.published.version + 1}），实际 ${parsed.version}"
        }
        errors += store.validatePolicyBindings(parsed)
        return parsed to errors.distinct()
    }

    fun validateDraft() {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _ui.value.policyState ?: return@launch
            val (parsed, errors) = validateDraftPolicy(_ui.value.draftJson, state)
            val bindings = parsed?.let { computeBindings(it) } ?: emptyList()
            _ui.update {
                it.copy(
                    draftJsonErrors = errors,
                    draftBindings = bindings,
                    draftJsonDirty = false,
                    error = if (errors.isEmpty()) null else "草稿校验未通过：${errors.first()}",
                    notice = if (errors.isEmpty()) "草稿校验通过（本地）；发布前仍会再次校验 UID 绑定" else null,
                )
            }
            audit(
                action = "policy_validate",
                result = if (errors.isEmpty()) "passed" else "failed",
                detail = if (errors.isEmpty()) "草稿 JSON 校验通过（未发布）" else errors.joinToString("；").take(500),
            )
        }
    }

    /**
     * 发布草稿：严格解析当前 JSON + 版本必须为 published+1 + package↔UID 绑定校验；全部通过才替换
     * 本地 published/lastGood；任何失败都不改变当前稳定策略。内核应用永远显示为待内核（feature 19）。
     */
    fun publishDraft() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在校验并发布策略…", error = null, notice = null) }
            try {
                val current = _ui.value.policyState
                if (current == null) {
                    _ui.update { it.copy(error = "策略状态尚未加载") }
                    return@launch
                }
                val (parsed, errors) = validateDraftPolicy(_ui.value.draftJson, current)
                if (parsed == null || errors.isNotEmpty()) {
                    _ui.update {
                        it.copy(
                            draftJsonErrors = errors,
                            draftBindings = parsed?.let { p -> computeBindings(p) } ?: it.draftBindings,
                            draftJsonDirty = false,
                        )
                    }
                    audit("policy_publish", "rejected", detail = "发布被拒绝（校验失败）：${errors.joinToString("；").take(500)}")
                    _ui.update { it.copy(error = "发布被拒绝，当前已发布策略未改变：${errors.joinToString("；")}") }
                    return@launch
                }
                val newState = NyxPolicyState(
                    published = parsed,
                    draft = parsed.copy(version = parsed.version + 1),
                    lastGood = current.published,
                    pendingKernelApply = true,
                )
                val stateErrors = store.validatePolicyState(newState)
                if (stateErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "发布被拒绝：${stateErrors.joinToString("；")}") }
                    audit("policy_publish", "rejected", detail = stateErrors.joinToString("；").take(500))
                    return@launch
                }
                val saveErrors = store.savePolicyState(newState)
                if (saveErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "发布失败（已发布策略未改变）：${saveErrors.joinToString("；")}") }
                    audit("policy_publish", "failed", detail = saveErrors.joinToString("；").take(500))
                    return@launch
                }
                _ui.update {
                    it.copy(
                        policyState = newState,
                        draftJson = NyxJson.encodePolicy(newState.draft),
                        draftJsonErrors = emptyList(),
                        draftJsonDirty = false,
                        publishedBindings = computeBindings(newState.published),
                        draftBindings = computeBindings(newState.draft),
                        notice = "已发布本地策略 v${newState.published.version}；lastGood=v${newState.lastGood?.version}；" +
                            "内核应用待 feature 19（未应用），旧内核版本不会被声称已回退。",
                    )
                }
                audit(
                    action = "policy_publish",
                    result = "local_published_pending_kernel",
                    detail = "本地发布 v${newState.published.version}（上次已发布 v${current.published.version} 作为 lastGood）；" +
                        "UID 绑定校验通过；pendingKernelApply=true；内核应用待 feature 19。",
                )
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    /** 回滚到上一稳定版本（仅本地已保存版本；内核从未应用，仍标记待内核）。无 lastGood 时拒绝。 */
    fun rollbackToLastGood() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在校验并回滚…", error = null, notice = null) }
            try {
                val current = _ui.value.policyState
                val lastGood = current?.lastGood
                if (current == null || lastGood == null) {
                    _ui.update { it.copy(error = "没有上一稳定版本可回滚（lastGood 为空）；当前策略未改变") }
                    return@launch
                }
                val errors = (NyxValidator.validatePolicy(lastGood) + store.validatePolicyBindings(lastGood)).distinct()
                if (errors.isNotEmpty()) {
                    _ui.update { it.copy(error = "回滚被拒绝：${errors.joinToString("；")}") }
                    audit("policy_rollback", "rejected", detail = errors.joinToString("；").take(500))
                    return@launch
                }
                val newState = NyxPolicyState(
                    published = lastGood,
                    draft = lastGood.copy(version = lastGood.version + 1),
                    lastGood = null,
                    pendingKernelApply = true,
                )
                val stateErrors = store.validatePolicyState(newState)
                if (stateErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "回滚被拒绝：${stateErrors.joinToString("；")}") }
                    return@launch
                }
                val saveErrors = store.savePolicyState(newState)
                if (saveErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "回滚失败（当前策略未改变）：${saveErrors.joinToString("；")}") }
                    return@launch
                }
                _ui.update {
                    it.copy(
                        policyState = newState,
                        draftJson = NyxJson.encodePolicy(newState.draft),
                        draftJsonErrors = emptyList(),
                        draftJsonDirty = false,
                        publishedBindings = computeBindings(newState.published),
                        draftBindings = computeBindings(newState.draft),
                        notice = "已回滚为本地策略 v${newState.published.version}（lastGood 已消费）；内核应用待 feature 19，不伪称内核已回滚。",
                    )
                }
                audit(
                    action = "policy_rollback",
                    result = "local_rollback_pending_kernel",
                    detail = "本地回滚到 lastGood v${newState.published.version}；lastGood 清空；pendingKernelApply=true；内核应用待 feature 19。",
                )
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    fun updateConfig(label: String, transform: (NyxControlConfig) -> NyxControlConfig) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value.config
            val gateActive = current.gateOffRequestedAt != null
            val newConfig = transform(current).copy(schema = NYX_SCHEMA_VERSION)
            if (gateActive && (newConfig.silentDegradeEnabled || newConfig.transientSnapshotEnabled || newConfig.localPolicyActionsEnabled)) {
                _ui.update { it.copy(error = "已记录 gate-off 请求：自动降级/快照/本地策略动作保持关闭；请先恢复自动救援快照清除请求") }
                return@launch
            }
            val errors = NyxValidator.validateConfig(newConfig)
            if (errors.isNotEmpty()) {
                _ui.update { it.copy(error = "配置校验失败，未保存：${errors.joinToString("；")}") }
                return@launch
            }
            val saveErrors = store.saveConfig(newConfig)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "配置保存失败：${saveErrors.joinToString("；")}") }
                return@launch
            }
            _ui.update {
                it.copy(
                    config = newConfig,
                    notice = "已保存：$label（配置已落盘；标注待内核的项未在内核生效）",
                    error = null,
                    monitorRunning = NyxMonitorService.isRunning,
                    monitorSummary = NyxMonitorService.lastSummary,
                )
            }
            audit("config_update", "saved_local", detail = "本地配置变更：$label")
            syncMonitor(newConfig)
            delay(350)
            refreshMonitorState()
        }
    }

    fun setLauncherMode(mode: LauncherMode) {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在切换启动入口…", error = null, notice = null) }
            try {
                val result: LauncherApplyResult = launcher.apply(mode)
                val config = store.loadConfig()
                if (result.ok) {
                    val saveErrors = store.saveConfig(config.copy(launcherMode = mode))
                    _ui.update {
                        it.copy(
                            launcher = result.state,
                            config = if (saveErrors.isEmpty()) config.copy(launcherMode = mode) else it.config,
                            notice = if (saveErrors.isEmpty()) {
                                result.message + "；应用包名/application label 未改变（仅静态启动别名/标签）"
                            } else {
                                result.message + "；但 launcherMode 配置保存失败：${saveErrors.joinToString("；")}"
                            },
                        )
                    }
                    audit(
                        action = "launcher_mode",
                        result = if (saveErrors.isEmpty()) "applied_verified" else "applied_config_save_failed",
                        detail = result.message + "；mode=${mode.name}；实际已启用=${result.state.enabledAliases.joinToString()}",
                    )
                } else {
                    _ui.update {
                        it.copy(
                            launcher = result.state,
                            error = result.message + "；实际启动入口状态已回读，配置未改变",
                        )
                    }
                    audit("launcher_mode", "failed_verified", detail = result.message)
                }
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    fun restoreLauncherDefault() = setLauncherMode(LauncherMode.DEFAULT)

    fun runSelfCheck() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在运行只读自检…", error = null, notice = null) }
            try {
                val current = _ui.value
                val policyState = current.policyState ?: runCatching { store.loadOrInitPolicyState() }.getOrNull()
                if (policyState == null) {
                    _ui.update { it.copy(error = "无法加载策略状态，自检未完成") }
                    return@launch
                }
                val config = current.config
                val result = repo.runSelfCheck(
                    config = config,
                    policyState = policyState,
                    publishedBindingErrors = store.validatePolicyBindings(policyState.published),
                    draftBindingErrors = store.validatePolicyBindings(policyState.draft),
                    runtime = current.runtime,
                )
                val runtime = current.runtime?.copy(
                    detectors = result.detectors,
                    chopin = result.chopin ?: current.runtime.chopin,
                    kernel = result.kernel ?: current.runtime.kernel,
                )
                _ui.update {
                    it.copy(
                        selfCheck = result,
                        runtime = runtime,
                        notice = "自检完成：${result.summary}",
                    )
                }
                audit("self_check", "completed_readonly", detail = result.summary + "；未执行内核写入")
            } catch (error: Throwable) {
                _ui.update { it.copy(error = "自检失败：${error.message ?: error.javaClass.simpleName}") }
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    fun applySelfCheckFix(fix: SelfCheckFix) {
        val newConfig = when (fix) {
            SelfCheckFix.DISABLE_DEBUG_MODE -> _ui.value.config.copy(mode = NyxMode.NORMAL)
            SelfCheckFix.DISABLE_DYNAMIC_HOOK_UNLOAD -> _ui.value.config.copy(dynamicHookUnloadEnabled = false)
        }
        updateConfig("自检修复：${fix.name}", { newConfig })
    }

    fun gateOffAll() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在保存自动救援快照并关闭本地增强…", error = null, notice = null) }
            try {
                val errors = store.gateOffAll()
                if (errors.isNotEmpty()) {
                    _ui.update { it.copy(error = "一键关闭未完成（未保存快照/配置）：${errors.joinToString("；")}") }
                    audit("gate_off", "failed", detail = errors.joinToString("；").take(500))
                    return@launch
                }
                val config = store.loadConfig()
                val policyState = store.loadOrInitPolicyState()
                val launcherResult = launcher.apply(LauncherMode.DEFAULT)
                val launcherNote = if (launcherResult.ok) "启动入口已恢复默认" else "启动入口恢复失败：${launcherResult.message}"
                val auditEntries = runCatching { store.loadAudit() }.getOrDefault(emptyList())
                _ui.update {
                    it.copy(
                        config = config,
                        policyState = policyState,
                        draftJson = NyxJson.encodePolicy(policyState.draft),
                        draftBindings = computeBindings(policyState.draft),
                        publishedBindings = computeBindings(policyState.published),
                        launcher = launcherResult.state,
                        audit = auditEntries,
                        autoSnapshotAvailable = store.hasAutoRescueSnapshot(),
                        monitorRunning = NyxMonitorService.isRunning,
                        notice = "本地新增增强已全部关闭并保存自动救援快照；gateOffRequestedAt 已记录；" +
                            "内核 gate 待 feature 36（未关闭内核）；$launcherNote；策略内容未改，内核应用仍待 feature 19。",
                    )
                }
                syncMonitor(config)
                audit(
                    action = "gate_off",
                    result = "local_off_kernel_pending",
                    detail = "已保存自动救援快照；本地新增增强/自动触发/最小暴露/模式/Chopin 自动保守关闭；启动入口恢复=${launcherResult.ok}；" +
                        "gateOffRequestedAt=${config.gateOffRequestedAt}；内核 gate 待 feature 36（未执行）；策略内容未改。",
                )
                delay(300)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    fun restoreAutoSnapshot() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在恢复自动救援快照…", error = null, notice = null) }
            try {
                val errors = store.restoreAutoRescueSnapshot()
                if (errors.isNotEmpty()) {
                    _ui.update { it.copy(error = "恢复自动救援快照失败（现有状态未覆盖）：${errors.joinToString("；")}") }
                    audit("rescue_restore_auto", "rejected", detail = errors.joinToString("；").take(500))
                    return@launch
                }
                val config = store.loadConfig()
                val policyState = store.loadOrInitPolicyState()
                val launcherResult = launcher.apply(config.launcherMode)
                val launcherNote = if (launcherResult.ok) "启动入口已按快照恢复" else "启动入口恢复失败：${launcherResult.message}"
                val auditEntries = runCatching { store.loadAudit() }.getOrDefault(emptyList())
                _ui.update {
                    it.copy(
                        config = config,
                        policyState = policyState,
                        draftJson = NyxJson.encodePolicy(policyState.draft),
                        draftJsonErrors = emptyList(),
                        draftJsonDirty = false,
                        draftBindings = computeBindings(policyState.draft),
                        publishedBindings = computeBindings(policyState.published),
                        launcher = launcherResult.state,
                        audit = auditEntries,
                        autoSnapshotAvailable = store.hasAutoRescueSnapshot(),
                        monitorRunning = NyxMonitorService.isRunning,
                        notice = "已恢复自动救援快照：本地配置/策略恢复；自动降级/快照/本地策略动作仍强制关闭；" +
                            "gate 本地请求已清除；策略 pendingKernelApply=true，需重新发布；$launcherNote；" +
                            "内核 gate 仍需重新请求（待内核 feature 36）。",
                    )
                }
                syncMonitor(config)
                audit(
                    action = "rescue_restore_auto",
                    result = "restored_local_pending_kernel",
                    detail = "已恢复自动救援快照；安全配置强制自动增强关闭；gate 请求清除；策略 pendingKernelApply=true（需重新发布）；" +
                        "启动入口恢复=${launcherResult.ok}；内核 gate 待 feature 36。",
                )
                delay(300)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    fun startMonitor() {
        viewModelScope.launch(Dispatchers.IO) {
            val config = _ui.value.config
            if (config.gateOffRequestedAt != null) {
                _ui.update { it.copy(error = "已记录 gate-off 请求；监测不会启动") }
                return@launch
            }
            if (!config.silentDegradeEnabled && !config.transientSnapshotEnabled) {
                _ui.update { it.copy(error = "自动降级/快照均未开启；监测服务不会启动（仅只读监测由页面手动刷新）") }
                return@launch
            }
            NyxMonitorService.start(app)
            audit("monitor_start", "requested", detail = "请求启动检测器监测前台服务；不保证系统一定启动")
            delay(500)
            refreshMonitorState()
        }
    }

    fun stopMonitor() {
        viewModelScope.launch(Dispatchers.IO) {
            NyxMonitorService.stop(app)
            audit("monitor_stop", "requested", detail = "请求停止检测器监测前台服务")
            delay(300)
            refreshMonitorState()
        }
    }

    private fun refreshMonitorState() {
        _ui.update {
            it.copy(
                monitorRunning = NyxMonitorService.isRunning,
                monitorSummary = NyxMonitorService.lastSummary,
            )
        }
    }

    private fun syncMonitor(config: NyxControlConfig) {
        val auto = config.gateOffRequestedAt == null && (config.silentDegradeEnabled || config.transientSnapshotEnabled)
        if (auto) {
            NyxMonitorService.start(app)
        } else {
            NyxMonitorService.stop(app)
        }
    }

    fun clearAudit() {
        viewModelScope.launch(Dispatchers.IO) {
            store.clearAudit()
            audit("audit_clear", "local_cleared", detail = "清空管理器本地私有审计（仅管理器存储）")
        }
    }

    private fun audit(action: String, result: String, packageName: String = "", uid: Int = 0, detail: String = "") {
        runCatching {
            store.appendAudit(
                AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = System.currentTimeMillis(),
                    source = AuditSource.MANAGER,
                    action = action,
                    packageName = packageName,
                    uid = uid,
                    result = result,
                    detail = detail,
                ),
            )
        }
        val latest = runCatching { store.loadAudit() }.getOrNull() ?: return
        _ui.update { it.copy(audit = latest) }
    }

    // ---- 文件导入导出（SAF Uri；严格校验，非法输入不覆盖当前状态） ----

    fun exportPublishedPolicy(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _ui.value.policyState
            if (state == null) {
                _ui.update { it.copy(error = "策略状态尚未加载，无法导出") }
                return@launch
            }
            val text = NyxJson.encodePolicy(state.published)
            val errors = NyxValidator.validatePolicy(state.published)
            if (errors.isNotEmpty()) {
                _ui.update { it.copy(error = "已发布策略校验失败，未导出：${errors.joinToString("；")}") }
                return@launch
            }
            if (text.length > me.weishu.kernelsu.data.nyx.NYX_MAX_POLICY_CHARS ||
                text.toByteArray(Charsets.UTF_8).size > me.weishu.kernelsu.data.nyx.NYX_MAX_POLICY_BYTES
            ) {
                _ui.update { it.copy(error = "已发布策略超过 64 KiB 上限，未导出") }
                return@launch
            }
            writeText(uri, text)?.let { error ->
                _ui.update { it.copy(error = "导出策略失败：$error") }
                audit("policy_export", "failed", detail = error)
                return@launch
            }
            _ui.update { it.copy(notice = "已导出已发布策略 v${state.published.version}（严格 JSON；未导出草稿）") }
            audit("policy_export", "exported_published", detail = "导出本地已发布策略 v${state.published.version}（未发布内核）")
        }
    }

    fun importPolicy(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _ui.value.policyState ?: run {
                _ui.update { it.copy(error = "策略状态尚未加载，无法导入") }
                return@launch
            }
            val (text, readError) = readText(uri)
            if (text == null) {
                _ui.update { it.copy(error = "导入策略失败：${readError ?: "无法读取文件"}") }
                return@launch
            }
            val (policy, decodeErrors) = store.decodePolicyJson(text)
            if (policy == null) {
                _ui.update { it.copy(error = "导入策略被拒绝（未改变草稿）：${decodeErrors.joinToString("；")}", draftJsonErrors = decodeErrors) }
                audit("policy_import", "rejected", detail = decodeErrors.joinToString("；").take(500))
                return@launch
            }
            val errors = mutableListOf<String>()
            if (policy.version != state.published.version + 1) {
                errors += "导入版本必须为已发布版本 + 1（${state.published.version + 1}），实际 ${policy.version}"
            }
            errors += store.validatePolicyBindings(policy)
            val bindings = computeBindings(policy)
            _ui.update {
                it.copy(
                    draftJson = NyxJson.encodePolicy(policy),
                    draftJsonErrors = errors.distinct(),
                    draftJsonDirty = false,
                    draftBindings = bindings,
                    notice = if (errors.isEmpty()) {
                        "已导入策略到草稿（未发布）；请点击『发布草稿』"
                    } else {
                        "已导入草稿但校验未通过，发布将阻塞：${errors.first()}"
                    },
                )
            }
            audit(
                "policy_import",
                if (errors.isEmpty()) "draft_imported" else "draft_imported_with_errors",
                detail = "导入策略 v${policy.version} 到草稿（未发布）；校验错误=${errors.size}：" + errors.joinToString("；").take(400),
            )
        }
    }

    fun exportRescue(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bundle = store.buildRescueBundle()
            val errors = (NyxValidator.validateRescue(bundle) + store.validateRescueBindings(bundle)).distinct()
            if (errors.isNotEmpty()) {
                _ui.update { it.copy(error = "导出救援快照前校验失败：${errors.joinToString("；")}") }
                audit("rescue_export", "failed", detail = errors.joinToString("；").take(500))
                return@launch
            }
            val text = store.encodeRescue(bundle)
            if (text.length > me.weishu.kernelsu.data.nyx.NYX_MAX_RESCUE_CHARS ||
                text.toByteArray(Charsets.UTF_8).size > me.weishu.kernelsu.data.nyx.NYX_MAX_RESCUE_BYTES
            ) {
                _ui.update { it.copy(error = "救援快照超过 512 KiB 上限，未导出") }
                return@launch
            }
            writeText(uri, text)?.let { error ->
                _ui.update { it.copy(error = "导出救援快照失败：$error") }
                audit("rescue_export", "failed", detail = error)
                return@launch
            }
            _ui.update { it.copy(notice = "已导出救援快照（含当前配置、published/draft/lastGood；不含审计/内核状态）") }
            audit("rescue_export", "exported", detail = "导出救援快照（未应用）")
        }
    }

    fun importRescue(uri: Uri) {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在校验并应用救援快照…", error = null, notice = null) }
            try {
                val (text, readError) = readText(uri)
                if (text == null) {
                    _ui.update { it.copy(error = "导入救援快照失败：${readError ?: "无法读取文件"}") }
                    return@launch
                }
                val (bundle, errors) = store.decodeRescueJson(text)
                if (bundle == null) {
                    _ui.update { it.copy(error = "导入救援快照被拒绝（未改变现有状态）：${errors.joinToString("；")}") }
                    audit("rescue_import", "rejected", detail = errors.joinToString("；").take(500))
                    return@launch
                }
                val applyErrors = store.applyRescueBundle(bundle)
                if (applyErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "应用救援快照失败（未改变现有状态）：${applyErrors.joinToString("；")}") }
                    audit("rescue_import", "rejected", detail = applyErrors.joinToString("；").take(500))
                    return@launch
                }
                val config = store.loadConfig()
                val policyState = store.loadOrInitPolicyState()
                val launcherResult = launcher.apply(config.launcherMode)
                val launcherNote = if (launcherResult.ok) "启动入口已按快照恢复" else "启动入口恢复失败：${launcherResult.message}"
                val auditEntries = runCatching { store.loadAudit() }.getOrDefault(emptyList())
                _ui.update {
                    it.copy(
                        config = config,
                        policyState = policyState,
                        draftJson = NyxJson.encodePolicy(policyState.draft),
                        draftJsonErrors = emptyList(),
                        draftJsonDirty = false,
                        draftBindings = computeBindings(policyState.draft),
                        publishedBindings = computeBindings(policyState.published),
                        launcher = launcherResult.state,
                        audit = auditEntries,
                        autoSnapshotAvailable = store.hasAutoRescueSnapshot(),
                        monitorRunning = NyxMonitorService.isRunning,
                        notice = "已应用导入的救援快照：自动降级/快照/本地动作强制关闭；gate 本地请求清除；" +
                            "策略 pendingKernelApply=true（需重新发布）；$launcherNote；内核 gate 待 feature 36。",
                    )
                }
                syncMonitor(config)
                audit(
                    "rescue_import",
                    "applied_local_pending_kernel",
                    detail = "导入并应用救援快照；自动增强强制关闭；策略 pendingKernelApply=true；启动入口恢复=${launcherResult.ok}；内核 gate 待 feature 36。",
                )
                delay(300)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    private suspend fun readText(uri: Uri): Pair<String?, String?> {
        val text = runCatching {
            app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrElse { error ->
            return null to "读取文件失败：${error.message ?: error.javaClass.simpleName}"
        }
        return if (text == null) null to "无法打开所选文件" else text to null
    }

    private suspend fun writeText(uri: Uri, text: String): String? = runCatching {
        val stream = app.contentResolver.openOutputStream(uri) ?: error("无法打开目标文件")
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        null
    }.getOrElse { error -> error.message ?: error.javaClass.simpleName }
}
