@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package me.weishu.kernelsu.ui.screen.nyx

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.weishu.kernelsu.data.nyx.CleanDepth
import me.weishu.kernelsu.data.nyx.CleanScope
import me.weishu.kernelsu.data.nyx.NYX_MAX_SYSFS_RULES
import me.weishu.kernelsu.data.nyx.NyxBootSafety
import me.weishu.kernelsu.data.nyx.NyxKernelContract
import me.weishu.kernelsu.data.nyx.NyxLauncherManager
import me.weishu.kernelsu.data.nyx.NyxMode
import me.weishu.kernelsu.data.nyx.LauncherMode
import me.weishu.kernelsu.data.nyx.NyxRepository
import me.weishu.kernelsu.data.nyx.NyxStore
import me.weishu.kernelsu.data.nyx.SelfCheckFix
import me.weishu.kernelsu.data.nyx.defaultDetectors
import me.weishu.kernelsu.data.nyx.displayName
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.theme.MaterialKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController
import me.weishu.kernelsu.ui.viewmodel.BindingView
import me.weishu.kernelsu.ui.viewmodel.NyxControlViewModel
import me.weishu.kernelsu.ui.viewmodel.NyxUiState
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

    var confirmGateOff by remember { mutableStateOf(false) }
    var pendingLauncherMode by remember { mutableStateOf<LauncherMode?>(null) }
    var pendingRescueUri by remember { mutableStateOf<Uri?>(null) }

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

    val gateActive = state.config.gateOffRequestedAt != null
    val editingEnabled = !state.busy && !gateActive

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state.config.minimalExposureEnabled) "系统工具" else "Nyx 安全与策略") },
                navigationIcon = { TextButton(onClick = { navigator.pop() }) { Text("返回") } },
                actions = { TextButton(onClick = viewModel::refreshRuntime, enabled = !state.busy) { Text("刷新探测") } },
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
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("错误", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        Text(message)
                        TextButton(onClick = viewModel::dismissMessages) { Text("知道了") }
                    }
                }
            }
            state.notice?.let { message ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("提示", fontWeight = FontWeight.Bold)
                        Text(message)
                        TextButton(onClick = viewModel::dismissMessages) { Text("知道了") }
                    }
                }
            }

            // ---- 启动安全（BLOCKED，禁用“待内核”表述） ----
            SectionCard("启动安全｜${NyxBootSafety.STATUS}（未实现/受阻）") {
                Text(NyxBootSafety.SUMMARY, color = MaterialTheme.colorScheme.error)
                Text("成功标记：${NyxBootSafety.SUCCESS_MARKER}；失败计数：${NyxBootSafety.FAILURE_COUNT?.toString() ?: "无（不伪造）"}；自动禁用：${NyxBootSafety.AUTO_DISABLE}")
                Text("没有安全的早期持久启动计数载体时，不显示启动成功/失败/自动回滚；只有手动救援（入口恢复、恢复救援快照、gate 请求）。")
                Text("内核 feature 37 boot_safety 未编译，不与“待内核”混淆。")
            }

            // ---- 检测器 + 春秋触发 ----
            SectionCard("检测器监测与自动降级（默认仅春秋）") {
                Text("默认检测器：${defaultDetectors().joinToString("、") { it.label.ifBlank { it.packageName } }}", style = MaterialTheme.typography.bodySmall)
                Text("默认范围仅春秋 Native Check；额外检测器属于用户显式扩展（配置上限 32，当前此页不做检测器增删）。", style = MaterialTheme.typography.bodySmall)
                val detectors = state.runtime?.detectors.orEmpty()
                if (detectors.isEmpty()) {
                    Text("尚未探测到检测器状态；点击右上角“刷新探测”。")
                } else {
                    detectors.forEach { detector ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("${detector.label.ifBlank { detector.packageName }}（${detector.packageName}）", fontWeight = FontWeight.Bold)
                                Text("已安装：${detector.installed}；UID：${detector.uid?.toString() ?: "未解析"}（${detector.resolutionSource.ifBlank { "无" }}）")
                                if (!detector.installed) Text("解析说明：${detector.resolutionReason.ifBlank { "未安装/不可见" }}")
                                Text("运行：${detector.running?.let { if (it) "是" else "否" } ?: "未知（无 root 或读取失败）"}；前台：${detector.foreground?.let { if (it) "是" else "否" } ?: "未知"}；PID：${detector.pids.joinToString().ifBlank { "无" }}")
                                Text("命中判断：${if (detector.triggered) "是（${detector.triggerReason}）" else detector.triggerReason}", fontWeight = FontWeight.Medium)
                                if (detector.note.isNotBlank()) Text("备注：${detector.note}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                ToggleRow(
                    title = "开启自动降级（silentDegradeEnabled，默认关；显式开启）",
                    subtitle = "只有管理器/前台监测服务在线时才会触发；内核 clean 待 feature 18，管理器不伪造 clean；内核 TTL 兜底待内核。管理器不在时不会触发。",
                    checked = state.config.silentDegradeEnabled,
                    enabled = editingEnabled,
                ) { checked -> viewModel.updateConfig("自动降级开关") { it.copy(silentDegradeEnabled = checked) } }
                ToggleRow(
                    title = "允许自动执行本地真实策略动作（默认关）",
                    subtitle = "仅在自动降级开启 + 已发布策略有效 + 管理器已授权 + 包↔UID 绑定有效时执行 revoke_su/umount_modules/audit_only；其余动作待内核。revoke_su 只影响未来授权，不终止当前 root 会话；umount_modules 只影响模块挂载视图。",
                    checked = state.config.localPolicyActionsEnabled,
                    enabled = editingEnabled,
                ) { checked -> viewModel.updateConfig("本地策略动作开关") { it.copy(localPolicyActionsEnabled = checked) } }
                Text("clean 深度：默认 nyx；nova 为实验性且内核 v1 不支持（待内核）", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceButton("nyx（默认）", state.config.cleanLevel == CleanDepth.NYX, enabled = editingEnabled) {
                        viewModel.updateConfig("clean 深度") { it.copy(cleanLevel = CleanDepth.NYX) }
                    }
                    ChoiceButton("nova（实验/待内核）", state.config.cleanLevel == CleanDepth.NOVA, enabled = editingEnabled) {
                        viewModel.updateConfig("clean 深度") { it.copy(cleanLevel = CleanDepth.NOVA) }
                    }
                }
                Text("clean 范围：UID 默认；全局为高风险", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceButton("仅检测器 UID", state.config.cleanScope == CleanScope.UID, enabled = editingEnabled) {
                        viewModel.updateConfig("clean 范围") { it.copy(cleanScope = CleanScope.UID) }
                    }
                    ChoiceButton("全局（高风险）", state.config.cleanScope == CleanScope.GLOBAL, enabled = editingEnabled) {
                        viewModel.updateConfig("clean 范围") { it.copy(cleanScope = CleanScope.GLOBAL) }
                    }
                }
                Text("TTL：clean ${state.config.cleanTtlMs} ms（默认 300000）；瞬时快照 ${state.config.transientSnapshotTtlMs} ms（默认 1500）；修改入口未提供，保持契约范围。")
                Text("内核 clean/快照均为待内核（feature 18/20）；管理器只记录触发与本地动作结果。")
            }

            // ---- 监测服务 ----
            SectionCard("管理器监测服务（真实本地）") {
                Text("前台服务运行状态：${if (state.monitorRunning) "运行中" else "未运行"}")
                Text("最近轮询：${state.monitorSummary.ifBlank { "无" }}", style = MaterialTheme.typography.bodySmall)
                Text("开启自动降级/瞬时快照时自动请求启动；关闭时停止。服务不监听开机、不自动重启；应用进程/服务不在时不会触发。要显示常驻通知需要系统通知权限；即使通知被隐藏，以本页/服务真实状态为准。")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::startMonitor, enabled = !state.busy) { Text("启动监测") }
                    OutlinedButton(onClick = viewModel::stopMonitor, enabled = !state.busy) { Text("停止监测") }
                }
                if (gateActive) Text("已记录 gate-off 请求：启动监测会被拒绝；需先恢复自动救援快照。", color = MaterialTheme.colorScheme.error)
            }

            // ---- 三模式 + 其他增强开关 ----
            SectionCard("三模式与其他管理器预设（内核项统一待内核）") {
                Text("运行模式（feature 32，管理器仅保存预设；当前不写内核）：", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceButton("minimal", state.config.mode == NyxMode.MINIMAL, enabled = editingEnabled) {
                        viewModel.updateConfig("运行模式") { it.copy(mode = NyxMode.MINIMAL) }
                    }
                    ChoiceButton("normal", state.config.mode == NyxMode.NORMAL, enabled = editingEnabled) {
                        viewModel.updateConfig("运行模式") { it.copy(mode = NyxMode.NORMAL) }
                    }
                    ChoiceButton("debug", state.config.mode == NyxMode.DEBUG, enabled = editingEnabled) {
                        viewModel.updateConfig("运行模式") { it.copy(mode = NyxMode.DEBUG) }
                    }
                }
                Text("minimal：减少新增 hook 点（待内核）；normal：默认；debug：仅私有审计调试日志，不写 printk/磁盘（待内核）。", style = MaterialTheme.typography.bodySmall)
                ToggleRow("策略热加载（待内核 feature 19）", "管理器仅保存预设；内核尚无热加载/策略执行。", state.config.policyHotReloadEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("策略热加载") { it.copy(policyHotReloadEnabled = checked) }
                }
                ToggleRow("瞬时快照（待内核 feature 20）", "TTL ${state.config.transientSnapshotTtlMs} ms；默认触发包：${state.config.transientTriggerPackages.joinToString()}；管理器只记录触发/快照待内核。", state.config.transientSnapshotEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("瞬时快照") { it.copy(transientSnapshotEnabled = checked) }
                }
                ToggleRow("sysfs 视图过滤（待内核 feature 21）", "规则数 ${state.config.sysfsRules.size}/$NYX_MAX_SYSFS_RULES；内核未接入，仅保存开关预设。", state.config.sysfsFilterEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("sysfs 过滤") { it.copy(sysfsFilterEnabled = checked) }
                }
                ToggleRow("私有审计内核日志（待内核 feature 22）", "仅记录内核侧私有审计的预设；管理器本地私有审计是真实可用的（见下方）。", state.config.auditKernelLoggingEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("内核私有审计") { it.copy(auditKernelLoggingEnabled = checked) }
                }
                ToggleRow("分级 ptrace 防护（待内核 feature 23）", "黑名单 ${state.config.ptraceBlacklistPackages.size} 项、可信调试 ${state.config.trustedDebugPackages.size} 项；内核未接入，仅保存预设。", state.config.ptraceGuardEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("分级 ptrace") { it.copy(ptraceGuardEnabled = checked) }
                }
                ToggleRow("mountinfo 短缓存（待内核 feature 24）", "TTL ${state.config.mountinfoCacheTtlMs} ms；内核未接入。", state.config.mountinfoCacheEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("mountinfo 缓存") { it.copy(mountinfoCacheEnabled = checked) }
                }
                ToggleRow("动态钩子卸载（待内核 feature 25；实验性最高风险）", "管理器仅保存预设；无内核实现，绝不伪造“已卸载”；自检会对开启本项给出 HIGH 警告。", state.config.dynamicHookUnloadEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("动态钩子卸载") { it.copy(dynamicHookUnloadEnabled = checked) }
                }
                ToggleRow("printk 过滤（待内核 feature 26）", "关键词：${state.config.printkKeywords.joinToString()}；内核未接入。", state.config.printkFilterEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("printk 过滤") { it.copy(printkFilterEnabled = checked) }
                }
                ToggleRow("管理器最小暴露（仅管理器 UI/通知文案；不是内核 clean）", "开启后本页标题与监测通知使用中性文案；不改包名/application label/图标，不隐藏内核信息。", state.config.minimalExposureEnabled, editingEnabled) { checked ->
                    viewModel.updateConfig("最小暴露") { it.copy(minimalExposureEnabled = checked) }
                }
            }

            // ---- Chopin ----
            SectionCard("Chopin 自动保守档与真机检测（feature 31 待内核）") {
                val chopin = state.runtime?.chopin
                if (chopin == null) {
                    Text("尚未探测 Chopin 证据；点击“刷新探测”。")
                } else {
                    Text("严格匹配：${if (chopin.strictMatch) "是" else "否"}（${chopin.strictReason}）", fontWeight = FontWeight.Bold)
                    Text("识别：${chopin.summary.ifBlank { "未识别" }}", style = MaterialTheme.typography.bodySmall)
                    Text("device=${chopin.device.ifBlank { "?" }}；model=${chopin.model.ifBlank { "?" }}；soc=${chopin.socModel.ifBlank { "?" }}；compatible=${chopin.compatible.ifBlank { "?" }}；kernel=${chopin.kernelRelease.ifBlank { "?" }}", style = MaterialTheme.typography.bodySmall)
                    chopin.evidence.forEach { Text("证据：$it", style = MaterialTheme.typography.bodySmall) }
                    Text("只有 device=chopin + model=M2104K10AC + compatible 含 mediatek,MT6893 的严格证据才自动保守；仅 MT6893 不启用。当前自动保守仅为本地预设，内核未应用。", style = MaterialTheme.typography.bodySmall)
                }
                ToggleRow("Chopin 自动保守档总开关", "默认 true（严格检测通过才可选）；内核未接入，不声称已生效。", state.config.chopinAutoConservative, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin 自动保守") { it.copy(chopinAutoConservative = checked) }
                }
                ToggleRow("hooks 保守", "内核待接入", state.config.chopinConservativeHooks, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin hooks 保守") { it.copy(chopinConservativeHooks = checked) }
                }
                ToggleRow("挂载顺序保守", "内核待接入", state.config.chopinMountOrder, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin 挂载顺序") { it.copy(chopinMountOrder = checked) }
                }
                ToggleRow("trace 安全保守", "内核待接入", state.config.chopinTraceSafe, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin trace 安全") { it.copy(chopinTraceSafe = checked) }
                }
                ToggleRow("日志安全保守", "内核待接入", state.config.chopinLogSafe, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin 日志安全") { it.copy(chopinLogSafe = checked) }
                }
                ToggleRow("回调保护保守", "内核待接入", state.config.chopinCallbackGuard, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin 回调保护") { it.copy(chopinCallbackGuard = checked) }
                }
                ToggleRow("快速降级保守", "内核待接入", state.config.chopinDegradeFast, editingEnabled) { checked ->
                    viewModel.updateConfig("Chopin 快速降级") { it.copy(chopinDegradeFast = checked) }
                }
            }

            // ---- 安全策略编辑/发布/回滚 ----
            SectionCard("安全策略（严格 JSON；本地发布/回滚，内核应用待 feature 19）") {
                val policyState = state.policyState
                if (policyState == null) {
                    Text("策略状态尚未加载。")
                } else {
                    Text("已发布本地：v${policyState.published.version}；草稿：v${policyState.draft.version}；上一稳定：${policyState.lastGood?.let { "v${it.version}" } ?: "无"}")
                    Text("本地待内核应用标记 pendingKernelApply=${policyState.pendingKernelApply}；内核应用状态：待 feature 19（未应用/未回滚），不会显示成已生效。")
                    Text("UID 绑定：策略按 UID 匹配；发布/恢复/本地动作前重新解析当前用户 UID。重装/更新/多用户后必须重新解析并发布。", style = MaterialTheme.typography.bodySmall)
                    Text("已发布策略绑定：", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                    BindingList(state.publishedBindings)
                    Text("草稿策略绑定（最近校验）：", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                    BindingList(state.draftBindings)
                    if (state.draftJsonDirty) Text("草稿 JSON 已修改但尚未校验；发布前会重新严格校验结构/版本/UID 绑定。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    state.draftJsonErrors.forEach { Text("校验错误：$it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = state.draftJson,
                        onValueChange = viewModel::onDraftJsonChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("草稿策略 JSON（严格 schema=1；未知字段/枚举/超 64KiB 会被拒绝）") },
                        enabled = editingEnabled,
                        minLines = 10,
                        maxLines = 22,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = viewModel::validateDraft, enabled = editingEnabled) { Text("校验草稿") }
                        Button(onClick = viewModel::publishDraft, enabled = editingEnabled) { Text("发布草稿（本地）") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = viewModel::rollbackToLastGood, enabled = editingEnabled && policyState.lastGood != null) {
                            Text("回滚上一稳定（本地）")
                        }
                        OutlinedButton(onClick = { importPolicyLauncher.launch(arrayOf("*/*")) }, enabled = editingEnabled) { Text("导入到草稿") }
                        OutlinedButton(onClick = { exportPolicyLauncher.launch("nyx-policy.json") }, enabled = !state.busy) { Text("导出已发布") }
                    }
                    Text("回滚仅使用本地 lastGood；回滚后 lastGood 清空、pendingKernelApply=true，需重新发布；不伪称内核已回滚。", style = MaterialTheme.typography.bodySmall)
                    Text("发布：严格校验通过才替换本地 published，旧 published 记为 lastGood；非法输入不会覆盖当前稳定策略；内核仍待 feature 19。", style = MaterialTheme.typography.bodySmall)
                    Text("动作支持：revoke_su / umount_modules 为管理器可执行（仅未来授权/模块挂载视图）；audit_only 本地记录；hide_loaded_modules / restore_view / disable_hooks / snapshot / clean 待内核。", style = MaterialTheme.typography.bodySmall)
                }
            }

            // ---- 启动入口/别名 ----
            SectionCard("启动图标隐藏与别名恢复（真实本地）") {
                val actual = state.launcher
                Text("真实启动入口（包管理器回读）：${actual?.actualMode?.let { NyxLauncherManager.displayNameFor(it) } ?: "不一致/未知"}")
                Text("已启用别名：${actual?.enabledAliases?.joinToString().orEmpty().ifBlank { "无（图标隐藏）" }}", style = MaterialTheme.typography.bodySmall)
                actual?.note?.takeIf { it.isNotBlank() }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text("配置 launcherMode=${state.config.launcherMode}；包名/application label/应用内界面不改变，仅 5 个预声明静态别名与人可读入口标签；不支持运行时任意改名或伪装。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceButton("Nyx", state.config.launcherMode == LauncherMode.DEFAULT && actual?.actualMode == LauncherMode.DEFAULT, enabled = !state.busy) {
                        viewModel.setLauncherMode(LauncherMode.DEFAULT)
                    }
                    ChoiceButton("工具箱", state.config.launcherMode == LauncherMode.TOOLS && actual?.actualMode == LauncherMode.TOOLS, enabled = !state.busy) {
                        viewModel.setLauncherMode(LauncherMode.TOOLS)
                    }
                    ChoiceButton("设备信息", state.config.launcherMode == LauncherMode.DEVICE && actual?.actualMode == LauncherMode.DEVICE, enabled = !state.busy) {
                        viewModel.setLauncherMode(LauncherMode.DEVICE)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceButton("备份与恢复", state.config.launcherMode == LauncherMode.BACKUP && actual?.actualMode == LauncherMode.BACKUP, enabled = !state.busy) {
                        viewModel.setLauncherMode(LauncherMode.BACKUP)
                    }
                    ChoiceButton("系统诊断", state.config.launcherMode == LauncherMode.DIAGNOSTICS && actual?.actualMode == LauncherMode.DIAGNOSTICS, enabled = !state.busy) {
                        viewModel.setLauncherMode(LauncherMode.DIAGNOSTICS)
                    }
                }
                OutlinedButton(onClick = { pendingLauncherMode = LauncherMode.HIDDEN }, enabled = !state.busy) {
                    Text("隐藏启动图标（可恢复）")
                }
                if (actual?.hidden == true) {
                    Text("当前无桌面启动图标；仍可通过救援码/ADB/本页恢复。", color = MaterialTheme.colorScheme.error)
                }
                Text("恢复：${me.weishu.kernelsu.data.nyx.NYX_RECOVERY_DIAL_CODE}（部分 MIUI 拨号器不会发送 secret code）；ADB：${NyxLauncherManager.RECOVERY_ADB}", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = viewModel::restoreLauncherDefault, enabled = !state.busy) { Text("恢复默认启动入口（Nyx）") }
                Text("隐藏图标不会隐藏包/设置项/最近任务；应用名仍为 Nyx。", style = MaterialTheme.typography.bodySmall)
            }

            // ---- 自检 ----
            SectionCard("只读自检（真实扫描；不写内核）") {
                val result = state.selfCheck
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::runSelfCheck, enabled = !state.busy) { Text("运行自检") }
                }
                if (result == null) {
                    Text("尚未运行；扫描 kallsyms/modules/SELinux/AVC/mountinfo/tracefs 等只读信息，并汇总启动安全 BLOCKED、待内核项与本地风险。")
                } else {
                    Text("结果：${result.summary}", fontWeight = FontWeight.Medium)
                    result.findings.forEach { finding ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("[${finding.severity}] ${finding.title}", fontWeight = FontWeight.Medium)
                                Text(finding.detail, style = MaterialTheme.typography.bodySmall)
                                finding.fix?.let { fix ->
                                    OutlinedButton(onClick = { viewModel.applySelfCheckFix(fix) }, enabled = editingEnabled) {
                                        Text(when (fix) {
                                            SelfCheckFix.DISABLE_DEBUG_MODE -> "修复：切回 normal 模式"
                                            SelfCheckFix.DISABLE_DYNAMIC_HOOK_UNLOAD -> "修复：关闭动态钩子卸载预设"
                                        })
                                    }
                                }
                            }
                        }
                    }
                    result.scan.forEach { line ->
                        Text("${line.label}：${line.value}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // ---- 运行时/内核只读探测 ----
            SectionCard("运行时与内核只读探测") {
                val runtime = state.runtime
                if (runtime == null) {
                    Text("暂无探测结果。")
                } else {
                    Text("root：${if (runtime.rootAvailable) "可用" else "不可用"}；管理器已授权：${runtime.managerAuthorized}；管理器版本：${runtime.managerVersion}")
                    Text("内核：${runtime.kernelRelease.ifBlank { "未知" }}；ksud：${runtime.ksudVersion.ifBlank { "未知" }}；ksud nyx 探测：${runtime.ksudNyxProbe.ifBlank { "无" }}；nyx 接口：${if (runtime.nyxInterfaceDetected) "检测到" else "未检测到"}")
                    Text("签名信息：${if (runtime.signing != null) "已读取" else "未读取"}；检测时间：${formatTime(runtime.checkedAt)}", style = MaterialTheme.typography.bodySmall)
                    val features = runtime.kernel?.features.orEmpty()
                    if (features.isNotEmpty()) {
                        Text("内核 feature 只读检测（管理器已接入项只有 ${NyxKernelContract.managerConnectedFeatureIds.sorted().joinToString()}；17–36/38 均未接入，37 BLOCKED）：", style = MaterialTheme.typography.bodySmall)
                        features.forEach { feature ->
                            Text("${feature.id} ${feature.label} → ${feature.status}${if (feature.managerConnected) "（管理器已接入）" else "（管理器未接入；仅只读 feature check）"}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("注意：feature check 只反映内核/接口答复，不代表这些增强已由管理器执行或内核已应用策略。", style = MaterialTheme.typography.bodySmall)
                }
            }

            // ---- 风险分级 ----
            SectionCard("风险分级（本页展示约定）") {
                Text("HIGH：启动安全 BLOCKED；clean 全局范围；nova 实验档；debug 模式；动态钩子卸载；自动执行本地策略动作；gate 请求。")
                Text("MEDIUM：自动降级、瞬时快照、热加载、sysfs 过滤、ptrace、printk、Chopin 自动保守（内核未接入）。")
                Text("LOW：仅管理器本地预设/只读探测/私有审计。所有内核项当前均为待内核/未执行，不属于已生效风险。", style = MaterialTheme.typography.bodySmall)
            }

            // ---- 一键关闭 / 救援 ----
            SectionCard("一键关闭全部新增增强 / gate 请求 / 救援") {
                if (gateActive) {
                    Text("gate 请求已记录于 ${state.config.gateOffRequestedAt?.let { formatTime(it) }}；本地新增增强均已关闭；内核 gate 待 feature 36（未关闭内核）。恢复自动救援快照会清除本地请求（内核 gate 仍需重新请求）。", color = MaterialTheme.colorScheme.error)
                } else {
                    Text("一键关闭会先保存自动救援快照，再关闭本地新增增强/自动触发/最小暴露/模式/Chopin 自动保守并恢复默认入口；策略内容不改；只记录 gate 请求，内核 gate 待 feature 36，绝不伪造内核已关闭。")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { confirmGateOff = true }, enabled = !state.busy && !gateActive) { Text("一键关闭全部新增增强") }
                    OutlinedButton(onClick = viewModel::restoreAutoSnapshot, enabled = !state.busy && state.autoSnapshotAvailable) { Text("恢复自动救援快照") }
                }
                Text("自动救援快照：${if (state.autoSnapshotAvailable) "存在（仅本地）" else "无"}。恢复快照会把自动降级/快照/本地动作强制关闭、清除本地 gate 请求，并令策略 pendingKernelApply=true（需重新发布）；不会自动重新开启自动增强。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { importRescueLauncher.launch(arrayOf("*/*")) }, enabled = !state.busy) { Text("导入救援快照") }
                    OutlinedButton(onClick = { exportRescueLauncher.launch("nyx-rescue.json") }, enabled = !state.busy) { Text("导出救援快照") }
                }
                Text("救援快照上限 512 KiB；导入需通过严格解析 + 结构校验 + 已发布/上一稳定策略 UID 绑定校验；不导出审计，不伪造内核状态。启动安全 BLOCKED，自动禁用/失败计数不可用。", style = MaterialTheme.typography.bodySmall)
            }

            // ---- 私有审计 ----
            SectionCard("本地私有审计（真实；仅管理器存储）") {
                Text("共 ${state.audit.size} 条；仅保存管理器动作/触发/本地动作结果；内核触发审计待 feature 22。最多 200 条，不上传。", style = MaterialTheme.typography.bodySmall)
                val entries = state.audit.sortedByDescending { it.time }.take(30)
                if (entries.isEmpty()) {
                    Text("暂无审计记录。")
                } else {
                    entries.forEach { entry ->
                        Text("${formatTime(entry.time)} [${entry.source.displayName}] ${entry.action} → ${entry.result}", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                        Text(
                            buildString {
                                if (entry.packageName.isNotBlank()) append("${entry.packageName} ")
                                if (entry.uid != 0) append("uid=${entry.uid} ")
                                append(entry.detail)
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                TextButton(onClick = viewModel::clearAudit, enabled = !state.busy) { Text("清空本地审计（会记一条清空审计）") }
            }

            Text("管理器本地真实能力：检测器状态读取/触发、本地 revoke_su/umount_modules、审计、入口别名、救援快照、策略本地发布/回滚。内核 clean/snapshot/policy/门禁等仅保存预设并显示待内核，不伪称生效。", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmGateOff) {
        AlertDialog(
            onDismissRequest = { confirmGateOff = false },
            title = { Text("确认一键关闭全部新增增强？") },
            text = { Text("将保存自动救援快照并关闭本地所有新增增强预设、自动触发、最小暴露与 Chopin 自动保守，恢复默认启动入口。策略内容不改；只记录 gate 请求（内核 gate 待 feature 36，不会真正关闭内核）；不会删除审计。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmGateOff = false
                    viewModel.gateOffAll()
                }) { Text("确认关闭（本地）") }
            },
            dismissButton = { TextButton(onClick = { confirmGateOff = false }) { Text("取消") } },
        )
    }
    if (pendingLauncherMode != null) {
        val mode = pendingLauncherMode
        AlertDialog(
            onDismissRequest = { pendingLauncherMode = null },
            title = { Text("隐藏启动图标？") },
            text = { Text("所有桌面启动别名将被禁用；应用仍保留在设置/最近任务。恢复方式：*#*#6969#*#*（部分 MIUI 可能不发送）、ADB 启动 MainActivity、或本页“恢复默认启动入口”。包名/应用名/应用内界面不变。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingLauncherMode = null
                    if (mode != null) viewModel.setLauncherMode(mode)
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
            text = { Text("将覆盖本地配置与策略（强制关闭自动增强、清除本地 gate 请求、策略待重新发布）；会重启默认/指定启动入口。文件必须通过严格解析、结构校验、已发布/上一稳定策略 UID 绑定校验；非法文件不会改变当前状态。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingRescueUri = null
                    if (uri != null) viewModel.importRescue(uri)
                }) { Text("导入并应用") }
            },
            dismissButton = { TextButton(onClick = { pendingRescueUri = null }) { Text("取消") } },
        )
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
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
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
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time))
