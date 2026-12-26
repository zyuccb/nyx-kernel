@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package me.weishu.kernelsu.ui.screen.nyx

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.weishu.kernelsu.data.nyx.DetectorMode
import me.weishu.kernelsu.data.nyx.LauncherMode
import me.weishu.kernelsu.data.nyx.NYX_RECOVERY_DIAL_CODE
import me.weishu.kernelsu.data.nyx.NyxLauncherManager
import me.weishu.kernelsu.data.nyx.SelfCheckSeverity
import me.weishu.kernelsu.data.nyx.displayName
import me.weishu.kernelsu.data.nyx.localTriggerDetectors
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.theme.MaterialKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController
import me.weishu.kernelsu.ui.viewmodel.BindingView
import me.weishu.kernelsu.ui.viewmodel.NyxControlViewModel
import me.weishu.kernelsu.ui.viewmodel.triggerEligibilityIssue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NyxControlScreen() {
    if (LocalUiMode.current == UiMode.Miuix) {
        val context = LocalContext.current
        MaterialKernelSUTheme(appSettings = ThemeController.getAppSettings(context)) {
            NyxControlContent()
        }
    } else {
        NyxControlContent()
    }
}

@Composable
private fun NyxControlContent() {
    val navigator = LocalNavigator.current
    val viewModel = viewModel<NyxControlViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var addDetectorPackage by remember { mutableStateOf("") }
    var addTargetPackage by remember { mutableStateOf("") }
    var pendingLauncherMode by remember { mutableStateOf<LauncherMode?>(null) }
    var pendingRescueUri by remember { mutableStateOf<Uri?>(null) }
    var confirmRollback by remember { mutableStateOf(false) }
    var confirmResetDraft by remember { mutableStateOf(false) }
    var confirmRecover by remember { mutableStateOf(false) }

    val importPolicyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importPolicy(uri)
    }
    val exportPolicyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportPublishedPolicy(uri)
    }
    val importRescueLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingRescueUri = uri
    }
    val exportRescueLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportRescue(uri)
    }
    val exportDiagnosticsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportDiagnostics(uri)
    }

    val editingEnabled = !state.busy && !state.loading
    val policyState = state.policyState
    val draftTargets = policyState?.draft?.targets.orEmpty()
    val publishedTargets = policyState?.published?.targets.orEmpty()
    val triggerCount = state.config.localTriggerDetectors.size

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Nyx 安全与策略") },
                navigationIcon = { TextButton(onClick = { navigator.pop() }) { Text("返回") } },
                actions = { TextButton(onClick = viewModel::refreshRuntime, enabled = !state.busy) { Text("刷新") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.loading) {
                Text("正在加载本地安全策略…")
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.busy) {
                Text(state.busyLabel.ifBlank { "处理中…" }, style = MaterialTheme.typography.labelLarge)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            state.error?.let { message ->
                MessageCard(title = "错误", message = message, isError = true, onDismiss = viewModel::dismissMessages)
            }
            state.notice?.let { message ->
                MessageCard(title = "提示", message = message, isError = false, onDismiss = viewModel::dismissMessages)
            }

            SectionCard("本地能力边界") {
                Text(
                    "本页只做管理器本地能力：读取检测器状态、前台监测、本地策略校验/发布、revoke_su（只影响未来授权）/umount_modules（只改模块挂载视图）/audit_only、启动入口别名、只读自检、审计、救援与诊断。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "不写入内核或任何设备分区；不显示未实现的内核状态，也不伪造成功。没有已发布 BLACK 目标和有效 UID 时，触发模式不可启用。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            // ---- 检测器与监测 ----
            SectionCard("检测器与前台监测") {
                Text(
                    "检测器模式：仅观察只记录命中；触发本地策略只在该包已发布 BLACK 目标、模板存在且当前 UID 绑定有效时可用。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "前台监测服务：${if (state.monitorRunning) "运行中" else "未运行"}" +
                        if (state.monitorSummary.isNotBlank()) " · ${state.monitorSummary}" else "",
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "监测服务只在存在触发模式且目标有效时运行；仅管理器进程/服务存活时生效；不监听开机广播，不自动重启。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (triggerCount == 0) {
                    Text("当前没有触发模式检测器，监测服务不会运行。", style = MaterialTheme.typography.bodySmall)
                } else if (!state.monitorRunning) {
                    OutlinedButton(onClick = viewModel::startMonitor, enabled = editingEnabled) { Text("启动监测") }
                }
                if (state.config.detectors.isEmpty()) {
                    Text("检测器列表为空；可在下方添加。", style = MaterialTheme.typography.bodySmall)
                }
                state.config.detectors.forEach { detector ->
                    val runtime = state.runtime?.detectors?.firstOrNull { it.packageName == detector.packageName }
                    val issue = state.triggerEligibilityIssue(detector.packageName)
                    val isTrigger = detector.mode == DetectorMode.LOCAL_POLICY
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${detector.label.ifBlank { detector.packageName }}（${detector.packageName}）" +
                                    if (detector.builtIn) " · 内置默认" else "",
                                fontWeight = FontWeight.Bold,
                            )
                            val installedText = when (runtime?.installed) {
                                true -> "已安装"
                                false -> "未安装"
                                null -> "安装状态尚未读取"
                            }
                            Text(
                                "$installedText；UID：${runtime?.uid?.toString() ?: "未解析"}；" +
                                    "运行：${runtime?.running?.let { if (it) "运行中" else "未运行" } ?: "未知（未探测或无 root）"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ChoiceButton(
                                    label = "仅观察",
                                    selected = !isTrigger,
                                    enabled = editingEnabled,
                                ) { viewModel.setDetectorMode(detector.packageName, DetectorMode.OBSERVE) }
                                ChoiceButton(
                                    label = "触发本地策略",
                                    selected = isTrigger,
                                    enabled = editingEnabled && issue == null,
                                ) { viewModel.setDetectorMode(detector.packageName, DetectorMode.LOCAL_POLICY) }
                                OutlinedButton(
                                    onClick = { viewModel.removeDetector(detector.packageName) },
                                    enabled = editingEnabled,
                                ) { Text("移除") }
                            }
                            if (isTrigger && issue != null) {
                                Text(
                                    "触发模式已失效：$issue。请切回仅观察，或重绑并发布有效目标。",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else if (!isTrigger && issue != null) {
                                Text("设为触发前需满足：$issue", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = addDetectorPackage,
                        onValueChange = { addDetectorPackage = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("添加检测器包名") },
                        enabled = editingEnabled,
                    )
                    Button(
                        onClick = { viewModel.addDetector(addDetectorPackage) },
                        enabled = editingEnabled && addDetectorPackage.isNotBlank(),
                    ) { Text("添加") }
                }
                Text("检测器上限 32 个；默认春秋检测器可移除也可重新添加；仅观察不执行动作。", style = MaterialTheme.typography.bodySmall)
            }

            // ---- 目标与 UID ----
            SectionCard("目标与 UID 绑定") {
                if (state.draftJsonDirty) {
                    Text(
                        "策略 JSON 有未校验的修改；目标添加/移除/重绑已禁用，请先校验 JSON、发布或恢复草稿，避免覆盖未保存编辑。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("已发布目标（当前生效策略）", fontWeight = FontWeight.Medium)
                if (publishedTargets.isEmpty()) {
                    Text("已发布策略没有目标；触发模式无法启用。", style = MaterialTheme.typography.bodySmall)
                }
                BindingList(state.publishedBindings)

                Text("草稿目标（发布前不影响已发布策略）", fontWeight = FontWeight.Medium)
                if (draftTargets.isEmpty()) {
                    Text("草稿没有目标。", style = MaterialTheme.typography.bodySmall)
                }
                draftTargets.forEach { target ->
                    val binding = state.draftBindings.firstOrNull { it.packageName == target.packageName }
                    val published = publishedTargets.any { it.packageName == target.packageName }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${target.label.ifBlank { target.packageName }}（${target.packageName}） · ${target.list.displayName} · 模板 ${target.template ?: "无"}",
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "策略 UID：${target.uids.joinToString()}；当前 UID：${binding?.resolvedUid?.toString() ?: "未解析"}；来源：${binding?.source?.ifBlank { "无" } ?: "无"}；" +
                                    "发布态：${if (published) "已存在" else "仅草稿"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            binding?.error?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            if (binding == null) {
                                Text("尚未读取该目标的绑定状态；点击“刷新”重试。", style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(
                                onClick = { viewModel.removeTarget(target.packageName) },
                                enabled = editingEnabled && !state.draftJsonDirty,
                            ) { Text("从草稿移除") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { viewModel.rebindAllTargets() },
                        enabled = editingEnabled && !state.draftJsonDirty && draftTargets.isNotEmpty(),
                    ) { Text("一键重绑全部到当前 UID") }
                }
                Text("重绑只改草稿、不自动发布；发布仍会强校验全部目标 UID 与触发模式有效性。", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = addTargetPackage,
                        onValueChange = { addTargetPackage = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("添加目标包名") },
                        enabled = editingEnabled && !state.draftJsonDirty,
                    )
                    Button(
                        onClick = { viewModel.addTarget(addTargetPackage) },
                        enabled = editingEnabled && !state.draftJsonDirty && addTargetPackage.isNotBlank(),
                    ) { Text("添加") }
                }
                Text(
                    "新增目标必须已在检测器列表中、当前可解析 UID、且不是管理器自身；使用默认本地模板（revoke_su / umount_modules / audit_only）。" +
                        "未解析 UID 不会写入占位值。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            // ---- 策略 JSON ----
            SectionCard("本地策略 JSON") {
                if (policyState == null) {
                    Text("策略状态尚未加载。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(
                        "已发布 v${policyState.published.version}；草稿 v${policyState.draft.version}；上一稳定 v${policyState.lastGood?.version ?: "无"}。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    "本地策略只接受管理器可执行动作：revoke_su（只影响未来授权）、umount_modules（只改模块挂载视图）、audit_only。其他动作会在校验阶段被拒绝，不会保存为未执行动作。",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = state.draftJson,
                    onValueChange = viewModel::onDraftJsonChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 360.dp),
                    label = { Text("策略 JSON（严格 schema=1）") },
                    enabled = editingEnabled,
                )
                if (state.draftJsonDirty) {
                    Text("JSON 有未校验的修改。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                state.draftJsonErrors.forEach { error ->
                    Text("· $error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::validateDraft, enabled = editingEnabled) { Text("校验 JSON") }
                    Button(onClick = viewModel::publishDraft, enabled = editingEnabled) { Text("发布草稿") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { confirmRollback = true },
                        enabled = editingEnabled && policyState?.lastGood != null && !state.draftJsonDirty,
                    ) { Text("回滚到上一稳定版本") }
                    OutlinedButton(
                        onClick = { confirmResetDraft = true },
                        enabled = editingEnabled && policyState != null,
                    ) { Text("恢复草稿为已发布副本") }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { importPolicyLauncher.launch(arrayOf("application/json", "text/*", "*/*")) }, enabled = editingEnabled) { Text("导入草稿") }
                    OutlinedButton(onClick = { exportPolicyLauncher.launch("nyx-policy.json") }, enabled = editingEnabled) { Text("导出已发布") }
                }
                Text("发布/回滚只作用于本地管理器记录，不写入内核，也不会自动执行动作；触发动作仅由运行中的监测服务按已发布策略执行。", style = MaterialTheme.typography.bodySmall)
            }

            // ---- 启动入口 ----
            SectionCard("启动入口别名") {
                val actual = state.launcher?.actualMode
                val actualName = actual?.let { NyxLauncherManager.displayNameFor(it) } ?: "无法确定"
                val configuredName = NyxLauncherManager.displayNameFor(state.config.launcherMode)
                Text("包管理器回读：$actualName；本地记录：$configuredName", fontWeight = FontWeight.Medium)
                if (actual != null && actual != state.config.launcherMode) {
                    Text("回读与本地记录不一致；以回读为准。可点击“恢复默认入口”。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (state.launcher?.hidden == true) {
                    Text("当前所有桌面启动别名均已隐藏。恢复：本页“恢复默认入口”、拨号 $NYX_RECOVERY_DIAL_CODE（部分 MIUI 拨号器不发送）或 ADB 启动 MainActivity。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text("已启用别名：${state.launcher?.enabledAliases?.joinToString()?.ifBlank { "无" } ?: "尚未回读"}", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val modes = listOf(
                        LauncherMode.DEFAULT to "Nyx",
                        LauncherMode.TOOLS to "工具箱",
                        LauncherMode.DEVICE to "设备信息",
                        LauncherMode.BACKUP to "备份与恢复",
                        LauncherMode.DIAGNOSTICS to "系统诊断",
                    )
                    modes.forEach { (mode, label) ->
                        ChoiceButton(
                            label = label,
                            selected = actual == mode,
                            enabled = editingEnabled,
                        ) {
                            viewModel.setLauncherMode(mode)
                        }
                    }
                    ChoiceButton(
                        label = "隐藏",
                        selected = actual == LauncherMode.HIDDEN,
                        enabled = editingEnabled,
                    ) { pendingLauncherMode = LauncherMode.HIDDEN }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::restoreLauncherDefault, enabled = editingEnabled) { Text("恢复默认入口") }
                }
                Text("只切换 5 个预声明静态 activity-alias 与桌面入口名；不改变包名、applicationId、application label 或应用内界面。", style = MaterialTheme.typography.bodySmall)
            }

            // ---- 只读自检 ----
            SectionCard("只读暴露面自检（真实扫描；无自动修复）") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::runSelfCheck, enabled = editingEnabled) { Text("运行只读自检") }
                    Text("只读；不写内核/分区，不自动修复。", style = MaterialTheme.typography.bodySmall)
                }
                val result = state.selfCheck
                if (result == null) {
                    Text("尚未运行自检；点击上方按钮获取当前真实读取结果。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(
                        "扫描时间：${formatTime(result.ranAt)}；结论：${result.summary}",
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("发现：", fontWeight = FontWeight.Medium)
                    if (result.findings.isEmpty()) {
                        Text("本次实际扫描未发现可报告问题；这不等于内核能力已存在或隐藏已生效。", style = MaterialTheme.typography.bodySmall)
                    }
                    result.findings.forEach { finding ->
                        Text(
                            "[${finding.severity.name}] ${finding.title}",
                            color = when (finding.severity) {
                                SelfCheckSeverity.HIGH -> MaterialTheme.colorScheme.error
                                SelfCheckSeverity.WARN -> MaterialTheme.colorScheme.tertiary
                                SelfCheckSeverity.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(finding.detail, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("扫描项与来源：", fontWeight = FontWeight.Medium)
                    result.scan.forEach { line ->
                        Text("${line.label}：${line.value}", style = MaterialTheme.typography.bodySmall)
                        Text("来源：${line.source}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // ---- 救援与诊断 ----
            SectionCard("恢复、救援与脱敏诊断") {
                Text(
                    "一键恢复：恢复默认启动入口，并把本地草稿重置为当前已发布策略的副本（版本 +1，未发布）；丢弃未保存 JSON 编辑；已发布策略不变。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = { confirmRecover = true }, enabled = editingEnabled) { Text("一键恢复默认入口并重置草稿") }
                Text("手动救援快照：恢复配置、策略与启动入口；检测器模式会被重置为仅观察，不会恢复自动触发；不导出审计。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { importRescueLauncher.launch(arrayOf("*/*")) }, enabled = editingEnabled) { Text("导入救援快照") }
                    OutlinedButton(onClick = { exportRescueLauncher.launch("nyx-rescue.json") }, enabled = editingEnabled) { Text("导出救援快照") }
                }
                Text("导出脱敏诊断：包含当前配置（检测器/启动入口）、策略摘要、绑定、自检结果/扫描项、最近 20 条审计摘要；不包含设备序列号、账号、令牌、完整签名证书或审计 UUID/路径/节点。", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { exportDiagnosticsLauncher.launch("nyx-diagnostics.json") }, enabled = editingEnabled) { Text("导出脱敏诊断") }
            }

            // ---- 审计 ----
            SectionCard("本地私有审计（真实；仅管理器存储）") {
                Text(
                    "共 ${state.audit.size} 条；最多 200 条，不上传。记录检测器模式、监测启动请求、目标重绑、策略发布/回滚、本地动作执行与失败；无内核触发来源时不显示内核触发。",
                    style = MaterialTheme.typography.bodySmall,
                )
                val entries = state.audit.sortedByDescending { it.time }.take(30)
                if (entries.isEmpty()) {
                    Text("暂无审计记录。", style = MaterialTheme.typography.bodySmall)
                }
                entries.forEach { entry ->
                    Text(
                        "${formatTime(entry.time)} [${entry.source.displayName}] ${entry.action} → ${entry.result}",
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        buildString {
                            if (entry.packageName.isNotBlank()) append("${entry.packageName} ")
                            if (entry.uid != 0) append("uid=${entry.uid} ")
                            append(entry.detail)
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = viewModel::clearAudit, enabled = editingEnabled) { Text("清空本地审计（会记录一条清空审计）") }
            }

            Text(
                "本页只呈现管理器本地可执行能力；不写入内核或设备分区，不显示未实现的内核状态，也不伪造成功。",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (pendingLauncherMode == LauncherMode.HIDDEN) {
        AlertDialog(
            onDismissRequest = { pendingLauncherMode = null },
            title = { Text("隐藏启动图标？") },
            text = {
                Text(
                    "5 个桌面启动别名将全部禁用；应用仍保留在设置/最近任务中。恢复方式：本页“恢复默认入口”、拨号 $NYX_RECOVERY_DIAL_CODE（部分 MIUI 拨号器不发送 secret code）或 ADB 启动 MainActivity。包名、应用名和应用内界面不变。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingLauncherMode = null
                    viewModel.setLauncherMode(LauncherMode.HIDDEN)
                }) { Text("确认隐藏") }
            },
            dismissButton = { TextButton(onClick = { pendingLauncherMode = null }) { Text("取消") } },
        )
    }
    if (pendingRescueUri != null) {
        val uri = pendingRescueUri
        AlertDialog(
            onDismissRequest = { pendingRescueUri = null },
            title = { Text("导入并应用救援快照？") },
            text = {
                Text(
                    "将覆盖本地配置与策略；检测器模式会重置为仅观察，本地触发关闭，启动入口按快照恢复；文件必须是严格 JSON、结构合法且已发布/上一稳定策略 UID 绑定有效，否则不会改变当前状态。不会写入内核。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRescueUri = null
                    if (uri != null) viewModel.importRescue(uri)
                }) { Text("导入并应用") }
            },
            dismissButton = { TextButton(onClick = { pendingRescueUri = null }) { Text("取消") } },
        )
    }
    if (confirmRollback) {
        AlertDialog(
            onDismissRequest = { confirmRollback = false },
            title = { Text("回滚到上一稳定版本？") },
            text = { Text("将把本地已发布策略恢复为 lastGood，并把它作为草稿的起点；未保存的 JSON 编辑不会保留；不涉及内核写入。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRollback = false
                    viewModel.rollbackToLastGood()
                }) { Text("确认回滚") }
            },
            dismissButton = { TextButton(onClick = { confirmRollback = false }) { Text("取消") } },
        )
    }
    if (confirmResetDraft) {
        AlertDialog(
            onDismissRequest = { confirmResetDraft = false },
            title = { Text("恢复草稿为已发布副本？") },
            text = { Text("草稿会被重置为当前已发布策略的副本（版本 +1），未保存的 JSON/草稿编辑会丢弃；已发布策略、配置和启动入口不变。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmResetDraft = false
                    viewModel.resetDraft()
                }) { Text("确认恢复草稿") }
            },
            dismissButton = { TextButton(onClick = { confirmResetDraft = false }) { Text("取消") } },
        )
    }
    if (confirmRecover) {
        AlertDialog(
            onDismissRequest = { confirmRecover = false },
            title = { Text("一键恢复默认入口并重置草稿？") },
            text = { Text("将恢复默认启动入口，并把本地草稿重置为当前已发布策略的副本（版本 +1）；丢弃未保存 JSON 编辑；已发布策略不变，不写入内核。两项独立执行，部分失败会如实报告。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRecover = false
                    viewModel.recoverDefaultEntryAndDraft()
                }) { Text("确认恢复") }
            },
            dismissButton = { TextButton(onClick = { confirmRecover = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun MessageCard(title: String, message: String, isError: Boolean, onDismiss: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
            Text(message)
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun BindingList(bindings: List<BindingView>) {
    if (bindings.isEmpty()) {
        Text("无目标（策略 targets 为空）", style = MaterialTheme.typography.bodySmall)
        return
    }
    bindings.forEach { binding ->
        val status = if (binding.ok) "绑定正常" else "绑定失败"
        Text(
            "${binding.packageName}：策略 UID ${binding.configuredUids.joinToString()} → 当前 ${binding.resolvedUid?.toString() ?: "未解析"}；来源 ${binding.source.ifBlank { "无" }}；$status",
            color = if (binding.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        binding.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun ChoiceButton(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    if (selected) {
        FilledTonalButton(onClick = onClick, enabled = enabled) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled) { Text(label) }
    }
}

private fun formatTime(time: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time))
