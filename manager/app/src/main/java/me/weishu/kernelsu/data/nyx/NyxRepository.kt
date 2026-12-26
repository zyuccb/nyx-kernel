package me.weishu.kernelsu.data.nyx

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.data.privacy.CmdOutcome
import me.weishu.kernelsu.data.privacy.PrivacyRepository
import me.weishu.kernelsu.ui.util.getKsuDaemonPath
import me.weishu.kernelsu.ui.util.getRootShell
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * NYX 只读探测：检测器安装/运行/前台、Chopin 真机证据、kernel/ksud/feature check、自检扫描。
 *
 * 严格约束：
 * - 只执行只读命令；不写 /data/adb/ksud、不写内核、不启动内核执行、不申请/修改 root。
 * - 管理器本地可验证的才显示为真实状态；17–36/38 内核能力只显示 feature check 只读结果，
 *   管理器未接入的一律标记 managerConnected=false，不显示“已生效”。
 * - 无 root 时运行/前台 = null（未知），不伪造成“未运行”；安装状态仍按 PM/root 回退解析。
 */
class NyxRepository(context: Context) {
    private val appContext = context.applicationContext
    private val store = NyxStore(appContext)
    private val privacyRepository = PrivacyRepository(appContext)
    private val launcherManager = NyxLauncherManager(appContext)

    companion object {
        private val TOP_ACTIVITY_PATTERNS = listOf(
            Regex("""(?m)^\s*(?:mResumedActivity|topResumedActivity)\b[^\n]*?\b([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/"""),
        )
        private val TOP_WINDOW_PATTERNS = listOf(
            Regex("""(?m)^\s*(?:mCurrentFocus|mFocusedApp|mFocusedWindow)\b[^\n]*?\b([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/"""),
        )
        private val SHELL_LIKE_PROCESS_NAMES = setOf(
            "sh", "su", "bash", "pm", "ps", "dumpsys", "cmd", "toybox",
            "app_process", "app_process32", "app_process64", "grep", "awk",
        )
        private val OLD_KERNEL_MAJOR_THRESHOLD = 5
    }

    // ---------------------------------------------------------------------
    // 基础 shell / 解析
    // ---------------------------------------------------------------------

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun looksLikeError(text: String): Boolean =
        text.lineSequence().any {
            val line = it.trimStart()
            line.startsWith("Error:") || line.startsWith("error:")
        }

    private fun runShell(command: String): CmdOutcome = runCatching {
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val result = getRootShell().newJob().add(command).to(out, err).exec()
        val text = (out + err)
            .flatMap { it.lines() }
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .trim()
        val ok = result.isSuccess && !looksLikeError(text)
        CmdOutcome(ok, text.ifEmpty { if (result.isSuccess) "" else "命令执行失败（退出码 ${result.code}）" })
    }.getOrElse {
        CmdOutcome(false, "root/shell 不可用: ${it.message ?: it.javaClass.simpleName}")
    }

    private fun clip(value: String, max: Int = 180): String {
        val oneLine = value.replace(Regex("\\s+"), " ").trim()
        return if (oneLine.length <= max) oneLine else oneLine.take(max) + "…"
    }

    private fun sanitize(value: String): String {
        val cleaned = value.map { ch ->
            if (ch.isISOControl()) ' ' else ch
        }.joinToString("").trim()
        return clip(cleaned, 160)
    }

    private fun firstLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun rootAvailableInternal(): Boolean {
        val outcome = runShell("id")
        return outcome.output.lineSequence().any { it.contains("uid=0") }
    }

    /** 真实 root 可用性（只读 `id`）；不使用 Shell.isRoot 以免与 ksud/Shizuku 回退混淆。 */
    suspend fun rootAvailable(): Boolean = withContext(Dispatchers.IO) {
        rootAvailableInternal()
    }

    private fun kernelRelease(root: Boolean): String {
        if (root) {
            val value = firstLine(runShell("uname -r 2>/dev/null").output)
            if (value.isNotBlank()) return value
        }
        return runCatching { System.getProperty("os.version").orEmpty() }.getOrDefault("")
    }

    // ---------------------------------------------------------------------
    // Chopin 真机检测
    // ---------------------------------------------------------------------

    private fun buildDevice(): String = runCatching { Build.DEVICE.orEmpty() }.getOrDefault("")
    private fun buildModel(): String = runCatching { Build.MODEL.orEmpty() }.getOrDefault("")
    private fun buildSocModel(): String = runCatching { Build.SOC_MODEL.orEmpty() }.getOrDefault("")

    /**
     * Chopin 检测证据：Build.DEVICE/MODEL/SOC_MODEL（无 root 也可得）+ getprop + /proc/device-tree。
     * 只有 device=chopin、model=M2104K10AC、device-tree compatible 含 mediatek,MT6893 同时满足才算严格匹配；
     * 仅 MT6893、仅 Build 字段或仅 compat 都不会自动启用保守档。
     */
    fun detectChopin(kernelRelease: String, root: Boolean): ChopinDetection {
        val propDevice = if (root) firstLine(runShell("getprop ro.product.device 2>/dev/null").output) else ""
        val propModel = if (root) firstLine(runShell("getprop ro.product.model 2>/dev/null").output) else ""
        val device = propDevice.ifBlank { buildDevice() }
        val model = propModel.ifBlank { buildModel() }
        val socModel = buildSocModel()
        val compatible = if (root) {
            sanitize(firstLine(runShell("cat /proc/device-tree/compatible 2>/dev/null | tr '\\000' ','").output))
        } else {
            ""
        }
        val deviceTreeModel = if (root) {
            sanitize(firstLine(runShell("cat /proc/device-tree/model 2>/dev/null | tr '\\000' ' '").output))
        } else {
            ""
        }
        val evidence = buildList {
            add("ro.product.device=$device")
            add("ro.product.model=$model")
            add("Build.SOC_MODEL=$socModel")
            if (compatible.isNotBlank()) add("device-tree compatible=$compatible")
            if (deviceTreeModel.isNotBlank()) add("device-tree model=$deviceTreeModel")
            add("kernel=$kernelRelease")
        }
        val detected = device == "chopin" && model == "M2104K10AC"
        val strictMatch = detected && compatible.contains("mediatek,MT6893")
        val summary = when {
            strictMatch -> "Chopin 严格匹配（device+model+compatible）"
            detected -> "Chopin 部分匹配（设备树证据不足，自动保守档不应用）"
            socModel.contains("MT6893", ignoreCase = true) || compatible.contains("MT6893", ignoreCase = true) ->
                "仅检测到 MT6893 证据，未确认为 Chopin，不自动启用保守档"
            else -> "未识别为 Chopin"
        }
        return ChopinDetection(
            device = device,
            model = model,
            socModel = socModel,
            compatible = compatible,
            deviceTreeModel = deviceTreeModel,
            kernelRelease = kernelRelease,
            detected = detected,
            strictMatch = strictMatch,
            evidence = evidence,
            summary = summary,
            source = "Build/ro.product.* + /proc/device-tree/compatible|model（只读）；无 root 时缺设备树字段",
        )
    }

    // ---------------------------------------------------------------------
    // 检测器安装 / 运行 / 前台
    // ---------------------------------------------------------------------

    private data class ProcRow(val pid: Int, val uid: Int, val name: String, val args: String)

    private data class ProcessScan(val rows: List<ProcRow>?, val note: String)

    private fun readProcesses(): ProcessScan {
        val outcome = runShell("ps -A -o PID,UID,NAME,ARGS 2>/dev/null")
        if (!outcome.ok) return ProcessScan(null, "进程列表读取失败：${clip(outcome.output)}")
        val lines = outcome.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ProcessScan(null, "ps 输出为空")
        val hasHeader = lines.first().contains("PID") && lines.first().contains("UID")
        val body = if (hasHeader) lines.drop(1) else lines
        val parsed = ArrayList<ProcRow>()
        body.forEach { line ->
            val parts = line.split(Regex("\\s+"), limit = 4)
            if (parts.size < 3) return@forEach
            val pid = parts[0].toIntOrNull() ?: return@forEach
            val uid = parts[1].toIntOrNull() ?: return@forEach
            parsed.add(ProcRow(pid, uid, parts[2], parts.getOrElse(3) { "" }))
        }
        if (parsed.isEmpty()) return ProcessScan(null, "ps 输出无法解析为 PID/UID/NAME/ARGS")
        return ProcessScan(parsed, "")
    }

    private fun processMatchesPackage(row: ProcRow, packageName: String): Boolean {
        val exactOrSub = { token: String -> token == packageName || token.startsWith("$packageName:") }
        if (exactOrSub(row.name)) return true
        if (row.name.lowercase() in SHELL_LIKE_PROCESS_NAMES) return false
        return row.args.split(Regex("\\s+")).any { exactOrSub(it) }
    }

    private fun readForegroundPackage(): String? {
        val activityOutcome = runShell("dumpsys activity activities 2>/dev/null")
        TOP_ACTIVITY_PATTERNS.forEach { pattern ->
            pattern.find(activityOutcome.output)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val windowOutcome = runShell("dumpsys window 2>/dev/null")
        TOP_WINDOW_PATTERNS.forEach { pattern ->
            pattern.find(windowOutcome.output)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun collectDetectors(root: Boolean, detectors: List<DetectorEntry>): List<DetectorStatus> {
        val now = System.currentTimeMillis()
        val ps: ProcessScan? = if (root) readProcesses() else null
        val foregroundPackage: String? = if (root) readForegroundPackage() else null
        return detectors.map { entry ->
            val pkg = entry.packageName
            val resolution = store.resolvePackage(pkg)
            val matched = ps?.rows?.filter { processMatchesPackage(it, pkg) }.orEmpty()
            val running: Boolean? = when {
                !root -> null
                ps?.rows == null -> null
                else -> matched.isNotEmpty()
            }
            val foreground: Boolean? = if (!root || foregroundPackage == null) null else foregroundPackage == pkg
            val notes = ArrayList<String>()
            if (resolution.uid == null) {
                notes.add("安装解析失败：${resolution.reason.ifBlank { "未安装或当前用户不可见" }}")
            }
            if (!root) {
                notes.add("无 root：无法读取进程/前台，运行状态未知；只表示安装状态")
            } else {
                if (ps?.rows == null) notes.add(ps?.note?.takeIf { it.isNotBlank() } ?: "进程列表不可用")
                if (foregroundPackage == null) notes.add("前台包名读取失败（dumpsys 无匹配）")
            }
            DetectorStatus(
                packageName = pkg,
                label = entry.label.ifBlank { pkg },
                builtIn = entry.builtIn,
                installed = resolution.uid != null,
                uid = resolution.uid ?: matched.firstOrNull()?.uid,
                resolutionSource = resolution.source,
                resolutionReason = resolution.reason,
                running = running,
                foreground = foreground,
                pids = matched.map { it.pid }.distinct().sorted(),
                foregroundPackage = foregroundPackage,
                note = notes.joinToString("；"),
                observedAt = now,
            )
        }
    }

    /** 轻量监测：只读检测器安装/运行/前台（不探测 feature check / 文件系统）。 */
    suspend fun probeDetectors(detectors: List<DetectorEntry>): List<DetectorStatus> =
        withContext(Dispatchers.IO) {
            val root = rootAvailableInternal()
            collectDetectors(root, detectors)
        }

    // ---------------------------------------------------------------------
    // kernel / ksud / feature check（只读）
    // ---------------------------------------------------------------------

    private suspend fun collectKernel(root: Boolean, release: String): KernelProbe {
        val ksudVersion = if (root) {
            val outcome = runShell("${quote(getKsuDaemonPath())} --version 2>&1")
            val text = outcome.output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(2)
                .joinToString(" | ")
            if (outcome.ok && text.isNotBlank()) clip(text, 160)
            else "未读取（${clip(outcome.output.ifBlank { "命令失败/无输出" })}）"
        } else {
            "未检测（无 root）"
        }
        // 管理器不再探测/展示 feature 17–38 与 ksud nyx 接口；这里只读 ksud 版本。
        return KernelProbe(
            rootAvailable = root,
            kernelRelease = release,
            ksudVersion = ksudVersion,
            note = "只读读取 ksud 版本；不请求/不声称任何未接入的内核扩展。",
        )
    }

    suspend fun probeKernel(): KernelProbe = withContext(Dispatchers.IO) {
        val root = rootAvailableInternal()
        val release = kernelRelease(root)
        collectKernel(root, release)
    }

    // ---------------------------------------------------------------------
    // 运行时概览
    // ---------------------------------------------------------------------

    suspend fun probeRuntime(detectors: List<DetectorEntry> = defaultDetectors()): NyxRuntimeInfo =
        withContext(Dispatchers.IO) {
            val root = rootAvailableInternal()
            val release = kernelRelease(root)
            val kernel = collectKernel(root, release)
            NyxRuntimeInfo(
                rootAvailable = root,
                managerAuthorized = runCatching { Natives.isManager }.getOrDefault(false),
                managerVersion = runCatching { Natives.version }.getOrDefault(-1),
                kernelRelease = release,
                ksudVersion = kernel.ksudVersion,
                ksudNyxProbe = kernel.ksudNyxProbe,
                nyxInterfaceDetected = kernel.nyxInterfaceDetected,
                signing = runCatching { privacyRepository.signingInfo() }.getOrNull(),
                chopin = detectChopin(release, root),
                detectors = collectDetectors(root, detectors),
                kernel = kernel,
                checkedAt = System.currentTimeMillis(),
            )
        }

    // ---------------------------------------------------------------------
    // 系统只读扫描（供自检）
    // ---------------------------------------------------------------------

    private data class SystemScan(
        val lines: List<SelfCheckScanLine>,
        val ksuSymbols: List<String>,
        val selinux: String,
        val avcDenied: Int?,
        val modules: List<String>,
        val mountinfoLines: Int?,
        val tracefs: String,
        val kernelMajor: Int?,
    )

    private fun collectSystemScan(root: Boolean, release: String, chopin: ChopinDetection): SystemScan {
        if (!root) {
            val unavailable = listOf(
                SelfCheckScanLine("内核版本", release.ifBlank { "未读取" }, "System os.version（无 root）"),
                SelfCheckScanLine("kallsyms 符号", "未扫描（无 root）", "/proc/kallsyms（只读）"),
                SelfCheckScanLine("已加载模块", "未扫描（无 root）", "/proc/modules（只读）"),
                SelfCheckScanLine("SELinux", "未扫描（无 root）", "getenforce（只读）"),
                SelfCheckScanLine("AVC denied 日志计数", "未扫描（无 root）", "dmesg（只读）"),
                SelfCheckScanLine("mountinfo", "未扫描（无 root）", "/proc/self/mountinfo（只读）"),
                SelfCheckScanLine("tracefs", "未扫描（无 root）", "/proc/mounts（只读）"),
                SelfCheckScanLine("设备树", "未扫描（无 root）", "/proc/device-tree（只读）"),
            )
            return SystemScan(unavailable, emptyList(), "未知", null, emptyList(), null, "未知（无 root）", kernelMajorOf(release))
        }

        val symbols = runShell(
            "grep -E 'kernelsu|ksu_|susfs|KernelSU' /proc/kallsyms 2>/dev/null | " +
                "awk '{print \$3}' | sort -u | head -20",
        ).output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.matches(Regex("[A-Za-z_][A-Za-z0-9_.]*")) }
            .distinct().toList()
        val modules = runShell("awk '{print \$1}' /proc/modules 2>/dev/null | head -12").output.lineSequence()
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
        val selinux = firstLine(runShell("getenforce 2>/dev/null").output)
        val avcRaw = runShell(
            "if dmesg >/dev/null 2>&1; then dmesg 2>/dev/null | grep -c 'avc: denied'; else echo UNAVAILABLE; fi",
        ).output
        val avcDenied = avcRaw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?.takeUnless { it == "UNAVAILABLE" }?.toIntOrNull()
        val mountinfoCount = firstLine(
            runShell("wc -l < /proc/self/mountinfo 2>/dev/null").output,
        ).toIntOrNull()
        val tracefs = firstLine(
            runShell("grep -m1 'tracefs' /proc/mounts 2>/dev/null").output,
        ).ifBlank {
            if (runShell("test -d /sys/kernel/tracing 2>/dev/null").ok) "tracefs 目录存在（/proc/mounts 未读到挂载）" else "未检测到"
        }
        val major = kernelMajorOf(release)
        val lines = buildList {
            add(SelfCheckScanLine("内核版本", release.ifBlank { "未读取" }, "uname -r（只读）"))
            add(
                SelfCheckScanLine(
                    "KSU/SUSFS 符号（kallsyms）",
                    if (symbols.isEmpty()) "未读到匹配符号名（不表示已隐藏）" else symbols.joinToString(", "),
                    "/proc/kallsyms（只读，最多 20 个）",
                ),
            )
            add(
                SelfCheckScanLine(
                    "已加载模块（/proc/modules）",
                    if (modules.isEmpty()) "未读到模块名" else modules.joinToString(", "),
                    "/proc/modules（只读，最多 12 个）",
                ),
            )
            add(SelfCheckScanLine("SELinux", selinux.ifBlank { "未读取" }, "getenforce（只读）"))
            add(
                SelfCheckScanLine(
                    "AVC denied 日志计数",
                    if (avcDenied == null) "不可用" else "$avcDenied（自开机累计，未必完整，不等于 NYX 效果）",
                    "dmesg | grep -c avc: denied（只读）",
                ),
            )
            add(
                SelfCheckScanLine(
                    "mountinfo 行数",
                    mountinfoCount?.let { "$it 行（仅计数，不展示挂载明细）" } ?: "未读取",
                    "/proc/self/mountinfo（只读）",
                ),
            )
            add(SelfCheckScanLine("tracefs", tracefs, "/proc/mounts；/sys/kernel/tracing（只读）"))
            add(
                SelfCheckScanLine(
                    "设备树",
                    "compatible=${chopin.compatible.ifBlank { "未读到" }}；model=${chopin.deviceTreeModel.ifBlank { "未读到" }}",
                    "/proc/device-tree/compatible|model（只读）",
                ),
            )
        }
        return SystemScan(lines, symbols, selinux, avcDenied, modules, mountinfoCount, tracefs, major)
    }

    private fun kernelMajorOf(release: String): Int? =
        Regex("""(?:^|[^\d])(\d+)\.\d+""").find(release)?.groupValues?.getOrNull(1)?.toIntOrNull()

    // ---------------------------------------------------------------------
    // 只读真实环境与暴露面扫描
    // ---------------------------------------------------------------------

    suspend fun runSelfCheck(
        config: NyxControlConfig,
        policyState: NyxPolicyState,
        publishedBindingErrors: List<String>? = null,
        draftBindingErrors: List<String>? = null,
        runtime: NyxRuntimeInfo? = null,
    ): SelfCheckResult = withContext(Dispatchers.IO) {
        val rt = runtime ?: probeRuntime(config.detectors)
        val root = rt.rootAvailable
        val publishedErrors = publishedBindingErrors ?: store.validatePolicyBindings(policyState.published)
        val draftErrors = draftBindingErrors ?: store.validatePolicyBindings(policyState.draft)
        val scanData = collectSystemScan(root, rt.kernelRelease, rt.chopin)
        val findings = ArrayList<SelfCheckFinding>()

        fun add(id: String, severity: SelfCheckSeverity, title: String, detail: String) {
            findings.add(SelfCheckFinding(id, severity, title, detail))
        }

        if (!root) {
            add(
                id = "no_root",
                severity = SelfCheckSeverity.WARN,
                title = "无 root：内核/检测器运行状态扫描不完整",
                detail = "运行/前台状态显示未知（不会显示为未运行）；ksud 版本、SELinux、模块、mountinfo、kallsyms 未读取；本地策略动作当前不可用。",
            )
        }
        if (!rt.managerAuthorized) {
            add(
                id = "manager_not_authorized",
                severity = SelfCheckSeverity.WARN,
                title = "当前管理器未被内核授权（Natives.isManager=false）",
                detail = "管理器无法执行 revoke_su/umount_modules 本地动作；安装/启动入口/签名等本地功能仍可用。",
            )
        }

        val triggerDetectors = config.localTriggerDetectors
        val localFlagMatches = config.localPolicyActionsEnabled == triggerDetectors.isNotEmpty()
        if (!localFlagMatches) {
            add(
                id = "local_flag_mismatch",
                severity = SelfCheckSeverity.WARN,
                title = "配置异常：本地动作开关与检测器模式不一致",
                detail = "localPolicyActionsEnabled=${config.localPolicyActionsEnabled}，触发模式检测器数=${triggerDetectors.size}。管理器会以检测器模式派生开关；请重新保存配置。",
            )
        }
        if (triggerDetectors.isNotEmpty()) {
            val missing = triggerDetectors.mapNotNull { detector ->
                val target = policyState.published.targets.firstOrNull {
                    it.packageName == detector.packageName && it.list == PolicyList.BLACK
                }
                val problem = when {
                    target == null -> "已发布策略中没有同包名 BLACK 目标"
                    target.template.isNullOrBlank() ||
                        policyState.published.templates.none { it.id == target.template } ->
                        "BLACK 目标引用的模板不存在"

                    else -> {
                        val resolution = store.resolvePackage(detector.packageName)
                        when {
                            resolution.uid == null ->
                                "当前 UID 解析失败：${resolution.reason.ifBlank { "未安装/当前用户不可见" }}"

                            resolution.uid !in target.uids ->
                                "已发布 UID ${target.uids.joinToString()} 与当前 UID ${resolution.uid} 不匹配"

                            else -> null
                        }
                    }
                }
                problem?.let { "${detector.packageName}：$it" }
            }
            if (missing.isNotEmpty()) {
                add(
                    id = "trigger_missing_published_target",
                    severity = SelfCheckSeverity.HIGH,
                    title = "触发模式检测器缺少已发布的有效 BLACK 目标/UID",
                    detail = missing.joinToString("；") + "。触发模式不应在此状态下执行；请发布有效策略或把检测器切回仅观察。",
                )
            }
            add(
                id = "local_policy_actions_enabled",
                severity = SelfCheckSeverity.INFO,
                title = "已启用 ${triggerDetectors.size} 个触发本地策略的检测器",
                detail = triggerDetectors.joinToString("、") { it.label.ifBlank { it.packageName } } +
                    "。动作仅限 revoke_su（只影响未来授权）、umount_modules（只改模块挂载视图，不隐藏已加载模块）、audit_only；" +
                    "仅前台监测服务存活时触发，失败/拒绝会如实写入私有审计。",
            )
        }
        if (config.detectors.isEmpty()) {
            add(
                id = "no_detectors",
                severity = SelfCheckSeverity.INFO,
                title = "检测器列表为空",
                detail = "当前不会监测或触发任何检测器；前台监测服务不会运行。",
            )
        }
        if (publishedErrors.isNotEmpty()) {
            add(
                id = "policy_published_binding",
                severity = SelfCheckSeverity.HIGH,
                title = "已发布策略的包↔UID 绑定失效/未解析",
                detail = publishedErrors.joinToString("；") + "。发布/恢复/本地执行都会拒绝；请重新解析并发布。",
            )
        }
        if (draftErrors.isNotEmpty()) {
            add(
                id = "policy_draft_binding",
                severity = SelfCheckSeverity.WARN,
                title = "草稿策略的目标尚未绑定当前 UID",
                detail = draftErrors.joinToString("；") + "。草稿可编辑，但发布会被拒绝，直到重新解析并绑定。",
            )
        }
        val triggered = rt.detectors.filter { it.triggered }
        if (triggered.isNotEmpty()) {
            val described = triggered.joinToString("；") { detector ->
                val mode = config.detectors.firstOrNull { it.packageName == detector.packageName }?.mode
                val modeText = when (mode) {
                    DetectorMode.LOCAL_POLICY -> "触发本地策略"
                    DetectorMode.OBSERVE -> "仅观察"
                    null -> "已不在检测器列表"
                }
                "${detector.label}：${detector.triggerReason}（$modeText）"
            }
            add(
                id = "detector_triggered",
                severity = SelfCheckSeverity.INFO,
                title = "检测器命中（只读快照）",
                detail = "$described。自检本身不执行动作；触发模式命中时由前台监测服务按已发布策略及 UID 绑定执行本地动作，并写入审计。",
            )
        }

        val signing = rt.signing
        if (signing == null) {
            add(
                id = "signing_unavailable",
                severity = SelfCheckSeverity.WARN,
                title = "未读取到管理器 APK 签名证书",
                detail = "PackageManager 未返回签名信息；本次自检不显示签名指纹，也不假设签名有效。",
            )
        }
        val launcher = runCatching { launcherManager.readState() }.getOrNull()
        if (launcher == null) {
            add(
                id = "launcher_read_failed",
                severity = SelfCheckSeverity.WARN,
                title = "无法回读启动入口别名",
                detail = "PackageManager 读取失败；启动入口真实状态未知，不以本地配置代替。",
            )
        } else {
            when {
                launcher.actualMode == null -> add(
                    id = "launcher_state_ambiguous",
                    severity = SelfCheckSeverity.WARN,
                    title = "启动入口回读异常",
                    detail = launcher.note.ifBlank { "无法确定唯一启动别名" } + "；可在本页恢复默认入口。",
                )

                launcher.actualMode != config.launcherMode -> add(
                    id = "launcher_mode_mismatch",
                    severity = SelfCheckSeverity.WARN,
                    title = "启动入口回读与本地记录不一致",
                    detail = "配置记录=${NyxLauncherManager.displayNameFor(config.launcherMode)}，" +
                        "包管理器回读=${NyxLauncherManager.displayNameFor(launcher.actualMode)}；以回读为准，可点击“恢复默认入口”。",
                )

                launcher.actualMode == LauncherMode.HIDDEN -> add(
                    id = "launcher_hidden",
                    severity = SelfCheckSeverity.INFO,
                    title = "当前所有桌面启动别名均已隐藏",
                    detail = "应用仍在设置/最近任务中；可用本页“恢复默认入口”、拨号 ${NYX_RECOVERY_DIAL_CODE}（部分 MIUI 拨号器不发送 secret code）或 ${NyxLauncherManager.RECOVERY_ADB} 恢复。",
                )
            }
        }
        if (scanData.selinux.equals("Permissive", ignoreCase = true)) {
            add(
                id = "selinux_permissive",
                severity = SelfCheckSeverity.WARN,
                title = "SELinux 当前为 Permissive",
                detail = "来自 getenforce 的只读结果；不是任何隐藏能力的效果，且偏离 Enforcing 基线。",
            )
        }
        if (scanData.ksuSymbols.isNotEmpty()) {
            add(
                id = "kallsyms_visible",
                severity = SelfCheckSeverity.WARN,
                title = "kallsyms 可读到 KSU/SUSFS 相关符号名（${scanData.ksuSymbols.size} 个）",
                detail = "只读扫描到的当前内核可读状态；管理器没有执行任何符号隐藏。",
            )
        }
        if (scanData.avcDenied != null && scanData.avcDenied > 0) {
            add(
                id = "avc_denied_present",
                severity = SelfCheckSeverity.INFO,
                title = "dmesg 中存在 AVC denied（${scanData.avcDenied} 条，自开机累计）",
                detail = "计数可能不完整；仅作只读提示，不能据此判断隐藏效果。",
            )
        }

        val ranAt = System.currentTimeMillis()
        val scanTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ranAt))
        val baseLines = buildList {
            add(SelfCheckScanLine("自检时间", scanTime, "管理器本地时钟"))
            add(SelfCheckScanLine("Root 权限", if (root) "可用（只读命令）" else "不可用", "id（只读）"))
            add(SelfCheckScanLine("管理器授权", if (rt.managerAuthorized) "isManager=true" else "isManager=false", "Natives.isManager（只读）"))
            add(SelfCheckScanLine("ksud 版本", rt.ksudVersion.ifBlank { "未读取" }, "${getKsuDaemonPath()} --version（只读）"))
            if (signing != null) {
                add(SelfCheckScanLine("管理器 APK 签名", "${signing.size} 字节 / ${signing.sha256.take(16)}…", "PackageManager GET_SIGNING_CERTIFICATES（只读）"))
            } else {
                add(SelfCheckScanLine("管理器 APK 签名", "未读取", "PackageManager GET_SIGNING_CERTIFICATES（只读）"))
            }
            add(
                SelfCheckScanLine(
                    "启动入口回读",
                    launcher?.actualMode?.let { NyxLauncherManager.displayNameFor(it) } ?: "不一致/未知",
                    "PackageManager getComponentEnabledSetting（只读回读）",
                ),
            )
            add(
                SelfCheckScanLine(
                    "启动入口配置",
                    NyxLauncherManager.displayNameFor(config.launcherMode),
                    "管理器本地配置（非回读）",
                ),
            )
            NyxLauncherManager.ALL_ALIASES.forEach { alias ->
                val value = when {
                    launcher == null -> "回读失败"
                    alias in launcher.enabledAliases -> "启用"
                    else -> "禁用"
                }
                add(SelfCheckScanLine("启动别名 $alias", value, "PackageManager 回读"))
            }
            rt.detectors.forEach { detector ->
                val mode = config.detectors.firstOrNull { it.packageName == detector.packageName }?.mode?.displayName
                    ?: "已不在检测器列表"
                val runtimeState = when {
                    detector.running == null && detector.foreground == null -> "运行/前台未知"
                    detector.triggered -> detector.triggerReason
                    else -> "未命中"
                }
                add(
                    SelfCheckScanLine(
                        "检测器 ${detector.label.ifBlank { detector.packageName }}",
                        "模式=$mode；${if (detector.installed) "已安装" else "未安装/未解析"}；UID=${detector.uid ?: "未解析"}；$runtimeState",
                        detector.resolutionSource.ifBlank { "只读探测" },
                    ),
                )
            }
        }
        val allScan = baseLines + scanData.lines
        val summary = buildString {
            val high = findings.count { it.severity == SelfCheckSeverity.HIGH }
            val warn = findings.count { it.severity == SelfCheckSeverity.WARN }
            val info = findings.count { it.severity == SelfCheckSeverity.INFO }
            append("只读自检完成：${findings.size} 项发现（HIGH $high / WARN $warn / INFO $info）。")
            append("结论仅来自本次实际扫描；未扫描/不可用项不会显示为通过。")
            if (!root) append(" 无 root，内核/检测器运行状态读取不完整。")
        }
        SelfCheckResult(
            rootAvailable = root,
            ranAt = ranAt,
            findings = findings,
            summary = summary,
            scan = allScan,
            detectors = rt.detectors,
        )
    }
}
