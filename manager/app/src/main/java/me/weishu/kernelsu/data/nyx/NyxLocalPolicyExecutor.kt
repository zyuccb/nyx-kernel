package me.weishu.kernelsu.data.nyx

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.ui.util.getFeatureStatus

enum class LocalActionStatus {
    EXECUTED,
    REFUSED,
    FAILED,
    PENDING_KERNEL,
}

val LocalActionStatus.displayName: String
    get() = when (this) {
        LocalActionStatus.EXECUTED -> "已执行（回读验证）"
        LocalActionStatus.REFUSED -> "已拒绝"
        LocalActionStatus.FAILED -> "失败/无法确认"
        LocalActionStatus.PENDING_KERNEL -> "待内核（未执行）"
    }

data class LocalActionOutcome(
    val action: PolicyAction,
    val packageName: String,
    val uid: Int,
    val status: LocalActionStatus,
    val detail: String,
)

/**
 * 管理器侧真实动作执行器（D-5）：
 * - 只有 revoke_su / umount_modules 调用既有 Natives profile API；audit_only 只记录；
 * - 其他动作一律返回 PENDING_KERNEL，不伪造；
 * - 执行前重新解析包↔UID 并确认仍在绑定列表；管理器未授权/绑定失效/内核特性不支持则拒绝；
 * - revoke_su 只影响未来 su 授权，不终止当前 root 会话；umount_modules 只影响模块挂载视图，
 *   不隐藏已加载模块、不卸载现有挂载；两者均回读验证，失败如实报 FAILED/REFUSED。
 */
class NyxLocalPolicyExecutor(context: Context) {
    private val appContext = context.applicationContext
    private val store = NyxStore(appContext)

    suspend fun execute(
        config: NyxControlConfig,
        policy: PolicyDocument,
        target: PolicyTarget,
    ): List<LocalActionOutcome> = withContext(Dispatchers.IO) {
        if (target.list != PolicyList.BLACK) return@withContext emptyList()
        val template = policy.templates.firstOrNull { it.id == target.template }
            ?: return@withContext listOf(
                LocalActionOutcome(
                    action = PolicyAction.AUDIT_ONLY,
                    packageName = target.packageName,
                    uid = target.uids.firstOrNull() ?: 0,
                    status = LocalActionStatus.REFUSED,
                    detail = "目标未绑定有效模板（${target.template ?: "null"}）；本地动作未执行。",
                ),
            )
        val uid = target.uids.firstOrNull() ?: 0
        fun refuseAll(detail: String): List<LocalActionOutcome> = template.actions.map { action ->
            LocalActionOutcome(
                action = action,
                packageName = target.packageName,
                uid = uid,
                status = if (action.managerSideSupported) LocalActionStatus.REFUSED else LocalActionStatus.PENDING_KERNEL,
                detail = if (action.managerSideSupported) detail else "待内核（未执行）：${action.displayName}",
            )
        }

        if (!config.localPolicyActionsEnabled) {
            return@withContext refuseAll("管理器本地策略动作未开启（localPolicyActionsEnabled=false）；未执行。")
        }
        if (config.gateOffRequestedAt != null) {
            return@withContext refuseAll("已记录 gate-off 请求；自动执行已停止，未执行。")
        }
        if (target.packageName == appContext.packageName) {
            return@withContext refuseAll("拒绝对管理器自身执行本地 profile 动作。")
        }
        val resolution = store.resolvePackage(target.packageName)
        if (resolution.uid == null) {
            return@withContext refuseAll(
                "执行前 UID 重解析失败：${resolution.reason.ifBlank { "未安装或当前用户不可见" }}；未执行。",
            )
        }
        if (resolution.uid !in target.uids) {
            return@withContext refuseAll(
                "执行前 UID 绑定失效：策略 ${target.uids.joinToString()}，当前 ${resolution.uid}（${resolution.source}）；未执行。",
            )
        }
        val managerAuthorized = runCatching { Natives.isManager }.getOrDefault(false)
        if (!managerAuthorized) {
            return@withContext refuseAll("当前管理器未被内核授权（isManager=false）；未执行。")
        }

        val outcomes = ArrayList<LocalActionOutcome>()
        template.actions.forEach { action ->
            when (action) {
                PolicyAction.AUDIT_ONLY -> outcomes.add(
                    LocalActionOutcome(
                        action = action,
                        packageName = target.packageName,
                        uid = resolution.uid,
                        status = LocalActionStatus.EXECUTED,
                        detail = "仅记录本地私有审计；无内核动作。",
                    ),
                )

                PolicyAction.REVOKE_SU -> outcomes.add(executeRevokeSu(target.packageName, resolution.uid))
                PolicyAction.UMOUNT_MODULES -> outcomes.add(executeUmountModules(target.packageName, resolution.uid))
                else -> outcomes.add(
                    LocalActionOutcome(
                        action = action,
                        packageName = target.packageName,
                        uid = resolution.uid,
                        status = LocalActionStatus.PENDING_KERNEL,
                        detail = "待内核（未执行）：${action.displayName}；管理器不会伪造该动作。",
                    ),
                )
            }
        }
        outcomes
    }

    private fun executeRevokeSu(packageName: String, uid: Int): LocalActionOutcome {
        val current = runCatching { Natives.getAppProfile(packageName, uid) }.getOrElse { error ->
            return LocalActionOutcome(
                action = PolicyAction.REVOKE_SU,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.FAILED,
                detail = "读取 profile 失败：${error.message ?: error.javaClass.simpleName}；未执行。",
            )
        }
        if (!current.allowSu) {
            return LocalActionOutcome(
                action = PolicyAction.REVOKE_SU,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.EXECUTED,
                detail = "回读 allowSu=false（当前已无永久 su 授权，无需写入）；未影响现有 root 会话。",
            )
        }
        val write = runCatching { Natives.setAppProfile(current.copy(allowSu = false)) }
        val wrote = write.getOrNull() == true
        if (!wrote) {
            val why = write.exceptionOrNull()?.message ?: "setAppProfile 返回 false"
            return LocalActionOutcome(
                action = PolicyAction.REVOKE_SU,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.FAILED,
                detail = "写入 allowSu=false 失败：$why；未确认生效。",
            )
        }
        val verified = runCatching { Natives.getAppProfile(packageName, uid).allowSu }.getOrNull()
        return if (verified == false) {
            LocalActionOutcome(
                action = PolicyAction.REVOKE_SU,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.EXECUTED,
                detail = "已写入 allowSu=false 并回读确认；仅影响未来 su 授权，不终止当前 root 会话。",
            )
        } else {
            LocalActionOutcome(
                action = PolicyAction.REVOKE_SU,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.FAILED,
                detail = "写入返回成功，但回读 allowSu=${verified?.toString() ?: "失败"}；无法确认生效，请重试。",
            )
        }
    }

    private suspend fun executeUmountModules(packageName: String, uid: Int): LocalActionOutcome {
        val feature = runCatching { getFeatureStatus("kernel_umount") }.getOrDefault("unsupported")
        if (feature != "supported" && feature != "managed") {
            return LocalActionOutcome(
                action = PolicyAction.UMOUNT_MODULES,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.REFUSED,
                detail = "内核未报告 kernel_umount 支持（feature check=$feature），不写入以避免假成功。",
            )
        }
        val current = runCatching { Natives.getAppProfile(packageName, uid) }.getOrElse { error ->
            return LocalActionOutcome(
                action = PolicyAction.UMOUNT_MODULES,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.FAILED,
                detail = "读取 profile 失败：${error.message ?: error.javaClass.simpleName}；未执行。",
            )
        }
        if (current.umountModules) {
            return LocalActionOutcome(
                action = PolicyAction.UMOUNT_MODULES,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.EXECUTED,
                detail = "回读 umountModules=true（已开启模块挂载视图设置，无需写入）；不隐藏已加载模块。",
            )
        }
        val write = runCatching { Natives.setAppProfile(current.copy(umountModules = true)) }
        if (write.getOrNull() != true) {
            val why = write.exceptionOrNull()?.message ?: "setAppProfile 返回 false"
            return LocalActionOutcome(
                action = PolicyAction.UMOUNT_MODULES,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.FAILED,
                detail = "写入 umountModules=true 失败：$why；未确认生效。",
            )
        }
        val verified = runCatching { Natives.getAppProfile(packageName, uid).umountModules }.getOrNull()
        return if (verified == true) {
            LocalActionOutcome(
                action = PolicyAction.UMOUNT_MODULES,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.EXECUTED,
                detail = "已写入 umountModules=true 并回读确认；仅影响模块挂载视图，不隐藏已加载模块、不卸载现有挂载。",
            )
        } else {
            LocalActionOutcome(
                action = PolicyAction.UMOUNT_MODULES,
                packageName = packageName,
                uid = uid,
                status = LocalActionStatus.FAILED,
                detail = "写入返回成功，但回读 umountModules=${verified?.toString() ?: "失败"}；无法确认生效，请重试。",
            )
        }
    }
}
