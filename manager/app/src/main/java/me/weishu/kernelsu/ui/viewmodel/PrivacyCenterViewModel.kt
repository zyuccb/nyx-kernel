package me.weishu.kernelsu.ui.viewmodel

import android.system.OsConstants
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.data.privacy.CmdOutcome
import me.weishu.kernelsu.data.privacy.KsuTraceState
import me.weishu.kernelsu.data.privacy.PrivacyRepository
import me.weishu.kernelsu.data.privacy.SusfsInfo
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.util.execKsud
import me.weishu.kernelsu.ui.util.getFeatureStatus

/**
 * State for the hiddenness-detection page only. Values are live trace readings
 * and the real su_compat / SELinux hide switches; no fake success state is stored.
 */
data class PrivacyUiState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val busyLabel: String = "",
    val ksuTraces: KsuTraceState? = null,
    val susfs: SusfsInfo? = null,
    val selinuxFeature: String = "未检测",
    val selinuxEnabled: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

class PrivacyCenterViewModel : ViewModel() {
    private val app = ksuApp
    private val repo = PrivacyRepository(app)
    private val _uiState = MutableStateFlow(PrivacyUiState())
    val uiState: StateFlow<PrivacyUiState> = _uiState.asStateFlow()

    init {
        refreshDetection(initial = true)
    }

    fun dismissMessages() {
        _uiState.update { it.copy(error = null, notice = null) }
    }

    /**
     * Re-reads what this application can see and what root can see. Nothing is
     * cached as a success or failure: every value comes from a fresh read.
     */
    fun refreshDetection() {
        refreshDetection(initial = false)
    }

    private fun refreshDetection(initial: Boolean) {
        val current = _uiState.value
        if (!initial && (current.loading || current.busy)) return
        _uiState.update { it.copy(loading = true, error = null, notice = null) }
        viewModelScope.launch {
            val tracesResult = runCatching {
                withContext(Dispatchers.IO) { repo.scanKsuTraces() }
            }
            val susfs = runCatching {
                withContext(Dispatchers.IO) { repo.probeSusfs() }
            }.getOrNull()
            val feature = runCatching { getFeatureStatus("selinux_hide") }.getOrDefault("unsupported")
            val selinux = runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(false)
            val failure = tracesResult.exceptionOrNull()
            _uiState.update {
                it.copy(
                    loading = false,
                    ksuTraces = tracesResult.getOrElse { e ->
                        KsuTraceState(
                            scanError = "KSU 痕迹检测失败: ${e.message ?: e.javaClass.simpleName}",
                            scannedAt = System.currentTimeMillis(),
                        )
                    },
                    susfs = susfs ?: it.susfs,
                    selinuxFeature = feature,
                    selinuxEnabled = selinux,
                    error = failure?.let { e -> "检测失败: ${e.message ?: e.javaClass.simpleName}" } ?: it.error,
                )
            }
        }
    }

    /**
     * Restores the standalone SELinux-hide switch. Calls KSU's native toggle,
     * saves the feature config when the kernel accepted it (or asked for a
     * reboot with EAGAIN), then re-reads the real state before reporting.
     */
    fun setSelinuxHide(enabled: Boolean) {
        val current = _uiState.value
        if (current.loading || current.busy) return
        if (current.selinuxFeature != "supported" && current.selinuxFeature != "managed") {
            val message = when (current.selinuxFeature) {
                "unsupported" -> "当前内核不支持隐藏 SELinux 修改（feature selinux_hide 不可用），未执行开关。"
                "未检测" -> "尚未完成 SELinux 隐藏功能检测，未执行开关。"
                else -> "当前无法确认 feature selinux_hide 可用（状态=${current.selinuxFeature}），未执行开关。"
            }
            _uiState.update { it.copy(error = message, notice = null) }
            return
        }
        _uiState.update {
            it.copy(
                busy = true,
                busyLabel = if (enabled) "正在开启隐藏 SELinux 修改…" else "正在关闭隐藏 SELinux 修改…",
                error = null,
                notice = null,
            )
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val status = runCatching { Natives.setSelinuxHideEnabled(enabled) }.getOrDefault(-1)
                val saveAttempted = status == 0 || status == -OsConstants.EAGAIN
                val saved = saveAttempted && runCatching { execKsud("feature save") }.getOrDefault(false)
                val actual = runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(false)
                val text = buildString {
                    append(
                        when (status) {
                            0 -> "内核已接受"
                            -OsConstants.EAGAIN -> "已写入，需重启后生效"
                            else -> "内核拒绝（status=$status）"
                        },
                    )
                    if (saveAttempted) {
                        append(if (saved) "，配置已保存" else "，配置保存失败")
                    }
                    append("；当前回读=").append(actual)
                }
                Triple(status, actual, text)
            }
            val (status, actual, text) = result
            val accepted = (status == 0 && actual == enabled) || status == -OsConstants.EAGAIN
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    selinuxEnabled = actual,
                    notice = if (accepted) text else null,
                    error = if (accepted) null else text,
                )
            }
        }
    }

    /**
     * The real su_compat switch: flips KSU's su_compat, saves it, then re-reads
     * application visibility and root state. The repository performs the
     * verification and automatically rolls back if the bundled ksud root
     * channel would be lost.
     */
    fun setSuCompat(enable: Boolean) {
        val current = _uiState.value
        if (current.loading || current.busy) return
        _uiState.update {
            it.copy(
                busy = true,
                busyLabel = if (enable) "正在恢复 su_compat…" else "正在关闭 su_compat…",
                error = null,
                notice = null,
            )
        }
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { repo.setSuCompat(enable) }
            }.getOrElse { e ->
                CmdOutcome(false, "操作失败: ${e.message ?: e.javaClass.simpleName}")
            }
            val tracesResult = runCatching {
                withContext(Dispatchers.IO) { repo.scanKsuTraces() }
            }
            val feature = runCatching { getFeatureStatus("selinux_hide") }.getOrDefault("unsupported")
            val selinux = runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(false)
            _uiState.update {
                it.copy(
                    busy = false,
                    busyLabel = "",
                    ksuTraces = tracesResult.getOrNull() ?: it.ksuTraces,
                    selinuxFeature = feature,
                    selinuxEnabled = selinux,
                    error = when {
                        !result.ok -> result.output.ifBlank { "su_compat 切换失败。" }
                        tracesResult.isFailure -> "su_compat 命令已执行，但随后回读失败，请点刷新重试。"
                        else -> null
                    },
                    notice = if (result.ok && tracesResult.isSuccess) {
                        result.output.ifBlank { "su_compat 已切换并完成回读。" }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
