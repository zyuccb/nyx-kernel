@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package me.weishu.kernelsu.ui.screen.privacy

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.theme.MaterialKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController
import me.weishu.kernelsu.ui.viewmodel.PrivacyCenterViewModel
import me.weishu.kernelsu.ui.viewmodel.PrivacyUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PrivacyCenterScreen() {
    if (LocalUiMode.current == UiMode.Miuix) {
        val context = LocalContext.current
        MaterialKernelSUTheme(appSettings = ThemeController.getAppSettings(context)) {
            PrivacyCenterContent()
        }
    } else {
        PrivacyCenterContent()
    }
}

@Composable
private fun PrivacyCenterContent() {
    val navigator = LocalNavigator.current
    val viewModel = viewModel<PrivacyCenterViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = { navigator.pop() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            modifier = Modifier.size(36.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.VisibilityOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                        ) {
                            Text(
                                "隐藏性检测",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "KSU 痕迹 · su_compat · SELinux 隐藏",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MessageBanner(state.error, isError = true, onDismiss = viewModel::dismissMessages)
            MessageBanner(state.notice, isError = false, onDismiss = viewModel::dismissMessages)
            if (state.busy) {
                BusyRow(state.busyLabel)
            }
            DetectionOverviewCard(state = state, onRefresh = viewModel::refreshDetection)
            SectionHeading(
                icon = Icons.Filled.Shield,
                title = "检测明细",
                subtitle = "逐项列出本应用视角与 root 视角的实际读数；不能隐藏的项目保持如实可见。",
            )
            KsuTraceCard(state = state, viewModel = viewModel)
            SelinuxCard(state = state, viewModel = viewModel)
        }
    }
}

// ---------------------------------------------------------------------------
// Actual hiddenness summary
// ---------------------------------------------------------------------------

@Composable
private fun DetectionOverviewCard(
    state: PrivacyUiState,
    onRefresh: () -> Unit,
) {
    val traces = state.ksuTraces
    val suVisible = traces?.suPathVisible
    val runtime = traces?.suCompatEnabled
    val rootSymbols = traces?.rootSymbolCount
    val managerCount = traces?.managerPackages?.size
    val susfs = state.susfs
    val susfsEnabled = susfs?.let { info ->
        when {
            info.status.lineSequence().any { it.trim().equals("true", ignoreCase = true) } -> true
            info.status.lineSequence().any { it.trim().equals("false", ignoreCase = true) } -> false
            else -> null
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(28.dp)
    val (conclusion, conclusionDetail) = when {
        traces == null && state.loading -> "正在检测隐藏性…" to "正在读取本应用视角与 root 视角的 KSU 痕迹。"
        traces == null -> "检测未完成" to "没有拿到检测结果；请点刷新重试，未检测时不会给出假结论。"
        suVisible == true -> "su 路径仍可见" to "本应用进程仍能 stat 到 /system/bin/su，隐藏尚未生效。"
        suVisible == false -> "su 路径已隐藏" to "本应用进程已看不到 KSU 的 /system/bin/su。"
        else -> "su 路径状态未知" to "本应用视角的 su 路径检测没有结果；请查看下方明细。"
    }
    val conclusionTone = when (suVisible) {
        true -> colorScheme.error
        false -> colorScheme.primary
        null -> colorScheme.outline
    }
    val pillText = when {
        traces == null && state.loading -> "检测中"
        traces == null -> "未完成"
        suVisible == true -> "su 可见"
        suVisible == false -> "su 已隐藏"
        else -> "未知"
    }
    val suTileValue = when {
        traces == null -> if (state.loading) "检测中" else "未知"
        suVisible == true -> "可见"
        suVisible == false -> "已隐藏"
        else -> "未知"
    }
    val suTileTone = when {
        traces == null -> colorScheme.outline
        suVisible == true -> colorScheme.error
        suVisible == false -> colorScheme.primary
        else -> colorScheme.outline
    }
    val compatTileValue = when (runtime) {
        true -> "开启"
        false -> "关闭"
        null -> "未知"
    }
    val compatTileTone = when (runtime) {
        true -> colorScheme.error
        false -> colorScheme.primary
        null -> colorScheme.outline
    }
    val susfsTileValue = when {
        susfs == null -> if (state.loading) "检测中" else "未知"
        susfsEnabled == true -> "已启用"
        susfsEnabled == false -> "未启用"
        else -> "未知"
    }
    val susfsTileTone = when {
        susfs == null -> colorScheme.outline
        susfsEnabled == true -> colorScheme.primary
        else -> colorScheme.outline
    }
    val susfsVersion = susfs?.version?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
    val susfsFooter = when {
        susfs == null && state.loading -> "SUSFS 检测中…"
        susfs == null -> "SUSFS 状态未知"
        else -> buildString {
            append("SUSFS ").append(susfsVersion ?: "版本未知")
            when (susfsEnabled) {
                true -> append("（已启用）")
                false -> append("（未启用）")
                null -> Unit
            }
        }
    }
    val rootViewText = if (traces != null) {
        buildString {
            append("root 视角仍能读到：")
            append(rootSymbols?.let { "$it 个 KSU/SUSFS 符号" } ?: "符号数未知")
            append("、")
            append(managerCount?.let { "$it 个管理器包" } ?: "管理器包数未知")
            append("；这些项目当前无法在运行时隐藏，下方只做如实列出。")
        }
    } else {
        null
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(
                Brush.linearGradient(
                    listOf(
                        colorScheme.primary.copy(alpha = 0.16f),
                        colorScheme.tertiary.copy(alpha = 0.10f),
                        colorScheme.surfaceContainerLow,
                    ),
                ),
            )
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f), cardShape)
            .padding(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = colorScheme.primary.copy(alpha = 0.16f),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.VisibilityOff,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "检测概览",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "只读检测；本页只提供真实且可回读的 su_compat 与 SELinux 隐藏切换。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(pillText, conclusionTone)
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    conclusion,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = conclusionTone,
                )
                Text(
                    conclusionDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HideStatTile("KSU su 路径", suTileValue, suTileTone, Modifier.weight(1f))
                HideStatTile("su_compat", compatTileValue, compatTileTone, Modifier.weight(1f))
                HideStatTile("SUSFS", susfsTileValue, susfsTileTone, Modifier.weight(1f))
            }
            if (rootViewText != null) {
                Text(
                    rootViewText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "$susfsFooter · 只读检测",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onRefresh,
                    enabled = !state.busy && !state.loading,
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (state.loading) "检测中…" else "刷新")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// KSU trace detail
// ---------------------------------------------------------------------------

@Composable
private fun KsuTraceCard(
    state: PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    val traces = state.ksuTraces
    val suVisible = traces?.suPathVisible
    val runtime = traces?.suCompatEnabled
    val persisted = traces?.suCompatPersisted
    val rootSymbols = traces?.rootSymbolCount
    val appSymbolsText = when (traces?.appKallsymsReadable) {
        true -> "可读（${traces?.appSymbolCount ?: "?"} 个）"
        false -> "不可读（权限拒绝/SELinux 禁读）"
        null -> "未检测"
    }
    val otherSuPaths = traces?.visibleSuPaths.orEmpty().filter { it != "/system/bin/su" }
    val selinuxLabel = when (state.selinuxFeature) {
        "supported", "managed" -> buildString {
            append("可用（").append(state.selinuxFeature)
            append(if (state.selinuxEnabled) "，已开启" else "，未开启")
            append("）")
        }
        "unsupported" -> "当前内核不支持"
        "未检测" -> "待检测"
        else -> state.selinuxFeature
    }
    val suTileValue = when {
        traces == null -> if (state.loading) "检测中" else "未知"
        traces.suPathVisible == true -> "可见"
        traces.suPathVisible == false -> "已隐藏"
        else -> "未知"
    }
    val suTileTone = when {
        traces?.suPathVisible == true -> MaterialTheme.colorScheme.error
        traces?.suPathVisible == false -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    val compatTileValue = when (runtime) {
        true -> "开启"
        false -> "关闭"
        null -> "未知"
    }
    val compatTileTone = when (runtime) {
        true -> MaterialTheme.colorScheme.error
        false -> MaterialTheme.colorScheme.primary
        null -> MaterialTheme.colorScheme.outline
    }
    val symbolTileValue = when (rootSymbols) {
        null -> "未知"
        0 -> "0 个"
        else -> "$rootSymbols 个"
    }
    val symbolTileTone = when {
        rootSymbols == null -> MaterialTheme.colorScheme.outline
        rootSymbols == 0 -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    var confirmDisable by remember { mutableStateOf(false) }

    SectionCard(
        title = "隐藏 KSU 痕迹",
        subtitle = "真实切换 KSU 的 su_compat 并回读；不能隐藏的痕迹只如实列出，不提供假开关。",
        icon = Icons.Filled.VisibilityOff,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HideStatTile("KSU su 路径", suTileValue, suTileTone, Modifier.weight(1f))
            HideStatTile("su_compat", compatTileValue, compatTileTone, Modifier.weight(1f))
            HideStatTile("root 符号", symbolTileValue, symbolTileTone, Modifier.weight(1f))
        }
        if (traces == null) {
            Text(
                if (state.loading) "正在检测 KSU 痕迹…" else "尚未完成检测，请点刷新重试。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (runtime == true) {
                OutlinedButton(
                    onClick = { confirmDisable = true },
                    enabled = !state.busy && !state.loading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("关闭 su 兼容模式并隐藏 /system/bin/su")
                }
                Text(
                    "关闭后，应用进程 stat 不到 /system/bin/su；依赖传统 su 的命令、脚本和其他 root 工具会失败。本管理器通过随包 ksud 取得 root，不依赖该路径，可在这里恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (runtime == false) {
                FilledTonalButton(
                    onClick = { viewModel.setSuCompat(true) },
                    enabled = !state.busy && !state.loading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("恢复 su 兼容模式")
                }
                Text(
                    "当前 su_compat 已关闭：/system/bin/su 应从应用视角消失；依赖传统 su 的 root 工具在恢复前无法使用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "尚未读到 su_compat 状态，未提供切换按钮；请先刷新检测。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (runtime != null && persisted != null && runtime != persisted) {
                Text(
                    "运行时 su_compat=${if (runtime) "开启" else "关闭"}，保存配置=${if (persisted) "开启" else "关闭"}；重启后会按保存配置恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (runtime == false && suVisible == true) {
                Text(
                    "注意：su_compat 已关闭，但 /system/bin/su 仍可被本应用 stat 到（可能是真实文件或其他组件提供）；本管理器无法移除它。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Text(
                "仍然可见 / 不可控",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                buildString {
                    append("• 管理器包（root 侧 pm 查询）：")
                    append(traces.managerPackages.joinToString("、").ifBlank { "未读到" })
                    append("。root 侧 pm 可枚举已安装包；本管理器不做改包名/伪装，也不卸载其他管理器。\n")
                    append("• root 视角 KSU/SUSFS 符号：")
                    append(rootSymbols?.let { "$it 个" } ?: "未读到")
                    append("；普通应用读 /proc/kallsyms：").append(appSymbolsText)
                    append("。当前内核无法在运行时隐藏 root 视角符号；源码中的编译期符号隐藏需刷入新内核才生效。\n")
                    if (otherSuPaths.isNotEmpty()) {
                        append("• 其他可见 su 路径：").append(otherSuPaths.joinToString("、"))
                        append("。本卡片只切换 KSU 的 /system/bin/su。\n")
                    }
                    append("• SELinux 隐藏：").append(selinuxLabel)
                    append("；adb_root：").append(triStateLabel(traces.adbRootEnabled))
                    append("；sulog：").append(triStateLabel(traces.sulogEnabled))
                    append("（adb_root 与 sulog 只读；SELinux 隐藏使用下方独立开关）。")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val scanTime = formatTime(traces.scannedAt)
            Text(
                buildString {
                    append("检测时间：").append(scanTime)
                    if (traces.scanError.isNotBlank()) append("；读取错误：").append(traces.scanError)
                    append("。su 路径由本应用进程 stat/access；特性、符号与包列表由 root 实时读取。")
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (traces.scanError.isNotBlank()) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        if (confirmDisable) {
            AlertDialog(
                onDismissRequest = { confirmDisable = false },
                title = { Text("关闭 su 兼容模式？") },
                text = {
                    Text(
                        "这会真实关闭 KSU 的 su_compat 内核特性并保存配置：\n\n" +
                            "• 应用进程将 stat 不到 /system/bin/su，传统 su 命令不可用；\n" +
                            "• 依赖 su 的 root 工具、脚本和自动化会失败；\n" +
                            "• 已运行的 root 进程不受影响；\n" +
                            "• 本管理器通过随包 ksud 取得 root，不依赖该路径，可随时在本卡片恢复；\n" +
                            "• 管理器包名、内核 root 符号等仍会存在，此操作不会隐藏它们。\n\n" +
                            "成功后重启仍保持关闭；失败时不会显示假成功。",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmDisable = false
                            viewModel.setSuCompat(false)
                        },
                    ) { Text("关闭并隐藏") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDisable = false }) { Text("取消") }
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// SELinux hide (independent card)
// ---------------------------------------------------------------------------

@Composable
private fun SelinuxCard(
    state: PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    val featureAvailable = state.selinuxFeature == "supported" || state.selinuxFeature == "managed"
    val badge = when {
        state.selinuxFeature == "未检测" -> "待检测"
        featureAvailable -> "可用"
        else -> "当前内核不支持"
    }
    SectionCard(
        title = "隐藏 SELinux 修改",
        subtitle = "独立开关；不依赖旧版隐藏套件。",
        icon = Icons.Filled.Security,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusPill(
                text = badge,
                tone = when {
                    state.selinuxFeature == "未检测" -> MaterialTheme.colorScheme.outline
                    featureAvailable -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.error
                },
            )
            Text(
                "功能状态：${state.selinuxFeature}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
        }
        SwitchRow(
            title = if (state.selinuxEnabled) "隐藏 SELinux 修改：已开启" else "隐藏 SELinux 修改：已关闭",
            subtitle = when {
                state.selinuxFeature == "未检测" -> "尚未检测，刷新只读状态后再操作。"
                featureAvailable -> "切换后回读内核实际状态；需要重启时（EAGAIN）会明确提示。"
                else -> "当前内核不支持（feature selinux_hide 不可用），开关不可用。"
            },
            checked = state.selinuxEnabled,
            onCheckedChange = { viewModel.setSelinuxHide(it) },
            enabled = featureAvailable && !state.busy && !state.loading,
        )
        Text(
            "成功与否以回读值为准：失败时不会显示你请求的值；写入被接受或返回 EAGAIN（需重启）时才会保存 feature 配置。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    enabled: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

// ---------------------------------------------------------------------------
// Shared composables
// ---------------------------------------------------------------------------

@Composable
private fun SectionHeading(icon: ImageVector, title: String, subtitle: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (icon != null) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun HideStatTile(
    label: String,
    value: String,
    tone: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.76f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(tone),
                )
                Text(
                    value,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, tone: Color) {
    Surface(
        shape = CircleShape,
        color = tone.copy(alpha = 0.12f),
        contentColor = tone,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tone),
            )
            Text(
                text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun BusyRow(label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(label.ifBlank { "处理中…" }, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun MessageBanner(text: String?, isError: Boolean, onDismiss: () -> Unit) {
    if (text.isNullOrBlank()) return
    val tone = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
        ),
        border = BorderStroke(1.dp, tone.copy(alpha = 0.25f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))

private fun triStateLabel(value: Boolean?): String = when (value) {
    true -> "开启"
    false -> "关闭"
    null -> "未知"
}
