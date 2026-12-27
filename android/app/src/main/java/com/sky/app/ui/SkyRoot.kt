package com.sky.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.MainViewModel
import kotlinx.coroutines.delay

private data class Tab(val title: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("首页", Icons.Rounded.Home),
    Tab("节点", Icons.Rounded.Hub),
    Tab("设置", Icons.Rounded.Settings),
)

const val LICENCE_NOTICE = "本软件开源免费，仅供学习交流使用，禁止售卖！"

@Composable
fun SkyRoot(vm: MainViewModel, onConnect: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var subPage by rememberSaveable { mutableStateOf("") }

    SkyBackground {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            AnimatedVisibility(busy.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Text(busy, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(2.dp)))
                }
            }
            Box(Modifier.weight(1f)) {
                Crossfade(tab, label = "tab") { t ->
                    val pad = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 110.dp)
                    when (t) {
                        0 -> HomeScreen(vm, pad, onConnect) { tab = 1 }
                        1 -> NodesScreen(vm, pad)
                        else -> when (subPage) {
                            "logs" -> LogsScreen(pad) { subPage = "" }
                            "apps" -> AppsScreen(vm, pad) { subPage = "" }
                            else -> SettingsScreen(vm, pad) { subPage = it }
                        }
                    }
                }
            }
        }

        // Floating glass tab bar.
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 14.dp)
                .fillMaxWidth()
                .glassSurface(RoundedCornerShape(30.dp), elevation = 16.dp)
                .padding(6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            tabs.forEachIndexed { i, t ->
                val sel = i == tab
                val cs = MaterialTheme.colorScheme
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (sel) cs.primary.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { tab = i; subPage = "" }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(t.icon, t.title, tint = if (sel) cs.primary else cs.onSurfaceVariant, modifier = Modifier.size(22.dp))
                    Text(
                        t.title, fontSize = 11.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) cs.primary else cs.onSurfaceVariant,
                    )
                }
            }
        }

        // Transient message.
        AnimatedVisibility(
            toast.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp, start = 24.dp, end = 24.dp),
            enter = fadeIn(), exit = fadeOut(),
        ) {
            Box(Modifier.glassSurface(RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(toast, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        LaunchedEffect(toast) {
            if (toast.isNotEmpty()) {
                delay(3500)
                vm.consumeToast()
            }
        }
    }

    if (!settings.noticeAccepted) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("使用须知") },
            text = {
                Text(
                    "$LICENCE_NOTICE\n\n基于开源项目 xehn（GPL-3.0）。",
                )
            },
            confirmButton = { TextButton(onClick = { vm.update { it.copy(noticeAccepted = true) } }) { Text("我知道了") } },
        )
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp),
    )
}

@Composable
fun ScreenTitle(text: String, sub: String = "") {
    Column(Modifier.padding(start = 4.dp, top = 6.dp, bottom = 6.dp)) {
        Text(text, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) cs.primary else cs.onSurface.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, color = if (selected) cs.onPrimary else cs.onSurface, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
fun RowSpacer() = Spacer(Modifier.width(8.dp))

/** Equal-width segmented control. */
@Composable
fun Segmented(options: List<Pair<String, String>>, selected: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cs.onSurface.copy(alpha = 0.06f))
            .padding(3.dp),
    ) {
        options.forEach { (key, label) ->
            val sel = key == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (sel) cs.primary else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onSelect(key) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, fontSize = 13.sp, maxLines = 1,
                    color = if (sel) cs.onPrimary else cs.onSurface,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/** Compact equal-width action button for button rows. */
@Composable
fun ActionButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(cs.primary.copy(alpha = if (enabled) 0.12f else 0.05f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (enabled) cs.primary else cs.onSurfaceVariant, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 13.sp, maxLines = 1, color = if (enabled) cs.onSurface else cs.onSurfaceVariant, fontWeight = FontWeight.Medium)
    }
}
