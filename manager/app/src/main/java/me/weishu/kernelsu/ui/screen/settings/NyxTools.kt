package me.weishu.kernelsu.ui.screen.settings

import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Inventory
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.concurrent.thread
import me.weishu.kernelsu.ui.NyxAutoHideService
import me.weishu.kernelsu.ui.util.execKsud
import me.weishu.kernelsu.ui.util.getKsuDaemonPath
import me.weishu.kernelsu.ui.util.getRootShell
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

private val bankPreset = listOf(
    "uname_value" to "4.14.186-build_QY-12.18",
    "enable_cleanup_residue" to "1",
    "hide_sus_mounts_for_all_procs" to "1",
    "enable_avc_log_spoofing" to "1",
)

private val gamePreset = listOf(
    "enable_cleanup_residue" to "1",
    "hide_sus_mounts_for_all_procs" to "1",
)

private val dailyPreset = listOf(
    "enable_cleanup_residue" to "1",
)


private val hideConfig = listOf(
    "enable_cleanup_residue" to "1",
    "hide_sus_mounts_for_all_procs" to "1",
    "enable_avc_log_spoofing" to "1",
)

private fun persistHiding(context: Context, enabled: Boolean) {
    context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
        .edit().putBoolean("persist_hiding", enabled).apply()
    thread {
        runCatching {
            val shell = getRootShell()
            if (enabled) {
                val conf = hideConfig.joinToString("\n") { (k, v) -> "$k=$v" }
                val boot = buildString {
                    appendLine("#!/system/bin/sh")
                    appendLine("# Nyx persistent hiding")
                    hideConfig.forEach { (k, v) ->
                        appendLine("$(getKsuDaemonPath()) susfs config set $k $v")
                    }
                }
                shell.newJob().add(
                    "mkdir -p /data/adb/ksu /data/adb/service.d",
                    "cat > /data/adb/ksu/susfs.conf <<EOF\n$conf\nEOF",
                    "cat > /data/adb/service.d/nyx-hide.sh <<EOF\n$boot\nEOF",
                    "chmod 755 /data/adb/service.d/nyx-hide.sh",
                    "chmod 644 /data/adb/ksu/susfs.conf",
                    "$(getKsuDaemonPath()) susfs module install",
                ).exec()
            } else {
                shell.newJob().add(
                    "rm -f /data/adb/service.d/nyx-hide.sh",
                    "rm -f /data/adb/ksu/susfs.conf",
                ).exec()
            }
        }
    }
}


private fun auditTrace(context: Context, onReport: (String) -> Unit) {
    thread {
        var score = 100
        val sb = StringBuilder("Nyx 反检测体检\n")
        val suPaths = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su")
        val su = suPaths.filter { File(it).exists() }
        if (su.isNotEmpty()) { score -= 25; sb.appendLine("- su 二进制：发现 " + su.joinToString()) } else sb.appendLine("- su 二进制：未发现")
        val adb = listOf("/data/adb/ksu", "/data/adb/modules", "/data/adb/magisk").filter { File(it).exists() }
        if (adb.isNotEmpty()) { score -= 20; sb.appendLine("- /data/adb 痕迹：" + adb.joinToString()) } else sb.appendLine("- /data/adb 痕迹：干净")
        val mounts = runCatching { File("/proc/mounts").readText() }.getOrDefault("")
        val sus = listOf("magisk", "ksu", "susfs").filter { mounts.contains(it, true) }
        if (sus.isNotEmpty()) { score -= 20; sb.appendLine("- 挂载表泄漏：" + sus.joinToString()) } else sb.appendLine("- 挂载表：干净")
        if (Build.TAGS?.contains("test-keys") == true) { score -= 15; sb.appendLine("- 系统签名：test-keys") } else sb.appendLine("- 系统签名：正常")
        val enforce = runCatching { File("/sys/fs/selinux/enforce").readText().trim() }.getOrDefault("?")
        sb.appendLine("- SELinux：" + enforce)
        sb.appendLine("- 暴露评分：" + score.coerceAtLeast(0) + "/100")
        sb.appendLine(if (score >= 85) "结论：很干净" else if (score >= 60) "结论：有痕迹，建议一键隐身" else "结论：高风险，先开一键隐身")
        val report = sb.toString()
        android.os.Handler(context.mainLooper).post { onReport(report) }
    }
}

private fun oneClickHide(context: Context) {
    thread {
        val keys = listOf(
            "enable_cleanup_residue" to "1",
            "hide_sus_mounts_for_all_procs" to "1",
            "enable_avc_log_spoofing" to "1",
            "enable_hide_bl" to "1",
        )
        runCatching { keys.forEach { (k, v) -> execKsud("susfs config set " + k + " " + v) } }
        runCatching { execKsud("susfs module install") }
        android.os.Handler(context.mainLooper).post {
            Toast.makeText(context, "一键隐身已应用（需内核支持）", Toast.LENGTH_SHORT).show()
        }
    }
}

private val randomUname = listOf(
    "4.14.186-build_QY-12.18",
    "4.14.186-perf-g1a2b3c4",
    "4.14.186-android13-release",
)

private fun randomUnameRotation(context: Context, enabled: Boolean) {
    context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
        .edit().putBoolean("random_uname", enabled).apply()
    thread {
        runCatching {
            val shell = getRootShell()
            if (enabled) {
                val d = "\u0024"
                val script = "#!/system/bin/sh\n" +
                    "n=" + d + "(( " + d + d + " % 3 ))\n" +
                    "case " + d + "n in\n" +
                    "0) V=\"" + randomUname[0] + "\" ;;\n" +
                    "1) V=\"" + randomUname[1] + "\" ;;\n" +
                    "*) V=\"" + randomUname[2] + "\" ;;\n" +
                    "esac\n" +
                    (getKsuDaemonPath() + " susfs config set uname_value " + d + "V\n")
                shell.newJob().add(
                    "mkdir -p /data/adb/service.d",
                    "cat > /data/adb/service.d/nyx-random-uname.sh <<NYXEOF\n" + script + "NYXEOF",
                    "chmod 755 /data/adb/service.d/nyx-random-uname.sh",
                ).exec()
            } else {
                shell.newJob().add("rm -f /data/adb/service.d/nyx-random-uname.sh").exec()
            }
        }
    }
}


private val fingerprintLibrary = listOf(
    "Pixel 7" to "6.1.68-android14-release",
    "Xiaomi 13" to "5.15.94-android13",
    "Galaxy S23" to "5.15.78-android13",
    "Redmi Note 10 Pro" to "4.14.186-build_QY-12.18",
)

private fun applyFingerprint(context: Context, uname: String, label: String) {
    thread {
        val ok = runCatching { execKsud("susfs config set uname_value " + uname) }.getOrDefault(false)
        android.os.Handler(context.mainLooper).post {
            Toast.makeText(
                context,
                if (ok) label + " 指纹已套用" else label + " 套用失败：需要内核支持",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
}

private fun addSusPath(context: Context, path: String) {
    thread {
        val ok = runCatching { execKsud("susfs add_sus_path " + path) }.getOrDefault(false)
        android.os.Handler(context.mainLooper).post {
            Toast.makeText(
                context,
                if (ok) "已隐藏 " + path else "隐藏失败：需要内核支持",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
}


private fun setLauncherVisible(context: Context, visible: Boolean) {
    val cn = ComponentName(context.packageName, context.packageName + ".NyxLauncher")
    runCatching {
        context.packageManager.setComponentEnabledSetting(
            cn,
            if (visible) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
    context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
        .edit().putBoolean("launcher_hidden", !visible).apply()
}


private fun auditModulePackage(context: Context, uri: Uri, onReport: (String) -> Unit) {
    thread {
        val sb = StringBuilder("Nyx 模块包体检\n")
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                java.util.zip.ZipInputStream(input).use { zip ->
                    var entry = zip.nextEntry
                    var files = 0
                    var hasUpdateBinary = false
                    var prop = ""
                    val scripts = ArrayList<String>()
                    while (entry != null) {
                        val name = entry.name
                        files++
                        if (name.endsWith("update-binary")) hasUpdateBinary = true
                        if (name == "module.prop") {
                            prop = zip.readBytes().toString(Charsets.UTF_8)
                        }
                        if (name == "service.sh" || name == "post-fs-data.sh" || name.endsWith(".sh")) {
                            scripts.add(name)
                        }
                        entry = zip.nextEntry
                    }
                    sb.appendLine("- 文件数：" + files)
                    sb.appendLine("- 安装脚本：" + if (hasUpdateBinary) "有" else "无（不是标准模块包）")
                    if (prop.isNotBlank()) {
                        prop.lineSequence().forEach { line ->
                            if (line.startsWith("name=") || line.startsWith("version=") || line.startsWith("id=")) {
                                sb.appendLine("- " + line)
                            }
                        }
                    } else {
                        sb.appendLine("- module.prop：缺失")
                    }
                    sb.appendLine("- 开机脚本：" + if (scripts.isEmpty()) "无" else scripts.joinToString())
                    sb.appendLine(if (hasUpdateBinary && scripts.isEmpty()) "结论：静态模块，风险低" else if (scripts.isNotEmpty()) "结论：含开机脚本，安装前建议看内容" else "结论：不是有效的模块包")
                }
            }
        }.onFailure { sb.appendLine("- 解析失败：" + it.message) }
        val report = sb.toString()
        android.os.Handler(context.mainLooper).post { onReport(report) }
    }
}


private fun usageAccessGranted(context: Context): Boolean {
    return runCatching {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
        )
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)
}

private fun toggleAutoHide(context: Context, enabled: Boolean) {
    if (enabled && !usageAccessGranted(context)) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        Toast.makeText(context, "先授予 Nyx 使用情况访问权限", Toast.LENGTH_LONG).show()
        return
    }
    runCatching {
        if (enabled) {
            val i = Intent(context, NyxAutoHideService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(i)
            else context.startService(i)
        } else {
            context.stopService(Intent(context, NyxAutoHideService::class.java))
        }
    }
}


private fun authorizeCurrentManager(context: Context) {
    thread {
        runCatching {
            val pm = context.packageManager
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val cert = info.signingInfo!!.apkContentsSigners[0].toByteArray()
            val size = cert.size
            val hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(cert).joinToString("") { b -> "%02x".format(b) }
            execKsud("manager add " + context.packageName + " " + size + " " + hash)
            android.os.Handler(context.mainLooper).post {
                Toast.makeText(context, "已授权当前管理器：$size / ${hash.take(12)}…", Toast.LENGTH_LONG).show()
            }
        }.onFailure {
            android.os.Handler(context.mainLooper).post {
                Toast.makeText(context, "授权失败：需要内核支持动态管理器", Toast.LENGTH_LONG).show()
            }
        }
    }
}

private fun listManagers(context: Context) {
    thread {
        val sb = StringBuilder("Nyx 动态管理器\n")
        runCatching {
            val shell = getRootShell()
            val out = mutableListOf<String>()
            shell.newJob().add(getKsuDaemonPath() + " manager list").to(out, null).exec()
            sb.append(out.joinToString("\n"))
        }
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("nyx-managers", sb.toString()))
        }
        android.os.Handler(context.mainLooper).post {
            Toast.makeText(context, "已授权列表已复制", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun setDynamicManagerEnabled(context: Context, enabled: Boolean) {
    thread {
        execKsud("manager set-enabled " + if (enabled) "true" else "false")
        android.os.Handler(context.mainLooper).post {
            Toast.makeText(context, if (enabled) "动态管理器已启用" else "动态管理器已关闭", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun applyPreset(context: Context, preset: List<Pair<String, String>>, label: String) {
    thread {
        val ok = runCatching {
            preset.map { (k, v) -> execKsud("susfs config set " + k + " " + v) }.all { it }
        }.getOrDefault(false)
        val msg = if (ok) label + " 已应用" else label + " 应用失败：需要已安装的 Nyx 内核"
        android.os.Handler(context.mainLooper).post {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

private fun selfCheck(context: Context) {
    val report = buildString {
        appendLine("Nyx 自检")
        appendLine("系统版本: " + Build.VERSION.RELEASE)
        appendLine("内核版本: " + System.getProperty("os.version"))
        appendLine("架构: " + System.getProperty("os.arch"))
        appendLine("SELinux: " + runCatching { File("/sys/fs/selinux/enforce").readText().trim() }.getOrDefault("未知"))
        appendLine("ksud: " + if (File("/data/adb/ksu/ksud").exists()) "存在" else "缺失")
        appendLine("susfs 节点: " + if (File("/sys/kernel/susfs").exists()) "存在" else "缺失")
        appendLine("管理器包名: " + context.packageName)
    }
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nyx-selfcheck", report))
    }
    Toast.makeText(context, "自检结果已复制到剪贴板", Toast.LENGTH_SHORT).show()
}

@Composable
fun NyxPresetCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(modifier = modifier.padding(top = 12.dp).fillMaxWidth()) {
        var report by remember { mutableStateOf<String?>(null) }
        var hideExpanded by remember { mutableStateOf(false) }

        report?.let { text ->
            Card(modifier = Modifier.fillMaxWidth()) {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.padding(14.dp)
                ) {
                    androidx.compose.material3.Text(
                        text = text,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                    )
                    androidx.compose.material3.TextButton(onClick = { report = null }) {
                        androidx.compose.material3.Text("关闭")
                    }
                }
            }
        }
        ArrowPreference(
            title = "隐藏与反检测",
            summary = "体检 / 一键隐身 / 指纹 / 隐藏路径 / 自隐藏 / 自动切换 / 动态管理器 / 持久化",
            startAction = {
                Icon(
                    Icons.Rounded.Security,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { hideExpanded = !hideExpanded },
        )
        if (hideExpanded) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { hideExpanded = false }) {
                androidx.compose.material3.Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                ) {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.88f)
                            .verticalScroll(androidx.compose.foundation.rememberScrollState())
                            .padding(12.dp)
                    ) {
                    ) {
        ArrowPreference(
            title = "反检测体检",
            summary = "扫描 su、/data/adb 痕迹、挂载表、签名，给出暴露评分",
            startAction = {
                Icon(
                    Icons.Rounded.Security,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { auditTrace(context) { report = it } },
        )
        ArrowPreference(
            title = "一键隐身",
            summary = "清理残留 + 隐藏挂载 + AVC 伪装 + BL 隐藏，并装开机自启",
            startAction = {
                Icon(
                    Icons.Rounded.Bolt,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { oneClickHide(context) },
        )
        var randUname by remember {
            mutableStateOf(
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .getBoolean("random_uname", false)
            )
        }
        SwitchPreference(
            title = "随机指纹轮换",
            summary = "每次开机随机挑一个内核 uname 伪装，防长期指纹关联",
            checked = randUname,
            startAction = {
                Icon(
                    Icons.Rounded.Shuffle,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onCheckedChange = { randUname = it; randomUnameRotation(context, it) },
        )
        ArrowPreference(
            title = "指纹库：POCO F5",
            summary = "伪装成 5.15.94-android13",
            startAction = {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { applyFingerprint(context, "5.15.94-android13", "POCO F5") },
        )
        ArrowPreference(
            title = "指纹库：Galaxy S23",
            summary = "伪装成 5.15.78-android13",
            startAction = {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { applyFingerprint(context, "5.15.78-android13", "Galaxy S23") },
        )
        ArrowPreference(
            title = "指纹库：Pixel 7",
            summary = "伪装成 6.1.68-android14-release",
            startAction = {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { applyFingerprint(context, "6.1.68-android14-release", "Pixel 7") },
        )
        ArrowPreference(
            title = "隐藏路径：模块目录",
            summary = "对检测隐藏 /data/adb/modules",
            startAction = {
                Icon(Icons.Rounded.FolderOff, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { addSusPath(context, "/data/adb/modules") },
        )
        ArrowPreference(
            title = "隐藏路径：KSU 目录",
            summary = "对检测隐藏 /data/adb/ksu",
            startAction = {
                Icon(Icons.Rounded.FolderOff, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { addSusPath(context, "/data/adb/ksu") },
        )
        ArrowPreference(
            title = "隐藏路径：临时目录",
            summary = "对检测隐藏 /data/local/tmp",
            startAction = {
                Icon(Icons.Rounded.FolderOff, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { addSusPath(context, "/data/local/tmp") },
        )
        var launcherHidden by remember {
            mutableStateOf(
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .getBoolean("launcher_hidden", false)
            )
        }
        SwitchPreference(
            title = "隐藏桌面图标",
            summary = "图标消失，从下拉控制中心的 Nyx 磁贴打开",
            checked = launcherHidden,
            startAction = {
                Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onCheckedChange = { launcherHidden = it; setLauncherVisible(context, !it) },
        )
        var autoHide by remember {
            mutableStateOf(
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .getBoolean("auto_hide", false)
            )
        }
        SwitchPreference(
            title = "按应用自动切换",
            summary = "打开银行/支付类应用时自动切严格隐藏，退出恢复",
            checked = autoHide,
            startAction = {
                Icon(Icons.Rounded.Autorenew, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onCheckedChange = { on ->
                autoHide = on
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .edit().putBoolean("auto_hide", on).apply()
                toggleAutoHide(context, on)
            },
        )
        var dynMgr by remember {
            mutableStateOf(
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .getBoolean("dynamic_manager", false)
            )
        }
        SwitchPreference(
            title = "动态管理器",
            summary = "不再把管理器签名写死在内核，开机后由 ksud 动态授权",
            checked = dynMgr,
            startAction = {
                Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onCheckedChange = { on ->
                dynMgr = on
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .edit().putBoolean("dynamic_manager", on).apply()
                setDynamicManagerEnabled(context, on)
            },
        )
        ArrowPreference(
            title = "授权当前管理器",
            summary = "读取本机签名（大小 + SHA-256）写入内核授权表",
            startAction = {
                Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { authorizeCurrentManager(context) },
        )
        ArrowPreference(
            title = "查看已授权管理器",
            summary = "列出动态管理器列表并复制",
            startAction = {
                Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { listManagers(context) },
        )
        var persist by remember {
            mutableStateOf(
                context.getSharedPreferences("nyx", Context.MODE_PRIVATE)
                    .getBoolean("persist_hiding", false)
            )
        }
        SwitchPreference(
            title = "持久隐藏（开机生效）",
            summary = "写入 /data/adb/ksu/susfs.conf 与开机脚本，重启后仍然隐藏",
            checked = persist,
            startAction = {
                Icon(
                    Icons.Rounded.Visibility,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onCheckedChange = { persist = it; persistHiding(context, it) },
        )
        }

        val modulePicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) auditModulePackage(context, uri) { report = it } }
        ArrowPreference(
            title = "模块包体检",
            summary = "安装前检查 zip：脚本、文件数、module.prop",
            startAction = {
                Icon(Icons.Rounded.Inventory, contentDescription = null, modifier = Modifier.padding(end = 6.dp), tint = colorScheme.onBackground)
            },
            onClick = { modulePicker.launch(arrayOf("application/zip", "application/octet-stream")) },
        )

        ArrowPreference(
            title = "隐藏预设：银行",
            summary = "改内核版本号、清残留、隐藏挂载与 AVC 日志",
            startAction = {
                Icon(
                    Icons.Rounded.AccountBalance,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { applyPreset(context, bankPreset, "银行模式") },
        )
        ArrowPreference(
            title = "隐藏预设：游戏",
            summary = "只做必要隐藏，尽量不影响性能",
            startAction = {
                Icon(
                    Icons.Rounded.SportsEsports,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { applyPreset(context, gamePreset, "游戏模式") },
        )
        ArrowPreference(
            title = "隐藏预设：日常",
            summary = "基础清理，最稳",
            startAction = {
                Icon(
                    Icons.Rounded.WbSunny,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { applyPreset(context, dailyPreset, "日常模式") },
        )
        ArrowPreference(
            title = "运行自检",
            summary = "检查内核、SELinux、ksud 与 susfs 节点，结果复制到剪贴板",
            startAction = {
                Icon(
                    Icons.Rounded.HealthAndSafety,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { selfCheck(context) },
        )
                        ArrowPreference(
                            title = "关闭",
                            summary = "收起隐藏与反检测",
                            onClick = { hideExpanded = false },
                        )
                    }
                }
            }
        }

        ArrowPreference(
            title = "更新通道：Nyx",
            summary = "github.com/zyuccb/nyx-kernel",
            startAction = {
                Icon(
                    Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/zyuccb/nyx-kernel"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                Unit
            },
        )
    }
}
