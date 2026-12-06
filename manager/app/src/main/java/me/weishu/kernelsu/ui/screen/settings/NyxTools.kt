package me.weishu.kernelsu.ui.screen.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.concurrent.thread
import me.weishu.kernelsu.ui.util.execKsud
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.preference.ArrowPreference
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
