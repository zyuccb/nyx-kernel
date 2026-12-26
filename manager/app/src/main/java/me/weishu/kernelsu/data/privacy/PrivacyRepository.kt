package me.weishu.kernelsu.data.privacy

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.ui.util.getKsuDaemonPath
import me.weishu.kernelsu.ui.util.getRootShell
import java.security.MessageDigest

data class AppOption(
    val packageName: String,
    val uid: Int,
    val label: String,
)

data class AppListResult(
    val apps: List<AppOption>,
    val note: String,
)

data class AuthorizedApp(
    val packageName: String,
    val uid: Int,
    val label: String,
)

data class AuthorizedListResult(
    val apps: List<AuthorizedApp>,
    val note: String,
)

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
 * All privileged privacy-center operations. Nothing in this class runs at app
 * startup: every mutating method is invoked only from an explicit user action.
 * Kernel/ksud capabilities are checked and reported honestly instead of being
 * emulated.
 */
class PrivacyRepository(context: Context) {
    private val appContext = context.applicationContext
    private val profileJson = Json { encodeDefaults = true }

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

    // ---- app inventory ----

    suspend fun listApps(): AppListResult = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val visible = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        val visibleLabels = visible.associate { ai ->
            ai.packageName to runCatching { pm.getApplicationLabel(ai).toString() }
                .getOrDefault(ai.packageName)
        }
        val fromShell = runCatching { parsePmList(runShell("pm list packages -U 2>/dev/null").output) }
            .getOrDefault(emptyList())
        val map = LinkedHashMap<String, AppOption>()
        if (fromShell.isNotEmpty()) {
            fromShell.forEach { (pkg, uid) ->
                val label = visibleLabels[pkg] ?: packageLabel(pm, pkg)
                map[pkg] = AppOption(pkg, uid, label)
            }
        } else {
            visible.forEach { ai ->
                map[ai.packageName] = AppOption(
                    ai.packageName,
                    ai.uid,
                    visibleLabels[ai.packageName] ?: ai.packageName,
                )
            }
        }
        // Always make the manager itself visible, even if package visibility hides it.
        map.putIfAbsent(
            appContext.packageName,
            AppOption(
                appContext.packageName,
                Process.myUid(),
                runCatching { appContext.applicationInfo.loadLabel(pm).toString() }
                    .getOrDefault(appContext.packageName),
            ),
        )
        val note = when {
            fromShell.isNotEmpty() -> ""
            else -> "无法通过 shell 读取完整包列表，仅显示当前可见应用；授权列表可能不完整。"
        }
        AppListResult(map.values.sortedBy { it.label.lowercase() }, note)
    }

    private fun packageLabel(pm: PackageManager, pkg: String): String = runCatching {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun parsePmList(output: String): List<Pair<String, Int>> {
        val result = ArrayList<Pair<String, Int>>()
        output.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (!line.startsWith("package:")) return@forEach
            val body = line.removePrefix("package:")
            val parts = body.split(Regex("\\s+"))
            val pkg = parts.firstOrNull { it.isNotEmpty() && !it.startsWith("uid:") } ?: return@forEach
            val uid = parts.firstOrNull { it.startsWith("uid:") }
                ?.removePrefix("uid:")?.toIntOrNull()
            if (uid != null) result.add(pkg to uid)
        }
        return result.distinctBy { it.first }
    }

    suspend fun loadAuthorizedApps(apps: List<AppOption>, listNote: String): AuthorizedListResult =
        withContext(Dispatchers.IO) {
            val authorized = ArrayList<AuthorizedApp>()
            apps.forEach { app ->
                if (app.uid < 10_000) return@forEach
                val allowed = runCatching {
                    Natives.getAppProfile(app.packageName, app.uid).allowSu
                }.getOrDefault(false)
                if (allowed) {
                    authorized.add(AuthorizedApp(app.packageName, app.uid, app.label))
                }
            }
            AuthorizedListResult(
                apps = authorized.sortedBy { it.label.lowercase() },
                note = listNote,
            )
        }

    suspend fun revokeRoot(app: AuthorizedApp): CmdOutcome = withContext(Dispatchers.IO) {
        runCatching {
            val profile = Natives.getAppProfile(app.packageName, app.uid)
            if (!profile.allowSu) {
                return@runCatching CmdOutcome(false, "该应用当前未被内核记录为已授权 root")
            }
            val ok = Natives.setAppProfile(profile.copy(allowSu = false))
            if (ok) {
                CmdOutcome(true, "已撤回「${app.label}」(${app.packageName}) 的永久 root 授权。")
            } else {
                CmdOutcome(false, "内核拒绝撤回授权（可能当前管理器无管理权限）。")
            }
        }.getOrElse {
            CmdOutcome(false, "撤回失败: ${it.message ?: it.javaClass.simpleName}")
        }
    }

    // ---- dynamic manager (manual only) ----

    suspend fun managerList(): CmdOutcome = withContext(Dispatchers.IO) { ksud("manager list") }

    suspend fun managerSetEnabled(enabled: Boolean): CmdOutcome = withContext(Dispatchers.IO) {
        ksud("manager set-enabled ${if (enabled) "true" else "false"}")
    }

    suspend fun managerAddSelf(): CmdOutcome = withContext(Dispatchers.IO) {
        val signing = signingInfo()
        if (signing == null) {
            return@withContext CmdOutcome(false, "无法读取当前 APK 的签名证书，未执行授权。")
        }
        val result = ksud(
            "manager add ${quote(appContext.packageName)} ${signing.size} ${signing.sha256}",
        )
        CmdOutcome(
            ok = result.ok,
            output = buildString {
                append(signing.describe())
                append("\n\n命令: manager add ${appContext.packageName} ${signing.size} ${signing.sha256}")
                append("\n\n")
                append(result.output.ifEmpty { if (result.ok) "命令已执行（无输出）" else "命令失败" })
            },
        )
    }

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

    // ---- timed / single-use root ----

    suspend fun grantTimedRoot(app: AppOption, seconds: Long): CmdOutcome = withContext(Dispatchers.IO) {
        runCatching {
            if (app.uid == Process.myUid()) {
                return@runCatching CmdOutcome(false, "不能把本管理器自身设为限时 root 目标。")
            }
            if (!Natives.isManager) {
                return@runCatching CmdOutcome(false, "当前管理器未被内核授权为管理器，无法执行 limit root。")
            }
            val profile = Natives.getAppProfile(app.packageName, app.uid)
            if (profile.allowSu) {
                return@runCatching CmdOutcome(false, "该应用已被永久授权 root，未执行限时授权。")
            }
            val clamped = seconds.coerceIn(0L, MAX_TIMED_ROOT_SECONDS)
            val updated = profile.copy(allowSu = true)
            val json = profileJson.encodeToString(Natives.Profile.serializer(), updated)
            val command = "temporary-root apply ${Process.myUid()} $clamped ${profile.allowSu} ${quote(json)}"
            val result = ksud(command)
            CmdOutcome(
                ok = result.ok,
                output = result.output.ifEmpty {
                    if (result.ok) "temporary-root apply 已执行" else "temporary-root apply 失败"
                },
            )
        }.getOrElse {
            CmdOutcome(false, "限时 root 失败: ${it.message ?: it.javaClass.simpleName}")
        }
    }

    // ---- SUSFS file hiding capability / add ----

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

    suspend fun registerSusfsPath(path: String): CmdOutcome = withContext(Dispatchers.IO) {
        val clean = path.trim()
        if (!isAllowedSusPath(clean)) {
            return@withContext CmdOutcome(
                false,
                "路径需为共享存储下的绝对路径（/sdcard/、/storage/ 或 /data/media/），且不能包含换行或引号。",
            )
        }
        val capability = probeSusfs()
        if (!capability.available) {
            return@withContext CmdOutcome(
                false,
                "当前内核不支持（需要 SUSFS v2.4.0+、按 UID 过滤 sus_path 的新内核，以及匹配的 ksud）。\n${capability.reason}",
            )
        }
        val current = ksud("susfs config get sus_path_uid_filter")
        if (!current.ok) {
            return@withContext CmdOutcome(false, "无法读取当前 sus_path_uid_filter，未添加路径: ${current.output}")
        }
        val existing = current.output.split(",", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val filter = if (appContext.packageName in existing) {
            existing
        } else {
            existing + appContext.packageName
        }
        // Preserve existing entries and append the manager, otherwise the manager
        // itself would not be able to see paths it has just added.
        val setFilter = ksud("susfs set-sus-path-uid-filter ${quote(filter.joinToString(","))}")
        if (!setFilter.ok) {
            return@withContext CmdOutcome(
                false,
                "设置 sus_path_uid_filter 失败，未添加路径（已有过滤项保持不变）。\n${setFilter.output}",
            )
        }
        val add = ksud("susfs add-sus-path ${quote(clean)}")
        if (!add.ok) {
            return@withContext CmdOutcome(
                false,
                "sus_path_uid_filter 已更新为「${filter.joinToString(",")}」，但添加隐藏路径失败：\n${add.output}",
            )
        }
        CmdOutcome(
            true,
            "已向当前内核提交隐藏路径: $clean\n" +
                "sus_path_uid_filter（保留已有项并追加管理器）: ${filter.joinToString(",")}\n" +
                "命令输出: ${add.output.ifEmpty { "无" }}\n" +
                "注意: 当前 SUSFS 没有运行时移除/列表接口；移除需重启或等待内核提供 API。此登记仅保存在本机加密列表，不代表跨重启持久化。",
        )
    }

    private fun isAllowedSusPath(path: String): Boolean {
        if (path.isEmpty() || path.length < 4) return false
        if (path.any { it == '\n' || it == '\r' || it == '\'' }) return false
        if (path.endsWith("/")) return false
        val prefixes = listOf("/sdcard/", "/storage/", "/data/media/")
        return prefixes.any { path.startsWith(it) }
    }

    companion object {
        const val MAX_TIMED_ROOT_SECONDS = 604_800L
    }
}
