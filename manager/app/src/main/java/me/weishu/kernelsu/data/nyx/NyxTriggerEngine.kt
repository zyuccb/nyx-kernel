package me.weishu.kernelsu.data.nyx

import android.content.Context
import java.util.UUID

data class TriggerTick(
    val triggered: List<DetectorStatus> = emptyList(),
    val localOutcomes: List<LocalActionOutcome> = emptyList(),
    val newAudit: List<AuditEntry> = emptyList(),
    val summary: String = "",
)

/**
 * 管理器监测触发逻辑（D-2）：
 * - 仅当显式开启自动降级/瞬时快照时才会触发；silentDegradeEnabled 默认 false；
 * - 仅由管理器进程（前台服务）驱动；管理器/服务不在时不会触发，也没有内核自检；
 * - 内核 clean/snapshot/策略动作未接入 → 只记录“待内核”，不伪造效果；TTL 兜底待内核；
 * - 本地真实动作仅在 silentDegradeEnabled && localPolicyActionsEnabled 且管理器已授权、绑定有效时执行；
 * - 触发/结束按 episode 记录，避免每个轮询周期重复写审计；服务重启会丢失内存状态（重复记录可接受）。
 */
class NyxTriggerEngine(context: Context) {
    private val appContext = context.applicationContext
    private val store = NyxStore(appContext)
    private val executor = NyxLocalPolicyExecutor(appContext)
    private val activePackages = linkedSetOf<String>()

    fun reset() {
        activePackages.clear()
    }

    suspend fun onStatuses(
        config: NyxControlConfig,
        policy: PolicyDocument,
        statuses: List<DetectorStatus>,
        now: Long = System.currentTimeMillis(),
    ): TriggerTick {
        val autoEnabled = config.silentDegradeEnabled || config.transientSnapshotEnabled
        if (config.gateOffRequestedAt != null || !autoEnabled) {
            activePackages.clear()
            return TriggerTick(
                triggered = statuses.filter { it.triggered },
                summary = if (config.gateOffRequestedAt != null) {
                    "已记录 gate-off 请求：自动触发已停止"
                } else {
                    "自动降级/快照未开启：仅只读监测，不触发"
                },
            )
        }

        val triggered = statuses.filter { it.triggered }
        val currentPackages = triggered.map { it.packageName }.toSet()
        val ended = activePackages.filter { it !in currentPackages }
        val started = triggered.filter { it.packageName !in activePackages }
        activePackages.clear()
        activePackages.addAll(currentPackages)

        val newEntries = ArrayList<AuditEntry>()
        val localOutcomes = ArrayList<LocalActionOutcome>()

        ended.forEach { pkg ->
            val entry = AuditEntry(
                id = UUID.randomUUID().toString(),
                time = now,
                source = AuditSource.MANAGER,
                action = "detector_trigger_end",
                packageName = pkg,
                result = "detector_stopped",
                detail = "检测器已不在运行/前台，本次触发窗口结束。内核 clean 的 TTL 兜底/自动恢复待内核（feature 18）；管理器不会伪造 restore_view。",
            )
            append(entry, newEntries)
        }

        started.forEach { status ->
            val pkg = status.packageName
            val uid = status.uid ?: 0
            val triggerEntry = AuditEntry(
                id = UUID.randomUUID().toString(),
                time = now,
                source = AuditSource.MANAGER,
                action = "detector_trigger",
                packageName = pkg,
                uid = uid,
                result = "triggered",
                detail = "${status.triggerReason}；silentDegrade=${config.silentDegradeEnabled}，snapshot=${config.transientSnapshotEnabled}，" +
                    "本地策略动作=${config.localPolicyActionsEnabled}；内核 clean/snapshot/策略执行待内核（未执行），TTL 兜底待内核。" +
                    "仅管理器进程/监测服务在线时触发。",
            )
            append(triggerEntry, newEntries)

            val target = policy.targets.firstOrNull {
                it.packageName == pkg && it.list == PolicyList.BLACK
            }
            val template = target?.let { t -> policy.templates.firstOrNull { it.id == t.template } }

            if (target == null || template == null) {
                val entry = AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = now,
                    source = AuditSource.MANAGER,
                    action = "local_actions_skipped",
                    packageName = pkg,
                    uid = uid,
                    result = "no_black_target",
                    detail = "已发布策略中未找到与检测器包名匹配的黑名单目标/模板；未执行本地策略动作。内核 clean 待内核。",
                )
                append(entry, newEntries)
            } else {
                val pendingActions = template.actions.filter { it.pendingKernel }
                if (pendingActions.isNotEmpty()) {
                    val entry = AuditEntry(
                        id = UUID.randomUUID().toString(),
                        time = now,
                        source = AuditSource.MANAGER,
                        action = "kernel_actions_pending",
                        packageName = pkg,
                        uid = uid,
                        result = "pending_kernel",
                        detail = "内核未接入，未执行：${pendingActions.joinToString(", ") { it.name.lowercase() }}（template=${template.id}）。" +
                            "不会把这些记为已应用。",
                    )
                    append(entry, newEntries)
                }
                val localEligible = config.silentDegradeEnabled && config.localPolicyActionsEnabled
                if (localEligible) {
                    val outcomes = executor.execute(config, policy, target)
                    outcomes.forEach { outcome ->
                        localOutcomes.add(outcome)
                        val entry = AuditEntry(
                            id = UUID.randomUUID().toString(),
                            time = now,
                            source = AuditSource.MANAGER,
                            action = "local_action:${outcome.action.name.lowercase()}",
                            packageName = outcome.packageName,
                            uid = outcome.uid,
                            result = outcome.status.name.lowercase(),
                            detail = "${outcome.status.displayName}：${outcome.detail}",
                        )
                        append(entry, newEntries)
                    }
                } else {
                    val why = when {
                        !config.silentDegradeEnabled -> "silentDegradeEnabled=false"
                        !config.localPolicyActionsEnabled -> "localPolicyActionsEnabled=false"
                        else -> "未满足本地动作条件"
                    }
                    val entry = AuditEntry(
                        id = UUID.randomUUID().toString(),
                        time = now,
                        source = AuditSource.MANAGER,
                        action = "local_actions_skipped",
                        packageName = pkg,
                        uid = uid,
                        result = "local_disabled",
                        detail = "本地策略动作未执行（$why）；仅记录触发；revoke_su/umount_modules 需要用户显式开启自动降级与本地动作，audit_only 仅在本地动作开启时记录。",
                    )
                    append(entry, newEntries)
                }
            }
        }

        val summary = when {
            triggered.isEmpty() -> "监测中：无检测器命中"
            else -> "命中 ${triggered.size}：${triggered.joinToString("、") { it.label }}（内核动作待接入/仅本地动作）"
        }
        return TriggerTick(
            triggered = triggered,
            localOutcomes = localOutcomes,
            newAudit = newEntries,
            summary = summary,
        )
    }

    private fun append(entry: AuditEntry, target: MutableList<AuditEntry>) {
        store.appendAudit(entry)
        target.add(entry)
    }
}
