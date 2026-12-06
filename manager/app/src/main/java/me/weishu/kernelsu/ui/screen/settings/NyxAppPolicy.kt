package me.weishu.kernelsu.ui.screen.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

internal const val NYX_MODE_DEFAULT = 0
internal const val NYX_MODE_HIDE = 1
internal const val NYX_MODE_ROOT = 2

internal object NyxPolicyStore {
    private const val PREF = "nyx_app_policy"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun mode(ctx: Context, pkg: String): Int = prefs(ctx).getInt(pkg, NYX_MODE_DEFAULT)
    fun setMode(ctx: Context, pkg: String, mode: Int) {
        prefs(ctx).edit().putInt(pkg, mode).apply()
    }
    fun denied(ctx: Context): Set<String> =
        prefs(ctx).all.filterValues { it == NYX_MODE_HIDE }.keys
    fun rooted(ctx: Context): Set<String> =
        prefs(ctx).all.filterValues { it == NYX_MODE_ROOT }.keys
}

private data class AppEntry(val label: String, val pkg: String)

private fun loadApps(ctx: Context): List<AppEntry> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val infos = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
    }.getOrDefault(emptyList())
    return infos.mapNotNull { ri ->
        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
        if (pkg == ctx.packageName) return@mapNotNull null
        val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
        AppEntry(label, pkg)
    }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
}

@Composable
fun NyxAppPolicyScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var round by remember { mutableIntStateOf(0) }
    var onlySet by remember { mutableStateOf(false) }

    LaunchedEffect(round) {
        apps = withContext(Dispatchers.IO) { runCatching { loadApps(context) }.getOrDefault(emptyList()) }
    }

    NyxMiuixScope {
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = "按应用策略",
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                imageVector = MiuixIcons.Back,
                                contentDescription = null,
                                tint = colorScheme.onBackground,
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Card(modifier = Modifier.padding(innerPadding).padding(12.dp).fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    ArrowPreference(
                        title = if (onlySet) "只看已设置" else "显示全部应用",
                        summary = "点应用切换：默认 → 隐藏 → 授权 root",
                        onClick = { onlySet = !onlySet },
                    )
                    ArrowPreference(
                        title = "查看策略清单",
                        summary = "整页列出黑名单和授权名单",
                        onClick = {
                            val deny = NyxPolicyStore.denied(context)
                            val root = NyxPolicyStore.rooted(context)
                            val text = buildString {
                                appendLine("隐藏（黑名单）：" + if (deny.isEmpty()) "无" else "")
                                deny.sorted().forEach { appendLine("  $it") }
                                appendLine()
                                appendLine("授权 root：" + if (root.isEmpty()) "无" else "")
                                root.sorted().forEach { appendLine("  $it") }
                            }
                            navigator.push(Route.NyxReport("按应用策略", text))
                        },
                    )
                    val shown = if (onlySet) apps.filter { NyxPolicyStore.mode(context, it.pkg) != NYX_MODE_DEFAULT } else apps
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(shown, key = { it.pkg }) { app ->
                            val mode = NyxPolicyStore.mode(context, app.pkg)
                            val modeText = when (mode) {
                                NYX_MODE_HIDE -> "隐藏"
                                NYX_MODE_ROOT -> "授权 root"
                                else -> "默认"
                            }
                            val modeColor = when (mode) {
                                NYX_MODE_HIDE -> Color(0xFFE53935)
                                NYX_MODE_ROOT -> Color(0xFF43A047)
                                else -> colorScheme.onSurfaceSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = when (mode) {
                                            NYX_MODE_DEFAULT -> NYX_MODE_HIDE
                                            NYX_MODE_HIDE -> NYX_MODE_ROOT
                                            else -> NYX_MODE_DEFAULT
                                        }
                                        NyxPolicyStore.setMode(context, app.pkg, next)
                                        round++
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(text = app.label, fontSize = 15.sp)
                                    Text(text = app.pkg, fontSize = 11.sp, color = colorScheme.onSurfaceSecondary)
                                }
                                Text(text = modeText, fontSize = 13.sp, color = modeColor)
                            }
                        }
                    }
                }
            }
        }
    }
}
