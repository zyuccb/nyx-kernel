package me.weishu.kernelsu.data.nyx

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * NYX 管理器侧安全控制/策略/救援模型。
 *
 * 设计约束（KERNEL_CONTRACT v1 + Lead D-1..D-7）：
 * - 本文件只描述管理器本地可保存/校验的数据；不代表任何内核功能已实现。
 * - 策略 JSON 与契约 §4.1 对齐：targets/templates、schema=1、内核按 UID 匹配；
 *   package↔UID 绑定只在发布时由管理器校验（见 NyxPolicyValidator.validateBindings）。
 * - 与 vNext 的 PrivacyStore/StealthPrefs 完全分离，不读写其键。
 */

const val NYX_DEFAULT_DETECTOR_PACKAGE = "com.chunqiunativecheck"
const val NYX_DEFAULT_DETECTOR_LABEL = "春秋 Native Check"
const val NYX_DEFAULT_TEMPLATE_ID = "chunqiu_default"
const val NYX_SCHEMA_VERSION = 1

const val NYX_MAX_POLICY_CHARS = 64 * 1024
const val NYX_MAX_POLICY_BYTES = 64 * 1024
const val NYX_MAX_RESCUE_CHARS = 512 * 1024
const val NYX_MAX_RESCUE_BYTES = 512 * 1024
const val NYX_MAX_TARGETS = 64
const val NYX_MAX_TEMPLATES = 16
const val NYX_MAX_UIDS_PER_TARGET = 8
const val NYX_MAX_ACTIONS_PER_TEMPLATE = 8
const val NYX_MAX_AUDIT_ENTRIES = 200
const val NYX_MAX_PACKAGE_ENTRIES = 32
const val NYX_MAX_DETECTORS = 32
const val NYX_MAX_SYSFS_RULES = 128
const val NYX_MAX_PRINTK_KEYWORDS = 16
const val NYX_MAX_PRINTK_KEYWORD_LENGTH = 32

const val NYX_CLEAN_TTL_MIN_MS = 10_000L
const val NYX_CLEAN_TTL_MAX_MS = 3_600_000L
const val NYX_CLEAN_TTL_DEFAULT_MS = 300_000L
const val NYX_SNAPSHOT_TTL_MIN_MS = 100L
const val NYX_SNAPSHOT_TTL_MAX_MS = 10_000L
const val NYX_SNAPSHOT_TTL_DEFAULT_MS = 1_500L
const val NYX_MOUNTINFO_TTL_MIN_MS = 100L
const val NYX_MOUNTINFO_TTL_MAX_MS = 5_000L
const val NYX_MOUNTINFO_TTL_DEFAULT_MS = 1_000L

const val NYX_RECOVERY_SECRET_HOST = "6969"
const val NYX_RECOVERY_DIAL_CODE = "*#*#6969#*#*"

@Serializable
enum class CleanDepth {
    @SerialName("nyx")
    NYX,

    /** 实验性：更接近 Nova/SUSFS 隐藏前；契约 v1 内核仅接受 nyx，禁用“已生效”展示。 */
    @SerialName("nova")
    NOVA,
}

@Serializable
enum class CleanScope {
    @SerialName("uid")
    UID,

    @SerialName("global")
    GLOBAL,
}

@Serializable
enum class NyxMode {
    @SerialName("minimal")
    MINIMAL,

    @SerialName("normal")
    NORMAL,

    @SerialName("debug")
    DEBUG,
}

@Serializable
enum class LauncherMode {
    @SerialName("default")
    DEFAULT,

    @SerialName("tools")
    TOOLS,

    @SerialName("device")
    DEVICE,

    @SerialName("backup")
    BACKUP,

    @SerialName("diagnostics")
    DIAGNOSTICS,

    @SerialName("hidden")
    HIDDEN,
}

@Serializable
enum class PolicyList {
    @SerialName("black")
    BLACK,

    @SerialName("white")
    WHITE,
}

@Serializable
enum class PolicyAction {
    @SerialName("revoke_su")
    REVOKE_SU,

    @SerialName("umount_modules")
    UMOUNT_MODULES,

    @SerialName("hide_loaded_modules")
    HIDE_LOADED_MODULES,

    @SerialName("restore_view")
    RESTORE_VIEW,

    @SerialName("disable_hooks")
    DISABLE_HOOKS,

    @SerialName("snapshot")
    SNAPSHOT,

    @SerialName("clean")
    CLEAN,

    @SerialName("audit_only")
    AUDIT_ONLY,
}

@Serializable
enum class PolicyScope {
    @SerialName("uid")
    UID,

    @SerialName("global")
    GLOBAL,
}

val NyxMode.displayName: String
    get() = when (this) {
        NyxMode.MINIMAL -> "minimal（最少 hooks）"
        NyxMode.NORMAL -> "normal（正常，默认）"
        NyxMode.DEBUG -> "debug（正常 hooks + 仅私有审计调试日志）"
    }

val CleanScope.displayName: String
    get() = when (this) {
        CleanScope.UID -> "仅检测器 UID（默认）"
        CleanScope.GLOBAL -> "全局（高风险）"
    }

val CleanDepth.displayName: String
    get() = when (this) {
        CleanDepth.NYX -> "nyx（挂起 NYX 新增层，回退 Nova；默认）"
        CleanDepth.NOVA -> "nova（实验性；未接入，本地策略不接受）"
    }

val LauncherMode.displayName: String
    get() = when (this) {
        LauncherMode.DEFAULT -> "Nyx（默认入口）"
        LauncherMode.TOOLS -> "工具箱"
        LauncherMode.DEVICE -> "设备信息"
        LauncherMode.BACKUP -> "备份与恢复"
        LauncherMode.DIAGNOSTICS -> "系统诊断"
        LauncherMode.HIDDEN -> "隐藏启动图标（救援码恢复）"
    }

val PolicyList.displayName: String
    get() = if (this == PolicyList.BLACK) "黑名单（命中执行）" else "白名单（豁免）"

val PolicyAction.displayName: String
    get() = when (this) {
        PolicyAction.REVOKE_SU -> "收回永久 su 授权（仅未来授权）"
        PolicyAction.UMOUNT_MODULES -> "模块挂载视图（非隐藏已加载模块）"
        PolicyAction.HIDE_LOADED_MODULES -> "隐藏已加载模块（未接入，本地策略不接受）"
        PolicyAction.RESTORE_VIEW -> "恢复文件/proc/SELinux 视图（未接入，本地策略不接受）"
        PolicyAction.DISABLE_HOOKS -> "临时禁用 hook（未接入，本地策略不接受）"
        PolicyAction.SNAPSHOT -> "瞬时快照（未接入，本地策略不接受）"
        PolicyAction.CLEAN -> "春秋 clean（未接入，本地策略不接受）"
        PolicyAction.AUDIT_ONLY -> "仅记录审计（管理器侧）"
    }

/**
 * D-5：只有 revoke_su / umount_modules 可由管理器用既有 API 真实执行；
 * audit_only 是本地记录；其余动作必须等 feature 19 内核实现，UI 不得标为已应用。
 */
val PolicyAction.managerSideSupported: Boolean
    get() = this == PolicyAction.REVOKE_SU || this == PolicyAction.UMOUNT_MODULES || this == PolicyAction.AUDIT_ONLY

val PolicyAction.pendingKernel: Boolean
    get() = !managerSideSupported

/**
 * 检测器行为模式：OBSERVE 只在前台服务内读取状态并记录命中；
 * LOCAL_POLICY 仅在已发布策略存在同包名 BLACK 目标且 UID 校验通过时执行管理器本地动作。
 */
@Serializable
enum class DetectorMode {
    @SerialName("observe")
    OBSERVE,

    @SerialName("local_policy")
    LOCAL_POLICY,
}

val DetectorMode.displayName: String
    get() = when (this) {
        DetectorMode.OBSERVE -> "仅观察（不执行动作）"
        DetectorMode.LOCAL_POLICY -> "触发本地策略"
    }

@Serializable
data class DetectorEntry(
    val packageName: String,
    val label: String = "",
    val builtIn: Boolean = false,
    val mode: DetectorMode = DetectorMode.OBSERVE,
)

fun defaultDetectors(): List<DetectorEntry> = listOf(
    DetectorEntry(
        packageName = NYX_DEFAULT_DETECTOR_PACKAGE,
        label = NYX_DEFAULT_DETECTOR_LABEL,
        builtIn = true,
        mode = DetectorMode.OBSERVE,
    ),
)

/** 配置中真正会触发本地策略的检测器；列表为空时前台监测服务不得运行。 */
val NyxControlConfig.localTriggerDetectors: List<DetectorEntry>
    get() = detectors.filter { it.mode == DetectorMode.LOCAL_POLICY }

/** 由检测器模式派生本地动作开关，避免出现“模式已触发但动作开关关闭”的伪状态。 */
fun NyxControlConfig.withDerivedLocalActions(): NyxControlConfig =
    copy(localPolicyActionsEnabled = detectors.any { it.mode == DetectorMode.LOCAL_POLICY })

/** 管理器监测/触发配置 + 所有新增安全控制的本地预设。全部内核执行项默认关闭。 */
@Serializable
data class NyxControlConfig(
    val schema: Int = NYX_SCHEMA_VERSION,
    // 春秋 clean / 监测触发（feature 18）
    val silentDegradeEnabled: Boolean = false,
    val cleanScope: CleanScope = CleanScope.UID,
    val cleanLevel: CleanDepth = CleanDepth.NYX,
    val cleanTtlMs: Long = NYX_CLEAN_TTL_DEFAULT_MS,
    // 管理器自身最小暴露（仅管理器 UI 文案；不是内核 clean）
    val minimalExposureEnabled: Boolean = false,
    // 三模式（feature 32）
    val mode: NyxMode = NyxMode.NORMAL,
    // 启动入口/组件别名
    val launcherMode: LauncherMode = LauncherMode.DEFAULT,
    val detectors: List<DetectorEntry> = defaultDetectors(),
    // Chopin 自动保守档（feature 31）
    val chopinAutoConservative: Boolean = true,
    val chopinConservativeHooks: Boolean = true,
    val chopinMountOrder: Boolean = true,
    val chopinTraceSafe: Boolean = true,
    val chopinLogSafe: Boolean = true,
    val chopinCallbackGuard: Boolean = true,
    val chopinDegradeFast: Boolean = true,
    // 策略热加载（feature 19）与本地已有动作执行（D-5，管理器真实动作）
    val policyHotReloadEnabled: Boolean = false,
    val localPolicyActionsEnabled: Boolean = false,
    // 瞬时快照（feature 20）
    val transientSnapshotEnabled: Boolean = false,
    val transientSnapshotTtlMs: Long = NYX_SNAPSHOT_TTL_DEFAULT_MS,
    val transientScope: CleanScope = CleanScope.UID,
    val transientTriggerPackages: List<String> = listOf(NYX_DEFAULT_DETECTOR_PACKAGE),
    // sysfs 视图过滤（feature 21）
    val sysfsFilterEnabled: Boolean = false,
    val sysfsRules: List<String> = emptyList(),
    // 私有审计（feature 22）
    val auditKernelLoggingEnabled: Boolean = false,
    // 分级 ptrace（feature 23）
    val ptraceGuardEnabled: Boolean = false,
    val ptraceBlacklistPackages: List<String> = listOf(NYX_DEFAULT_DETECTOR_PACKAGE),
    val trustedDebugPackages: List<String> = emptyList(),
    // mountinfo 短缓存（feature 24）
    val mountinfoCacheEnabled: Boolean = false,
    val mountinfoCacheTtlMs: Long = NYX_MOUNTINFO_TTL_DEFAULT_MS,
    // 动态钩子卸载（feature 25；实验性最高风险，默认关）
    val dynamicHookUnloadEnabled: Boolean = false,
    // printk 过滤（feature 26；keyword 可配置；待内核）
    val printkFilterEnabled: Boolean = false,
    val printkKeywords: List<String> = listOf("ksu", "susfs", "root", "patch"),
    // 手动 gate 请求（feature 36）：仅记录“请求关闭新增增强”，不伪称内核已执行。
    val gateOffRequestedAt: Long? = null,
)

// 说明：以上 silentDegrade/clean/mode/chopin/sysfs/ptrace/... 字段为既有存储格式兼容保留；
// 管理器当前不再读取它们做触发或展示，也不代表内核已实现。

@Serializable
data class PolicyTarget(
    @SerialName("package")
    val packageName: String,
    val uids: List<Int>,
    val label: String = "",
    val list: PolicyList,
    val template: String? = null,
)

@Serializable
data class PolicyTemplate(
    val id: String,
    val actions: List<PolicyAction>,
    val scope: PolicyScope = PolicyScope.UID,
    @SerialName("ttl_ms")
    val ttlMs: Long? = null,
    @SerialName("snapshot_ttl_ms")
    val snapshotTtlMs: Long? = null,
)

/**
 * 契约 §4.1 策略文件。字段精确对齐；不要加入契约外字段（导出会被 ksud 拒绝）。
 * 字段名 `uids`、`ttl_ms`、`snapshot_ttl_ms` 由 @SerialName 保持。
 */
@Serializable
data class PolicyDocument(
    val schema: Int,
    val version: Int,
    val targets: List<PolicyTarget>,
    val templates: List<PolicyTemplate>,
)

/** 管理器本地策略状态：当前稳定版本、下一版本草稿、上一稳定版本。 */
data class NyxPolicyState(
    val published: PolicyDocument,
    val draft: PolicyDocument,
    val lastGood: PolicyDocument? = null,
)

fun defaultPolicyTemplate(): PolicyTemplate = PolicyTemplate(
    id = NYX_DEFAULT_TEMPLATE_ID,
    // 只保留管理器当前能真实执行的动作（撤回未来 su 授权 / 卸载模块挂载视图 / 仅审计）。
    actions = listOf(
        PolicyAction.REVOKE_SU,
        PolicyAction.UMOUNT_MODULES,
        PolicyAction.AUDIT_ONLY,
    ),
    scope = PolicyScope.UID,
)

/**
 * 默认本地策略：仅春秋检测器为目标（其他检测器不默认启用）。
 * UID 由 NyxStore 用 PackageManager/root pm 解析；未安装或解析失败时不生成目标，
 * 绝不以固定占位 UID 冒充绑定成功。
 */
fun defaultPolicyDocument(
    version: Int = 1,
    chunqiuUid: Int? = null,
): PolicyDocument {
    val targets = if (chunqiuUid == null) {
        emptyList()
    } else {
        listOf(
            PolicyTarget(
                packageName = NYX_DEFAULT_DETECTOR_PACKAGE,
                uids = listOf(chunqiuUid),
                label = NYX_DEFAULT_DETECTOR_LABEL,
                list = PolicyList.BLACK,
                template = NYX_DEFAULT_TEMPLATE_ID,
            ),
        )
    }
    return PolicyDocument(
        schema = NYX_SCHEMA_VERSION,
        version = version,
        targets = targets,
        templates = listOf(defaultPolicyTemplate()),
    )
}

@Serializable
enum class AuditSource {
    @SerialName("kernel_trigger")
    KERNEL_TRIGGER,

    @SerialName("manager")
    MANAGER,
}

val AuditSource.displayName: String
    get() = if (this == AuditSource.KERNEL_TRIGGER) "内核触发（历史记录）" else "管理器"

/**
 * 管理器可展示的审计条目。内核侧触发记录当前没有来源（待 feature 22）；
 * `source=KERNEL_TRIGGER` 仅预留给未来读取，管理器不会伪造此类条目。
 * 仅保存在管理器私有存储；不上传、不导出到救援文件。
 */
@Serializable
data class AuditEntry(
    val id: String,
    val time: Long,
    val source: AuditSource,
    val action: String,
    val packageName: String = "",
    val uid: Int = 0,
    val path: String = "",
    val node: String = "",
    val result: String = "",
    val detail: String = "",
)

@Serializable
data class NyxRescueBundle(
    val schema: Int,
    val exportedAt: Long,
    val config: NyxControlConfig,
    val publishedPolicy: PolicyDocument,
    val draftPolicy: PolicyDocument,
    val lastGoodPolicy: PolicyDocument? = null,
)

/** 自检结果：仅本次实际只读扫描得到的内容；不持久化内核状态，不伪造时间/来源。 */
enum class SelfCheckSeverity {
    INFO,
    WARN,
    HIGH,
}

data class SelfCheckFinding(
    val id: String,
    val severity: SelfCheckSeverity,
    val title: String,
    val detail: String,
)

data class SelfCheckScanLine(
    val label: String,
    val value: String,
    val source: String = "只读扫描",
)

data class SelfCheckResult(
    val rootAvailable: Boolean,
    val ranAt: Long,
    val findings: List<SelfCheckFinding>,
    val summary: String,
    val scan: List<SelfCheckScanLine> = emptyList(),
    val kernel: KernelProbe? = null,
    val chopin: ChopinDetection? = null,
    val detectors: List<DetectorStatus> = emptyList(),
)

/** 包↔UID 解析结果（含真实来源/失败原因；用于发布/恢复/UI 展示，不伪造成功）。 */
data class PackageResolution(
    val uid: Int?,
    val source: String,
    val reason: String = "",
)

/**
 * 策略 JSON 编解码。wire 用于导入/导出/本地版本文件：未知字段/未知枚举/非法 JSON 直接拒绝；
 * explicitNulls=false 用于省略“白名单无 template”等可选 null 字段。
 * storage 仅用于管理器自己的 SharedPreferences（可忽略未来新增字段，避免升级即丢配置）。
 */
object NyxJson {
    @OptIn(ExperimentalSerializationApi::class)
    val wire: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
    }

    val storage: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encodePolicy(policy: PolicyDocument): String =
        wire.encodeToString(PolicyDocument.serializer(), policy)

    fun encodeConfig(config: NyxControlConfig): String =
        wire.encodeToString(NyxControlConfig.serializer(), config)

    fun encodeRescue(bundle: NyxRescueBundle): String =
        wire.encodeToString(NyxRescueBundle.serializer(), bundle)

    fun encodeAudit(entries: List<AuditEntry>): String =
        wire.encodeToString(ListSerializer(AuditEntry.serializer()), entries)

    fun decodeAudit(text: String): List<AuditEntry> =
        storage.decodeFromString(ListSerializer(AuditEntry.serializer()), text)

    fun encodeDetectors(detectors: List<DetectorEntry>): String =
        wire.encodeToString(ListSerializer(DetectorEntry.serializer()), detectors)

    fun decodeDetectors(text: String): List<DetectorEntry> =
        storage.decodeFromString(ListSerializer(DetectorEntry.serializer()), text)
}
