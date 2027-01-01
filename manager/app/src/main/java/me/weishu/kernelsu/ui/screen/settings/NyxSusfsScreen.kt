package me.weishu.kernelsu.ui.screen.settings

import android.content.Context
import android.widget.Toast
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
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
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

private data class SusfsStatus(
    val implementation: String = "",
    val version: String = "",
    val moduleInstalled: Boolean = false,
    val autoStart: Boolean = false,
) {
    val supported: Boolean
        get() = implementation == "builtin" || implementation == "lkm"
}

private fun susfsOutput(args: String): String {
    val out = mutableListOf<String>()
    runCatching {
        val shell = getRootShell()
        shell.newJob().add("${getKsuDaemonPath()} susfs $args").to(out, null).exec()
    }
    return out.joinToString("\n").trim()
}

private suspend fun readSusfsStatus(): SusfsStatus = withContext(Dispatchers.IO) {
    SusfsStatus(
        implementation = susfsOutput("implementation"),
        version = susfsOutput("version"),
        moduleInstalled = susfsOutput("module status").equals("installed", ignoreCase = true),
        autoStart = susfsOutput("config get auto_start_enabled").equals("true", ignoreCase = true),
    )
}

@Composable
fun NyxSusfsScreen() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<SusfsStatus?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            status = withContext(Dispatchers.IO) { readSusfsStatus() }
        }
    }

    fun setAutoStart(enabled: Boolean) {
        if (busy) return
        scope.launch {
            busy = true
            val ok = withContext(Dispatchers.IO) {
                if (enabled) installSusfsAutoStart() else removeSusfsAutoStart()
            }
            busy = false
            Toast.makeText(
                context,
                when {
                    !ok -> "操作失败：需要内核支持 SUSFS"
                    enabled -> "SUSFS 开机模块已安装"
                    else -> "SUSFS 开机模块已移除"
                },
                Toast.LENGTH_SHORT,
            ).show()
            status = withContext(Dispatchers.IO) { readSusfsStatus() }
        }
    }

    LaunchedEffect(Unit) {
        status = withContext(Dispatchers.IO) { readSusfsStatus() }
    }

    val implementation = status?.implementation.orEmpty()
    val implementationText = when (implementation) {
        "builtin" -> "内置"
        "lkm" -> "LKM"
        "unsupported" -> "不支持"
        "unknown" -> "未知"
        "" -> "读取中…"
        else -> implementation
    }
    val versionText = status?.version.orEmpty().let { raw ->
        when {
            raw.isBlank() -> if (status == null) "读取中…" else "-"
            raw.equals("unsupport", ignoreCase = true) ||
                raw.equals("unsupported", ignoreCase = true) -> "不支持"
            else -> raw
        }
    }
    val moduleText = when {
        status == null -> "读取中…"
        status?.moduleInstalled == true -> "已安装"
        else -> "未安装"
    }
    val autoStartText = when {
        status == null -> "读取中…"
        status?.autoStart == true -> "已开启"
        else -> "未开启"
    }
    NyxMiuixScope {
        val kernelColor = if (status?.supported == false) colorScheme.error else colorScheme.onSurface
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = "SUSFS 模块",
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
                                imageVector = Icons.Rounded.Extension,
                                contentDescription = null,
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(
                                text = "SUSFS 模块",
                                fontSize = 22.sp,
                                color = colorScheme.onPrimaryContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "内核状态 · 开机自动应用 · 模块安装",
                                fontSize = 13.sp,
                                color = colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "运行状态",
                    fontSize = 13.sp,
                    color = colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        StatusRow("内核实现", implementationText, kernelColor)
                        DividerLine()
                        StatusRow("版本", versionText, colorScheme.onSurface)
                        DividerLine()
                        StatusRow("开机模块", moduleText, colorScheme.onSurface)
                        DividerLine()
                        StatusRow("开机自动应用", autoStartText, colorScheme.onSurface)
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "模块管理",
                    fontSize = 13.sp,
                    color = colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        SwitchPreference(
                            title = "开机自动应用",
                            summary = "安装 SuSFS 开机自启模块，重启后自动应用已保存的配置",
                            checked = status?.autoStart == true,
                            startAction = {
                                Icon(
                                    Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            onCheckedChange = { on -> setAutoStart(on) },
                        )
                        ArrowPreference(
                            title = "安装 / 更新模块",
                            summary = "使用已保存的 SUSFS 配置重新生成开机模块",
                            startAction = {
                                Icon(
                                    Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            onClick = { setAutoStart(true) },
                        )
                        ArrowPreference(
                            title = "移除模块",
                            summary = "删除 /data/adb/modules/susfs_manager",
                            startAction = {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            onClick = { setAutoStart(false) },
                        )
                        ArrowPreference(
                            title = "刷新状态",
                            summary = "重新读取 SUSFS 内核与开机模块状态",
                            startAction = {
                                Icon(
                                    Icons.Rounded.Autorenew,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            onClick = { refresh() },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (busy) {
                        "正在处理…"
                    } else {
                        "先到「隐藏与反检测」点一次「一键隐藏」保存配置，再开启开机自动应用。"
                    },
                    fontSize = 12.sp,
                    color = colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = colorScheme.onSurfaceSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            fontSize = 14.sp,
            color = valueColor,
        )
    }
}

@Composable
private fun DividerLine() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(colorScheme.outline.copy(alpha = 0.15f))
    )
}
