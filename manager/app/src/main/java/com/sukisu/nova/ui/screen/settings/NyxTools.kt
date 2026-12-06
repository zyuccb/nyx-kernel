package com.sukisu.nova.ui.screen.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sukisu.nova.ui.component.miuix.AppCard
import com.sukisu.nova.ui.theme.backgroundAwareCardColors
import com.sukisu.nova.ui.util.createRootShell
import com.sukisu.nova.ui.util.getKsuDaemonPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    val result = runCatching {
        val shell = createRootShell()
        val cmd = buildString {
            preset.forEach { (k, v) ->
                append(getKsuDaemonPath()).append(" susfs config set ")
                    .append(k).append(" ").append(v).append("; ")
            }
        }
        shell.newJob().add(cmd).exec().isSuccess
    }
    val text = when {
        result.isFailure -> "$label：需要已安装的 Nyx 内核"
        result.getOrDefault(false) -> "$label 已应用"
        else -> "$label 应用失败"
    }
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

private fun selfCheck(context: Context) {
    val report = runCatching {
        val shell = createRootShell()
        val lines = mutableListOf<String>()
        listOf(
            "uname -r",
            "getenforce",
            "id -u",
            "ls /sys/kernel/susfs",
            "cat /proc/mounts | grep -c susfs",
        ).forEach { c ->
            val r = shell.newJob().add(c).exec()
            val out = (r.out + r.err).joinToString(" ").trim()
            lines.add(c + " -> " + out.ifEmpty { "(空)" })
        }
        lines.joinToString("\n")
    }.getOrElse { "自检失败：$it" }
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nyx-selfcheck", report))
    }
    Toast.makeText(context, "自检结果已复制到剪贴板", Toast.LENGTH_SHORT).show()
}

@Composable
fun NyxToolsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openRepo = {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/zyuccb/nyx-kernel"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        Unit
    }

    AppCard(
        modifier = modifier.padding(top = 12.dp).fillMaxWidth(),
        colors = backgroundAwareCardColors(),
    ) {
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
            onClick = {
                scope.launch(Dispatchers.IO) { applyPreset(context, bankPreset, "银行模式") }
            },
        )
        ArrowPreference(
            title = "隐藏预设：游戏",
            summary = "只做必要隐藏，尽量不影响性能与兼容",
            startAction = {
                Icon(
                    Icons.Rounded.SportsEsports,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = {
                scope.launch(Dispatchers.IO) { applyPreset(context, gamePreset, "游戏模式") }
            },
        )
        ArrowPreference(
            title = "隐藏预设：日常",
            summary = "基础清理，日常使用最稳",
            startAction = {
                Icon(
                    Icons.Rounded.WbSunny,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = {
                scope.launch(Dispatchers.IO) { applyPreset(context, dailyPreset, "日常模式") }
            },
        )
        ArrowPreference(
            title = "运行自检",
            summary = "检查内核、SUSFS、SELinux 与隐藏状态，结果复制到剪贴板",
            startAction = {
                Icon(
                    Icons.Rounded.HealthAndSafety,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = {
                scope.launch(Dispatchers.IO) { selfCheck(context) }
            },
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
            onClick = openRepo,
        )
    }
}
