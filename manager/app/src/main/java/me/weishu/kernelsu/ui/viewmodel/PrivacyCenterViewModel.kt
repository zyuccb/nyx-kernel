package me.weishu.kernelsu.ui.viewmodel

import android.app.KeyguardManager
import android.system.OsConstants
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.data.privacy.AppListResult
import me.weishu.kernelsu.data.privacy.AppOption
import me.weishu.kernelsu.data.privacy.AuthorizedApp
import me.weishu.kernelsu.data.privacy.CmdOutcome
import me.weishu.kernelsu.data.privacy.LeaseRecord
import me.weishu.kernelsu.data.privacy.PrivacyRepository
import me.weishu.kernelsu.data.privacy.PrivacyState
import me.weishu.kernelsu.data.privacy.PrivacyStore
import me.weishu.kernelsu.data.privacy.SusfsInfo
import me.weishu.kernelsu.data.privacy.TimelineEntry
import me.weishu.kernelsu.data.privacy.UnlockOutcome
import me.weishu.kernelsu.data.privacy.VaultEntry
import me.weishu.kernelsu.data.privacy.VaultMode
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.util.StealthPrefs
import me.weishu.kernelsu.ui.util.execKsud
import me.weishu.kernelsu.ui.util.getFeatureStatus
import java.util.UUID

enum class PrivacyGate { SETUP, LOCKED, UNLOCKED }

data class PrivacyUiState(
    val gate: PrivacyGate = PrivacyGate.SETUP,
    val configured: Boolean = false,
    val isDecoy: Boolean = false,
    val deviceSecure: Boolean = false,
    val hasDeviceUnlock: Boolean = false,
    val isManager: Boolean = false,
    val vault: List<VaultEntry> = emptyList(),
    val timeline: List<TimelineEntry> = emptyList(),
    val leases: List<LeaseRecord> = emptyList(),
    val registeredPaths: List<String> = emptyList(),
    val apps: List<AppOption> = emptyList(),
    val appsNote: String = "",
    val loadingApps: Boolean = false,
    val authorized: List<AuthorizedApp> = emptyList(),
    val authorizedNote: String = "",
    val susfs: SusfsInfo? = null,
    val selinuxFeature: String = "未检测",
    val selinuxEnabled: Boolean = false,
    val signingInfo: me.weishu.kernelsu.data.privacy.SigningInfo? = null,
    val dynamicManagerEnabled: Boolean? = null,
    val dynamicManagerOutput: String = "",
    val timedRootOutput: String = "",
    val fileVaultOutput: String = "",
    val suppressToast: Boolean = false,
    val suppressNotifications: Boolean = false,
    val clearTimelineOnExit: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String = "",
    val error: String? = null,
    val notice: String? = null,
)

class PrivacyCenterViewModel : ViewModel() {
    private val app = ksuApp
    private val store = PrivacyStore(app)
    private val repo = PrivacyRepository(app)
    private val mutex = Mutex()
    private val _uiState = MutableStateFlow(PrivacyUiState())
    val uiState: StateFlow<PrivacyUiState> = _uiState.asStateFlow()

    private var realState = PrivacyState()
    private var decoyState = PrivacyState()
    private var session = 0
    private var refreshJob: Job? = null

    init {
        val configured = store.isConfigured()
        val keyguard = runCatching { app.getSystemService(KeyguardManager::class.java) }.getOrNull()
        _uiState.value = PrivacyUiState(
            gate = if (configured) PrivacyGate.LOCKED else PrivacyGate.SETUP,
            configured = configured,
            deviceSecure = runCatching { keyguard?.isDeviceSecure == true }.getOrDefault(false),
            hasDeviceUnlock = configured && store.hasDeviceWrap(),
            isManager = runCatching { Natives.isManager }.getOrDefault(false),
            signingInfo = repo.signingInfo(),
            suppressToast = StealthPrefs.suppressToast(app),
            suppressNotifications = StealthPrefs.suppressNotifications(app),
            clearTimelineOnExit = StealthPrefs.clearTimelineOnExit(app),
        )
    }

    fun dismissMessages() {
        _uiState.update { it.copy(error = null, notice = null) }
    }

    // ---- setup / unlock / lock ----

    fun setup(realPin: String, confirmPin: String, decoyPin: String) {
        if (_uiState.value.busy) return
        if (realPin.length < 4 || realPin.any { !it.isDigit() }) {
            _uiState.update { it.copy(error = "真实 PIN 至少 4 位数字。", notice = null) }
            return
        }
        if (realPin != confirmPin) {
            _uiState.update { it.copy(error = "两次输入的真实 PIN 不一致。", notice = null) }
            return
        }
        if (decoyPin.length < 4 || decoyPin.any { !it.isDigit() }) {
            _uiState.update { it.copy(error = "诱饵 PIN 至少 4 位数字。", notice = null) }
            return
        }
        if (decoyPin == realPin) {
            _uiState.update { it.copy(error = "诱饵 PIN 不能与真实 PIN 相同，否则无法进入诱饵视图。", notice = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, busyLabel = "创建加密保险箱", error = null, notice = null) }
            mutex.withLock {
                val result = withContext(Dispatchers.IO) { runCatching { store.setup(realPin, decoyPin) } }
                if (result.isSuccess) {
                    session += 1
                    realState = PrivacyState(
                        timeline = listOf(
                            newTimeline("初始化隐私中心", "创建真实/诱饵 PIN 与 AES-GCM 加密存储", "成功", true),
                        ),
                    )
                    withContext(Dispatchers.IO) { runCatching { store.saveRealState(realState) } }
                    _uiState.update {
                        it.copy(
                            gate = PrivacyGate.UNLOCKED,
                            configured = true,
                            isDecoy = false,
                            hasDeviceUnlock = store.hasDeviceWrap(),
                            vault = realState.vault,
                            timeline = realState.timeline,
                            leases = realState.leases,
                            registeredPaths = realState.registeredPaths,
                            busy = false,
                            busyLabel = "",
                            notice = "真实 PIN 已生效。诱饵 PIN 将打开只含保险箱的干净视图，不显示 root/授权数据。",
                            error = null,
                        )
                    }
                    refreshSecurityData()
                } else {
                    _uiState.update {
                        it.copy(
                            busy = false,
                            busyLabel = "",
                            error = "初始化失败: ${result.exceptionOrNull()?.message ?: "未知错误"}",
                        )
                    }
                }
            }
        }
    }

    fun unlock(pin: String) {
        if (_uiState.value.busy) return
        if (pin.isBlank()) {
            _uiState.update { it.copy(error = "请输入 PIN。", notice = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, busyLabel = "验证 PIN", error = null, notice = null) }
            val outcome = mutex.withLock {
                withContext(Dispatchers.IO) { runCatching { store.unlock(pin) }.getOrNull() }
            }
            if (outcome == null) {
                _uiState.update {
                    it.copy(busy = false, busyLabel = "", error = "PIN 错误：真实 PIN 与诱饵 PIN 均不匹配。")
                }
                return@launch
            }
            applyUnlocked(outcome)
        }
    }

    fun unlockWithDevice() {
        if (_uiState.value.busy) return
        if (!_uiState.value.hasDeviceUnlock || !_uiState.value.deviceSecure) {
            _uiState.update {
                it.copy(error = "系统锁屏验证不可用：需要系统已设置锁屏，且已创建系统验证包装。", notice = null)
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, busyLabel = "解密真实保险箱", error = null, notice = null) }
            val outcome = mutex.withLock {
                withContext(Dispatchers.IO) { runCatching { store.unlockWithDevice() }.getOrNull() }
            }
            if (outcome == null) {
                _uiState.update {
                    it.copy(
                        busy = false,
                        busyLabel = "",
                        error = "系统锁屏验证后无法解密真实保险箱；请改用真实 PIN 解锁。",
                    )
                }
                return@launch
            }
            applyUnlocked(outcome)
        }
    }

    private fun applyUnlocked(outcome: UnlockOutcome) {
        val decoy = outcome.mode == VaultMode.DECOY
        if (decoy) decoyState = outcome.state else realState = outcome.state
        session += 1
        val state = outcome.state
        _uiState.update {
            it.copy(
                gate = PrivacyGate.UNLOCKED,
                configured = true,
                isDecoy = decoy,
                hasDeviceUnlock = store.hasDeviceWrap(),
                vault = state.vault,
                timeline = state.timeline,
                leases = state.leases,
                registeredPaths = state.registeredPaths,
                apps = emptyList(),
                appsNote = "",
                loadingApps = false,
                authorized = emptyList(),
                authorizedNote = "",
                susfs = null,
                selinuxFeature = "未检测",
                selinuxEnabled = false,
                dynamicManagerEnabled = null,
                dynamicManagerOutput = "",
                timedRootOutput = "",
                fileVaultOutput = "",
                busy = false,
                busyLabel = "",
                error = null,
                notice = null,
            )
        }
        if (!decoy) refreshSecurityData()
    }

    /** Locks immediately and clears all decrypted data from memory. */
    fun lock() {
        if (_uiState.value.gate == PrivacyGate.LOCKED) return
        session += 1
        refreshJob?.cancel()
        refreshJob = null
        viewModelScope.launch {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    val clearOnExit = StealthPrefs.clearTimelineOnExit(app)
                    try {
                        if (clearOnExit) {
                            if (_uiState.value.isDecoy) {
                                if (decoyState.timeline.isNotEmpty() || decoyState.leases.isNotEmpty()) {
                                    decoyState = decoyState.copy(timeline = emptyList(), leases = emptyList())
                                    runCatching { store.saveDecoyState(decoyState) }
                                }
                            } else if (realState.timeline.isNotEmpty() || realState.leases.isNotEmpty()) {
                                realState = realState.copy(timeline = emptyList(), leases = emptyList())
                                runCatching { store.saveRealState(realState) }
                            }
                        }
                    } finally {
                        store.lock()
                    }
                }
                realState = PrivacyState()
                decoyState = PrivacyState()
                _uiState.update {
                    it.copy(
                        gate = if (it.configured) PrivacyGate.LOCKED else PrivacyGate.SETUP,
                        isDecoy = false,
                        vault = emptyList(),
                        timeline = emptyList(),
                        leases = emptyList(),
                        registeredPaths = emptyList(),
                        apps = emptyList(),
                        appsNote = "",
                        loadingApps = false,
                        authorized = emptyList(),
                        authorizedNote = "",
                        susfs = null,
                        selinuxFeature = "未检测",
                        selinuxEnabled = false,
                        dynamicManagerEnabled = null,
                        dynamicManagerOutput = "",
                        timedRootOutput = "",
                        fileVaultOutput = "",
                        busy = false,
                        busyLabel = "",
                        error = null,
                        notice = null,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        refreshJob?.cancel()
        store.lock()
    }

    // ---- security data refresh (read-only) ----

    fun refreshSecurityData() {
        val state = _uiState.value
        if (state.gate != PrivacyGate.UNLOCKED || state.isDecoy) return
        val currentSession = session
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { if (session == currentSession) it.copy(loadingApps = true) else it }
            val list = try {
                repo.listApps()
            } catch (e: Exception) {
                AppListResult(emptyList(), "读取应用列表失败: ${e.message ?: e.javaClass.simpleName}")
            }
            if (!isActive || session != currentSession) return@launch
            val isManager = runCatching { Natives.isManager }.getOrDefault(false)
            val authorizedResult = try {
                repo.loadAuthorizedApps(list.apps, list.note)
            } catch (e: Exception) {
                me.weishu.kernelsu.data.privacy.AuthorizedListResult(
                    emptyList(),
                    "读取已授权应用失败: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val feature = runCatching { getFeatureStatus("selinux_hide") }.getOrDefault("unsupported")
            val selinux = runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(false)
            val susfs = runCatching { repo.probeSusfs() }.getOrNull()
            if (!isActive || session != currentSession) return@launch
            val current = _uiState.value
            if (current.gate != PrivacyGate.UNLOCKED || current.isDecoy) return@launch
            val note = buildString {
                if (authorizedResult.note.isNotBlank()) append(authorizedResult.note)
                if (!isManager) {
                    if (isNotEmpty()) append(" ")
                    append("当前管理器未被内核授权为管理器，授权列表可能为空或不完整。")
                }
            }.trim()
            _uiState.update {
                it.copy(
                    apps = list.apps,
                    appsNote = list.note,
                    loadingApps = false,
                    authorized = authorizedResult.apps,
                    authorizedNote = note,
                    isManager = isManager,
                    signingInfo = repo.signingInfo() ?: it.signingInfo,
                    selinuxFeature = feature,
                    selinuxEnabled = selinux,
                    susfs = susfs,
                )
            }
        }
    }

    // ---- app lock / authorization ----

    fun revokeApp(app: AuthorizedApp) {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "撤回 root 授权", error = null, notice = null) }
            val outcome = mutex.withLock {
                val result = withContext(Dispatchers.IO) { repo.revokeRoot(app) }
                withContext(Dispatchers.IO) {
                    logReal(
                        "撤回 root 授权",
                        "${app.label} (${app.packageName})",
                        summary(result),
                        result.ok,
                    )
                }
                result
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    authorized = if (outcome.ok) {
                        it.authorized.filterNot { a -> a.packageName == app.packageName }
                    } else {
                        it.authorized
                    },
                    notice = if (outcome.ok) outcome.output else null,
                    error = if (outcome.ok) null else outcome.output,
                )
            }
            if (outcome.ok) refreshSecurityData()
        }
    }

    // ---- vault ----

    fun addVaultEntry(title: String, secret: String, note: String) {
        if (_uiState.value.busy) return
        if (title.isBlank() || secret.isBlank()) {
            _uiState.update { it.copy(error = "保险箱条目的标题和内容不能为空。", notice = null) }
            return
        }
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "加密保存", error = null, notice = null) }
            val decoy = _uiState.value.isDecoy
            val saved = mutex.withLock {
                withContext(Dispatchers.IO) {
                    val entry = VaultEntry(
                        id = UUID.randomUUID().toString(),
                        title = title.trim(),
                        secret = secret,
                        note = note.trim(),
                        createdAt = System.currentTimeMillis(),
                    )
                    if (decoy) {
                        decoyState = decoyState.copy(vault = decoyState.vault + entry)
                        runCatching { store.saveDecoyState(decoyState) }.isSuccess
                    } else {
                        realState = realState.copy(vault = realState.vault + entry)
                        runCatching { store.saveRealState(realState) }.isSuccess
                    }
                }
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    error = if (saved) null else "保险箱条目未能写入加密存储，请重试。",
                    notice = if (saved) "已加密保存到${if (decoy) "当前" else "真实"}保险箱。" else null,
                )
            }
        }
    }

    fun deleteVaultEntry(id: String) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "删除条目", error = null, notice = null) }
            val decoy = _uiState.value.isDecoy
            val saved = mutex.withLock {
                withContext(Dispatchers.IO) {
                    if (decoy) {
                        decoyState = decoyState.copy(vault = decoyState.vault.filterNot { it.id == id })
                        runCatching { store.saveDecoyState(decoyState) }.isSuccess
                    } else {
                        realState = realState.copy(vault = realState.vault.filterNot { it.id == id })
                        runCatching { store.saveRealState(realState) }.isSuccess
                    }
                }
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    error = if (saved) null else "删除未能写入加密存储。",
                )
            }
        }
    }

    // ---- local records / reset ----

    fun clearLocalRecords() {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "清理本地记录", error = null, notice = null) }
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    realState = realState.copy(timeline = emptyList(), leases = emptyList())
                    runCatching { store.saveRealState(realState) }
                }
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    notice = "已清理本地时间线与租约记录。未撤回内核中已生效的 root 授权，也不会终止正在运行的 root 进程。",
                    error = null,
                )
            }
        }
    }

    fun resetPrivacy() {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, busyLabel = "重置隐私中心", error = null, notice = null) }
            mutex.withLock {
                val reset = withContext(Dispatchers.IO) { runCatching { store.reset() } }
                if (reset.isSuccess) {
                    session += 1
                    refreshJob?.cancel()
                    refreshJob = null
                    realState = PrivacyState()
                    decoyState = PrivacyState()
                    _uiState.update {
                        it.copy(
                            gate = PrivacyGate.SETUP,
                            configured = false,
                            isDecoy = false,
                            hasDeviceUnlock = false,
                            vault = emptyList(),
                            timeline = emptyList(),
                            leases = emptyList(),
                            registeredPaths = emptyList(),
                            apps = emptyList(),
                            appsNote = "",
                            loadingApps = false,
                            authorized = emptyList(),
                            authorizedNote = "",
                            susfs = null,
                            selinuxFeature = "未检测",
                            selinuxEnabled = false,
                            dynamicManagerEnabled = null,
                            dynamicManagerOutput = "",
                            timedRootOutput = "",
                            fileVaultOutput = "",
                            busy = false,
                            busyLabel = "",
                            error = null,
                            notice = "隐私中心已重置：真实/诱饵 PIN、保险箱、时间线、租约、路径登记及系统验证密钥均已删除。",
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            busy = false,
                            busyLabel = "",
                            error = "重置失败: ${reset.exceptionOrNull()?.message ?: "未知错误"}",
                        )
                    }
                }
            }
        }
    }

    // ---- stealth switches ----

    fun setSuppressToast(enabled: Boolean) {
        StealthPrefs.prefs(app).edit().putBoolean(StealthPrefs.KEY_SUPPRESS_TOAST, enabled).apply()
        _uiState.update { it.copy(suppressToast = enabled) }
    }

    fun setSuppressNotifications(enabled: Boolean) {
        StealthPrefs.prefs(app).edit().putBoolean(StealthPrefs.KEY_SUPPRESS_NOTIFICATIONS, enabled).apply()
        _uiState.update { it.copy(suppressNotifications = enabled) }
    }

    fun setClearTimelineOnExit(enabled: Boolean) {
        StealthPrefs.prefs(app).edit().putBoolean(StealthPrefs.KEY_CLEAR_TIMELINE_ON_EXIT, enabled).apply()
        _uiState.update { it.copy(clearTimelineOnExit = enabled) }
    }

    // ---- SELinux hide card ----

    fun setSelinuxHide(enabled: Boolean) {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        if (_uiState.value.selinuxFeature == "unsupported") {
            _uiState.update {
                it.copy(
                    error = "当前内核不支持隐藏 SELinux 修改（feature selinux_hide 不可用），未执行开关。",
                    notice = null,
                )
            }
            return
        }
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "切换 SELinux 隐藏", error = null, notice = null) }
            val result = mutex.withLock {
                withContext(Dispatchers.IO) {
                    val status = runCatching { Natives.setSelinuxHideEnabled(enabled) }.getOrDefault(-1)
                    var saved = false
                    if (status == 0 || status == -OsConstants.EAGAIN) {
                        saved = runCatching { execKsud("feature save") }.getOrDefault(false)
                    }
                    // Always read the real state; never display the requested value if it was rejected.
                    val actual = runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(false)
                    val text = buildString {
                        append(
                            when (status) {
                                0 -> "内核已接受"
                                -OsConstants.EAGAIN -> "已写入，需重启后生效"
                                else -> "内核拒绝（status=$status）"
                            },
                        )
                        if (status == 0 || status == -OsConstants.EAGAIN) {
                            append(if (saved) "，配置已保存" else "，配置保存失败")
                        }
                        append("；当前回读=").append(actual)
                    }
                    logReal(
                        "SELinux 隐藏",
                        if (enabled) "请求开启" else "请求关闭",
                        text,
                        (status == 0 && actual == enabled) || status == -OsConstants.EAGAIN,
                    )
                    Triple(status, actual, text)
                }
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            val (status, actual, text) = result
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    selinuxEnabled = actual,
                    notice = if ((status == 0 && actual == enabled) || status == -OsConstants.EAGAIN) text else null,
                    error = if ((status == 0 && actual == enabled) || status == -OsConstants.EAGAIN) null else text,
                )
            }
        }
    }

    // ---- dynamic manager (manual only) ----

    fun managerList() {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "读取动态管理器列表", error = null, notice = null) }
            val outcome = withContext(Dispatchers.IO) { repo.managerList() }
            if (session != startSession || _uiState.value.gate != PrivacyGate.UNLOCKED) return@launch
            val enabled = outcome.output.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("enabled:", ignoreCase = true) }
                ?.substringAfter(":")
                ?.trim()
                ?.toBooleanStrictOrNull()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    dynamicManagerEnabled = if (outcome.ok) (enabled ?: it.dynamicManagerEnabled) else null,
                    dynamicManagerOutput = outcome.output.ifEmpty {
                        if (outcome.ok) "命令已执行（无输出）" else "命令失败"
                    },
                    error = if (outcome.ok) null else "读取已授权管理器失败（内核可能未接入动态管理器）",
                    notice = if (outcome.ok) "已读取动态管理器列表。" else null,
                )
            }
        }
    }

    fun managerSetEnabled(enabled: Boolean) {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "切换动态管理器", error = null, notice = null) }
            val outcome = withContext(Dispatchers.IO) { repo.managerSetEnabled(enabled) }
            if (session != startSession || _uiState.value.gate != PrivacyGate.UNLOCKED) return@launch
            if (!_uiState.value.isDecoy) {
                mutex.withLock {
                    withContext(Dispatchers.IO) {
                        logReal(
                            "动态管理器开关",
                            if (enabled) "set-enabled true" else "set-enabled false",
                            summary(outcome),
                            outcome.ok,
                        )
                    }
                }
            }
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    dynamicManagerEnabled = if (outcome.ok) enabled else null,
                    dynamicManagerOutput = outcome.output.ifEmpty {
                        if (outcome.ok) "命令已执行（无输出）" else "命令失败"
                    },
                    notice = if (outcome.ok) "动态管理器状态已请求更新（以实际内核状态为准）。" else null,
                    error = if (outcome.ok) null else "设置动态管理器状态失败（状态未知）",
                )
            }
        }
    }

    fun managerAddSelf() {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "授权当前管理器", error = null, notice = null) }
            val outcome = withContext(Dispatchers.IO) { repo.managerAddSelf() }
            if (session != startSession || _uiState.value.gate != PrivacyGate.UNLOCKED) return@launch
            if (!_uiState.value.isDecoy) {
                mutex.withLock {
                    withContext(Dispatchers.IO) {
                        val detail = "add ${app.packageName}"
                        logReal("授权当前管理器", detail, summary(outcome), outcome.ok)
                    }
                }
            }
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    signingInfo = repo.signingInfo() ?: it.signingInfo,
                    dynamicManagerOutput = outcome.output,
                    notice = if (outcome.ok) "已执行 manager add，请用「查看已授权管理器」确认实际结果。" else null,
                    error = if (outcome.ok) null else "授权当前管理器失败",
                )
            }
        }
    }

    // ---- timed root ----

    fun grantTimedRoot(app: AppOption, seconds: Long) {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        if (!_uiState.value.isManager) {
            _uiState.update {
                it.copy(
                    error = "当前管理器未被内核授权为管理器，无法执行限时 root。",
                    notice = null,
                )
            }
            return
        }
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "申请限时 root", error = null, notice = null) }
            val outcome = mutex.withLock {
                val result = withContext(Dispatchers.IO) { repo.grantTimedRoot(app, seconds) }
                withContext(Dispatchers.IO) {
                    if (result.ok) {
                        val now = System.currentTimeMillis()
                        val lease = LeaseRecord(
                            id = UUID.randomUUID().toString(),
                            packageName = app.packageName,
                            label = app.label,
                            uid = app.uid,
                            mode = durationLabel(seconds),
                            createdAt = now,
                            expiresAt = if (seconds == 0L) 0L else now + seconds * 1000L,
                        )
                        realState = realState.copy(leases = (realState.leases + lease).takeLast(MAX_LEASES))
                    }
                    logReal(
                        "限时 root",
                        "${app.label} (${app.packageName}) · ${durationLabel(seconds)}",
                        summary(result),
                        result.ok,
                    )
                }
                result
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    timedRootOutput = outcome.output,
                    notice = if (outcome.ok) "已请求限时 root。不会终止该应用正在运行的 root 进程；撤销/清除本地记录也不会结束已运行进程。" else null,
                    error = if (outcome.ok) null else outcome.output.ifEmpty { "限时 root 请求失败" },
                )
            }
            if (outcome.ok) refreshSecurityData()
        }
    }

    // ---- SUSFS file vault ----

    fun addFileVaultPath(path: String) {
        if (_uiState.value.busy || _uiState.value.isDecoy) return
        val capability = _uiState.value.susfs
        if (capability?.available != true) {
            _uiState.update {
                it.copy(
                    error = "当前内核不支持文件保险箱：需要 SUSFS v2.4.0+ 与按 UID 过滤 sus_path 的新内核，以及匹配的 ksud。" +
                        (capability?.reason?.takeIf { r -> r.isNotBlank() }?.let { r -> " 详情: $r" } ?: ""),
                    notice = null,
                )
            }
            return
        }
        viewModelScope.launch {
            val startSession = session
            _uiState.update { it.copy(busy = true, busyLabel = "提交文件隐藏", error = null, notice = null) }
            val trimmed = path.trim()
            val outcome = mutex.withLock {
                val result = withContext(Dispatchers.IO) { repo.registerSusfsPath(trimmed) }
                withContext(Dispatchers.IO) {
                    if (result.ok && trimmed.isNotEmpty() && trimmed !in realState.registeredPaths) {
                        realState = realState.copy(registeredPaths = realState.registeredPaths + trimmed)
                    }
                    logReal("文件保险箱", "提交隐藏路径 $trimmed", summary(result), result.ok)
                }
                result
            }
            if (session != startSession) return@launch
            syncActiveToUi()
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    fileVaultOutput = outcome.output,
                    notice = if (outcome.ok) "已向当前内核提交隐藏路径。本页列表仅为本地登记；SUSFS 没有运行时移除接口。" else null,
                    error = if (outcome.ok) null else outcome.output.ifEmpty { "添加隐藏路径失败" },
                )
            }
        }
    }

    // ---- helpers ----

    private suspend fun syncActiveToUi() {
        withContext(Dispatchers.Main.immediate) {
            if (_uiState.value.gate != PrivacyGate.UNLOCKED) return@withContext
            if (_uiState.value.isDecoy) {
                _uiState.update {
                    it.copy(
                        vault = decoyState.vault,
                        timeline = decoyState.timeline,
                        leases = decoyState.leases,
                        registeredPaths = decoyState.registeredPaths,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        vault = realState.vault,
                        timeline = realState.timeline,
                        leases = realState.leases,
                        registeredPaths = realState.registeredPaths,
                    )
                }
            }
        }
    }

    private fun logReal(action: String, detail: String, result: String, success: Boolean) {
        val entry = newTimeline(action, detail, result, success)
        realState = realState.copy(timeline = (realState.timeline + entry).takeLast(MAX_TIMELINE))
        runCatching { store.saveRealState(realState) }
    }

    private fun newTimeline(action: String, detail: String, result: String, success: Boolean): TimelineEntry =
        TimelineEntry(
            id = UUID.randomUUID().toString(),
            time = System.currentTimeMillis(),
            action = action,
            detail = detail,
            result = result,
            success = success,
        )

    private fun summary(outcome: CmdOutcome): String =
        outcome.output.take(600).ifBlank { if (outcome.ok) "成功（无输出）" else "失败（无输出）" }

    private fun durationLabel(seconds: Long): String = when (seconds) {
        0L -> "直到重启"
        else -> {
            val minutes = seconds / 60
            when {
                minutes % 60 == 0L && minutes >= 60 -> "${minutes / 60} 小时"
                else -> "$minutes 分钟"
            }
        }
    }

    companion object {
        private const val MAX_TIMELINE = 200
        private const val MAX_LEASES = 100
    }
}
