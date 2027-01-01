package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.theme.MiuixKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController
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
internal fun NyxMiuixScope(content: @Composable () -> Unit) {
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
            Column(
                modifier = Modifier
                    .padding(innerPadding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(colorScheme.primaryContainer, colorScheme.secondaryContainer)
                            )
                        )
                        .padding(20.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(
                                text = "Nyx 隐藏",
                                fontSize = 22.sp,
                                color = colorScheme.onPrimaryContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "挂载 · SELinux · BL · 路径 · 残留",
                                fontSize = 13.sp,
                                color = colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "隐藏控制",
                    fontSize = 13.sp,
                    color = colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
                var selinuxHide by remember {
                    mutableStateOf(
                        runCatching { Natives.isSelinuxHideEnabled() }.getOrDefault(false)
                    )
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        ArrowPreference(
                            title = "一键隐藏",
                            summary = "隐藏挂载、SELinux、BL、路径与残留，SUSFS 开机自动应用",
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
                        SwitchPreference(
                            title = "隐藏 SELinux 修改",
                            summary = "保持 Enforcing，隐藏 SELinux 修改与 AVC 痕迹",
                            checked = selinuxHide,
                            startAction = {
                                Icon(
                                    Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            onCheckedChange = { on ->
                                selinuxHide = on
                                setSelinuxHide(context, on)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "一键隐藏会写入 SUSFS 配置，并安装开机自动生效的 SUSFS 模块；部分内核项需要重启后生效。",
                    fontSize = 12.sp,
                    color = colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}
