@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package me.weishu.kernelsu.ui.screen.privacy

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderDelete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.weishu.kernelsu.data.privacy.AppOption
import me.weishu.kernelsu.data.privacy.LeaseRecord
import me.weishu.kernelsu.data.privacy.TimelineEntry
import me.weishu.kernelsu.data.privacy.VaultEntry
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.theme.MaterialKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController
import me.weishu.kernelsu.ui.viewmodel.PrivacyCenterViewModel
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
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val viewModel = viewModel<PrivacyCenterViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val activity = remember(context) { context.findActivity() }

    // Clear volatile local records when leaving if the user enabled that switch.
    // There is no PIN lock and no automatic relock anymore.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onLeaveScreen()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onLeaveScreen()
        }
    }

    // Privacy center is always screenshot-protected while it is on screen.
    DisposableEffect(activity) {
        val window = activity?.window
        val hadSecure = window?.attributes?.flags
            ?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!hadSecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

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
                                    Icons.Filled.Security,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                "隐私中心",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "隐藏 · 隐身 · 本地隐私",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            if (state.opening) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.dp)
                        Text(
                            "正在打开设备绑定的本地加密存储…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                RealContent(
                    state = state,
                    viewModel = viewModel,
                    context = context,
                    onRefresh = viewModel::refreshSecurityData,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Unlocked content
// ---------------------------------------------------------------------------

@Composable
private fun RealContent(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
    context: Context,
    onRefresh: () -> Unit,
) {
    HideOverviewCard(state = state, onRefresh = onRefresh)

    SectionHeading(
        icon = Icons.Filled.Shield,
        title = "隐藏与隐身",
        subtitle = "SUSFS 路径、KSU 痕迹、SELinux 修改与本机提示/清理；每一项状态都来自本机实时回读。",
    )
    FileVaultCard(state = state, viewModel = viewModel)
    SelinuxCard(state = state, viewModel = viewModel)
    KsuTraceCard(state = state, viewModel = viewModel)
    StealthCard(state = state, viewModel = viewModel)

    SectionHeading(
        icon = Icons.Filled.Settings,
        title = "保险箱与授权",
        subtitle = "本机加密保险箱、root 授权与限时 root 记录。",
    )
    VaultCard(state = state, viewModel = viewModel)
    ZeroTrustAuthorizationCard(state = state, viewModel = viewModel)
    DynamicManagerCard(state = state, viewModel = viewModel, context = context)
    TimedRootCard(state = state, viewModel = viewModel, context = context)
    TimelineCard(state = state, viewModel = viewModel, showActions = true)
    ResetCard(state = state, viewModel = viewModel)
}

// ---------------------------------------------------------------------------
// Hide overview
// ---------------------------------------------------------------------------

@Composable
private fun HideOverviewCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    onRefresh: () -> Unit,
) {
    val fileAvailable = state.susfs?.available == true
    val fileValue = when {
        fileAvailable -> "可用"
        state.susfs != null -> "不可用"
        state.loadingApps -> "检测中"
        else -> "待检测"
    }
    val fileTone = when {
        fileAvailable -> MaterialTheme.colorScheme.primary
        state.susfs != null -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }
    val selinuxSupported = state.selinuxFeature == "supported" || state.selinuxFeature == "managed"
    val selinuxValue = when {
        state.selinuxFeature == "未检测" -> "待检测"
        selinuxSupported -> "可用"
        else -> "不可用"
    }
    val selinuxTone = when {
        state.selinuxFeature == "未检测" -> MaterialTheme.colorScheme.outline
        selinuxSupported -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    val stealthCount = listOf(
        state.suppressToast,
        state.suppressNotifications,
        state.clearTimelineOnExit,
    ).count { it }
    val colorScheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(28.dp)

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
                            Icons.Filled.Security,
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
                        "隐藏控制台",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "当前内核能力与本机隐身开关的真实状态。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HideStatTile("文件隐藏", fileValue, fileTone, Modifier.weight(1f))
                HideStatTile("SELinux 隐藏", selinuxValue, selinuxTone, Modifier.weight(1f))
                HideStatTile("隐身开关", "$stealthCount/3 开启", colorScheme.primary, Modifier.weight(1f))
            }
            Text(
                "密码门禁已移除：打开本页即可管理。保险箱、时间线与本地登记由设备绑定的 AES-256-GCM 密钥加密保存；任何能打开本应用并进入本页的人都可以读取。",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "SUSFS ${state.susfs?.version?.takeIf { it.isNotBlank() } ?: "版本未知"} · 只读检测",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onRefresh,
                    enabled = !state.busy && !state.loadingApps,
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (state.loadingApps) "检测中…" else "刷新")
                }
            }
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
private fun SectionHeading(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Vault
// ---------------------------------------------------------------------------

@Composable
private fun VaultCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    var title by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var lastCount by remember { mutableStateOf(-1) }
    LaunchedEffect(state.vault.size) {
        if (lastCount >= 0 && state.vault.size > lastCount) {
            title = ""
            secret = ""
            note = ""
        }
        lastCount = state.vault.size
    }

    SectionCard(
        title = "保险箱（加密）",
        subtitle = "标题、内容与备注经设备绑定的 AES-256-GCM 密钥加密保存；不设置自动备份。",
        icon = Icons.Filled.Shield,
    ) {
        if (state.vault.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            ) {
                Text(
                    "保险箱为空，添加第一条加密记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        } else {
            state.vault.asReversed().forEach { entry ->
                VaultEntryRow(entry = entry, onDelete = { viewModel.deleteVaultEntry(entry.id) }, busy = state.busy)
                HorizontalDivider()
            }
        }
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("标题") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = secret,
            onValueChange = { secret = it },
            label = { Text("内容（密文保存）") },
            minLines = 2,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("备注（可选）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { viewModel.addVaultEntry(title, secret, note) },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("加密保存")
        }
    }
}

@Composable
private fun VaultEntryRow(entry: VaultEntry, onDelete: () -> Unit, busy: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                entry.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onDelete, enabled = !busy) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        }
        SelectionContainer {
            Text(entry.secret, style = MaterialTheme.typography.bodyMedium)
        }
        if (entry.note.isNotBlank()) {
            Text(
                entry.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            formatTime(entry.createdAt),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// A. Authorization
// ---------------------------------------------------------------------------

@Composable
private fun ZeroTrustAuthorizationCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    SectionCard(
        title = "已授权应用",
        subtitle = "预授权由内核记录；本页读取并允许撤回。撤回不会终止正在运行的 root 进程。",
    ) {
        if (state.loadingApps) {
            BusyRow("正在读取已授权应用…")
        }
        if (state.authorizedNote.isNotBlank()) {
            Text(
                state.authorizedNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.appsNote.isNotBlank()) {
            Text(
                state.appsNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.authorized.isEmpty()) {
            Text(
                if (state.loadingApps) "读取中…" else "当前未发现已授权应用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            state.authorized.forEach { app ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${app.packageName} · uid ${app.uid}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.revokeApp(app) },
                        enabled = !state.busy,
                    ) {
                        Text("撤回授权")
                    }
                }
                HorizontalDivider()
            }
        }
        Text(
            "A 零信任说明：未授权 su 由内核静默拒绝；本管理器没有 SuRequest 路径，也不能拦截或记录其他应用向内核发起的 su 请求。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Dynamic manager (manual only)
// ---------------------------------------------------------------------------

@Composable
private fun DynamicManagerCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
    context: Context,
) {
    val clipboardManager = remember(context) {
        runCatching { context.getSystemService(ClipboardManager::class.java) }.getOrNull()
    }
    SectionCard(
        title = "动态管理器",
        subtitle = "仅在你点击按钮时执行 manager 命令；启动、解锁和进入本页都不会自动运行。",
    ) {
        Text(
            "独立卡片保留动态管理器能力。不会恢复旧版自动隐藏、指纹、自动反检测或 SUSFS 持久化按钮。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val signing = state.signingInfo
        if (signing != null) {
            SelectionContainer {
                Text(
                    "当前 APK ${signing.describe()}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        } else {
            Text(
                "未能读取当前 APK 的签名证书。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val mgrEnabled = state.dynamicManagerEnabled
        SwitchRow(
            title = if (mgrEnabled == null) "动态管理器开关（状态未知）" else if (mgrEnabled) "动态管理器：已启用" else "动态管理器：已关闭",
            subtitle = if (mgrEnabled == null) {
                "先点「查看已授权管理器」读取实际状态；读取失败时不会猜测状态。"
            } else {
                "切换会执行 manager set-enabled true/false。"
            },
            checked = mgrEnabled == true,
            onCheckedChange = { viewModel.managerSetEnabled(it) },
            enabled = mgrEnabled != null && !state.busy,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = viewModel::managerList,
                enabled = !state.busy,
                modifier = Modifier.weight(1f),
            ) {
                Text("查看已授权管理器")
            }
            OutlinedButton(
                onClick = viewModel::managerAddSelf,
                enabled = !state.busy && signing != null,
                modifier = Modifier.weight(1f),
            ) {
                Text("授权当前管理器")
            }
        }
        if (state.busy && state.busyLabel.contains("管理器") || state.busyLabel == "授权当前管理器") {
            BusyRow(state.busyLabel)
        }
        if (state.dynamicManagerOutput.isNotBlank()) {
            CodeBox(state.dynamicManagerOutput)
            TextButton(
                onClick = {
                    clipboardManager?.setPrimaryClip(
                        ClipData.newPlainText("动态管理器输出", state.dynamicManagerOutput),
                    )
                },
            ) {
                Text("复制输出")
            }
        }
        Text(
            "「授权当前管理器」会读取 APK 签名证书大小与 SHA-256，然后执行 manager add <包名> <大小> <哈希>。这些命令需要内核/ksud 接入动态管理器；失败会如实显示，不会假装成功。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Timed root
// ---------------------------------------------------------------------------

@Composable
private fun TimedRootCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
    context: Context,
) {
    var selectedApp by remember { mutableStateOf<AppOption?>(null) }
    var selectedSeconds by rememberSaveable { mutableStateOf(600L) }
    var showPicker by remember { mutableStateOf(false) }
    var appFilter by remember { mutableStateOf("") }
    val authorizedPkgs = remember(state.authorized) { state.authorized.map { it.packageName }.toSet() }
    val candidates = remember(state.apps, state.authorized) {
        state.apps.filter {
            it.uid >= 10_000 && it.packageName != context.packageName && it.packageName !in authorizedPkgs
        }
    }

    SectionCard(
        title = "限时 root",
        subtitle = "通过内置 libksud 的 temporary-root apply 请求限时授权；不写入 /data/adb/ksud。",
    ) {
        if (!state.isManager) {
            Text(
                "当前管理器未被内核授权为管理器，限时 root 不可用；下面的按钮会保持禁用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            "目标应用：${selectedApp?.let { "${it.label} (${it.packageName})" } ?: "未选择"}",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = { showPicker = true },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("选择目标应用")
        }
        if (state.appsNote.isNotBlank()) {
            Text(
                state.appsNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("时长", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DurationButton("10 分钟", selectedSeconds == 600L, Modifier.weight(1f)) { selectedSeconds = 600L }
            DurationButton("30 分钟", selectedSeconds == 1800L, Modifier.weight(1f)) { selectedSeconds = 1800L }
            DurationButton("1 小时", selectedSeconds == 3600L, Modifier.weight(1f)) { selectedSeconds = 3600L }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DurationButton("24 小时", selectedSeconds == 86400L, Modifier.weight(1f)) { selectedSeconds = 86400L }
            DurationButton("直到重启", selectedSeconds == 0L, Modifier.weight(1f)) { selectedSeconds = 0L }
        }
        Text(
            "「直到重启」以内核 temporary-root 的 0 秒模式提交；不再单独提供「永久」按钮，永久授权请在授权管理页撤回。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Single-use root needs kernel grant counting; intentionally disabled and honestly labelled.
        SwitchRow(
            title = "一次性 root（一次授权仅一次使用）",
            subtitle = "需要内核 grant 计数，未支持（开关不可用）",
            checked = false,
            onCheckedChange = null,
            enabled = false,
        )
        Button(
            onClick = { selectedApp?.let { viewModel.grantTimedRoot(it, selectedSeconds) } },
            enabled = !state.busy && state.isManager && selectedApp != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("申请限时 root")
        }
        Text(
            "限制：仅当本管理器被内核授权时可执行；目标应用已永久授权时不会执行；不会终止目标应用已运行的 root 进程，也不会在到期后强杀进程。本地租约记录只用于界面提示，不代表内核状态。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.leases.isNotEmpty()) {
            HorizontalDivider()
            Text("本地租约记录（参考）", style = MaterialTheme.typography.labelLarge)
            state.leases.asReversed().forEach { lease ->
                LeaseRow(lease)
            }
        }
        if (state.timedRootOutput.isNotBlank()) {
            CodeBox(state.timedRootOutput)
        }
    }

    if (showPicker) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("选择限时 root 目标") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "仅列出普通应用（uid≥10000），排除本管理器和当前已永久授权的应用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = appFilter,
                        onValueChange = { appFilter = it },
                        label = { Text("筛选应用") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    val filtered = candidates.filter {
                        appFilter.isBlank() ||
                            it.label.contains(appFilter, ignoreCase = true) ||
                            it.packageName.contains(appFilter, ignoreCase = true)
                    }
                    if (state.loadingApps && state.apps.isEmpty()) {
                        BusyRow("应用列表读取中…")
                    }
                    if (filtered.isEmpty()) {
                        Text(
                            "没有匹配的应用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                            items(filtered, key = { it.packageName }) { item ->
                                TextButton(
                                    onClick = {
                                        selectedApp = item
                                        showPicker = false
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            item.packageName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPicker = false }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun DurationButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (selected) {
        FilledTonalButton(onClick = onClick, modifier = modifier) { Text(label, maxLines = 1) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(label, maxLines = 1) }
    }
}

@Composable
private fun LeaseRow(lease: LeaseRecord) {
    val now = System.currentTimeMillis()
    val expiry = when {
        lease.expiresAt == 0L -> "直到重启（本地记录）"
        lease.expiresAt > now -> "预计到期 ${formatTime(lease.expiresAt)}"
        else -> "本地记录已到期（不代表内核状态）"
    }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            "${lease.label} (${lease.packageName})",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "${lease.mode} · 提交于 ${formatTime(lease.createdAt)} · $expiry",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// File vault (SUSFS)
// ---------------------------------------------------------------------------

@Composable
private fun FileVaultCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    var path by remember { mutableStateOf("") }
    val susfs = state.susfs
    val available = susfs?.available == true
    val checking = susfs == null && state.loadingApps
    val version = susfs?.version?.takeIf { it.isNotBlank() }

    SectionCard(
        title = "文件保险箱（SUSFS 隐藏）",
        subtitle = "通过 SUSFS 按 UID 隐藏共享存储路径；需要新内核与匹配的 ksud，不满足时不提供隐藏按钮。",
        icon = Icons.Filled.FolderDelete,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusPill(
                text = when {
                    available -> "可用"
                    checking -> "检测中"
                    else -> "当前内核不支持"
                },
                tone = when {
                    available -> MaterialTheme.colorScheme.primary
                    checking -> MaterialTheme.colorScheme.outline
                    else -> MaterialTheme.colorScheme.error
                },
            )
            if (version != null) {
                StatusPill("SUSFS $version", MaterialTheme.colorScheme.outline)
            }
        }
        if (susfs == null) {
            Text(
                if (checking) "正在只读检测 SUSFS 能力…" else "尚未检测到 SUSFS 能力；请点击上方「刷新」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                if (available) "当前内核支持：SUSFS ${version ?: "版本未知"}，sus_path 可用。"
                else "当前内核不支持按 UID 过滤的 sus_path，未提供可用的隐藏按钮。",
                style = MaterialTheme.typography.bodyMedium,
                color = if (available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            if (susfs.reason.isNotBlank()) {
                Text(
                    susfs.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "检测结果：status=${susfs.status.ifBlank { "空" }}；version=${susfs.version.ifBlank { "空" }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
        }
        OutlinedTextField(
            value = path,
            onValueChange = { path = it },
            label = { Text("要隐藏的共享存储路径（如 /sdcard/Download/secret）") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
            enabled = available && !state.busy,
        )
        Button(
            onClick = { viewModel.addFileVaultPath(path) },
            enabled = available && !state.busy && path.isNotBlank(),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (available) "提交隐藏路径" else "当前内核不支持")
        }
        Text(
            "提交时会保留现有 sus_path_uid_filter 并追加本管理器，然后调用 susfs add-sus-path。不会修改 /data/adb/ksud，也不会写入系统分区。SUSFS 当前没有运行时列表/移除接口；隐藏路径的移除需要重启或等待内核 API。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.registeredPaths.isNotEmpty()) {
            HorizontalDivider()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "本次登记（仅本地记录）",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                StatusPill("${state.registeredPaths.size} 条", MaterialTheme.colorScheme.outline)
            }
            state.registeredPaths.asReversed().forEach { p ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                ) {
                    Text(
                        "· $p",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            Text(
                "此列表只是本机加密记录，不是内核查询结果；重启后内核是否保留隐藏路径取决于内核/ksud 的持久化实现。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.fileVaultOutput.isNotBlank()) {
            CodeBox(state.fileVaultOutput)
        }
        Text(
            "支持范围：仅共享存储下的绝对路径（/sdcard/、/storage/、/data/media/）。请勿隐藏系统关键路径。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Timeline
// ---------------------------------------------------------------------------

@Composable
private fun TimelineCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
    showActions: Boolean,
) {
    SectionCard(
        title = "时间线",
        subtitle = "仅记录本管理器发起的本地操作；记录加密保存在本机。",
    ) {
        if (state.timeline.isEmpty()) {
            Text(
                "还没有本地操作记录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            state.timeline.asReversed().forEach { entry ->
                TimelineRow(entry)
            }
        }
        if (showActions) {
            Text(
                "KSU sulog 只记录已执行的授权；/data/adb/ksu/log/sulog.log 还可能由其他组件写入，本管理器无法完全控制或隐藏该文件。时间线不包含内核 su 请求。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = viewModel::clearLocalRecords,
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("清理本地记录/租约")
                }
            }
            Text(
                "清理只删除本地时间线与租约记录，不会撤回内核中已生效的 root 授权，也不会终止正在运行的 root 进程。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TimelineRow(entry: TimelineEntry) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (entry.success) "成功" else "失败",
                style = MaterialTheme.typography.labelSmall,
                color = if (entry.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.width(6.dp))
            Text(entry.action, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(
                formatTime(entry.time),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (entry.detail.isNotBlank()) {
            Text(
                entry.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (entry.result.isNotBlank()) {
            SelectionContainer {
                Text(
                    entry.result,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
    HorizontalDivider()
}

// ---------------------------------------------------------------------------
// SELinux hide (independent card)
// ---------------------------------------------------------------------------

@Composable
private fun SelinuxCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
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
            enabled = featureAvailable && !state.busy,
        )
        Text(
            "成功与否以回读值为准：失败时不会显示你请求的值；写入被接受或返回 EAGAIN（需重启）时才会保存 feature 配置。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// KSU traces
// ---------------------------------------------------------------------------

@Composable
private fun KsuTraceCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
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
        "supported", "managed" -> "可用（${state.selinuxFeature}）"
        "unsupported" -> "当前内核不支持"
        "未检测" -> "待检测"
        else -> state.selinuxFeature
    }
    val suTileValue = when {
        traces == null -> "检测中"
        traces.suPathVisible == true -> "可见"
        else -> "已隐藏"
    }
    val suTileTone = when {
        traces == null -> MaterialTheme.colorScheme.outline
        traces.suPathVisible == true -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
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
                "正在检测 KSU 痕迹…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (runtime == true) {
                OutlinedButton(
                    onClick = { confirmDisable = true },
                    enabled = !state.busy && !state.loadingApps,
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
                    enabled = !state.busy && !state.loadingApps,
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
                    append("（后两项只读，不在此卡切换）。")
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
// B. Stealth
// ---------------------------------------------------------------------------

@Composable
private fun StealthCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    SectionCard(
        title = "隐身与清理",
        subtitle = "只控制本管理器自己的数据与提示；不能隐藏内核/其他组件的行为。",
        icon = Icons.Filled.DeleteSweep,
    ) {
        SwitchRow(
            title = "静默 Toast",
            subtitle = "开启后本管理器内所有 Toast 不再弹出。",
            checked = state.suppressToast,
            onCheckedChange = viewModel::setSuppressToast,
            enabled = true,
        )
        SwitchRow(
            title = "静默通知",
            subtitle = "抑制下载完成/失败通知；下载进行中的前台服务通知受 Android 要求无法隐藏。",
            checked = state.suppressNotifications,
            onCheckedChange = viewModel::setSuppressNotifications,
            enabled = true,
        )
        SwitchRow(
            title = "离开/锁屏时清理本地记录",
            subtitle = "离开本页或锁屏时清空本地时间线与租约记录；不撤回内核授权，不终止 root 进程。",
            checked = state.clearTimelineOnExit,
            onCheckedChange = viewModel::setClearTimelineOnExit,
            enabled = true,
        )
        Text(
            "应用已启用：allowBackup=false、excludeFromRecents=true；隐私页启用 FLAG_SECURE。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "诚实说明：/data/adb/ksu/log/sulog.log 可能由其他组件持续写入（即使 KSU sulog 开关关闭），本管理器无法删除或阻止该写入；撤回授权不会终止已经运行的 root 进程。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Reset
// ---------------------------------------------------------------------------

@Composable
private fun ResetCard(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    var showReset by remember { mutableStateOf(false) }
    SectionCard(
        title = "重置隐私中心",
        subtitle = "清除本机隐私数据并重新初始化；需手动确认。",
    ) {
        Text(
            "将删除本机加密保险箱、时间线、租约、路径登记与设备密钥，并立即重新初始化空保险箱。旧版 PIN 配置与诱饵数据也会一并清除。不会撤回内核授权，也不会终止 root 进程。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { showReset = true },
            enabled = !state.busy,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("重置隐私中心…", color = MaterialTheme.colorScheme.error)
        }
    }
    if (showReset) {
        AlertDialog(
            onDismissRequest = { showReset = false },
            title = { Text("确认重置隐私中心？") },
            text = {
                Text("此操作不可恢复：保险箱、时间线、租约、路径登记、旧版 PIN 配置与设备密钥都会被删除，并重新初始化空保险箱。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showReset = false
                    viewModel.resetPrivacy()
                }) {
                    Text("确认重置", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReset = false }) { Text("取消") }
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Shared composables
// ---------------------------------------------------------------------------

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
private fun CodeBox(text: String) {
    SelectionContainer {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth(),
        )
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
