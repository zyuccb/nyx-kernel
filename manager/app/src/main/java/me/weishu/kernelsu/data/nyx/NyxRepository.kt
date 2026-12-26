package me.weishu.kernelsu.data.nyx

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.data.privacy.CmdOutcome
import me.weishu.kernelsu.data.privacy.PrivacyRepository
import me.weishu.kernelsu.ui.util.getFeatureStatus
import me.weishu.kernelsu.ui.util.getKsuDaemonPath
import me.weishu.kernelsu.ui.util.getRootShell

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
        val ksudPath = quote(getKsuDaemonPath())
        val ksudVersion = if (root) {
            val outcome = runShell("$ksudPath --version 2>&1")
            val text = outcome.output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(2)
                .joinToString(" | ")
            if (outcome.ok && text.isNotBlank()) clip(text, 160)
            else "未读取（${clip(outcome.output.ifBlank { "命令失败/无输出" })}）"
        } else {
            "未检测（无 root）"
        }
        val nyxOutcome = if (root) runShell("$ksudPath nyx status --json 2>&1") else null
        val nyxDetected = nyxOutcome != null && nyxOutcome.ok &&
            nyxOutcome.output.contains("\"nyx_abi\"")
        val nyxProbe = when {
            !root -> "未检测（无 root）"
            nyxDetected -> "检测到 ksud nyx status 接口（含 nyx_abi）；管理器 v1 尚未适配，仍不会执行内核动作"
            else -> "未检测到 ksud nyx 接口（当前 ksud/内核未提供，待内核/待 ksud）；管理器不会请求未实现命令"
        }
        val featureNames = NyxKernelContract.featureNames
        val features = featureNames.keys.sorted().map { id ->
            val name = featureNames.getValue(id)
            val status = if (root) {
                runCatching { getFeatureStatus(name) }.getOrDefault("unsupported")
            } else {
                "未检测（无 root）"
            }
            val managerConnected = id in NyxKernelContract.managerConnectedFeatureIds
            val label = NyxKernelContract.featureLabels[id] ?: name
            val note = if (id in NyxKernelContract.pendingFeatureNames.keys) {
                "管理器未接入该新增能力；feature check 只读结果不代表管理器会执行/已生效"
            } else {
                "既有 Nova feature check 只读结果"
            }
            FeatureProbe(
                id = id,
                name = name,
                label = label,
                status = status,
                managerConnected = managerConnected,
                note = note,
            )
        }
        return KernelProbe(
            rootAvailable = root,
            kernelRelease = release,
            ksudVersion = ksudVersion,
            ksudNyxProbe = nyxProbe,
            nyxInterfaceDetected = nyxDetected,
            features = features,
            note = "17–36/38 为新增 feature 清单，管理器尚未接入执行（37 boot_safety 为 BLOCKED，未实现，不在此清单）；" +
                "feature check 仅只读状态，不代表内核/管理器已应用任何策略。",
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
    // 自检（只读 + 待内核/BLOCKED 说明）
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
        val kernelProbe = rt.kernel ?: probeKernel()
        val publishedErrors = publishedBindingErrors ?: store.validatePolicyBindings(policyState.published)
        val draftErrors = draftBindingErrors ?: store.validatePolicyBindings(policyState.draft)
        val scanData = collectSystemScan(root, rt.kernelRelease, rt.chopin)
        val findings = ArrayList<SelfCheckFinding>()

        fun add(
            id: String,
            severity: SelfCheckSeverity,
            title: String,
            detail: String,
            fix: SelfCheckFix? = null,
        ) {
            findings.add(SelfCheckFinding(id, severity, title, detail, fix))
        }

        // 1) 启动安全：永远 BLOCKED，不是“待内核”。
        add(
            id = "boot_safety_blocked",
            severity = SelfCheckSeverity.HIGH,
            title = "启动安全：BLOCKED（未实现/受阻）",
            detail = "无已证明安全的早期持久启动计数载体（pstore/ramoops 不是启动计数器，/data 覆盖不了早期 panic）；" +
                "本版不显示成功标记/失败次数/自动回退，仅提供手动 gate-off 请求与本地救援入口。这不是“待内核”。",
        )
        add(
            id = "string_scrub_compile_time",
            severity = SelfCheckSeverity.INFO,
            title = "string_scrub 是编译期只读能力",
            detail = "feature 27 若未在编译期内核开启，运行时关闭/开启不存在；运行时“关闭”不等于字符串从内核镜像消失。本版不提供运行时开关。",
        )
        if (!root) {
            add(
                id = "no_root",
                severity = SelfCheckSeverity.WARN,
                title = "无 root：内核/检测器运行状态探测不完整",
                detail = "运行/前台状态显示未知（不会显示为未运行）；ksud 能力/feature check/内核扫描不可用；本地策略动作会被拒绝。",
            )
        }
        if (!rt.managerAuthorized) {
            add(
                id = "manager_not_authorized",
                severity = SelfCheckSeverity.WARN,
                title = "当前管理器未被内核授权（isManager=false）",
                detail = "管理器无法执行 su/umount 本地策略动作，ksud 请求也可能被拒绝；这不是管理器本地可修复的状态。",
            )
        }
        val pendingEnabled = buildList {
            if (config.policyHotReloadEnabled) add("策略热加载")
            if (config.sysfsFilterEnabled) add("sysfs 视图过滤")
            if (config.auditKernelLoggingEnabled) add("内核私有审计日志")
            if (config.ptraceGuardEnabled) add("分级 ptrace")
            if (config.mountinfoCacheEnabled) add("mountinfo 短缓存")
            if (config.printkFilterEnabled) add("printk 过滤")
            if (config.mode == NyxMode.MINIMAL) add("minimal 模式")
        }
        if (pendingEnabled.isNotEmpty()) {
            add(
                id = "pending_toggles_enabled",
                severity = SelfCheckSeverity.INFO,
                title = "已开启 ${pendingEnabled.size} 项待内核能力（仅本地保存）",
                detail = "${pendingEnabled.joinToString("、")} 对应的内核 feature 尚未实现/未接入，管理器不会执行，也不会显示已生效。",
            )
        }
        add(
            id = "pending_kernel_features",
            severity = SelfCheckSeverity.INFO,
            title = "新增内核能力 17–36/38 均未由管理器接入",
            detail = "feature check 只是只读结果；策略热加载、自动 clean、瞬时快照、sysfs 过滤、私有审计、ptrace 等在内核接入前全部为“待内核”，当前不生效。",
        )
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
        if (policyState.pendingKernelApply) {
            add(
                id = "policy_pending_kernel",
                severity = SelfCheckSeverity.INFO,
                title = "策略已本地发布 v${policyState.published.version}，内核应用待接入",
                detail = "管理器已记录发布，但没有伪造“内核已应用”；当前不会下发至内核。",
            )
        }
        val triggered = rt.detectors.filter { it.triggered }
        if (triggered.isNotEmpty()) {
            val triggerText = triggered.joinToString("；") { "${it.label}：${it.triggerReason}" }
            val autoOn = config.silentDegradeEnabled || config.transientSnapshotEnabled
            add(
                id = "detector_triggered",
                severity = if (autoOn) SelfCheckSeverity.WARN else SelfCheckSeverity.INFO,
                title = if (autoOn) "检测器命中：自动降级/快照已开启但内核待接入" else "检测器命中：自动降级当前未开启",
                detail = "$triggerText。自检只读展示，不执行动作；" +
                    if (autoOn) {
                        "内核 clean/快照待接入，管理器仅记录触发并执行已允许的本地策略动作（需另开本地动作与管理器授权）。"
                    } else {
                        "自动降级默认关闭；当前不会触发 clean/降级/快照。"
                    },
            )
        }
        if (config.silentDegradeEnabled) {
            add(
                id = "silent_degrade_enabled",
                severity = SelfCheckSeverity.INFO,
                title = "自动降级已显式开启（silentDegradeEnabled=true）",
                detail = "仅春秋/已配置检测器运行或前台时由管理器监测服务触发；clean TTL=${config.cleanTtlMs}ms，管理器不在/服务停止时不会触发，" +
                    "TTL 兜底由内核实现（待内核）；深度 ${config.cleanLevel.name.lowercase()}，范围 ${config.cleanScope.name.lowercase()}。",
            )
        }
        if (config.cleanLevel == CleanDepth.NOVA) {
            add(
                id = "clean_depth_nova",
                severity = SelfCheckSeverity.WARN,
                title = "clean 深度 nova 为实验性（待内核）",
                detail = "内核 v1 只接受 nyx；nova 仅保存为预设，不会显示生效。",
            )
        }
        if (config.cleanScope == CleanScope.GLOBAL) {
            add(
                id = "clean_scope_global",
                severity = SelfCheckSeverity.WARN,
                title = "clean 范围 global 为高风险",
                detail = "全局范围可能影响检测器之外的进程；当前仅保存，待内核且需显式确认。",
            )
        }
        if (config.mode == NyxMode.DEBUG) {
            add(
                id = "debug_mode",
                severity = SelfCheckSeverity.WARN,
                title = "debug 模式已开启",
                detail = "调试日志设计为仅写入私有审计，不写 printk/磁盘；排障后建议回到 normal。",
                fix = SelfCheckFix.DISABLE_DEBUG_MODE,
            )
        }
        if (config.dynamicHookUnloadEnabled) {
            add(
                id = "dynamic_hook_unload",
                severity = SelfCheckSeverity.HIGH,
                title = "动态钩子卸载为实验性最高风险（默认关）",
                detail = "内核 feature 25 尚未接入，当前不会执行；开启仅保存预设。启用前必须有救援/重刷路径并阅读风险说明，建议保持关闭。",
                fix = SelfCheckFix.DISABLE_DYNAMIC_HOOK_UNLOAD,
            )
        }
        if (config.transientSnapshotEnabled) {
            add(
                id = "transient_snapshot_enabled",
                severity = SelfCheckSeverity.WARN,
                title = "瞬时快照已开启（仅保存，待内核）",
                detail = "快照 TTL=${config.transientSnapshotTtlMs}ms；内核 feature 20 未接入，管理器不会伪造快照或快照结果。",
            )
        }
        if (config.localPolicyActionsEnabled) {
            add(
                id = "local_policy_actions_enabled",
                severity = SelfCheckSeverity.WARN,
                title = "本地策略动作已开启（仅 revoke_su / umount_modules / audit_only）",
                detail = "需要管理器已授权且包↔UID 绑定有效；revoke_su 只影响未来授权，umount_modules 只影响挂载视图（不隐藏已加载模块），" +
                    "其余模板动作仍待内核。执行结果会逐项写入私有审计；失败/拒绝不会被记成成功。",
            )
            val umount = kernelProbe.features.firstOrNull { it.id == 1 }
            if (umount != null && umount.status == "unsupported") {
                add(
                    id = "local_umount_unsupported",
                    severity = SelfCheckSeverity.WARN,
                    title = "kernel_umount feature check 为 unsupported",
                    detail = "本地 umount_modules 动作会被拒绝或不可靠生效；管理器不会把它记成成功。",
                )
            }
        }
        if (config.minimalExposureEnabled) {
            add(
                id = "minimal_exposure",
                severity = SelfCheckSeverity.INFO,
                title = "最小暴露仅作用于管理器自身 UI",
                detail = "它把管理器入口/标题改为中性文案，不是内核 clean/manager_stealth；内核隐藏能力（feature 35 等）仍待内核。",
            )
        }
        val auto = config.chopinAutoConservative
        if (auto) {
            val strict = rt.chopin.strictMatch
            add(
                id = "chopin_auto_conservative",
                severity = SelfCheckSeverity.INFO,
                title = if (strict) "Chopin 自动保守档已就绪（仅本地配置；内核待接入）" else "Chopin 自动保守档开启但未严格匹配，不会应用",
                detail = if (strict) {
                    "检测到 Chopin 严格证据；feature 31 待内核，当前不改变内核行为。" +
                        "保守位：hooks=${config.chopinConservativeHooks}，mountOrder=${config.chopinMountOrder}，traceSafe=${config.chopinTraceSafe}，" +
                        "logSafe=${config.chopinLogSafe}，callbackGuard=${config.chopinCallbackGuard}，degradeFast=${config.chopinDegradeFast}。"
                } else {
                    rt.chopin.strictReason + "。其他 MT6893 设备不会自动启用保守档。"
                },
            )
        }
        if (scanData.kernelMajor != null && scanData.kernelMajor < OLD_KERNEL_MAJOR_THRESHOLD) {
            add(
                id = "old_kernel",
                severity = SelfCheckSeverity.WARN,
                title = "旧内核（${rt.kernelRelease}，< $OLD_KERNEL_MAJOR_THRESHOLD.x）",
                detail = "动态钩子/kprobe 类能力（feature 25/28 等）风险更高且未接入；管理器不会尝试执行；请保持这些开关关闭。",
            )
        }
        if (scanData.selinux.equals("Permissive", ignoreCase = true)) {
            add(
                id = "selinux_permissive",
                severity = SelfCheckSeverity.WARN,
                title = "SELinux 当前为 Permissive",
                detail = "自检只读结果；不是 NYX 隐藏效果，且与安全基线相悖。",
            )
        }
        if (scanData.ksuSymbols.isNotEmpty()) {
            add(
                id = "kallsyms_visible",
                severity = SelfCheckSeverity.WARN,
                title = "kallsyms 可读到 KSU/SUSFS 相关符号名（${scanData.ksuSymbols.size} 个）",
                detail = "只读扫描结果，不代表 NYX 隐藏能力已存在；符号隐藏/kprobe/ftrace 隐藏等（feature 28/29）待内核，管理器不能宣称已隐藏。",
            )
        }
        if (scanData.avcDenied != null && scanData.avcDenied > 0) {
            add(
                id = "avc_denied_present",
                severity = SelfCheckSeverity.INFO,
                title = "dmesg 中存在 AVC denied（${scanData.avcDenied} 条，自开机累计）",
                detail = "计数可能不完整，且不能据此判断 NYX 隐藏效果；仅作只读提示。",
            )
        }
        if (config.gateOffRequestedAt != null) {
            add(
                id = "gate_off_requested",
                severity = SelfCheckSeverity.INFO,
                title = "已记录关闭全部新增增强的请求（待内核）",
                detail = "请求时间 ${config.gateOffRequestedAt}；feature 36 nyx_gate 尚未接入，内核未执行；" +
                    "管理器本地增强已关闭、自动触发已停，保留既有 Nova 能力。不会伪称已完成内核 gate-off。",
            )
        }
        if (config.auditKernelLoggingEnabled) {
            add(
                id = "audit_kernel_logging",
                severity = SelfCheckSeverity.INFO,
                title = "内核私有审计日志开关已保存（待内核）",
                detail = "设计为仅写私有审计、不写 printk/磁盘；当前 feature 22 未接入，不会写任何内核日志。",
            )
        }

        val summary = buildString {
            val high = findings.count { it.severity == SelfCheckSeverity.HIGH }
            val warn = findings.count { it.severity == SelfCheckSeverity.WARN }
            val info = findings.count { it.severity == SelfCheckSeverity.INFO }
            append("只读自检完成：${findings.size} 项发现（HIGH $high / WARN $warn / INFO $info）。")
            append("BLOCKED/待内核项不计为已生效。")
            if (!root) append(" 无 root，运行/前台与内核扫描不完整。")
        }
        val baseLines = buildList {
            add(SelfCheckScanLine("Root 权限", if (root) "可用（只读命令）" else "不可用", "id（只读）"))
            add(SelfCheckScanLine("管理器授权", if (rt.managerAuthorized) "isManager=true" else "isManager=false", "Natives.isManager（只读）"))
            add(SelfCheckScanLine("ksud 版本", rt.ksudVersion, "${getKsuDaemonPath()} --version（只读）"))
            add(SelfCheckScanLine("ksud nyx 接口", rt.ksudNyxProbe, "ksud nyx status --json（只读探测；不执行策略）"))
            rt.signing?.let { signing ->
                add(SelfCheckScanLine("管理器 APK 签名", "${signing.size} 字节 / ${signing.sha256.take(16)}…", "PackageManager GET_SIGNING_CERTIFICATES（只读）"))
            }
            add(SelfCheckScanLine("Chopin 判定", "${rt.chopin.summary}；${rt.chopin.strictReason}", "见 Chopin 证据"))
            rt.detectors.forEach { detector ->
                val state = when {
                    detector.running == null && detector.foreground == null -> "运行/前台未知"
                    detector.triggered -> detector.triggerReason
                    else -> "未命中"
                }
                add(SelfCheckScanLine("检测器 ${detector.label}", "${if (detector.installed) "已安装" else "未安装/未解析"}；$state", detector.resolutionSource.ifBlank { "只读探测" }))
            }
        }
        val allScan = baseLines + scanData.lines
        SelfCheckResult(
            rootAvailable = root,
            ranAt = System.currentTimeMillis(),
            findings = findings,
            summary = summary,
            scan = allScan,
            kernel = kernelProbe,
            chopin = rt.chopin,
            detectors = rt.detectors,
        )
    }
}
