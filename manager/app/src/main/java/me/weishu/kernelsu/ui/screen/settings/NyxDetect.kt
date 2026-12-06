package me.weishu.kernelsu.ui.screen.settings

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

private data class DetectResult(
    val title: String,
    val detail: String,
    val risky: Boolean,
)

private fun sh(cmd: String): String = runCatching {
    val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader().readText().trim()
    p.waitFor()
    out
}.getOrDefault("")

private fun readFileQuiet(path: String): String = runCatching {
    File(path).readText()
}.getOrDefault("")

private fun pkgInstalled(ctx: Context, pkg: String): Boolean = runCatching {
    ctx.packageManager.getPackageInfo(pkg, 0)
    true
}.getOrDefault(false)

private fun rootPaths(): List<String> {
    val paths = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
        "/data/local/su", "/data/local/bin/su", "/data/local/xbin/su",
        "/system/sd/xbin/su", "/system/bin/failsafe/su", "/data/adb/ksu/bin/su",
        "/debug_ramdisk/su", "/system/bin/.ext/.su",
    )
    return paths.filter { runCatching { File(it).exists() }.getOrDefault(false) }
}

private fun doDetect(ctx: Context): List<DetectResult> {
    val out = ArrayList<DetectResult>()

    // 1. su 二进制
    val suPaths = rootPaths()
    val whichSu = sh("which su 2>/dev/null")
    if (suPaths.isEmpty() && whichSu.isEmpty()) {
        out += DetectResult("su 二进制", "未发现常见 su 路径", false)
    } else {
        out += DetectResult("su 二进制", (suPaths + listOfNotNull(whichSu.ifEmpty { null })).distinct().take(4).joinToString("\n"), true)
    }

    // 2. root 管理器
    val managers = listOf(
        "com.topjohnwu.magisk" to "Magisk",
        "me.weishu.kernelsu" to "KernelSU",
        "com.sukisu.ultra" to "SukiSU",
        "com.nyx.manager" to "Nyx",
        "com.dergoogler.mmrl" to "MMRL",
        "io.github.vvb2060.magisk" to "Magisk Alpha",
    )
    val found = managers.filter { pkgInstalled(ctx, it.first) }.map { it.second }
    out += DetectResult(
        "Root 管理器",
        if (found.isEmpty()) "未发现已知 root 管理器" else "已安装：" + found.joinToString(" / "),
        found.isNotEmpty(),
    )

    // 3. KernelSU 痕迹
    val ksuTraces = ArrayList<String>()
    listOf("/data/adb/ksu", "/data/adb/modules", "/data/adb/ksud").forEach {
        if (runCatching { File(it).exists() }.getOrDefault(false)) ksuTraces += it
    }
    val kallsyms = sh("grep -iE 'ksu_|kernelsu' /proc/kallsyms 2>/dev/null | head -3")
    if (kallsyms.isNotEmpty()) ksuTraces += "/proc/kallsyms 含 KSU 符号"
    out += DetectResult(
        "KernelSU 痕迹",
        if (ksuTraces.isEmpty()) "未发现 KSU 目录/符号" else ksuTraces.joinToString("\n"),
        ksuTraces.isNotEmpty(),
    )

    // 4. Magisk 痕迹
    val magiskTraces = ArrayList<String>()
    listOf("/sbin/.magisk", "/data/adb/magisk", "/cache/.disable_magisk").forEach {
        if (runCatching { File(it).exists() }.getOrDefault(false)) magiskTraces += it
    }
    val magiskd = sh("pgrep -f magiskd 2>/dev/null")
    if (magiskd.isNotEmpty()) magiskTraces += "magiskd 进程存在"
    out += DetectResult(
        "Magisk 痕迹",
        if (magiskTraces.isEmpty()) "未发现 Magisk 痕迹" else magiskTraces.joinToString("\n"),
        magiskTraces.isNotEmpty(),
    )

    // 5. Zygisk / Xposed
    val hookTraces = ArrayList<String>()
    val modules = sh("ls /data/adb/modules 2>/dev/null")
    if (modules.isNotEmpty()) hookTraces += "模块目录：" + modules.split("\n").take(5).joinToString(",")
    if (sh("ls /data/adb/lspd 2>/dev/null").isNotEmpty()) hookTraces += "/data/adb/lspd（LSPosed）"
    val maps = readFileQuiet("/proc/self/maps")
    if (maps.contains("zygisk", true) || maps.contains("riru", true)) hookTraces += "自身 maps 含 zygisk/riru"
    val xposed = runCatching { Class.forName("de.robv.android.xposed.XposedBridge") }.isSuccess
    if (xposed) hookTraces += "XposedBridge 类可加载"
    out += DetectResult(
        "注入框架",
        if (hookTraces.isEmpty()) "未发现 Zygisk / LSPosed / Xposed" else hookTraces.joinToString("\n"),
        hookTraces.isNotEmpty(),
    )

    // 6. 挂载痕迹
    val mounts = readFileQuiet("/proc/self/mounts")
    val mountHits = mounts.lineSequence()
        .filter { l -> Regex("(magisk|overlay|susfs)").containsMatchIn(l) && Regex(" /(system|vendor|product|odm|my_)").containsMatchIn(l) }
        .take(3).toList()
    out += DetectResult(
        "挂载痕迹",
        if (mountHits.isEmpty()) "系统分区未见 overlay/magisk 挂载" else mountHits.joinToString("\n"),
        mountHits.isNotEmpty(),
    )

    // 7. SUSFS
    val susfs = ArrayList<String>()
    if (runCatching { File("/proc/susfs").exists() }.getOrDefault(false)) susfs += "/proc/susfs 存在"
    val kv = readFileQuiet("/proc/version")
    if (kv.contains("susfs", true)) susfs += "/proc/version 含 susfs"
    val susfsSh = sh("ls /sys/kernel/susfs 2>/dev/null")
    if (susfsSh.isNotEmpty()) susfs += "/sys/kernel/susfs 可读"
    out += DetectResult(
        "SUSFS 状态",
        if (susfs.isEmpty()) "未检测到 SUSFS 接口" else susfs.joinToString("\n"),
        false,
    )

    // 8. SELinux
    val enforce = readFileQuiet("/sys/fs/selinux/enforce").trim()
    val seState = when (enforce) {
        "1" -> "强制模式（正常）"
        "0" -> "宽容模式（异常）"
        else -> "无法读取"
    }
    out += DetectResult("SELinux", seState, enforce == "0")

    // 9. 调试器
    val status = readFileQuiet("/proc/self/status")
    val tracer = status.lineSequence().firstOrNull { it.startsWith("TracerPid") }?.substringAfter(":")?.trim() ?: "0"
    out += DetectResult(
        "调试器",
        if (tracer == "0" || tracer.isEmpty()) "未被 ptrace 附加" else "TracerPid=$tracer，正在被调试",
        tracer != "0" && tracer.isNotEmpty(),
    )

    // 10. Frida
    val frida = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", 27042), 200) }
        true
    }.getOrDefault(false)
    out += DetectResult(
        "Frida",
        if (frida) "27042 端口可连接" else "未发现 frida-server 端口",
        frida,
    )

    // 11. 模拟器
    val emu = ArrayList<String>()
    val fp = android.os.Build.FINGERPRINT
    val hw = android.os.Build.HARDWARE
    if (fp.startsWith("generic") || fp.contains("test-keys")) emu += "指纹异常：$fp"
    if (hw.contains("goldfish") || hw.contains("ranchu")) emu += "硬件：$hw"
    if (readFileQuiet("/dev/qemu_pipe").isNotEmpty()) emu += "存在 qemu_pipe"
    out += DetectResult(
        "模拟器",
        if (emu.isEmpty()) "真机特征" else emu.joinToString("\n"),
        emu.isNotEmpty(),
    )

    // 12. 系统属性
    val debuggable = sh("getprop ro.debuggable").trim()
    val secure = sh("getprop ro.secure").trim()
    val propRisk = debuggable == "1"
    out += DetectResult(
        "系统属性",
        "ro.debuggable=$debuggable  ro.secure=$secure" + if (propRisk) "\n可调试系统，易被检测" else "",
        propRisk,
    )

    // 13. ADB / 开发者选项
    val adb = runCatching {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 0)
    }.getOrDefault(0)
    val dev = runCatching {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
    }.getOrDefault(0)
    out += DetectResult(
        "开发者选项",
        "ADB=${if (adb == 1) "开" else "关"}，开发者选项=${if (dev == 1) "开" else "关"}",
        adb == 1 || dev == 1,
    )

    // 14. 系统分区可写
    val rw = sh("mount 2>/dev/null | grep ' /system ' | grep -c rw")
    out += DetectResult(
        "系统分区",
        if (rw.trim() == "0" || rw.isEmpty()) "/system 只读" else "/system 可写（异常）",
        rw.trim() != "0" && rw.isNotEmpty(),
    )

    // 15. 环境变量
    val path = System.getenv("PATH") ?: ""
    val pathRisk = path.split(":").any { it.contains("sbin") || it.contains("su/") }
    out += DetectResult(
        "环境变量",
        if (pathRisk) "PATH 含可疑目录：$path" else "PATH 正常",
        pathRisk,
    )

    // 16. 游戏/银行常见检测面
    val extras = ArrayList<String>()
    if (runCatching { File("/system/framework/XposedBridge.jar").exists() }.getOrDefault(false)) extras += "XposedBridge.jar"
    if (runCatching { File("/data/local/tmp/frida-server").exists() }.getOrDefault(false)) extras += "frida-server 文件"
    if (sh("pidof frida-server 2>/dev/null").isNotEmpty()) extras += "frida 进程"
    if (sh("pidof magiskd 2>/dev/null").isNotEmpty()) extras += "magiskd 进程"
    out += DetectResult(
        "常见检测特征",
        if (extras.isEmpty()) "未命中常见特征" else extras.joinToString("、"),
        extras.isNotEmpty(),
    )

    return out.sortedByDescending { it.risky }
}

@Composable
fun NyxDetectScreen() {
    NyxDetectBody(bottomPadding = 0.dp, showBack = true)
}

@Composable
fun NyxDetectPager(bottomInnerPadding: Dp) {
    NyxDetectBody(bottomPadding = bottomInnerPadding, showBack = false)
}

@Composable
private fun NyxDetectBody(bottomPadding: Dp, showBack: Boolean) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    var results by remember { mutableStateOf<List<DetectResult>>(emptyList()) }
    var scanning by remember { mutableStateOf(true) }
    var round by remember { mutableIntStateOf(0) }

    LaunchedEffect(round) {
        scanning = true
        results = withContext(Dispatchers.IO) { runCatching { doDetect(context) }.getOrDefault(emptyList()) }
        scanning = false
    }

    val riskyItems = results.filter { it.risky }
    val riskCount = riskyItems.size

    NyxMiuixScope {
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = "环境检测",
                    navigationIcon = {
                        if (showBack) {
                            IconButton(onClick = { navigator.pop() }) {
                                Icon(
                                    imageVector = MiuixIcons.Back,
                                    contentDescription = null,
                                    tint = colorScheme.onBackground,
                                )
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            Card(
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(horizontal = 12.dp)
                    .padding(top = 12.dp, bottom = 12.dp + bottomPadding)
                    .fillMaxSize()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    ArrowPreference(
                        title = if (scanning) "检测中…" else "重新检测",
                        summary = if (scanning) "正在逐项检查" else "已检测 ${results.size} 项，只显示异常 $riskCount 项",
                        onClick = { round++ },
                    )
                    ArrowPreference(
                        title = "查看报告文本",
                        summary = "把本次结果整页展开",
                        onClick = {
                            val text = riskyItems.joinToString("\n\n") { r ->
                                (if (r.risky) "[异常] " else "[正常] ") + r.title + "\n" + r.detail
                            }
                            navigator.push(Route.NyxReport("环境检测报告", text.ifEmpty { "尚未完成检测" }))
                        },
                    )
                    if (!scanning && riskyItems.isEmpty()) {
                        Text(
                            text = "未发现异常项",
                            fontSize = 15.sp,
                            color = Color(0xFF43A047),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                        )
                    }
                    riskyItems.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = item.title,
                                    fontSize = 16.sp,
                                )
                                Text(
                                    text = if (item.risky) "  异常" else "  正常",
                                    fontSize = 13.sp,
                                    color = if (item.risky) Color(0xFFE53935) else Color(0xFF43A047),
                                )
                            }
                            Text(
                                text = item.detail,
                                fontSize = 13.sp,
                                color = colorScheme.onSurfaceSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NyxDetectEntryMiuix() {
    val navigator = LocalNavigator.current
    Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth()) {
        ArrowPreference(
            title = "环境检测",
            summary = "查一遍 root、注入框架、SUSFS 和各路检测痕迹",
            onClick = { navigator.push(Route.NyxDetect) },
        )
    }
}

@Composable
fun NyxDetectEntryMaterial() {
    val navigator = LocalNavigator.current
    androidx.compose.material3.Card(
        onClick = { navigator.push(Route.NyxDetect) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                androidx.compose.material3.Text(
                    text = "环境检测",
                    fontSize = 16.sp,
                )
                androidx.compose.material3.Text(
                    text = "查一遍 root、注入框架、SUSFS 和各路检测痕迹",
                    fontSize = 13.sp,
                )
            }
        }
    }
}
