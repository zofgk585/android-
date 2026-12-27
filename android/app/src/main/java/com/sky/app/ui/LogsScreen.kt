package com.sky.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.VpnState

@Composable
fun LogsScreen(pad: PaddingValues, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val logs by VpnState.logs.collectAsStateWithLifecycle()
    val clip = LocalClipboardManager.current
    val cs = MaterialTheme.colorScheme
    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle("日志", "${logs.size} 行") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("返回", Icons.Rounded.ArrowBack, Modifier.weight(1f)) { onBack() }
                ActionButton("复制", Icons.Rounded.ContentCopy, Modifier.weight(1f)) { clip.setText(AnnotatedString(logs.joinToString("\n"))) }
                ActionButton("清空", Icons.Rounded.DeleteSweep, Modifier.weight(1f)) { VpnState.clearLogs() }
            }
            Spacer(Modifier.height(6.dp))
        }
        item {
            GlassCard(padding = 14.dp) {
                if (logs.isEmpty()) Text("暂无日志", color = cs.onSurfaceVariant)
                logs.takeLast(400).reversed().forEach { l ->
                    Text(l, color = cs.onSurface, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
                }
            }
        }
    }
}
