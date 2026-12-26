package me.weishu.kernelsu.data.nyx

import me.weishu.kernelsu.data.privacy.SigningInfo

/**
 * 只读探测结果与运行时状态。
 * 所有字段都带来源/不确定标记；管理器绝不把“已安装”当“正在运行”，也不把内核未接入当“已生效”。
 */
data class DetectorStatus(
    val packageName: String,
    val label: String,
    val builtIn: Boolean,
    val installed: Boolean,
    val uid: Int? = null,
    val resolutionSource: String = "",
    val resolutionReason: String = "",
    val running: Boolean? = null,
    val foreground: Boolean? = null,
    val pids: List<Int> = emptyList(),
    val foregroundPackage: String? = null,
    val note: String = "",
    val observedAt: Long = System.currentTimeMillis(),
) {
    /** 真实命中：进程在运行，或（有 root 时）处于前台；只安装不触发。 */
    val triggered: Boolean
        get() = running == true || foreground == true

    val triggerReason: String
        get() = when {
            foreground == true && running == true -> "检测器在前台且进程运行"
            foreground == true -> "检测器在前台"
            running == true -> "检测器进程正在运行"
            running == null && foreground == null -> "无法读取运行/前台状态（无 root 或命令失败）"
            else -> "检测器未运行"
        }
}

data class ChopinDetection(
    val device: String = "",
    val model: String = "",
    val socModel: String = "",
    val compatible: String = "",
    val deviceTreeModel: String = "",
    val kernelRelease: String = "",
    val detected: Boolean = false,
    val strictMatch: Boolean = false,
    val evidence: List<String> = emptyList(),
    val summary: String = "",
    val source: String = "",
) {
    /** Chopin 自动保守档只有在严格证据齐备时才可应用；仅 MT6893 或部分字段匹配不自动开启。 */
    val strictReason: String
        get() = when {
            strictMatch -> "device/model/device-tree compatible 严格匹配"
            detected -> "仅部分匹配（缺少完整设备树/型号证据，自动保守档不应用）"
            else -> "未识别为 Chopin（仅 MT6893 不会自动启用）"
        }
}

data class FeatureProbe(
    val id: Int,
    val name: String,
    val label: String,
    val status: String,
    val managerConnected: Boolean,
    val note: String = "",
)

data class KernelProbe(
    val rootAvailable: Boolean = false,
    val kernelRelease: String = "",
    val ksudVersion: String = "",
    val ksudNyxProbe: String = "",
    val nyxInterfaceDetected: Boolean = false,
    val features: List<FeatureProbe> = emptyList(),
    val note: String = "",
)

data class NyxRuntimeInfo(
    val rootAvailable: Boolean = false,
    val managerAuthorized: Boolean = false,
    val managerVersion: Int = -1,
    val kernelRelease: String = "",
    val ksudVersion: String = "",
    val ksudNyxProbe: String = "",
    val nyxInterfaceDetected: Boolean = false,
    val signing: SigningInfo? = null,
    val chopin: ChopinDetection = ChopinDetection(),
    val detectors: List<DetectorStatus> = emptyList(),
    val kernel: KernelProbe? = null,
    val checkedAt: Long = System.currentTimeMillis(),
)
