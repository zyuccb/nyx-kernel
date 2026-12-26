package me.weishu.kernelsu.ui.screen.privacy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.theme.MaterialKernelSUTheme
import me.weishu.kernelsu.ui.theme.ThemeController

/**
 * Privacy / stealth center entry. The checkpoint build only exposes the route; the full
 * A/B/C + vault + timed-root + file-hide + timeline UI is implemented in a follow-up commit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyCenterScreen() {
    if (LocalUiMode.current == UiMode.Miuix) {
        val context = LocalContext.current
        MaterialKernelSUTheme(appSettings = ThemeController.getAppSettings(context)) {
            PrivacyPlaceholder()
        }
    } else {
        PrivacyPlaceholder()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrivacyPlaceholder() {
    Scaffold(
        topBar = { TopAppBar(title = { Text("隐私中心") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("隐私中心", style = MaterialTheme.typography.headlineSmall)
            Text("应用锁 · 诱饵视图 · 保险箱 · 限时 root · 文件隐藏 · 时间线", style = MaterialTheme.typography.bodyMedium)
            Text("当前为第一版占位页；完整功能将在下一版接入。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
