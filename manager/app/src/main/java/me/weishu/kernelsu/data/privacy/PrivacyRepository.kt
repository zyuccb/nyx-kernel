package me.weishu.kernelsu.data.privacy

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.topjohnwu.superuser.Shell
import me.weishu.kernelsu.ui.util.getKsuDaemonPath
import me.weishu.kernelsu.ui.util.getRootShell
import java.io.File
import java.security.MessageDigest

data class SusfsInfo(
    val available: Boolean,
    val status: String,
    val version: String,
    val features: String,
    val reason: String,
)

data class SigningInfo(
    val size: Int,
    val sha256: String,
) {
    fun describe(): String = "签名证书大小: $size 字节\n证书 SHA-256: $sha256"
}

data class CmdOutcome(
    val ok: Boolean,
    val output: String,
)

/**
 * Real, read-back state for the KSU trace surface. App-process checks (su paths and
 * /proc/kallsyms) are separated from root-only feature/symbol reads so the UI can
 * state exactly what an application can see and what only root can see.
 */
data class KsuTraceState(
    val suPathVisible: Boolean? = null,
    val visibleSuPaths: List<String> = emptyList(),
    val suCompatEnabled: Boolean? = null,
    val suCompatPersisted: Boolean? = null,
    val adbRootEnabled: Boolean? = null,
    val sulogEnabled: Boolean? = null,
    val rootSymbolCount: Int? = null,
    val appKallsymsReadable: Boolean? = null,
    val appSymbolCount: Int? = null,
    val appKallsymsError: String = "",
    val managerPackages: List<String> = emptyList(),
    val scanError: String = "",
    val scannedAt: Long = 0L,
)

/**
 * Hiddenness detection and the only real hide action on the detection page.
 * All reads are live; the only mutating method is [setSuCompat].
 */
class PrivacyRepository(context: Context) {
    private val appContext = context.applicationContext

    // ---- generic root / ksud helpers ----

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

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

    private fun ksud(args: String): CmdOutcome = runShell("${quote(getKsuDaemonPath())} $args")

    // ---- signing info (used by NYX self-check), not a hide action ----

    /** Reads the APK signing certificate (size + SHA-256) without touching root. */
    fun signingInfo(): SigningInfo? = runCatching {
        val pm = appContext.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(cert)
            .joinToString("") { b -> "%02x".format(b) }
        SigningInfo(cert.size, hash)
    }.getOrNull()

    // ---- SUSFS capability summary (read-only) ----

    suspend fun probeSusfs(): SusfsInfo = withContext(Dispatchers.IO) {
        val status = ksud("susfs status")
        val version = ksud("susfs version")
        val features = ksud("susfs features")
        val statusTrue = status.output.lineSequence().any { it.trim().equals("true", ignoreCase = true) }
        val ver = parseVersion(version.output)
        val hasSusPath = features.output.contains("CONFIG_KSU_SUSFS_SUS_PATH")
        val versionOk = ver != null && versionAtLeast(ver, 2, 4, 0)
        val available = status.ok && statusTrue && hasSusPath && versionOk
        val reason = when {
            !status.ok -> "susfs status 不可用: ${status.output.ifEmpty { "无输出" }}"
            !statusTrue -> "SUSFS 未启用（status=${status.output.ifEmpty { "空" }}）"
            !versionOk -> "SUSFS 版本低于 v2.4.0 或无法解析（${version.output.ifEmpty { "无输出" }}）；当前内核不支持按 UID 过滤 sus_path"
            !hasSusPath -> "当前内核未暴露 CONFIG_KSU_SUSFS_SUS_PATH"
            else -> ""
        }
        SusfsInfo(
            available = available,
            status = status.output,
            version = version.output,
            features = features.output,
            reason = reason,
        )
    }

    private fun versionAtLeast(version: Triple<Int, Int, Int>, major: Int, minor: Int, patch: Int): Boolean {
        return version.first > major ||
            (version.first == major && (version.second > minor || (version.second == minor && version.third >= patch)))
    }

    private fun parseVersion(text: String): Triple<Int, Int, Int>? {
        val match = Regex("""(?i)v?(\d+)\.(\d+)\.(\d+)""").find(text) ?: return null
        return Triple(
            match.groupValues[1].toIntOrNull() ?: return null,
            match.groupValues[2].toIntOrNull() ?: return null,
            match.groupValues[3].toIntOrNull() ?: return null,
        )
    }

    // ---- KSU trace audit / real su_compat switch ----

    private fun readVisibleSuPaths(): List<String> = SU_PATHS.filter { path ->
        val file = File(path)
        runCatching { file.exists() || file.canExecute() }.getOrDefault(false)
    }

    private fun rootFeatureValue(feature: String, persisted: Boolean, errors: MutableList<String>): Boolean? {
        val command = if (persisted) "feature get --config $feature" else "feature get $feature"
        val result = ksud(command)
        val value = parseFeatureValue(result.output)
        if (!result.ok || value == null) {
            errors.add("$command: ${result.output.ifBlank { if (result.ok) "无 Value 行" else "命令失败" }}")
        }
        return value
    }

    private fun parseFeatureValue(output: String): Boolean? {
        val line = output.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("Value:") } ?: return null
        return when (line.substringAfter("Value:").trim().toIntOrNull()) {
            0 -> false
            1 -> true
            else -> null
        }
    }

    private fun countKernelSymbols(text: String): Int =
        text.lineSequence().count { KSU_SYMBOL_REGEX.containsMatchIn(it) }

    /**
     * Opens a brand-new root shell through the bundled ksud (`debug su`) only —
     * exactly the primary channel createRootShell() uses — and checks its effective
     * UID. No `su`/`sh` fallback is allowed here, so this proves the manager's own
     * root channel does not depend on /system/bin/su.
     */
    private fun verifyNewRootShell(): Boolean = runCatching {
        var uid = ""
        Shell.Builder.create().build(getKsuDaemonPath(), "debug", "su").use { shell ->
            val out = ArrayList<String>()
            shell.newJob().add("id -u").to(out, null).exec()
            uid = out.firstOrNull()?.trim().orEmpty()
        }
        uid == "0"
    }.getOrDefault(false)

    /**
     * Reads what this app can actually see, plus root-only feature/symbol state.
     * Nothing is mutating here; the only mutating operation is [setSuCompat].
     */
    suspend fun scanKsuTraces(): KsuTraceState = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        val visibleSuPaths = runCatching { readVisibleSuPaths() }.getOrElse {
            errors.add("su 路径检查失败: ${it.message ?: it.javaClass.simpleName}")
            emptyList()
        }
        val suCompat = rootFeatureValue("su_compat", false, errors)
        val suCompatPersisted = rootFeatureValue("su_compat", true, errors)
        val adbRoot = rootFeatureValue("adb_root", false, errors)
        val sulog = rootFeatureValue("sulog", false, errors)

        val packagesOutcome = runShell("pm list packages 2>/dev/null")
        val managerPackages = if (packagesOutcome.ok) {
            val all = packagesOutcome.output.lineSequence()
                .map { it.trim().removePrefix("package:") }
                .filter { it.isNotEmpty() }
                .toList()
            (listOf(appContext.packageName) + all.filter(::isRootManagerPackage)).distinct()
                .sortedWith(compareBy<String> { it != appContext.packageName }.thenBy { it })
        } else {
            errors.add("pm list packages: ${packagesOutcome.output.ifBlank { "无输出" }}")
            listOf(appContext.packageName)
        }

        val rootSymbolOutcome = runShell("grep -icE 'kernelsu|ksu_|susfs' /proc/kallsyms 2>/dev/null")
        val rootSymbols = rootSymbolOutcome.output.lineSequence().mapNotNull { it.trim().toIntOrNull() }.firstOrNull()
        if (rootSymbols == null) {
            errors.add("root 符号统计: ${rootSymbolOutcome.output.ifBlank { if (rootSymbolOutcome.ok) "无计数输出" else "命令失败" }}")
        }

        var appReadable: Boolean? = null
        var appCount: Int? = null
        var appError = ""
        runCatching {
            val text = File("/proc/kallsyms").bufferedReader().use { it.readText() }
            appReadable = true
            appCount = countKernelSymbols(text)
        }.onFailure {
            appReadable = false
            appError = it.message ?: it.javaClass.simpleName
        }

        KsuTraceState(
            suPathVisible = "/system/bin/su" in visibleSuPaths,
            visibleSuPaths = visibleSuPaths,
            suCompatEnabled = suCompat,
            suCompatPersisted = suCompatPersisted,
            adbRootEnabled = adbRoot,
            sulogEnabled = sulog,
            rootSymbolCount = rootSymbols,
            appKallsymsReadable = appReadable,
            appSymbolCount = appCount,
            appKallsymsError = appError,
            managerPackages = managerPackages,
            scanError = errors.distinct().joinToString("；").take(800),
            scannedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Real kernel feature change: toggles KSU's su_compat, persists it with
     * `feature save`, then reads back runtime, saved config and this app's own
     * /system/bin/su visibility. Success requires all three to match the request.
     */
    suspend fun setSuCompat(enable: Boolean): CmdOutcome = withContext(Dispatchers.IO) {
        val target = if (enable) 1 else 0
        val set = ksud("feature set su_compat $target")
        if (!set.ok) {
            return@withContext CmdOutcome(
                false,
                "设置 su_compat=$target 失败：${set.output.ifBlank { "命令失败" }}",
            )
        }
        val save = ksud("feature save")
        val runtime = parseFeatureValue(ksud("feature get su_compat").output)
        val persisted = parseFeatureValue(ksud("feature get --config su_compat").output)
        val suPathVisible = runCatching {
            File("/system/bin/su").exists() || File("/system/bin/su").canExecute()
        }.getOrDefault(false)
        val runtimeOk = runtime == enable
        val persistedOk = persisted == enable
        val pathOk = if (enable) suPathVisible else !suPathVisible
        val otherSuPaths = runCatching { readVisibleSuPaths().filter { it != "/system/bin/su" } }
            .getOrDefault(emptyList())
        var rootChannelOk: Boolean? = null
        if (!enable) {
            rootChannelOk = verifyNewRootShell()
            if (rootChannelOk != true) {
                // The existing persistent shell is still alive, so it can undo the
                // feature change. Never leave the user without a verified manager
                // root channel as a side effect of hiding.
                val undoCmd = ksud("feature set su_compat 1")
                val undoRuntime = parseFeatureValue(ksud("feature get su_compat").output)
                val undoPersistedBeforeSave = parseFeatureValue(ksud("feature get --config su_compat").output)
                val undoSave = ksud("feature save")
                val undoPersisted = parseFeatureValue(ksud("feature get --config su_compat").output)
                val undoVisible = runCatching {
                    File("/system/bin/su").exists() || File("/system/bin/su").canExecute()
                }.getOrDefault(false)
                val undoOk = undoCmd.ok && undoSave.ok && undoRuntime == true && undoPersisted == true && undoVisible
                val message = buildString {
                    append("关闭 su_compat 后，随包 ksud 的新 root shell 未能回读到 uid=0。")
                    append("为避免管理器失去恢复能力，已自动恢复 su_compat：运行时=")
                    append(featureValueLabel(undoRuntime)).append("，保存配置=")
                    append(featureValueLabel(undoPersisted)).append("（关闭前保存配置=")
                    append(featureValueLabel(undoPersistedBeforeSave)).append("），")
                    append("/system/bin/su=").append(if (undoVisible) "可见" else "不可见").append("。")
                    append(" feature set ${if (undoCmd.ok) "成功" else "失败"}，feature save ${if (undoSave.ok) "成功" else "失败"}。")
                    if (!undoOk) append(" 自动恢复未完全成功，请立即检查 KSU 管理器与 root 授权状态。")
                    append(" 本次未隐藏。")
                }
                return@withContext CmdOutcome(false, message)
            }
        }
        val ok = save.ok && runtimeOk && persistedOk && pathOk && (enable || rootChannelOk == true)
        val text = buildString {
            append("su_compat 运行时=").append(featureValueLabel(runtime))
            append("，保存配置=").append(featureValueLabel(persisted))
            append("；应用进程 stat /system/bin/su=").append(if (suPathVisible) "可见" else "不可见").append("。")
            if (save.ok) {
                append("feature 配置已保存。")
            } else {
                append("feature save 失败：${save.output.ifBlank { "命令失败" }}；重启后可能恢复为旧值。")
            }
            if (!runtimeOk) append(" 运行时回读与请求不一致（请求 $target，实际 ${featureValueLabel(runtime)}）。")
            if (!persistedOk) append(" 配置回读与请求不一致（请求 $target，实际 ${featureValueLabel(persisted)}）。")
            if (!enable && !pathOk) {
                append(" su_compat 已关闭，但 /system/bin/su 仍可见（可能是真实文件或其他组件提供），本管理器无法移除它。")
            }
            if (enable && !pathOk) append(" su_compat 已开启，但 /system/bin/su 仍不可见；请检查 KSU 特性或设备状态。")
            if (otherSuPaths.isNotEmpty()) {
                append(" 另有可见 su 路径：").append(otherSuPaths.joinToString("、")).append("（非 KSU 的 /system/bin/su，本操作不处理）。")
            }
            if (!enable && ok) append(" 已新建随包 ksud root shell 并回读 uid=0；管理器 root 通道不依赖 /system/bin/su。")
        }
        CmdOutcome(ok, text)
    }

    private fun featureValueLabel(value: Boolean?): String = when (value) {
        true -> "开启(1)"
        false -> "关闭(0)"
        null -> "未知"
    }

    private fun isRootManagerPackage(pkg: String): Boolean =
        pkg in KNOWN_ROOT_MANAGER_PACKAGES || ROOT_MANAGER_PATTERN.containsMatchIn(pkg)

    companion object {
        private val KSU_SYMBOL_REGEX = Regex("(?i)kernelsu|ksu_|susfs")
        private val ROOT_MANAGER_PATTERN = Regex("(?i)(^|\\.)(kernelsu|sukisu|resukisu|apatch|magisk)(\\.|$)")
        private val KNOWN_ROOT_MANAGER_PACKAGES = setOf(
            "me.weishu.kernelsu",
            "com.rifsxd.ksunext",
            "com.sukisu.nova",
            "com.sukisu.ultra",
            "com.resukisu.resukisu",
            "me.bmax.apatch",
            "com.topjohnwu.magisk",
        )
        private val SU_PATHS = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su")
    }
}
