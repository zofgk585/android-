package com.sky.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.MainViewModel
import com.sky.app.Phase
import com.sky.app.VpnState
import com.sky.app.flagOf
import com.sky.app.fmtBytes
import com.sky.app.fmtRate
import com.sky.app.protoLabel
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(vm: MainViewModel, pad: PaddingValues, onConnect: () -> Unit, openNodes: () -> Unit) {
    val s by VpnState.session.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val subs by vm.subs.collectAsStateWithLifecycle()
    val alerts by VpnState.alerts.collectAsStateWithLifecycle()
    val pin by vm.vpngatePin.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme

    val active = s.phase != Phase.IDLE
    val statusText = when (s.phase) {
        Phase.IDLE -> "未连接"
        Phase.CONNECTING -> s.stage.ifEmpty { "连接中" } + "…"
        Phase.CONNECTED -> "已连接"
        Phase.DEGRADED -> "节点异常"
        Phase.DISCONNECTING -> "正在断开…"
    }
    val ringColor by animateColorAsState(
        when (s.phase) {
            Phase.CONNECTED -> Color(0xFF34C759)
            Phase.DEGRADED -> Color(0xFFFF9F0A)
            Phase.CONNECTING, Phase.DISCONNECTING -> cs.primary
            Phase.IDLE -> cs.onSurfaceVariant.copy(alpha = 0.5f)
        },
        label = "ring",
    )

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.phase) {
        while (s.phase == Phase.CONNECTED || s.phase == Phase.DEGRADED) {
            now = System.currentTimeMillis(); delay(1000)
        }
    }

    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { ScreenTitle("Sky", statusText) }

        // Connect orb.
        item {
            Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                val pulse = rememberInfiniteTransition(label = "pulse")
                val k by pulse.animateFloat(
                    1f, if (s.phase == Phase.CONNECTING) 1.08f else 1f,
                    infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "k",
                )
                Box(
                    Modifier
                        .size(210.dp)
                        .scale(k)
                        .glassSurface(CircleShape, elevation = 24.dp)
                        .border(3.dp, Brush.sweepGradient(listOf(ringColor, ringColor.copy(alpha = 0.25f), ringColor)), CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (s.phase == Phase.IDLE) onConnect() else if (s.phase != Phase.DISCONNECTING) vm.stopVpn()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(78.dp).background(ringColor.copy(alpha = 0.16f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, null, tint = ringColor, modifier = Modifier.size(42.dp))
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(if (active) "点击断开" else "点击连接", color = cs.onSurfaceVariant, fontSize = 13.sp)
                        if (s.startedAt > 0 && (s.phase == Phase.CONNECTED || s.phase == Phase.DEGRADED)) {
                            Text(clock((now - s.startedAt) / 1000), color = cs.onSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        if (s.lastError.isNotEmpty()) {
            item {
                GlassCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = Color(0xFFFF9F0A))
                        Spacer(Modifier.size(10.dp))
                        Text(s.lastError, color = cs.onSurface, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        // Explicit connection mode: WARP endpoints or a subscription node. Only the
        // user changes it; registering through a node never switches it.
        item {
            Segmented(
                listOf("warp" to "WARP", "sub" to "订阅节点"), settings.mode,
            ) { m -> if (!active) vm.update { it.copy(mode = m) } }
            if (settings.mode == "sub") {
                Spacer(Modifier.height(10.dp))
                Segmented(
                    listOf("direct" to "节点直出", "vg" to "接 VPN Gate"), if (settings.subExit) "vg" else "direct",
                ) { k -> if (!active) vm.update { it.copy(subExit = k == "vg") } }
            }
            val curNode = subs.firstOrNull { it.id == settings.subId }?.nodes?.firstOrNull { it.name == settings.nodeName }
            if (settings.mode == "sub" && curNode?.front?.isNotEmpty() == true) {
                Spacer(Modifier.height(10.dp))
                var pick by remember { mutableStateOf(false) }
                GlassCard(onClick = if (!active) ({ pick = true }) else null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("前置节点", color = cs.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Text(
                            settings.subVia.ifEmpty { "需要选择" },
                            color = if (settings.subVia.isEmpty()) cs.error else cs.onSurface,
                            fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        )
                        if (!active) Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant)
                    }
                }
                if (pick) {
                    val choices = subs.flatMap { sub -> sub.nodes.filter { it.front.isEmpty() }.map { sub to it } }
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { pick = false },
                        confirmButton = {},
                        dismissButton = { androidx.compose.material3.TextButton({ pick = false }) { Text("取消") } },
                        title = { Text("前置节点") },
                        text = {
                            androidx.compose.foundation.lazy.LazyColumn(Modifier.height(440.dp)) {
                                items(choices.size) { i ->
                                    val (sub, n) = choices[i]
                                    val sel = settings.subVia == n.name && (settings.subViaSub == sub.id || settings.subViaSub.isEmpty())
                                    Column(
                                        Modifier.fillMaxWidth().clickable {
                                            vm.update { it.copy(subVia = n.name, subViaSub = sub.id) }; pick = false
                                        }.padding(vertical = 10.dp),
                                    ) {
                                        Text("${flagOf(n.cc)} ${n.name}", color = if (sel) cs.primary else cs.onSurface)
                                        if (subs.size > 1) Text(sub.name, color = cs.onSurfaceVariant, fontSize = 11.sp)
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }

        // Current node — tap to choose (only when disconnected; Sky never switches by itself).
        item {
            val label: String
            val flag: String
            if (settings.mode == "sub") {
                val node = subs.firstOrNull { it.id == settings.subId }?.nodes?.firstOrNull { it.name == settings.nodeName }
                label = node?.name ?: "未选择节点"
                flag = flagOf(node?.cc ?: "")
            } else {
                label = settings.endpoint.ifEmpty { "未选择端点" }
                flag = "❄️"
            }
            GlassCard(onClick = if (!active) openNodes else null) {
                Text(
                    (if (settings.mode == "sub") "订阅节点" else "WARP · ${protoLabel(settings.proto)}") +
                        (pin?.takeIf { settings.mode != "sub" || settings.subExit }?.let { "  →  ${flagOf(it.optString("country_short"))} ${it.optString("ip")}" } ?: ""),
                    color = cs.onSurfaceVariant, fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(flag, fontSize = 26.sp)
                    Spacer(Modifier.size(12.dp))
                    Text(label, color = cs.onSurface, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (!active) Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant)
                }
            }
        }

        // Exit + traffic.
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassCard(Modifier.weight(1f)) {
                    Text("出口 IP", color = cs.onSurfaceVariant, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(s.ip.ifEmpty { "—" }, color = cs.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        listOf(flagOf(s.country).takeIf { s.country.isNotEmpty() } ?: "", s.country, s.colo).filter { it.isNotEmpty() }.joinToString(" "),
                        color = cs.onSurfaceVariant, fontSize = 12.sp,
                    )
                }
                GlassCard(Modifier.weight(1f)) {
                    Text("延迟", color = cs.onSurfaceVariant, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(if (s.rttMs > 0) "${s.rttMs} ms" else "—", color = cs.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (s.fails > 0) "连续失败 ${s.fails} 次" else "检测正常", color = if (s.fails > 0) Color(0xFFFF9F0A) else cs.onSurfaceVariant, fontSize = 12.sp)
                }
            }
        }
        item {
            GlassCard {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text("↑ 上传", color = cs.onSurfaceVariant, fontSize = 12.sp)
                        Text(fmtRate(s.upRate), color = cs.onSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text("共 ${fmtBytes(s.up)}", color = cs.onSurfaceVariant, fontSize = 12.sp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("↓ 下载", color = cs.onSurfaceVariant, fontSize = 12.sp)
                        Text(fmtRate(s.downRate), color = cs.onSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text("共 ${fmtBytes(s.down)}", color = cs.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            }
        }

        if (alerts.isNotEmpty()) {
            item { SectionTitle("最近告警") }
            items(alerts.take(5).size) { i ->
                val a = alerts[i]
                GlassCard(padding = 14.dp) {
                    Text(a.title, color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(a.body, color = cs.onSurfaceVariant, fontSize = 12.sp)
                    Text(
                        java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(a.time)),
                        color = cs.onSurfaceVariant.copy(alpha = 0.7f), fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

private fun clock(sec: Long): String {
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return "%02d:%02d:%02d".format(h, m, s)
}
