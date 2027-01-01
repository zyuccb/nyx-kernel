package me.weishu.kernelsu.ui.screen.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import me.weishu.kernelsu.ui.util.execKsud
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

internal val hideConfig = listOf(
    "enable_cleanup_residue" to "true",
    "hide_sus_mounts_for_all_procs" to "true",
    "enable_avc_log_spoofing" to "true",
    "enable_hide_bl" to "true",
)

internal val hiddenPaths = listOf(
    "/data/adb",
    "/data/adb/modules",
    "/data/adb/ksu",
    "/data/adb/service.d",
    "/data/adb/post-fs-data.d",
    "/data/local/tmp",
)

internal val hideFeatures = listOf("mount_hide", "selinux_hide")

internal fun installSusfsAutoStart(): Boolean {
    val installed = runCatching { execKsud("susfs module install") }.getOrDefault(false)
    if (!installed) return false
    return runCatching { execKsud("susfs config set auto_start_enabled true") }.getOrDefault(false)
}

internal fun removeSusfsAutoStart(): Boolean {
    val removed = runCatching { execKsud("susfs module remove") }.getOrDefault(false)
    if (!removed) return false
    return runCatching { execKsud("susfs config set auto_start_enabled false") }.getOrDefault(false)
}

internal fun oneClickHide(context: Context) {
    thread {
        val configOk = hideConfig
            .map { (k, v) -> execKsud("susfs config set $k $v") }
            .all { it }
        val pathsValue = hiddenPaths.joinToString(";")
        val pathsOk = execKsud("susfs config set sus_paths '$pathsValue'")
        val mountOk = runCatching { execKsud("susfs hide-sus-mnts-for-non-su-procs 1") }.getOrDefault(false)
        val avcOk = runCatching { execKsud("susfs enable-avc-log-spoofing 1") }.getOrDefault(false)
        hiddenPaths.forEach { path -> execKsud("susfs add-sus-path $path") }
        val featuresOk = hideFeatures
            .map { feature -> execKsud("feature set $feature 1", true) }
            .all { it }
        execKsud("feature save", true)
        val autoStartOk = installSusfsAutoStart()
        android.os.Handler(context.mainLooper).post {
            val complete = configOk && pathsOk && mountOk && avcOk && featuresOk && autoStartOk
            val msg = if (complete) {
                "一键隐藏已应用，SUSFS 开机自动生效"
            } else {
                "一键隐藏部分完成：需要 SUSFS / 内核支持"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun setSelinuxHide(context: Context, enabled: Boolean) {
    thread {
        val status = runCatching { Natives.setSelinuxHideEnabled(enabled) }.getOrDefault(-1)
        runCatching { execKsud("feature save", true) }
        android.os.Handler(context.mainLooper).post {
            val msg = if (status == 0) {
                if (enabled) "隐藏 SELinux 修改已开启" else "隐藏 SELinux 修改已关闭"
            } else if (status == -android.system.OsConstants.EAGAIN) {
                "隐藏 SELinux 修改需重启生效"
            } else {
                "设置失败（$status）：需要内核支持 selinux_hide"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
fun NyxPresetCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    Card(modifier = modifier.padding(top = 12.dp).fillMaxWidth()) {
        ArrowPreference(
            title = "隐藏与反检测",
            summary = "一键隐藏 / 隐藏 SELinux 修改",
            startAction = {
                Icon(
                    Icons.Rounded.Security,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { navigator.push(Route.NyxHide) },
        )
        ArrowPreference(
            title = "SUSFS 模块",
            summary = "查看状态 / 安装更新 / 移除开机模块",
            startAction = {
                Icon(
                    Icons.Rounded.Extension,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { navigator.push(Route.NyxSusfs) },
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
