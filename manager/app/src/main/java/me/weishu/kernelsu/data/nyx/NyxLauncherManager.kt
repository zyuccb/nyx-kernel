package me.weishu.kernelsu.data.nyx

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

data class LauncherState(
    val actualMode: LauncherMode? = LauncherMode.DEFAULT,
    val enabledAliases: List<String> = emptyList(),
    val hidden: Boolean = false,
    val note: String = "",
)

data class LauncherApplyResult(
    val ok: Boolean,
    val message: String,
    val state: LauncherState,
)

/**
 * 启动入口别名管理：
 * - 仅 5 个预声明静态 activity-alias（Nyx/工具箱/设备信息/备份与恢复/系统诊断）+ hidden=全部禁用；
 * - 不改变包名、applicationId、application label，不支持运行时任意改名/伪装成其他应用；
 * - 别名只影响桌面入口显示名/入口，点击后进入同一 MainActivity（不做子页面路由）；
 * - 每次切换都启用目标别名再禁用其他，随后回读包管理器状态校验；失败不改配置、如实报错；
 * - 恢复路径：仪表盘内按钮、`*#*#6969#*#*`（部分 MIUI 拨号器不发送 secret code）、ADB 启动 MainActivity。
 */
class NyxLauncherManager(context: Context) {
    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager

    companion object {
        const val NAMESPACE = "me.weishu.kernelsu"
        const val ALIAS_DEFAULT = "NyxLauncher"
        const val ALIAS_TOOLS = "NyxLauncherTools"
        const val ALIAS_DEVICE = "NyxLauncherDevice"
        const val ALIAS_BACKUP = "NyxLauncherBackup"
        const val ALIAS_DIAGNOSTICS = "NyxLauncherDiagnostics"

        val ALL_ALIASES = listOf(
            ALIAS_DEFAULT, ALIAS_TOOLS, ALIAS_DEVICE, ALIAS_BACKUP, ALIAS_DIAGNOSTICS,
        )

        fun aliasFor(mode: LauncherMode): String? = when (mode) {
            LauncherMode.DEFAULT -> ALIAS_DEFAULT
            LauncherMode.TOOLS -> ALIAS_TOOLS
            LauncherMode.DEVICE -> ALIAS_DEVICE
            LauncherMode.BACKUP -> ALIAS_BACKUP
            LauncherMode.DIAGNOSTICS -> ALIAS_DIAGNOSTICS
            LauncherMode.HIDDEN -> null
        }

        fun modeForAlias(alias: String): LauncherMode? = when (alias) {
            ALIAS_DEFAULT -> LauncherMode.DEFAULT
            ALIAS_TOOLS -> LauncherMode.TOOLS
            ALIAS_DEVICE -> LauncherMode.DEVICE
            ALIAS_BACKUP -> LauncherMode.BACKUP
            ALIAS_DIAGNOSTICS -> LauncherMode.DIAGNOSTICS
            else -> null
        }

        fun displayNameFor(mode: LauncherMode): String = when (mode) {
            LauncherMode.DEFAULT -> "Nyx"
            LauncherMode.TOOLS -> "工具箱"
            LauncherMode.DEVICE -> "设备信息"
            LauncherMode.BACKUP -> "备份与恢复"
            LauncherMode.DIAGNOSTICS -> "系统诊断"
            LauncherMode.HIDDEN -> "隐藏启动图标"
        }

        const val RECOVERY_ADB = "adb shell am start -n com.nyx.manager/me.weishu.kernelsu.ui.MainActivity"
    }

    private fun componentName(alias: String): ComponentName =
        ComponentName(appContext.packageName, "$NAMESPACE.$alias")

    private fun declaredEnabled(alias: String): Boolean = alias == ALIAS_DEFAULT

    private fun effectiveEnabled(alias: String): Boolean {
        val component = componentName(alias)
        return when (pm.getComponentEnabledSetting(component)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
            else -> declaredEnabled(alias)
        }
    }

    /** 读取真实（包管理器）启动入口状态；不依赖配置文件，避免“配置已写但实际隐藏/失败”的假象。 */
    fun readState(): LauncherState {
        val enabled = runCatching { ALL_ALIASES.filter { effectiveEnabled(it) } }.getOrElse { error ->
            return LauncherState(
                actualMode = null,
                enabledAliases = emptyList(),
                hidden = false,
                note = "读取启动别名失败：${error.message ?: error.javaClass.simpleName}",
            )
        }
        val mode = when {
            enabled.isEmpty() -> LauncherMode.HIDDEN
            enabled.size == 1 -> modeForAlias(enabled.first())
            else -> null
        }
        val note = when {
            mode == null -> "检测到多个启动别名同时启用（${enabled.joinToString()}）；可恢复默认入口。"
            mode == LauncherMode.HIDDEN -> "所有桌面启动别名均已禁用（隐藏）；应用仍保留在设置/最近任务，可用救援码/ADB/仪表盘恢复。"
            else -> ""
        }
        return LauncherState(
            actualMode = mode,
            enabledAliases = enabled,
            hidden = enabled.isEmpty(),
            note = note,
        )
    }

    /**
     * 应用启动入口模式并回读验证。HIDDEN 禁用全部别名；其他模式先启用目标再禁用其余。
     * 返回的 state 是操作后的真实状态；ok=false 时调用方不得把配置里的 launcherMode 当作已生效。
     */
    fun apply(mode: LauncherMode): LauncherApplyResult {
        return runCatching {
            val targetAlias = aliasFor(mode)
            if (targetAlias != null) {
                pm.setComponentEnabledSetting(
                    componentName(targetAlias),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            (ALL_ALIASES - setOfNotNull(targetAlias)).forEach { alias ->
                pm.setComponentEnabledSetting(
                    componentName(alias),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            val state = readState()
            val ok = when (mode) {
                LauncherMode.HIDDEN -> state.enabledAliases.isEmpty()
                else -> state.enabledAliases == listOfNotNull(targetAlias)
            }
            LauncherApplyResult(
                ok = ok,
                message = if (ok) {
                    "启动入口已切换为：${displayNameFor(mode)}（回读验证通过）"
                } else {
                    "启动入口切换后回读不一致：期望 ${displayNameFor(mode)}，实际已启用=${state.enabledAliases.joinToString().ifBlank { "无" }}"
                },
                state = state,
            )
        }.getOrElse { error ->
            LauncherApplyResult(
                ok = false,
                message = "启动入口切换失败：${error.message ?: error.javaClass.simpleName}",
                state = readState(),
            )
        }
    }

    fun restoreDefault(): LauncherApplyResult = apply(LauncherMode.DEFAULT)
}
