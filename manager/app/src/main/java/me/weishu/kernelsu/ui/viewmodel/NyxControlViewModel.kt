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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.weishu.kernelsu.data.nyx.AuditEntry
import me.weishu.kernelsu.data.nyx.AuditSource
import me.weishu.kernelsu.data.nyx.DetectorEntry
import me.weishu.kernelsu.data.nyx.DetectorMode
import me.weishu.kernelsu.data.nyx.LauncherApplyResult
import me.weishu.kernelsu.data.nyx.LauncherMode
import me.weishu.kernelsu.data.nyx.LauncherState
import me.weishu.kernelsu.data.nyx.NYX_DEFAULT_DETECTOR_LABEL
import me.weishu.kernelsu.data.nyx.NYX_DEFAULT_DETECTOR_PACKAGE
import me.weishu.kernelsu.data.nyx.NYX_DEFAULT_TEMPLATE_ID
import me.weishu.kernelsu.data.nyx.NYX_MAX_DETECTORS
import me.weishu.kernelsu.data.nyx.NYX_MAX_POLICY_BYTES
import me.weishu.kernelsu.data.nyx.NYX_MAX_POLICY_CHARS
import me.weishu.kernelsu.data.nyx.NYX_MAX_RESCUE_BYTES
import me.weishu.kernelsu.data.nyx.NYX_MAX_RESCUE_CHARS
import me.weishu.kernelsu.data.nyx.NYX_MAX_TARGETS
import me.weishu.kernelsu.data.nyx.NYX_MAX_TEMPLATES
import me.weishu.kernelsu.data.nyx.NYX_SCHEMA_VERSION
import me.weishu.kernelsu.data.nyx.NyxControlConfig
import me.weishu.kernelsu.data.nyx.NyxJson
import me.weishu.kernelsu.data.nyx.NyxLauncherManager
import me.weishu.kernelsu.data.nyx.NyxPolicyState
import me.weishu.kernelsu.data.nyx.NyxRepository
import me.weishu.kernelsu.data.nyx.NyxRuntimeInfo
import me.weishu.kernelsu.data.nyx.NyxStore
import me.weishu.kernelsu.data.nyx.NyxValidator
import me.weishu.kernelsu.data.nyx.PolicyDocument
import me.weishu.kernelsu.data.nyx.PolicyList
import me.weishu.kernelsu.data.nyx.PolicyTarget
import me.weishu.kernelsu.data.nyx.SelfCheckResult
import me.weishu.kernelsu.data.nyx.defaultPolicyTemplate
import me.weishu.kernelsu.data.nyx.localTriggerDetectors
import me.weishu.kernelsu.data.nyx.withDerivedLocalActions
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.util.NyxMonitorService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
)

/**
 * 返回触发模式不可启用的原因；null 表示已发布策略中存在有效的 BLACK 目标、模板和当前 UID 绑定。
 * UI 用它在按钮旁给出明确原因；ViewModel 在保存模式/发布/回滚时会重新校验，不依赖 UI 预处理。
 */
fun NyxUiState.triggerEligibilityIssue(packageName: String): String? {
    val policy = policyState?.published ?: return "策略尚未加载"
    val target = policy.targets.firstOrNull { it.packageName == packageName && it.list == PolicyList.BLACK }
        ?: return "已发布策略中没有该包的黑名单目标"
    if (target.template.isNullOrBlank() || policy.templates.none { it.id == target.template }) {
        return "黑名单目标引用的模板不存在"
    }
    val binding = publishedBindings.firstOrNull { it.packageName == packageName }
        ?: return "尚未记录该包的 UID 绑定"
    return binding.error
}

private data class DraftCheck(
    val policy: PolicyDocument?,
    val persistable: Boolean,
    val errors: List<String>,
    val bindingErrors: List<String>,
)

/**
 * Nyx 安全与策略 ViewModel（仅管理器本地真实能力）：
 * - 检测器增减/模式、前台监测服务（仅触发模式且已发布目标/UID 有效时运行）；
 * - 目标与 UID 绑定（草稿操作、发布时强校验、一键重绑）；
 * - 策略 JSON 编辑/校验/本地发布/回滚、导入导出；
 * - 启动入口别名、只读暴露面自检、审计、手动救援快照、默认入口+草稿恢复、脱敏诊断导出。
 * 不执行、不显示任何内核写入、热加载、快照、clean 或 gate 伪状态。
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
        val loaded = runCatching { store.loadConfig() }.getOrDefault(NyxControlConfig()).withDerivedLocalActions()
        if (runCatching { store.saveConfig(loaded) }.isFailure) {
            // 配置归一化保存失败不阻塞读取；页面仍使用派生后的内存状态。
        }
        val config = loaded
        val policyState = runCatching { store.loadOrInitPolicyState() }.getOrNull()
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
                monitorRunning = NyxMonitorService.isRunning,
                monitorSummary = NyxMonitorService.lastSummary,
            )
        }
        syncMonitor(config)
        delay(250)
        refreshMonitorState()
        refreshRuntimeInternal(showNotice = false)
    }

    fun dismissMessages() {
        _ui.update { it.copy(error = null, notice = null) }
    }

    fun refreshRuntime() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在只读探测…", error = null, notice = null) }
            try {
                refreshRuntimeInternal(showNotice = true)
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    private suspend fun refreshRuntimeInternal(showNotice: Boolean) {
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
                monitorRunning = NyxMonitorService.isRunning,
                monitorSummary = NyxMonitorService.lastSummary,
                notice = if (showNotice) "运行时状态已刷新（只读探测）" else it.notice,
                error = if (showNotice) null else it.error,
            )
        }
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

    private fun isTriggerEligible(packageName: String, policy: PolicyDocument, bindings: List<BindingView>): Boolean {
        val target = policy.targets.firstOrNull { it.packageName == packageName && it.list == PolicyList.BLACK }
            ?: return false
        if (target.template.isNullOrBlank() || policy.templates.none { it.id == target.template }) return false
        val binding = bindings.firstOrNull { it.packageName == packageName } ?: return false
        return binding.ok
    }

    // ---------------------------------------------------------------------
    // 检测器与监测服务
    // ---------------------------------------------------------------------

    fun addDetector(packageName: String) {
        if (_ui.value.busy) return
        val pkg = packageName.trim()
        if (!NyxValidator.isValidAndroidPackage(pkg)) {
            _ui.update { it.copy(error = "检测器包名不合法：$pkg", notice = null) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value.config
            if (current.detectors.any { it.packageName == pkg }) {
                _ui.update { it.copy(error = "检测器已存在：$pkg", notice = null) }
                return@launch
            }
            if (current.detectors.size >= NYX_MAX_DETECTORS) {
                _ui.update { it.copy(error = "检测器数量已达上限 $NYX_MAX_DETECTORS", notice = null) }
                return@launch
            }
            val entry = if (pkg == NYX_DEFAULT_DETECTOR_PACKAGE) {
                DetectorEntry(packageName = pkg, label = NYX_DEFAULT_DETECTOR_LABEL, builtIn = true, mode = DetectorMode.OBSERVE)
            } else {
                DetectorEntry(packageName = pkg, label = pkg, builtIn = false, mode = DetectorMode.OBSERVE)
            }
            val newConfig = current.copy(
                schema = NYX_SCHEMA_VERSION,
                detectors = current.detectors + entry,
            ).withDerivedLocalActions()
            val errors = NyxValidator.validateConfig(newConfig)
            if (errors.isNotEmpty()) {
                _ui.update { it.copy(error = "检测器未添加：${errors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.saveConfig(newConfig)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "检测器未添加（配置保存失败）：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(config = newConfig, notice = "已添加检测器：$pkg（默认仅观察；不会自动触发）", error = null)
            }
            audit("detector_add", "saved_local", packageName = pkg, detail = "添加检测器；默认模式=仅观察；未自动启用触发")
        }
    }

    fun removeDetector(packageName: String) {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value.config
            val existing = current.detectors.firstOrNull { it.packageName == packageName }
            if (existing == null) {
                _ui.update { it.copy(error = "检测器不存在：$packageName", notice = null) }
                return@launch
            }
            val newConfig = current.copy(
                schema = NYX_SCHEMA_VERSION,
                detectors = current.detectors.filterNot { it.packageName == packageName },
            ).withDerivedLocalActions()
            val errors = NyxValidator.validateConfig(newConfig)
            if (errors.isNotEmpty()) {
                _ui.update { it.copy(error = "检测器未移除：${errors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.saveConfig(newConfig)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "检测器未移除（配置保存失败）：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(
                    config = newConfig,
                    notice = "已移除检测器：$packageName；策略目标不会自动删除，请按需在目标列表移除",
                    error = null,
                )
            }
            audit(
                "detector_remove",
                "saved_local",
                packageName = packageName,
                detail = "移除检测器；原模式=${existing.mode.name.lowercase()}；未自动删除策略目标",
            )
            syncMonitor(newConfig)
            delay(250)
            refreshMonitorState()
        }
    }

    fun setDetectorMode(packageName: String, mode: DetectorMode) {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value
            val currentConfig = current.config
            val existing = currentConfig.detectors.firstOrNull { it.packageName == packageName }
            if (existing == null) {
                _ui.update { it.copy(error = "检测器不存在：$packageName", notice = null) }
                return@launch
            }
            if (mode == DetectorMode.LOCAL_POLICY) {
                val policyState = current.policyState ?: runCatching { store.loadOrInitPolicyState() }.getOrNull()
                if (policyState == null) {
                    _ui.update { it.copy(error = "策略状态尚未加载，无法启用触发模式", notice = null) }
                    return@launch
                }
                val bindings = computeBindings(policyState.published)
                if (!isTriggerEligible(packageName, policyState.published, bindings)) {
                    _ui.update {
                        it.copy(
                            error = "不能启用触发本地策略：已发布策略中没有 $packageName 的有效 BLACK 目标/模板与当前 UID 绑定。请先发布目标并绑定当前 UID，或保持仅观察。",
                            notice = null,
                        )
                    }
                    audit(
                        "detector_mode",
                        "rejected",
                        packageName = packageName,
                        detail = "启用触发模式被拒绝：缺少有效已发布 BLACK 目标/UID 绑定",
                    )
                    return@launch
                }
            }
            val newConfig = currentConfig.copy(
                schema = NYX_SCHEMA_VERSION,
                detectors = currentConfig.detectors.map {
                    if (it.packageName == packageName) it.copy(mode = mode) else it
                },
            ).withDerivedLocalActions()
            val errors = NyxValidator.validateConfig(newConfig)
            if (errors.isNotEmpty()) {
                _ui.update { it.copy(error = "检测器模式未保存：${errors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.saveConfig(newConfig)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "检测器模式保存失败：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(
                    config = newConfig,
                    notice = if (mode == DetectorMode.LOCAL_POLICY) {
                        "已保存：$packageName 设为触发本地策略；仅发起前景监测，不代表已触发或已执行动作"
                    } else {
                        "已保存：$packageName 设为仅观察（不执行动作）"
                    },
                    error = null,
                    monitorRunning = NyxMonitorService.isRunning,
                    monitorSummary = NyxMonitorService.lastSummary,
                )
            }
            audit(
                "detector_mode",
                "saved_local",
                packageName = packageName,
                detail = "检测器模式=${mode.name.lowercase()}；localPolicyActionsEnabled=${newConfig.localPolicyActionsEnabled}；触发动作仅由监测服务执行",
            )
            syncMonitor(newConfig)
            delay(300)
            refreshMonitorState()
            _ui.update {
                val trigger = newConfig.localTriggerDetectors.isNotEmpty()
                it.copy(
                    notice = when {
                        !trigger -> "已保存为仅观察；没有触发模式检测器，监测服务不会运行"
                        NyxMonitorService.isRunning -> "已保存；触发模式存在且目标/UID 有效，监测服务正在运行"
                        else -> "已保存；触发模式存在但监测服务未运行（系统可能限制或已回收）；可点击“启动监测”重试"
                    },
                )
            }
        }
    }

    fun startMonitor() {
        if (_ui.value.busy) return
        val config = _ui.value.config
        if (config.localTriggerDetectors.isEmpty() || !config.localPolicyActionsEnabled) {
            _ui.update { it.copy(error = "没有触发本地策略的检测器；监测服务不会运行", notice = null) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            if (!runCatching { store.hasEligibleTriggerTarget(config) }.getOrDefault(false)) {
                _ui.update { it.copy(error = "触发模式缺少有效的已发布 BLACK 目标/UID 绑定；监测服务不会运行", notice = null) }
                audit("monitor_start", "rejected", detail = "无有效已发布目标/UID 绑定")
                return@launch
            }
            NyxMonitorService.start(app)
            audit("monitor_start", "requested", detail = "请求启动前台监测服务；不保证系统一定启动")
            delay(350)
            refreshMonitorState()
            _ui.update {
                it.copy(
                    notice = if (NyxMonitorService.isRunning) "监测服务已启动（仅管理器进程/服务存活时运行）"
                    else "监测服务尚未运行（系统可能限制前台服务）；可稍后重试",
                    error = null,
                )
            }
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

    /** 仅当存在触发模式检测器、且其已发布目标/模板/UID 均有效时启动；其他情况停止服务。 */
    private fun syncMonitor(config: NyxControlConfig) {
        val shouldRun = config.localTriggerDetectors.isNotEmpty() &&
            config.localPolicyActionsEnabled &&
            runCatching { store.hasEligibleTriggerTarget(config) }.getOrDefault(false)
        if (shouldRun) NyxMonitorService.start(app) else NyxMonitorService.stop(app)
    }

    // ---------------------------------------------------------------------
    // 目标与 UID（草稿操作；发布时强校验）
    // ---------------------------------------------------------------------

    private fun draftEditBlocked(): Boolean =
        if (_ui.value.draftJsonDirty) {
            _ui.update {
                it.copy(
                    error = "策略 JSON 有未校验的修改；请先点击“校验 JSON”应用，或“恢复草稿”/重新导入后再修改目标，避免覆盖未保存编辑",
                    notice = null,
                )
            }
            true
        } else {
            false
        }

    fun addTarget(packageName: String) {
        if (_ui.value.busy || draftEditBlocked()) return
        val pkg = packageName.trim()
        if (!NyxValidator.isValidAndroidPackage(pkg)) {
            _ui.update { it.copy(error = "目标包名不合法：$pkg", notice = null) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value
            val policyState = current.policyState
            if (policyState == null) {
                _ui.update { it.copy(error = "策略状态尚未加载", notice = null) }
                return@launch
            }
            if (pkg == app.packageName) {
                _ui.update { it.copy(error = "不能把管理器自身作为策略目标", notice = null) }
                return@launch
            }
            if (current.config.detectors.none { it.packageName == pkg }) {
                _ui.update { it.copy(error = "目标必须是检测器列表中的包（当前无本地触发路径）：请先添加检测器 $pkg", notice = null) }
                return@launch
            }
            if (policyState.draft.targets.any { it.packageName == pkg }) {
                _ui.update { it.copy(error = "草稿中已存在目标：$pkg", notice = null) }
                return@launch
            }
            if (policyState.draft.targets.size >= NYX_MAX_TARGETS) {
                _ui.update { it.copy(error = "目标数量已达上限 $NYX_MAX_TARGETS", notice = null) }
                return@launch
            }
            val resolution = runCatching { store.resolvePackage(pkg) }.getOrNull()
            val uid = resolution?.uid
            if (uid == null || uid < 10_000) {
                _ui.update {
                    it.copy(
                        error = "无法解析 $pkg 的当前 UID（${resolution?.reason?.ifBlank { "未安装或当前用户不可见" } ?: "解析失败"}）；不会写入占位 UID",
                        notice = null,
                    )
                }
                return@launch
            }
            val draft = policyState.draft
            val templates = draft.templates.toMutableList()
            if (templates.none { it.id == NYX_DEFAULT_TEMPLATE_ID }) {
                if (templates.size >= NYX_MAX_TEMPLATES) {
                    _ui.update { it.copy(error = "模板数量已达上限 $NYX_MAX_TEMPLATES，无法为新目标添加默认本地模板", notice = null) }
                    return@launch
                }
                templates += defaultPolicyTemplate()
            }
            val target = PolicyTarget(
                packageName = pkg,
                uids = listOf(uid),
                label = if (pkg == NYX_DEFAULT_DETECTOR_PACKAGE) NYX_DEFAULT_DETECTOR_LABEL else pkg,
                list = PolicyList.BLACK,
                template = NYX_DEFAULT_TEMPLATE_ID,
            )
            val newDraft = draft.copy(targets = draft.targets + target, templates = templates)
            val policyErrors = NyxValidator.validatePolicy(newDraft)
            if (policyErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "目标未添加：${policyErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            val newState = policyState.copy(draft = newDraft)
            val stateErrors = store.validatePolicyState(newState)
            if (stateErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "目标未添加：${stateErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.savePolicyState(newState)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "目标未添加（草稿保存失败）：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(
                    policyState = newState,
                    draftJson = NyxJson.encodePolicy(newDraft),
                    draftJsonErrors = emptyList(),
                    draftJsonDirty = false,
                    draftBindings = computeBindings(newDraft),
                    notice = "已添加目标 $pkg（UID $uid，BLACK，默认本地模板）到草稿（未发布）；本地发布后才生效",
                    error = null,
                )
            }
            audit(
                "target_add",
                "draft_saved",
                packageName = pkg,
                uid = uid,
                detail = "添加 BLACK 目标到草稿；UID=$uid（来源 ${resolution?.source ?: "未知"}）；模板=$NYX_DEFAULT_TEMPLATE_ID；未发布",
            )
        }
    }

    fun removeTarget(packageName: String) {
        if (_ui.value.busy || draftEditBlocked()) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value
            val policyState = current.policyState
            if (policyState == null) {
                _ui.update { it.copy(error = "策略状态尚未加载", notice = null) }
                return@launch
            }
            val target = policyState.draft.targets.firstOrNull { it.packageName == packageName }
            if (target == null) {
                _ui.update { it.copy(error = "草稿中不存在目标：$packageName", notice = null) }
                return@launch
            }
            val newDraft = policyState.draft.copy(targets = policyState.draft.targets.filterNot { it.packageName == packageName })
            val newState = policyState.copy(draft = newDraft)
            val stateErrors = store.validatePolicyState(newState)
            if (stateErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "目标未移除：${stateErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.savePolicyState(newState)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "目标未移除（草稿保存失败）：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(
                    policyState = newState,
                    draftJson = NyxJson.encodePolicy(newDraft),
                    draftJsonErrors = emptyList(),
                    draftJsonDirty = false,
                    draftBindings = computeBindings(newDraft),
                    notice = "已从草稿移除目标 $packageName（未发布）；已发布策略与运行中的动作不受影响，发布后覆盖",
                    error = null,
                )
            }
            audit("target_remove", "draft_saved", packageName = packageName, detail = "从草稿移除目标；未发布")
        }
    }

    /**
     * 一键重绑：把草稿内所有可解析目标更新为当前 UID。不可解析的目标保持原样并如实报告；
     * 只保存草稿，不自动发布；若重绑产生重复 UID 等结构错误则整体拒绝。
     */
    fun rebindAllTargets() {
        if (_ui.value.busy || draftEditBlocked()) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value
            val policyState = current.policyState
            if (policyState == null) {
                _ui.update { it.copy(error = "策略状态尚未加载", notice = null) }
                return@launch
            }
            var changed = 0
            var already = 0
            val unresolved = mutableListOf<String>()
            val newTargets = policyState.draft.targets.map { target ->
                val resolution = runCatching { store.resolvePackage(target.packageName) }.getOrNull()
                val uid = resolution?.uid
                when {
                    uid == null -> {
                        unresolved += "${target.packageName}（${resolution?.reason?.ifBlank { "未安装或当前用户不可见" } ?: "解析失败"}）"
                        target
                    }
                    target.uids == listOf(uid) -> {
                        already++
                        target
                    }
                    else -> {
                        changed++
                        target.copy(uids = listOf(uid))
                    }
                }
            }
            if (changed == 0) {
                _ui.update {
                    it.copy(
                        notice = buildString {
                            append("没有需要重绑的 UID（已匹配 $already 个目标）")
                            if (unresolved.isNotEmpty()) append("；${unresolved.size} 个目标无法解析：${unresolved.joinToString("；")}")
                        },
                        error = null,
                    )
                }
                audit("target_rebind", "no_change", detail = "重绑未改变目标；已匹配=$already；无法解析=${unresolved.joinToString("；").take(400)}")
                return@launch
            }
            val newDraft = policyState.draft.copy(targets = newTargets)
            val policyErrors = NyxValidator.validatePolicy(newDraft)
            if (policyErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "重绑被拒绝（会产生结构错误）：${policyErrors.joinToString("；")}", notice = null) }
                audit("target_rebind", "rejected", detail = policyErrors.joinToString("；").take(500))
                return@launch
            }
            val newState = policyState.copy(draft = newDraft)
            val stateErrors = store.validatePolicyState(newState)
            if (stateErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "重绑被拒绝：${stateErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.savePolicyState(newState)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "重绑失败（草稿保存失败）：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(
                    policyState = newState,
                    draftJson = NyxJson.encodePolicy(newDraft),
                    draftJsonErrors = emptyList(),
                    draftJsonDirty = false,
                    draftBindings = computeBindings(newDraft),
                    notice = buildString {
                        append("已重绑 $changed 个目标到当前 UID（草稿，未发布）")
                        if (already > 0) append("；$already 个原本已匹配")
                        if (unresolved.isNotEmpty()) append("；${unresolved.size} 个无法解析，保持原样：${unresolved.joinToString("；")}")
                    },
                    error = null,
                )
            }
            audit(
                "target_rebind",
                "draft_saved",
                detail = "重绑 $changed 个目标到当前 UID（草稿）；已匹配=$already；无法解析=${unresolved.joinToString("；").take(300)}；未发布",
            )
        }
    }

    // ---------------------------------------------------------------------
    // 策略 JSON：校验/发布/回滚/恢复
    // ---------------------------------------------------------------------

    fun onDraftJsonChange(text: String) {
        _ui.update { it.copy(draftJson = text, draftJsonDirty = true, draftJsonErrors = emptyList(), error = null, notice = null) }
    }

    private fun checkDraft(text: String, policyState: NyxPolicyState): DraftCheck {
        val (parsed, structuralErrors) = store.decodePolicyJson(text)
        if (parsed == null) return DraftCheck(null, false, structuralErrors, emptyList())
        val versionErrors = mutableListOf<String>()
        if (parsed.version != policyState.published.version + 1) {
            versionErrors += "草稿版本必须为已发布版本 + 1（${policyState.published.version + 1}），实际 ${parsed.version}"
        }
        val bindingErrors = store.validatePolicyBindings(parsed)
        return DraftCheck(
            policy = parsed,
            persistable = versionErrors.isEmpty(),
            errors = (versionErrors + bindingErrors).distinct(),
            bindingErrors = bindingErrors,
        )
    }

    private fun updateDraftApplied(newState: NyxPolicyState, bindingErrors: List<String>) {
        _ui.update {
            it.copy(
                policyState = newState,
                draftJson = NyxJson.encodePolicy(newState.draft),
                draftJsonErrors = bindingErrors,
                draftJsonDirty = false,
                draftBindings = computeBindings(newState.draft),
            )
        }
    }

    private suspend fun persistDraftIfNeeded(current: NyxPolicyState, parsed: PolicyDocument, bindingErrors: List<String>): List<String> {
        if (current.draft == parsed) return emptyList()
        val newState = current.copy(draft = parsed)
        val errors = store.savePolicyState(newState)
        if (errors.isEmpty()) updateDraftApplied(newState, bindingErrors)
        return errors
    }

    fun validateDraft() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value.policyState
            if (current == null) {
                _ui.update { it.copy(error = "策略状态尚未加载", notice = null) }
                return@launch
            }
            val check = checkDraft(_ui.value.draftJson, current)
            val parsed = check.policy
            if (parsed == null || !check.persistable) {
                _ui.update {
                    it.copy(
                        draftJsonErrors = check.errors,
                        error = "草稿校验未通过：${check.errors.joinToString("；")}",
                        notice = null,
                    )
                }
                audit("policy_validate", "failed", detail = check.errors.joinToString("；").take(500))
                return@launch
            }
            val saveErrors = persistDraftIfNeeded(current, parsed, check.bindingErrors)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "草稿保存失败：${saveErrors.joinToString("；")}", notice = null) }
                audit("policy_validate", "failed", detail = saveErrors.joinToString("；").take(500))
                return@launch
            }
            _ui.update {
                it.copy(
                    draftJsonErrors = check.bindingErrors,
                    draftJsonDirty = false,
                    error = if (check.bindingErrors.isEmpty()) null else "草稿已保存，但发布仍会被绑定校验阻塞：${check.bindingErrors.first()}",
                    notice = if (check.bindingErrors.isEmpty()) {
                        "草稿结构/版本校验通过并已保存（未发布）；规则动作仅限 revoke_su / umount_modules / audit_only"
                    } else {
                        "草稿已保存（未发布）；${check.bindingErrors.size} 项 UID 绑定问题需先修复"
                    },
                )
            }
            audit(
                "policy_validate",
                if (check.bindingErrors.isEmpty()) "passed" else "saved_with_binding_errors",
                detail = "草稿 JSON 校验并保存（未发布）；绑定错误=${check.bindingErrors.size}：" + check.bindingErrors.joinToString("；").take(400),
            )
        }
    }

    fun publishDraft() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在校验并发布本地策略…", error = null, notice = null) }
            try {
                val current = _ui.value.policyState
                if (current == null) {
                    _ui.update { it.copy(error = "策略状态尚未加载") }
                    return@launch
                }
                val check = checkDraft(_ui.value.draftJson, current)
                val parsed = check.policy
                if (parsed == null || !check.persistable) {
                    _ui.update {
                        it.copy(
                            draftJsonErrors = check.errors,
                            error = "发布被拒绝，当前已发布策略未改变：${check.errors.joinToString("；")}",
                        )
                    }
                    audit("policy_publish", "rejected", detail = "发布被拒绝（结构/版本校验失败）：${check.errors.joinToString("；").take(500)}")
                    return@launch
                }
                if (check.bindingErrors.isNotEmpty()) {
                    val saveErrors = persistDraftIfNeeded(current, parsed, check.bindingErrors)
                    if (saveErrors.isNotEmpty()) {
                        _ui.update { it.copy(error = "发布被拒绝；草稿也未能保存：${saveErrors.joinToString("；")}") }
                        audit("policy_publish", "rejected", detail = "绑定校验失败且草稿保存失败：${saveErrors.joinToString("；").take(500)}")
                        return@launch
                    }
                    _ui.update {
                        it.copy(
                            draftJsonDirty = false,
                            draftJsonErrors = check.bindingErrors,
                            error = "发布被拒绝，当前已发布策略未改变：发布前需修复 UID 绑定：${check.bindingErrors.joinToString("；")}",
                        )
                    }
                    audit("policy_publish", "rejected", detail = "发布被拒绝（UID 绑定失败）：${check.bindingErrors.joinToString("；").take(500)}")
                    return@launch
                }
                val config = _ui.value.config
                val bindings = computeBindings(parsed)
                val orphaned = config.localTriggerDetectors.filterNot { detector ->
                    isTriggerEligible(detector.packageName, parsed, bindings)
                }
                if (orphaned.isNotEmpty()) {
                    val saveErrors = persistDraftIfNeeded(current, parsed, emptyList())
                    _ui.update {
                        it.copy(
                            error = "发布被拒绝：触发模式检测器在目标策略中缺少有效 BLACK 目标/模板/UID：${orphaned.joinToString("、") { it.packageName }}。已保存为草稿；请先重绑/发布有效目标或切回仅观察。当前已发布策略未改变。",
                        )
                    }
                    audit(
                        "policy_publish",
                        "rejected_trigger_orphan",
                        detail = "发布被拒绝：触发模式缺少有效目标/UID；草稿保存错误=${saveErrors.joinToString("；").take(200)}",
                    )
                    return@launch
                }
                val newState = NyxPolicyState(
                    published = parsed,
                    draft = parsed.copy(version = parsed.version + 1),
                    lastGood = current.published,
                )
                val stateErrors = store.validatePolicyState(newState)
                if (stateErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "发布被拒绝：${stateErrors.joinToString("；")}") }
                    audit("policy_publish", "rejected", detail = stateErrors.joinToString("；").take(500))
                    return@launch
                }
                val saveErrors = store.savePolicyState(newState)
                if (saveErrors.isNotEmpty()) {
                    _ui.update { it.copy(error = "发布失败（当前已发布策略未改变）：${saveErrors.joinToString("；")}") }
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
                        notice = "已发布本地策略 v${newState.published.version}（上一版本 v${current.published.version} 记为 lastGood）。" +
                            "仅管理器本地策略：不会写入内核/设备分区；动作仅在触发模式检测器命中且 UID 有效时由监测服务执行",
                        error = null,
                    )
                }
                audit(
                    "policy_publish",
                    "local_published",
                    detail = "本地发布策略 v${newState.published.version}；lastGood=v${current.published.version}；UID 绑定校验通过；未执行内核写入",
                )
                syncMonitor(config)
                delay(250)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    fun rollbackToLastGood() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在校验并回滚本地策略…", error = null, notice = null) }
            try {
                val current = _ui.value.policyState
                val lastGood = current?.lastGood
                if (current == null || lastGood == null) {
                    _ui.update { it.copy(error = "没有上一稳定版本可回滚（lastGood 为空）；当前策略未改变") }
                    return@launch
                }
                if (_ui.value.draftJsonDirty) {
                    _ui.update { it.copy(error = "策略 JSON 有未校验修改；请先校验/恢复草稿，再回滚，避免未保存编辑丢失") }
                    return@launch
                }
                val errors = (NyxValidator.validatePolicy(lastGood) + store.validatePolicyBindings(lastGood)).distinct()
                if (errors.isNotEmpty()) {
                    _ui.update { it.copy(error = "回滚被拒绝：${errors.joinToString("；")}") }
                    audit("policy_rollback", "rejected", detail = errors.joinToString("；").take(500))
                    return@launch
                }
                val bindings = computeBindings(lastGood)
                val config = _ui.value.config
                val orphaned = config.localTriggerDetectors.filterNot { detector ->
                    isTriggerEligible(detector.packageName, lastGood, bindings)
                }
                if (orphaned.isNotEmpty()) {
                    _ui.update {
                        it.copy(
                            error = "回滚被拒绝：lastGood 中缺少触发模式检测器的有效 BLACK 目标/模板/UID：${orphaned.joinToString("、") { it.packageName }}；当前策略未改变",
                        )
                    }
                    audit("policy_rollback", "rejected_trigger_orphan", detail = "回滚后触发模式无有效目标/UID；当前策略未改变")
                    return@launch
                }
                val newState = NyxPolicyState(
                    published = lastGood,
                    draft = lastGood.copy(version = lastGood.version + 1),
                    lastGood = null,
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
                        notice = "已回滚本地策略到 v${newState.published.version}（lastGood 已消费）；仅本地策略，不涉及内核应用",
                        error = null,
                    )
                }
                audit("policy_rollback", "local_rollback", detail = "本地回滚到 lastGood v${newState.published.version}；lastGood 清空；未执行内核写入")
                syncMonitor(config)
                delay(250)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    /** 恢复本地策略草稿：重置为当前已发布策略的副本（version+1），丢弃未保存 JSON/草稿编辑；published 不变。 */
    fun resetDraft() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _ui.value.policyState
            if (current == null) {
                _ui.update { it.copy(error = "策略状态尚未加载", notice = null) }
                return@launch
            }
            val newState = current.copy(draft = current.published.copy(version = current.published.version + 1))
            val stateErrors = store.validatePolicyState(newState)
            if (stateErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "恢复草稿被拒绝：${stateErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            val saveErrors = store.savePolicyState(newState)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "恢复草稿失败：${saveErrors.joinToString("；")}", notice = null) }
                return@launch
            }
            _ui.update {
                it.copy(
                    policyState = newState,
                    draftJson = NyxJson.encodePolicy(newState.draft),
                    draftJsonErrors = emptyList(),
                    draftJsonDirty = false,
                    draftBindings = computeBindings(newState.draft),
                    notice = "已恢复草稿：重置为已发布 v${current.published.version} 的副本（版本 v${newState.draft.version}）；未保存编辑已丢弃；已发布策略未改变",
                    error = null,
                )
            }
            audit(
                "draft_reset",
                "local_reset",
                detail = "草稿重置为 published v${current.published.version} 副本；丢弃未保存编辑；published 未变",
            )
        }
    }

    // ---------------------------------------------------------------------
    // 启动入口
    // ---------------------------------------------------------------------

    fun setLauncherMode(mode: LauncherMode) {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在切换启动入口…", error = null, notice = null) }
            try {
                val result: LauncherApplyResult = launcher.apply(mode)
                val config = store.loadConfig().withDerivedLocalActions()
                if (result.ok) {
                    val saveErrors = store.saveConfig(config.copy(schema = NYX_SCHEMA_VERSION, launcherMode = mode))
                    _ui.update {
                        it.copy(
                            launcher = result.state,
                            config = if (saveErrors.isEmpty()) config.copy(launcherMode = mode) else it.config,
                            notice = if (saveErrors.isEmpty()) {
                                result.message + "；应用包名/application label 未改变（仅静态启动别名/标签）"
                            } else {
                                result.message + "；但 launcherMode 配置保存失败：${saveErrors.joinToString("；")}"
                            },
                            error = null,
                        )
                    }
                    audit(
                        "launcher_mode",
                        if (saveErrors.isEmpty()) "applied_verified" else "applied_config_save_failed",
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

    /**
     * 一键恢复：默认启动入口 + 本地策略草稿恢复为已发布副本。
     * 两项独立执行并如实汇报部分失败；不修改已发布策略，不恢复任何自动触发。
     */
    fun recoverDefaultEntryAndDraft() {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, busyLabel = "正在恢复默认入口与本地草稿…", error = null, notice = null) }
            try {
                val launcherResult = launcher.apply(LauncherMode.DEFAULT)
                var launcherConfigNote = ""
                var launcherConfigOk = false
                if (launcherResult.ok) {
                    val oldConfig = runCatching { store.loadConfig() }.getOrDefault(_ui.value.config).withDerivedLocalActions()
                    val saveErrors = store.saveConfig(oldConfig.copy(schema = NYX_SCHEMA_VERSION, launcherMode = LauncherMode.DEFAULT))
                    launcherConfigOk = saveErrors.isEmpty()
                    if (!launcherConfigOk) launcherConfigNote = "（launcherMode 配置保存失败：${saveErrors.joinToString("；")}）"
                }
                val currentState = runCatching { store.loadOrInitPolicyState() }.getOrNull()
                var draftResetOk = false
                var draftResetNote = ""
                if (currentState == null) {
                    draftResetNote = "（无法读取策略状态，草稿未恢复）"
                } else {
                    val newState = currentState.copy(draft = currentState.published.copy(version = currentState.published.version + 1))
                    val stateErrors = store.validatePolicyState(newState)
                    val saveErrors = if (stateErrors.isEmpty()) store.savePolicyState(newState) else stateErrors
                    if (saveErrors.isEmpty()) {
                        draftResetOk = true
                        draftResetNote = "草稿已重置为已发布 v${currentState.published.version} 的副本（v${newState.draft.version}），未保存编辑已丢弃"
                    } else {
                        draftResetNote = "草稿恢复失败：${saveErrors.joinToString("；")}"
                    }
                }
                val config = runCatching { store.loadConfig() }.getOrDefault(_ui.value.config).withDerivedLocalActions()
                val policyState = runCatching { store.loadOrInitPolicyState() }.getOrNull()
                val auditEntries = runCatching { store.loadAudit() }.getOrDefault(_ui.value.audit)
                _ui.update {
                    it.copy(
                        config = config,
                        policyState = policyState,
                        draftJson = policyState?.let { s -> NyxJson.encodePolicy(s.draft) } ?: it.draftJson,
                        draftJsonErrors = emptyList(),
                        draftJsonDirty = false,
                        draftBindings = policyState?.let { s -> computeBindings(s.draft) } ?: emptyList(),
                        publishedBindings = policyState?.let { s -> computeBindings(s.published) } ?: emptyList(),
                        launcher = launcherResult.state,
                        audit = auditEntries,
                        monitorRunning = NyxMonitorService.isRunning,
                        monitorSummary = NyxMonitorService.lastSummary,
                        notice = "恢复默认入口：${if (launcherResult.ok) "成功" else "失败（${launcherResult.message}）"}$launcherConfigNote；" +
                            "草稿：${if (draftResetOk) "已恢复" else "未恢复"}（$draftResetNote）；已发布策略未变。",
                        error = if (launcherResult.ok && draftResetOk) null else "一键恢复存在失败项；详情见提示",
                    )
                }
                audit(
                    "recover_default_entry_and_draft",
                    if (launcherResult.ok && draftResetOk) "completed_local" else "partial",
                    detail = "launcher_ok=${launcherResult.ok}；launcher_config_saved=$launcherConfigOk；draft_reset_ok=$draftResetOk；" +
                        "launcher=${launcherResult.message}；draft=$draftResetNote",
                )
                syncMonitor(config)
                delay(250)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 自检
    // ---------------------------------------------------------------------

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
                val result = repo.runSelfCheck(
                    config = current.config,
                    policyState = policyState,
                    publishedBindingErrors = store.validatePolicyBindings(policyState.published),
                    draftBindingErrors = store.validatePolicyBindings(policyState.draft),
                    runtime = current.runtime,
                )
                val runtime = current.runtime?.copy(detectors = result.detectors)
                _ui.update {
                    it.copy(
                        selfCheck = result,
                        runtime = runtime,
                        notice = "只读自检完成（${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(result.ranAt))}）：${result.summary}",
                        error = null,
                    )
                }
                audit("self_check", "completed_readonly", detail = result.summary.take(500))
            } catch (error: Throwable) {
                _ui.update { it.copy(error = "自检失败：${error.message ?: error.javaClass.simpleName}") }
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 审计
    // ---------------------------------------------------------------------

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

    // ---------------------------------------------------------------------
    // 文件导入导出（SAF Uri；严格校验，非法输入不覆盖当前状态）
    // ---------------------------------------------------------------------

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
            if (text.length > NYX_MAX_POLICY_CHARS || text.toByteArray(Charsets.UTF_8).size > NYX_MAX_POLICY_BYTES) {
                _ui.update { it.copy(error = "已发布策略超过 64 KiB 上限，未导出") }
                return@launch
            }
            writeText(uri, text)?.let { error ->
                _ui.update { it.copy(error = "导出策略失败：$error") }
                audit("policy_export", "failed", detail = error)
                return@launch
            }
            _ui.update { it.copy(notice = "已导出已发布策略 v${state.published.version}（严格 JSON；未导出草稿）", error = null) }
            audit("policy_export", "exported_published", detail = "导出本地已发布策略 v${state.published.version}")
        }
    }

    fun importPolicy(uri: Uri) {
        if (_ui.value.busy) return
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
            val check = checkDraft(text, state)
            val parsed = check.policy
            if (parsed == null || !check.persistable) {
                _ui.update {
                    it.copy(
                        error = "导入策略被拒绝（未改变草稿）：${check.errors.joinToString("；")}",
                        draftJsonErrors = check.errors,
                    )
                }
                audit("policy_import", "rejected", detail = check.errors.joinToString("；").take(500))
                return@launch
            }
            val saveErrors = persistDraftIfNeeded(state, parsed, check.bindingErrors)
            if (saveErrors.isNotEmpty()) {
                _ui.update { it.copy(error = "导入策略未保存：${saveErrors.joinToString("；")}") }
                audit("policy_import", "failed", detail = saveErrors.joinToString("；").take(500))
                return@launch
            }
            _ui.update {
                it.copy(
                    draftJsonErrors = check.bindingErrors,
                    draftJsonDirty = false,
                    error = if (check.bindingErrors.isEmpty()) null else "已导入草稿，但发布仍会被绑定校验阻塞：${check.bindingErrors.first()}",
                    notice = if (check.bindingErrors.isEmpty()) {
                        "已导入策略到草稿（未发布）；请点击“发布草稿”"
                    } else {
                        "已导入草稿但校验未通过，发布将阻塞：${check.bindingErrors.first()}"
                    },
                )
            }
            audit(
                "policy_import",
                if (check.bindingErrors.isEmpty()) "draft_imported" else "draft_imported_with_errors",
                detail = "导入策略 v${parsed.version} 到草稿（未发布）；绑定错误=${check.bindingErrors.size}：" + check.bindingErrors.joinToString("；").take(400),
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
            if (text.length > NYX_MAX_RESCUE_CHARS || text.toByteArray(Charsets.UTF_8).size > NYX_MAX_RESCUE_BYTES) {
                _ui.update { it.copy(error = "救援快照超过 512 KiB 上限，未导出") }
                return@launch
            }
            writeText(uri, text)?.let { error ->
                _ui.update { it.copy(error = "导出救援快照失败：$error") }
                audit("rescue_export", "failed", detail = error)
                return@launch
            }
            _ui.update { it.copy(notice = "已导出救援快照（含当前配置、published/draft/lastGood；不含审计/内核状态）", error = null) }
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
                val config = store.loadConfig().withDerivedLocalActions()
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
                        monitorRunning = NyxMonitorService.isRunning,
                        monitorSummary = NyxMonitorService.lastSummary,
                        notice = "已应用导入的救援快照：检测器模式重置为仅观察，本地触发关闭；$launcherNote；" +
                            "已发布策略保持快照内容，未执行任何内核写入；如需触发请重新启用并发布",
                        error = null,
                    )
                }
                syncMonitor(config)
                audit(
                    "rescue_import",
                    "applied_local",
                    detail = "导入并应用救援快照；检测器重置为仅观察；localPolicyActionsEnabled=${config.localPolicyActionsEnabled}；" +
                        "启动入口恢复=${launcherResult.ok}；启动入口结果=${launcherResult.message}",
                )
                delay(250)
                refreshMonitorState()
            } finally {
                _ui.update { it.copy(busy = false, busyLabel = "") }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 脱敏诊断导出
    // ---------------------------------------------------------------------

    fun exportDiagnostics(uri: Uri) {
        if (_ui.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            val state = _ui.value
            val config = state.config
            val policyState = state.policyState
            val pkgInfo = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
            val versionName = pkgInfo?.versionName ?: "unknown"
            val versionCode = pkgInfo?.longVersionCode ?: -1L
            fun clip(value: String, max: Int): String {
                val oneLine = value.replace(Regex("\\s+"), " ").trim()
                return if (oneLine.length <= max) oneLine else oneLine.take(max) + "…"
            }
            fun bindingsJson(list: List<BindingView>) = buildJsonArray {
                list.forEach { binding ->
                    add(buildJsonObject {
                        put("packageName", binding.packageName)
                        putJsonArray("configuredUids") { binding.configuredUids.forEach { add(JsonPrimitive(it)) } }
                        if (binding.resolvedUid == null) put("resolvedUid", JsonNull) else put("resolvedUid", binding.resolvedUid)
                        put("source", clip(binding.source, 120))
                        put("ok", binding.ok)
                        if (binding.error == null) put("error", JsonNull) else put("error", clip(binding.error, 240))
                    })
                }
            }
            val root = buildJsonObject {
                put("schema", 1)
                put("generatedAt", System.currentTimeMillis())
                put("generatedAtLocal", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
                put("scopeNote", "仅管理器本地脱敏诊断；不包含设备序列号、账号、令牌、完整签名证书、审计 UUID/路径/节点。")
                put("app", buildJsonObject {
                    put("packageName", app.packageName)
                    put("versionName", versionName)
                    put("versionCode", versionCode)
                })
                put("config", buildJsonObject {
                    put("schema", config.schema)
                    put("launcherMode", config.launcherMode.name.lowercase())
                    put("localPolicyActionsEnabled", config.localPolicyActionsEnabled)
                    put("triggerDetectorCount", config.localTriggerDetectors.size)
                    putJsonArray("detectors") {
                        config.detectors.forEach { detector ->
                            add(buildJsonObject {
                                put("packageName", detector.packageName)
                                put("label", clip(detector.label, 80))
                                put("builtIn", detector.builtIn)
                                put("mode", detector.mode.name.lowercase())
                            })
                        }
                    }
                })
                put("policy", if (policyState == null) JsonNull else buildJsonObject {
                    put("publishedVersion", policyState.published.version)
                    put("draftVersion", policyState.draft.version)
                    val lastGood = policyState.lastGood
                    if (lastGood == null) put("lastGoodVersion", JsonNull) else put("lastGoodVersion", lastGood.version)
                    put("published", Json.parseToJsonElement(NyxJson.encodePolicy(policyState.published)))
                    put("draft", Json.parseToJsonElement(NyxJson.encodePolicy(policyState.draft)))
                })
                put("bindings", buildJsonObject {
                    put("published", bindingsJson(state.publishedBindings))
                    put("draft", bindingsJson(state.draftBindings))
                })
                put("launcher", state.launcher?.let { current ->
                    buildJsonObject {
                        val actual = current.actualMode
                        if (actual == null) put("actualMode", JsonNull) else put("actualMode", actual.name.lowercase())
                        putJsonArray("enabledAliases") { current.enabledAliases.forEach { add(JsonPrimitive(it)) } }
                        put("hidden", current.hidden)
                        put("note", clip(current.note, 300))
                    }
                } ?: JsonNull)
                put("runtime", state.runtime?.let { runtime ->
                    buildJsonObject {
                        put("rootAvailable", runtime.rootAvailable)
                        put("managerAuthorized", runtime.managerAuthorized)
                        put("managerVersion", runtime.managerVersion)
                        put("kernelRelease", clip(runtime.kernelRelease, 160))
                        put("ksudVersion", clip(runtime.ksudVersion, 120))
                        put("ksudNyxProbe", clip(runtime.ksudNyxProbe, 200))
                        put("nyxInterfaceDetected", runtime.nyxInterfaceDetected)
                        put("signingSha256Prefix", runtime.signing?.sha256?.take(16) ?: "")
                        put("detectors", buildJsonArray {
                            runtime.detectors.forEach { detector ->
                                add(buildJsonObject {
                                    put("packageName", detector.packageName)
                                    put("label", clip(detector.label, 80))
                                    put("installed", detector.installed)
                                    if (detector.uid == null) put("uid", JsonNull) else put("uid", detector.uid)
                                    if (detector.running == null) put("running", JsonNull) else put("running", detector.running)
                                    if (detector.foreground == null) put("foreground", JsonNull) else put("foreground", detector.foreground)
                                    put("source", clip(detector.resolutionSource, 120))
                                })
                            }
                        })
                    }
                } ?: JsonNull)
                put("monitor", buildJsonObject {
                    put("running", NyxMonitorService.isRunning)
                    put("summary", clip(NyxMonitorService.lastSummary, 300))
                    put("triggerDetectorPackages", buildJsonArray {
                        config.localTriggerDetectors.forEach { add(JsonPrimitive(it.packageName)) }
                    })
                })
                put("selfCheck", state.selfCheck?.let { result ->
                    buildJsonObject {
                        put("ranAt", result.ranAt)
                        put("rootAvailable", result.rootAvailable)
                        put("summary", clip(result.summary, 900))
                        putJsonArray("findings") {
                            result.findings.forEach { finding ->
                                add(buildJsonObject {
                                    put("id", finding.id)
                                    put("severity", finding.severity.name)
                                    put("title", clip(finding.title, 180))
                                    put("detail", clip(finding.detail, 500))
                                })
                            }
                        }
                        putJsonArray("scan") {
                            result.scan.forEach { line ->
                                add(buildJsonObject {
                                    put("label", clip(line.label, 160))
                                    put("value", clip(line.value, 500))
                                    put("source", clip(line.source, 200))
                                })
                            }
                        }
                        putJsonArray("detectors") {
                            result.detectors.forEach { detector ->
                                add(buildJsonObject {
                                    put("packageName", detector.packageName)
                                    put("label", clip(detector.label, 80))
                                    put("installed", detector.installed)
                                    if (detector.uid == null) put("uid", JsonNull) else put("uid", detector.uid)
                                    if (detector.running == null) put("running", JsonNull) else put("running", detector.running)
                                    if (detector.foreground == null) put("foreground", JsonNull) else put("foreground", detector.foreground)
                                })
                            }
                        }
                    }
                } ?: JsonNull)
                putJsonArray("audit") {
                    state.audit.take(20).forEach { entry ->
                        add(buildJsonObject {
                            put("time", entry.time)
                            put("source", entry.source.name.lowercase())
                            put("action", entry.action)
                            put("packageName", entry.packageName)
                            put("uid", entry.uid)
                            put("result", entry.result)
                            put("detail", clip(entry.detail, 200))
                        })
                    }
                }
            }
            val text = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), root)
            writeText(uri, text)?.let { error ->
                _ui.update { it.copy(error = "导出诊断失败：$error") }
                audit("diagnostics_export", "failed", detail = error)
                return@launch
            }
            _ui.update {
                it.copy(
                    notice = "已导出脱敏诊断（配置、策略摘要、绑定、自检、最近 20 条审计；不含 UUID/路径/序列号/令牌）",
                    error = null,
                )
            }
            audit("diagnostics_export", "exported", detail = "导出脱敏诊断；不包含审计 UUID/路径/节点、设备序列号、账号或令牌")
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
