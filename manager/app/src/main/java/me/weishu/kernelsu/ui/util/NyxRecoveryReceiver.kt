package me.weishu.kernelsu.ui.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import me.weishu.kernelsu.data.nyx.AuditEntry
import me.weishu.kernelsu.data.nyx.AuditSource
import me.weishu.kernelsu.data.nyx.LauncherMode
import me.weishu.kernelsu.data.nyx.NYX_RECOVERY_DIAL_CODE
import me.weishu.kernelsu.data.nyx.NYX_RECOVERY_SECRET_HOST
import me.weishu.kernelsu.data.nyx.NyxLauncherManager
import me.weishu.kernelsu.data.nyx.NyxStore
import me.weishu.kernelsu.ui.MainActivity
import java.util.UUID

/**
 * 启动图标恢复入口：`*#*#6969#*#*` (android_secret_code host=6969)。
 *
 * - 只做两件事：恢复默认启动别名（.NyxLauncher）+ 尝试打开 MainActivity；
 * - 只写 launcherMode=DEFAULT 与一条私有审计；不修改 gate/策略/内核，不申请 root；
 * - receiver 必须保持 exported=true 且不被别名切换禁用；MIUI/部分拨号器不会发送 secret code，
 *   此时用 `adb shell am start -n com.nyx.manager/me.weishu.kernelsu.ui.MainActivity`
 *   或在仍可打开的应用内使用恢复按钮。
 */
class NyxRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.provider.Telephony.SECRET_CODE") return
        if (intent.data?.host != NYX_RECOVERY_SECRET_HOST) return

        val appContext = context.applicationContext
        val store = NyxStore(appContext)
        val launcher = NyxLauncherManager(appContext)
        val result = launcher.apply(LauncherMode.DEFAULT)
        var configSaved = false
        if (result.ok) {
            val config = store.loadConfig()
            if (config.launcherMode != LauncherMode.DEFAULT) {
                val saveErrors = store.saveConfig(config.copy(launcherMode = LauncherMode.DEFAULT))
                configSaved = saveErrors.isEmpty()
            } else {
                configSaved = true
            }
        }

        var launchDetail = ""
        val launchOk = runCatching {
            val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            appContext.startActivity(launchIntent)
        }.fold(
            onSuccess = { true },
            onFailure = { error ->
                launchDetail = "；打开 MainActivity 失败（${error.message ?: error.javaClass.simpleName}），请用 ADB 或应用内入口"
                false
            },
        )

        val detail = buildString {
            append("救援码 $NYX_RECOVERY_DIAL_CODE：${result.message}")
            if (result.ok) {
                append(if (configSaved) "；launcherMode=DEFAULT 已保存" else "；launcherMode 配置保存失败")
            }
            if (launchOk) append("；已尝试打开 MainActivity")
            append(launchDetail)
            append("。未修改 gate/策略/内核。")
        }
        runCatching {
            store.appendAudit(
                AuditEntry(
                    id = UUID.randomUUID().toString(),
                    time = System.currentTimeMillis(),
                    source = AuditSource.MANAGER,
                    action = "recovery_secret_code",
                    result = if (result.ok && launchOk) "recovered" else "partial_or_failed",
                    detail = detail,
                ),
            )
        }
    }
}
