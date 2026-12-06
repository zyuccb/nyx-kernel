package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import me.weishu.kernelsu.R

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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Autorenew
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
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.NyxAutoHideService
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import me.weishu.kernelsu.ui.theme.MiuixKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController
import me.weishu.kernelsu.ui.util.execKsud
import me.weishu.kernelsu.ui.util.getKsuDaemonPath
import me.weishu.kernelsu.ui.util.getRootShell
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
private fun NyxMiuixScope(content: @Composable () -> Unit) {
    if (LocalUiMode.current == UiMode.Miuix) {
        content()
    } else {
        MiuixKernelSUTheme(
            appSettings = ThemeController.getAppSettings(LocalContext.current),
            content = content,
        )
    }
}

@Composable
fun NyxHideScreen() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    NyxMiuixScope {
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = "隐藏与反检测",
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                imageVector = MiuixIcons.Back,
                                contentDescription = null,
                                tint = colorScheme.onBackground,
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Card(
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(12.dp)
                    .fillMaxSize()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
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
            onClick = { auditTrace(context) { navigator.push(Route.NyxReport("Nyx 报告", it)) } },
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
            onClick = { listManagers(context) { navigator.push(Route.NyxReport("Nyx 报告", it)) } },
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

        val modulePicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) auditModulePackage(context, uri) { navigator.push(Route.NyxReport("Nyx 报告", it)) } }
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
            onClick = { selfCheck(context) { navigator.push(Route.NyxReport("Nyx 报告", it)) } },
        )
                }
            }
        }
    }
}

@Composable
fun NyxReportScreen(title: String, content: String) {
    val navigator = LocalNavigator.current
    NyxMiuixScope {
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = title,
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                imageVector = MiuixIcons.Back,
                                contentDescription = null,
                                tint = colorScheme.onBackground,
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(16.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(content)
            }
        }
    }
}


@Composable
fun NyxThanksScreen() {
    val navigator = LocalNavigator.current
    NyxMiuixScope {
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = "感谢名单",
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                imageVector = MiuixIcons.Back,
                                contentDescription = null,
                                tint = colorScheme.onBackground,
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Card(
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(12.dp)
                    .fillMaxSize()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        androidx.compose.foundation.Image(
                            painter = painterResource(id = R.drawable.nyx_thanks_avatar),
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                        )
                        androidx.compose.foundation.layout.Column(
                            modifier = Modifier.padding(start = 12.dp)
                        ) {
                            Text("五月")
                            Text("图标与测试支持")
                        }
                    }
                    Text("内核：SukiSU-Nova / SUSFS 上游")
                    Text("管理器：KernelSU 上游 UI")
                    Text("构建：Nyx CI")
                }
            }
        }
    }
}


@Composable
fun NyxThanksCard() {
    val navigator = LocalNavigator.current
    Card(modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth()) {
        ArrowPreference(
            title = "感谢名单",
            summary = "看看是谁一起把这东西做出来的",
            startAction = {
                Icon(
                    androidx.compose.material.icons.Icons.Rounded.Favorite,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { navigator.push(Route.NyxThanks) },
        )
    }
}
