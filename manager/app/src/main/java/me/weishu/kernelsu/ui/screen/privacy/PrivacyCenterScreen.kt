@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package me.weishu.kernelsu.ui.screen.privacy

import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import me.weishu.kernelsu.ui.viewmodel.PrivacyGate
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

    // App lock: lock as soon as the screen stops (background, task switch, system credential UI).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.lock()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.lock()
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

    val keyguard = remember(context) {
        runCatching { context.getSystemService(KeyguardManager::class.java) }.getOrNull()
    }
    var credentialError by remember { mutableStateOf<String?>(null) }
    val credentialLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            credentialError = null
            viewModel.unlockWithDevice()
        } else {
            credentialError = "系统锁屏验证已取消，未解密真实保险箱。"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("隐私中心") },
                navigationIcon = {
                    TextButton(onClick = { navigator.pop() }) { Text("返回") }
                },
                actions = {
                    if (state.gate == PrivacyGate.UNLOCKED) {
                        TextButton(onClick = { viewModel.lock() }) { Text("锁定") }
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MessageBanner(state.error, isError = true, onDismiss = viewModel::dismissMessages)
            MessageBanner(state.notice, isError = false, onDismiss = viewModel::dismissMessages)

            when (state.gate) {
                PrivacyGate.SETUP -> SetupContent(
                    busy = state.busy,
                    busyLabel = state.busyLabel,
                    onSubmit = viewModel::setup,
                )
                PrivacyGate.LOCKED -> LockedContent(
                    busy = state.busy,
                    busyLabel = state.busyLabel,
                    hasDeviceUnlock = state.hasDeviceUnlock,
                    deviceSecure = state.deviceSecure,
                    credentialError = credentialError,
                    onUnlock = viewModel::unlock,
                    onSystemCredential = {
                        val intent = keyguard?.createConfirmDeviceCredentialIntent(
                            "解锁隐私中心",
                            "验证系统锁屏以解密真实保险箱",
                        )
                        if (intent == null) {
                            credentialError = "系统未设置安全锁屏，无法使用系统验证。"
                        } else {
                            credentialError = null
                            credentialLauncher.launch(intent)
                        }
                    },
                )
                PrivacyGate.UNLOCKED -> {
                    if (state.isDecoy) {
                        DecoyShellContent(
                            state = state,
                            viewModel = viewModel,
                        )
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
    }
}

// ---------------------------------------------------------------------------
// Gate screens
// ---------------------------------------------------------------------------

@Composable
private fun SetupContent(
    busy: Boolean,
    busyLabel: String,
    onSubmit: (String, String, String) -> Unit,
) {
    var realPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var decoyPin by remember { mutableStateOf("") }

    SectionCard(
        title = "首次设置：真实 PIN 与诱饵 PIN",
        subtitle = "隐私中心使用两套独立的加密保险箱；PIN 遗忘后无法恢复明文。",
    ) {
        Text(
            "真实 PIN 解锁完整功能：授权管理、限时 root、文件保险箱、动态管理器与 SELinux 隐藏。诱饵 PIN 打开只含保险箱的干净视图，不显示 root 与授权数据。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "加密方式：PBKDF2-HMAC-SHA256（120000 次）派生密钥，AES-256-GCM 加密；保险箱、时间线、租约与路径登记都以密文保存在应用私有存储。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "系统锁屏验证（可选）：创建时会尝试用 Android Keystore 包装真实密钥；如果设备已设置安全锁屏，之后可在锁屏页用系统 PIN/图案/密码解锁真实保险箱。它是应用层门禁，不等同于应用内生物识别。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PinField("真实 PIN（至少 4 位数字）", realPin) { realPin = it }
        PinField("确认真实 PIN", confirmPin) { confirmPin = it }
        PinField("诱饵 PIN（至少 4 位数字，不能与真实 PIN 相同）", decoyPin) { decoyPin = it }
        Text(
            "忘记真实 PIN 时，只能通过系统锁屏验证（如已创建）或执行重置清除全部本地隐私数据；无法找回密文。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        if (busy) BusyRow(busyLabel)
        Button(
            onClick = { onSubmit(realPin, confirmPin, decoyPin) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("创建并进入真实保险箱")
        }
    }
}

@Composable
private fun LockedContent(
    busy: Boolean,
    busyLabel: String,
    hasDeviceUnlock: Boolean,
    deviceSecure: Boolean,
    credentialError: String?,
    onUnlock: (String) -> Unit,
    onSystemCredential: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    SectionCard(
        title = "已锁定",
        subtitle = "输入 PIN 解锁。界面切到后台、锁屏或离开本页时会自动锁定并清除内存中的密钥。",
    ) {
        PinField("PIN", pin) { pin = it }
        if (credentialError != null) {
            Text(credentialError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (busy) BusyRow(busyLabel)
        Button(
            onClick = { onUnlock(pin) },
            enabled = !busy && pin.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("解锁")
        }
        if (hasDeviceUnlock && deviceSecure) {
            OutlinedButton(
                onClick = onSystemCredential,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("系统锁屏验证（解密真实保险箱）")
            }
            Text(
                "仅验证系统锁屏，不是应用内生物识别；系统验证失败时仍可使用 PIN。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                if (!deviceSecure) "系统未设置安全锁屏；仅可使用 PIN 解锁。"
                else "创建时未成功写入 Android Keystore 包装；仅可使用 PIN 解锁。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Decoy / "unrooted" shell
// ---------------------------------------------------------------------------

@Composable
private fun DecoyShellContent(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
) {
    // Deliberately only the local vault and local timeline. No root/kernel status,
    // no authorization list and no privileged actions are shown or loaded here.
    SectionCard(
        title = "隐私中心",
        subtitle = "当前环境未检测到 root 环境；仅显示本地保险箱与本地时间线。",
    ) {
        Text(
            "保险箱内容仅保存在当前加密视图中。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    VaultCard(state = state, viewModel = viewModel)
    TimelineCard(
        state = state,
        viewModel = viewModel,
        showActions = false,
    )
}

// ---------------------------------------------------------------------------
// Real unlocked content
// ---------------------------------------------------------------------------

@Composable
private fun RealContent(
    state: me.weishu.kernelsu.ui.viewmodel.PrivacyUiState,
    viewModel: PrivacyCenterViewModel,
    context: Context,
    onRefresh: () -> Unit,
) {
    SectionCard(
        title = "真实保险箱",
        subtitle = if (state.loadingApps) "正在只读读取应用列表与内核能力…" else "已解锁；退出、切后台或锁屏时自动锁定并清除内存密钥。",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "真实视图",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRefresh, enabled = !state.busy && !state.loadingApps) {
                Text(if (state.loadingApps) "读取中…" else "刷新只读状态")
            }
        }
        Text(
            "A 零信任：未授权 su 由内核静默拒绝，本管理器不拦截、不记录、不弹窗请求；没有 SuRequest 请求队列。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Optional gating switch that depends on a kernel/ksud request queue; intentionally not available yet.
        SwitchRow(
            title = "锁屏/后台仅解锁，前台才询问",
            subtitle = "需新内核 + ksud 请求队列，当前未接入（开关不可用）",
            checked = false,
            onCheckedChange = null,
            enabled = false,
        )
    }

    VaultCard(state = state, viewModel = viewModel)

    ZeroTrustAuthorizationCard(state = state, viewModel = viewModel)

    DynamicManagerCard(state = state, viewModel = viewModel, context = context)

    TimedRootCard(state = state, viewModel = viewModel, context = context)

    FileVaultCard(state = state, viewModel = viewModel)

    TimelineCard(state = state, viewModel = viewModel, showActions = true)

    SelinuxCard(state = state, viewModel = viewModel)

    StealthCard(state = state, viewModel = viewModel)

    ResetCard(state = state, viewModel = viewModel)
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
        subtitle = "标题、内容与备注经 AES-256-GCM 加密后保存在私有存储；不设置自动备份。",
    ) {
        if (state.vault.isEmpty()) {
            Text(
                "保险箱为空。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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

    SectionCard(
        title = "文件保险箱（SUSFS 隐藏）",
        subtitle = "需要新内核的 SUSFS v2.4.0+、按 UID 过滤的 sus_path 以及匹配的 ksud；不满足时会明确显示不支持。",
    ) {
        if (susfs == null) {
            if (state.loadingApps) BusyRow("正在只读检测 SUSFS 能力…") else Text(
                "尚未检测到 SUSFS 能力；请点击上方「刷新只读状态」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                if (available) "当前内核支持：SUSFS ${susfs.version.ifBlank { "版本未知" }}，sus_path 可用。"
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
            )
        }
        OutlinedTextField(
            value = path,
            onValueChange = { path = it },
            label = { Text("要隐藏的共享存储路径（如 /sdcard/Download/secret）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = available && !state.busy,
        )
        Button(
            onClick = { viewModel.addFileVaultPath(path) },
            enabled = available && !state.busy && path.isNotBlank(),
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
            Text("本次登记（仅本地记录）", style = MaterialTheme.typography.labelLarge)
            state.registeredPaths.asReversed().forEach { p ->
                Text("· $p", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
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
        subtitle = "仅记录本管理器发起的本地操作；默认加密保存。",
    ) {
        if (state.timeline.isEmpty()) {
            Text(
                "时间线为空。",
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
    SectionCard(
        title = "隐藏 SELinux 修改",
        subtitle = "独立开关；不依赖旧版隐藏套件。",
    ) {
        Text(
            "功能状态：${state.selinuxFeature}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            title = "退出/锁屏时清理本地记录",
            subtitle = "锁定或离开时清空本地时间线与租约记录；不撤回内核授权，不终止 root 进程。",
            checked = state.clearTimelineOnExit,
            onCheckedChange = viewModel::setClearTimelineOnExit,
            enabled = true,
        )
        Text(
            "已启用：allowBackup=false、excludeFromRecents=true、隐私页 FLAG_SECURE；退出/锁屏自动清除内存密钥。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "诚实说明：/data/adb/ksu/log/sulog.log 可能由其他组件持续写入（即使 KSU sulog 开关关闭），本管理器无法删除或阻止该写入；撤回授权不会终止已经运行的 root 进程。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = viewModel::lock,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("立即锁定并清除内存密钥")
        }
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
        subtitle = "只在真实视图可用，且需要手动确认。",
    ) {
        Text(
            "将删除真实/诱饵 PIN、两套加密保险箱、时间线、租约、路径登记与系统验证包装。不会撤回内核授权，也不会终止 root 进程。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { showReset = true },
            enabled = !state.busy,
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
                Text("此操作不可恢复：真实 PIN、诱饵 PIN、保险箱明文、时间线、租约、路径登记和系统锁屏验证包装都会被删除。")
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
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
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
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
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
private fun PinField(label: String, value: String, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { input ->
            if (input.length <= 12 && input.all { it.isDigit() }) onValueChange(input)
        },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
    )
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
