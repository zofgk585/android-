package com.sky.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.MainViewModel
import com.sky.app.Phase
import com.sky.app.VpnState
import com.sky.app.flagOf
import com.sky.app.protoLabel

@Composable
fun NodesScreen(vm: MainViewModel, pad: PaddingValues) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val session by VpnState.session.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(if (settings.mode == "sub") 1 else 0) }
    val locked = session.phase != Phase.IDLE

    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle("节点", if (locked) "连接中，断开后才能更换节点" else "手动选择，Sky 不会自动切换") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("WARP", section == 0, { section = 0 })
                Pill("订阅", section == 1, { section = 1 })
            }
        }
        if (section == 0) {
            warpSection(vm, locked)
            vpngateSection(vm, locked)
        } else {
            subSection(vm, locked)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.warpSection(vm: MainViewModel, locked: Boolean) {
    item {
        val settings by vm.settings.collectAsStateWithLifecycle()
        SectionTitle("协议")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("awg", "wg", "masque", "masque-h2").forEach { p ->
                Pill(protoLabel(p), settings.proto == p, { if (!locked) vm.update { it.copy(proto = p) } })
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassCard(Modifier.weight(1f), onClick = { if (!locked) vm.scan() }, padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Refresh, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(8.dp))
                    Text("扫描端点", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                }
            }
            var showReg by remember { mutableStateOf(false) }
            if (showReg) RegisterDialog(vm) { showReg = false }
            GlassCard(Modifier.weight(1f), onClick = { if (!locked) showReg = true }, padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(8.dp))
                    Text("WARP 账号", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        SectionTitle("可用端点（点选锁定）")
    }
    item {
        val eps by vm.endpoints.collectAsStateWithLifecycle()
        val settings by vm.settings.collectAsStateWithLifecycle()
        val cs = MaterialTheme.colorScheme
        if (eps.isEmpty()) {
            GlassCard { Text("还没有扫描结果。点「扫描端点」，首次会自动注册 WARP 账号。", color = cs.onSurfaceVariant) }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                eps.forEach { e ->
                    val sel = settings.mode == "warp" && settings.endpoint == e.endpoint
                    GlassCard(onClick = { if (!locked) vm.selectEndpoint(e.endpoint) }, padding = 14.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(flagOf(e.iso.ifEmpty { e.country }), fontSize = 22.sp)
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.endpoint, color = cs.onSurface, fontWeight = FontWeight.SemiBold)
                                Text(
                                    listOf(e.colo, e.city).filter { it.isNotEmpty() }.joinToString(" · ") +
                                        (if (e.speed > 0) "  ·  %.0f Mbps".format(e.speed) else ""),
                                    color = cs.onSurfaceVariant, fontSize = 12.sp,
                                )
                            }
                            if (sel) Icon(Icons.Rounded.CheckCircle, null, tint = cs.primary)
                        }
                    }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.vpngateSection(vm: MainViewModel, locked: Boolean) {
    item {
        val pin by vm.vpngatePin.collectAsStateWithLifecycle()
        val list by vm.vpngate.collectAsStateWithLifecycle()
        val cs = MaterialTheme.colorScheme
        SectionTitle("WARP 出口（锁定，不会自动更换）")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Cloudflare 直出", pin == null, { if (!locked) vm.pinVPNGate(null) })
            Pill("VPN Gate 中继", pin != null, { if (!locked && list.isEmpty()) vm.fetchVPNGate(false) })
            Pill("刷新列表", false, { if (!locked) vm.fetchVPNGate(true) })
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("测试前 30 个", false, { if (!locked) vm.testVPNGate(false) })
            Pill("测试全部", false, { if (!locked) vm.testVPNGate(true) })
        }
        Text(
            "选中中继后流量走 WARP → 该中继。测试会经你选的 WARP 入口做真实握手；绿色=握手快，✕=不可用/拒绝认证。中继失效只会提醒或断开，不会换成别的中继。",
            color = cs.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, start = 4.dp),
        )
        if (pin != null) {
            Spacer(Modifier.height(8.dp))
            GlassCard(padding = 14.dp) {
                Text("当前出口", color = cs.onSurfaceVariant, fontSize = 12.sp)
                Text(
                    "${flagOf(pin!!.optString("country_short"))} ${pin!!.optString("ip")}:${pin!!.optInt("port")} · ${pin!!.optString("transport").uppercase()}",
                    color = cs.onSurface, fontWeight = FontWeight.SemiBold,
                )
            }
        }
        if (list.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            GlassCard(padding = 10.dp) {
                list.take(60).forEach { n ->
                    val id = n.optString("id")
                    val sel = pin?.optString("id") == id
                    val tested = n.has("test_ms") || n.has("test_err")
                    val tms = n.optLong("test_ms")
                    val terr = n.optString("test_err")
                    val ms = if (tested) tms else n.optLong("latency_ms")
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (sel) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable { if (!locked) vm.pinVPNGate(n) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(flagOf(n.optString("country_short")), fontSize = 18.sp)
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${n.optString("ip")}:${n.optInt("port")}", color = cs.onSurface)
                            Text(
                                buildString {
                                    append(n.optString("country_long")).append(" · ").append(n.optString("transport").uppercase())
                                    when {
                                        terr == "AUTH_FAILED" -> append(" · 拒绝认证")
                                        terr.isNotEmpty() -> append(" · 测试不通")
                                        tms > 0 -> append(" · 实测 ${n.optLong("test_bps") / 1024} KB/s")
                                        else -> append(" · 未实测")
                                    }
                                },
                                color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            when {
                                tested && terr.isNotEmpty() -> "✕"
                                tested && ms > 0 -> "握手 ${"%.1f".format(ms / 1000.0)}s"
                                ms > 0 -> "$ms ms"
                                else -> "—"
                            },
                            fontSize = 12.sp,
                            color = when {
                                ms <= 0 -> if (tested) cs.error else cs.onSurfaceVariant
                                ms < (if (tested) 5000 else 200) -> Color(0xFF34C759)
                                ms < (if (tested) 12000 else 500) -> Color(0xFFFF9F0A)
                                else -> cs.error
                            },
                        )
                        if (sel) {
                            Spacer(Modifier.size(6.dp))
                            Icon(Icons.Rounded.CheckCircle, null, tint = cs.primary)
                        }
                    }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.subSection(vm: MainViewModel, locked: Boolean) {
    item {
        var show by remember { mutableStateOf(false) }
        Spacer(Modifier.height(6.dp))
        GlassCard(onClick = { show = true }, padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.size(8.dp))
                Text("导入订阅 / 节点链接", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
            Text(
                "支持 Clash/mihomo 订阅、Base64 订阅，以及 ss / ssr / vmess / vless / trojan / hysteria2 / tuic 链接，可直接粘贴 FlClash 里的订阅地址。",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
            )
        }
        if (show) AddSubDialog(onDismiss = { show = false }) { name, url -> show = false; vm.addSubscription(name, url) }
    }
    item {
        val subs by vm.subs.collectAsStateWithLifecycle()
        val settings by vm.settings.collectAsStateWithLifecycle()
        val pings by vm.pings.collectAsStateWithLifecycle()
        val cs = MaterialTheme.colorScheme
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (subs.isEmpty()) {
                GlassCard { Text("还没有订阅。", color = cs.onSurfaceVariant) }
            }
            subs.forEach { sub ->
                var expanded by rememberSaveable(sub.id) { mutableStateOf(sub.id == settings.subId) }
                GlassCard(padding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { expanded = !expanded }) {
                            Text(sub.name, color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            Text("${sub.nodes.size} 个节点", color = cs.onSurfaceVariant, fontSize = 12.sp)
                        }
                        IconButton(onClick = { vm.pingSub(sub.id) }) { Icon(Icons.Rounded.Speed, "测延迟", tint = cs.onSurfaceVariant) }
                        IconButton(onClick = { vm.refreshSub(sub.id) }) { Icon(Icons.Rounded.Refresh, "更新", tint = cs.onSurfaceVariant) }
                        IconButton(onClick = { if (!locked || settings.subId != sub.id) vm.deleteSub(sub.id) }) {
                            Icon(Icons.Rounded.Delete, "删除", tint = cs.onSurfaceVariant)
                        }
                    }
                    if (expanded) {
                        Spacer(Modifier.height(6.dp))
                        sub.nodes.forEach { n ->
                            val sel = settings.mode == "sub" && settings.subId == sub.id && settings.nodeName == n.name
                            val ms = pings["${sub.id}/${n.name}"]
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (sel) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
                                    .clickable { if (!locked) vm.selectNode(sub.id, n.name) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(flagOf(n.cc), fontSize = 18.sp)
                                Spacer(Modifier.size(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(n.name, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(n.type, color = cs.onSurfaceVariant, fontSize = 11.sp)
                                }
                                if (ms != null) {
                                    Text(
                                        if (ms < 0) "超时" else "$ms ms",
                                        fontSize = 12.sp,
                                        color = when {
                                            ms < 0 -> cs.error
                                            ms < 200 -> Color(0xFF34C759)
                                            ms < 500 -> Color(0xFFFF9F0A)
                                            else -> cs.error
                                        },
                                    )
                                    Spacer(Modifier.size(8.dp))
                                }
                                if (sel) Icon(Icons.Rounded.CheckCircle, null, tint = cs.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddSubDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    val clip = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入订阅") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("名称（可选）") }, singleLine = true)
                OutlinedTextField(
                    url, { url = it }, label = { Text("订阅地址或节点链接") }, minLines = 2, maxLines = 5,
                    trailingIcon = {
                        IconButton(onClick = { clip.getText()?.text?.let { url = it } }) { Icon(Icons.Rounded.ContentPaste, "粘贴") }
                    },
                )
            }
        },
        confirmButton = { TextButton(enabled = url.isNotBlank(), onClick = { onAdd(name, url) }) { Text("导入") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun RegisterDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val node = vm.selectedNode()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("注册 WARP 账号") },
        text = {
            Text(
                "大陆网络通常无法直连 Cloudflare 注册接口。\n\n" +
                    "• 直接注册：网络能访问 Cloudflare 时使用\n" +
                    "• 通过订阅节点注册：临时借用你选中的订阅节点完成注册，只用这一次，之后扫描和连接 WARP 不再需要它\n\n" +
                    (if (node != null) "当前选中的节点：${node.name}" else "你还没有选中订阅节点，先到「订阅」里导入并点选一个。"),
            )
        },
        confirmButton = {
            TextButton(enabled = node != null, onClick = { onDismiss(); vm.register(false, viaNode = true) }) { Text("通过订阅节点注册") }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss(); vm.register(false) }) { Text("直接注册") }
        },
    )
}
