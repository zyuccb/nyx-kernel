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
 * 管理器本地检测器触发逻辑：
 * - 只有显式设为 LOCAL_POLICY 且已发布策略存在同包名 BLACK 目标（执行时仍校验 UID 绑定）的检测器才会执行本地动作；
 * - 仅由管理器进程中的前台监测服务驱动；服务/进程不在时不会触发，没有开机自启，也不存在内核自检；
 * - 动作只用既有 Natives profile API（revoke_su/umount_modules）或纯本地 audit_only，绝不伪造内核效果；
 * - 触发/结束按 episode 记录，避免每个轮询周期重复写审计；服务重启会丢失内存状态（重复记录可接受）。
 */
class NyxTriggerEngine(context: Context) {
    private val appContext = context.applicationContext
    private val store = NyxStore(appContext)
    private val executor = NyxLocalPolicyExecutor(appContext)
    private val activeTriggerPackages = linkedSetOf<String>()
    private val activeObservedPackages = linkedSetOf<String>()

    fun reset() {
        activeTriggerPackages.clear()
        activeObservedPackages.clear()
    }

    suspend fun onStatuses(
        config: NyxControlConfig,
        policy: PolicyDocument,
        statuses: List<DetectorStatus>,
        now: Long = System.currentTimeMillis(),
    ): TriggerTick {
        val modes = config.detectors.associate { it.packageName to it.mode }
        val triggerEnabled = config.localTriggerDetectors.isNotEmpty()
        val triggered = statuses.filter {
            it.triggered && modes[it.packageName] == DetectorMode.LOCAL_POLICY
        }
        val observed = statuses.filter {
            it.triggered && modes[it.packageName] == DetectorMode.OBSERVE
        }
        if (!triggerEnabled || !config.localPolicyActionsEnabled) {
            activeTriggerPackages.clear()
            activeObservedPackages.clear()
            return TriggerTick(
                triggered = triggered,
                summary = if (!triggerEnabled) {
                    "没有“触发本地策略”模式的检测器：不执行本地动作"
                } else {
                    "配置未派生本地动作开关：不执行本地动作"
                },
            )
        }

        val newEntries = ArrayList<AuditEntry>()
        val localOutcomes = ArrayList<LocalActionOutcome>()

        val currentTrigger = triggered.map { it.packageName }.toSet()
        val endedTrigger = activeTriggerPackages.filter { it !in currentTrigger }
        val startedTrigger = triggered.filter { it.packageName !in activeTriggerPackages }
        activeTriggerPackages.clear()
        activeTriggerPackages.addAll(currentTrigger)

        val currentObserved = observed.map { it.packageName }.toSet()
        val endedObserved = activeObservedPackages.filter { it !in currentObserved }
        val startedObserved = observed.filter { it.packageName !in activeObservedPackages }
        activeObservedPackages.clear()
        activeObservedPackages.addAll(currentObserved)

        endedTrigger.forEach { pkg ->
            append(
                AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = now,
                    source = AuditSource.MANAGER,
                    action = "detector_trigger_end",
                    packageName = pkg,
                    result = "detector_stopped",
                    detail = "检测器已不在运行/前台，本次本地触发窗口结束。",
                ),
                newEntries,
            )
        }
        startedTrigger.forEach { status ->
            val pkg = status.packageName
            append(
                AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = now,
                    source = AuditSource.MANAGER,
                    action = "detector_trigger",
                    packageName = pkg,
                    uid = status.uid ?: 0,
                    result = "triggered",
                    detail = "${status.triggerReason}；模式=local_policy；仅管理器进程/监测服务在线时记录。",
                ),
                newEntries,
            )

            val target = policy.targets.firstOrNull {
                it.packageName == pkg && it.list == PolicyList.BLACK
            }
            val template = target?.let { t -> policy.templates.firstOrNull { it.id == t.template } }
            when {
                target == null || template == null -> append(
                    AuditEntry(
                        id = UUID.randomUUID().toString(),
                        time = now,
                        source = AuditSource.MANAGER,
                        action = "local_actions_skipped",
                        packageName = pkg,
                        uid = status.uid ?: 0,
                        result = "no_black_target",
                        detail = "已发布策略中未找到与检测器包名匹配的 BLACK 目标/模板；未执行本地动作。",
                    ),
                    newEntries,
                )

                !config.localPolicyActionsEnabled -> append(
                    AuditEntry(
                        id = UUID.randomUUID().toString(),
                        time = now,
                        source = AuditSource.MANAGER,
                        action = "local_actions_skipped",
                        packageName = pkg,
                        uid = status.uid ?: 0,
                        result = "local_disabled",
                        detail = "本地策略动作未开启（localPolicyActionsEnabled=false）；未执行本地动作。",
                    ),
                    newEntries,
                )

                else -> executor.execute(config, policy, target).forEach { outcome ->
                    localOutcomes.add(outcome)
                    append(
                        AuditEntry(
                            id = UUID.randomUUID().toString(),
                            time = now,
                            source = AuditSource.MANAGER,
                            action = "local_action:${outcome.action.name.lowercase()}",
                            packageName = outcome.packageName,
                            uid = outcome.uid,
                            result = outcome.status.name.lowercase(),
                            detail = "${outcome.status.displayName}：${outcome.detail}",
                        ),
                        newEntries,
                    )
                }
            }
        }

        endedObserved.forEach { pkg ->
            append(
                AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = now,
                    source = AuditSource.MANAGER,
                    action = "detector_observe_end",
                    packageName = pkg,
                    result = "detector_stopped",
                    detail = "仅观察检测器已不在运行/前台，本次观察窗口结束。",
                ),
                newEntries,
            )
        }
        startedObserved.forEach { status ->
            append(
                AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = now,
                    source = AuditSource.MANAGER,
                    action = "detector_observed",
                    packageName = status.packageName,
                    uid = status.uid ?: 0,
                    result = "observed",
                    detail = "${status.triggerReason}；模式=observe；只记录，不执行任何动作。",
                ),
                newEntries,
            )
        }

        val hits = triggered.size + observed.size
        val summary = when {
            hits == 0 -> "监测中：无检测器命中"
            triggered.isEmpty() -> "仅观察命中 ${observed.size}：${observed.joinToString("、") { it.label }}（未执行本地动作）"
            observed.isEmpty() -> "触发命中 ${triggered.size}：${triggered.joinToString("、") { it.label }}（结果见审计）"
            else -> "触发命中 ${triggered.size}：${triggered.joinToString("、") { it.label }}；仅观察命中 ${observed.size}（未执行本地动作）"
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
