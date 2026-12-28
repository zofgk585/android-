package com.sky.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import com.sky.app.Node
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.FilterChip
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
import com.sky.app.Repo
import com.sky.app.VpnState
import com.sky.app.flagOf
import com.sky.app.protoLabel

@Composable
fun NodesScreen(vm: MainViewModel, pad: PaddingValues) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val session by VpnState.session.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(if (settings.mode == "sub") "sub" else "warp") }
    val locked = session.phase != Phase.IDLE

    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle("节点", if (locked) "连接中，已锁定" else "") }
        item { Segmented(listOf("warp" to "WARP", "sub" to "订阅", "exit" to "出口"), section) { section = it } }
        when (section) {
            "warp" -> warpSection(vm, locked)
            "sub" -> subSection(vm, locked)
            else -> vpngateSection(vm, locked)
        }
    }
}

private fun msColor(ms: Long, good: Long, ok: Long, fail: Color, idle: Color): Color = when {
    ms < 0 -> fail
    ms == 0L -> idle
    ms < good -> Color(0xFF34C759)
    ms < ok -> Color(0xFFFF9F0A)
    else -> fail
}

private fun androidx.compose.foundation.lazy.LazyListScope.warpSection(vm: MainViewModel, locked: Boolean) {
    item {
        val settings by vm.settings.collectAsStateWithLifecycle()
        var showReg by remember { mutableStateOf(false) }
        if (showReg) RegisterDialog(vm) { showReg = false }
        Spacer(Modifier.height(2.dp))
        Segmented(
            listOf("awg" to "AWG", "wg" to "WG", "masque" to "MASQUE", "masque-h2" to "H2"), settings.proto,
        ) { p -> if (!locked) vm.update { it.copy(proto = p) } }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("扫描端点", Icons.Rounded.Radar, Modifier.weight(1f), enabled = !locked) { vm.scan() }
            ActionButton("清缓存", Icons.Rounded.CleaningServices, Modifier.weight(1f), enabled = !locked) { vm.clearWarpCache() }
            ActionButton("WARP 账号", Icons.Rounded.Person, Modifier.weight(1f), enabled = !locked) { showReg = true }
        }
    }
    item {
        val eps by vm.endpoints.collectAsStateWithLifecycle()
        val settings by vm.settings.collectAsStateWithLifecycle()
        val cs = MaterialTheme.colorScheme
        if (eps.isEmpty()) {
            GlassCard { Text("暂无端点", color = cs.onSurfaceVariant) }
        } else {
            GlassCard(padding = 8.dp) {
                eps.forEach { e ->
                    val sel = settings.mode == "warp" && settings.endpoint == e.endpoint
                    NodeRow(
                        flag = flagOf(e.iso.ifEmpty { e.country }),
                        title = e.endpoint,
                        sub = listOf(e.colo, e.city).filter { it.isNotEmpty() }.joinToString(" · "),
                        right = if (e.speed > 0) "%.0f Mbps".format(e.speed) else "",
                        rightColor = cs.onSurfaceVariant,
                        selected = sel,
                    ) { if (!locked) vm.selectEndpoint(e.endpoint) }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun NodeRow(
    flag: String, title: String, sub: String, right: String, rightColor: Color, selected: Boolean,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(flag, fontSize = 18.sp)
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            if (sub.isNotEmpty()) Text(sub, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (right.isNotEmpty()) {
            Spacer(Modifier.size(6.dp))
            Text(right, fontSize = 12.sp, color = rightColor)
        }
        if (selected) {
            Spacer(Modifier.size(6.dp))
            Icon(Icons.Rounded.CheckCircle, null, tint = cs.primary, modifier = Modifier.size(20.dp))
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.vpngateSection(vm: MainViewModel, locked: Boolean) {
    item {
        val pin by vm.vpngatePin.collectAsStateWithLifecycle()
        val list by vm.vpngate.collectAsStateWithLifecycle()
        val settings by vm.settings.collectAsStateWithLifecycle()
        val cs = MaterialTheme.colorScheme
        Spacer(Modifier.height(2.dp))
        if (settings.mode == "sub") {
            Segmented(
                listOf("none" to "节点直出", "vg" to "接 VPN Gate"), if (settings.subExit) "vg" else "none",
            ) { k -> if (!locked) vm.update { it.copy(subExit = k == "vg") } }
        } else {
            Segmented(
                listOf("none" to "Cloudflare 直出", "vg" to "VPN Gate 中继"),
                if (pin != null) "vg" else "none",
            ) { k -> if (!locked && k == "none") vm.pinVPNGate(null) }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("刷新", Icons.Rounded.Refresh, Modifier.weight(1f), enabled = !locked) { vm.fetchVPNGate(true) }
            ActionButton("测可用", Icons.Rounded.Speed, Modifier.weight(1f), enabled = !locked) { vm.testVPNGate(Repo.TestScope.OK) }
            ActionButton("测全部", Icons.Rounded.NetworkCheck, Modifier.weight(1f), enabled = !locked) { vm.testVPNGate(Repo.TestScope.ALL) }
            ActionButton("清缓存", Icons.Rounded.CleaningServices, Modifier.weight(1f), enabled = !locked) { vm.clearVPNGateCache() }
        }
        Spacer(Modifier.height(10.dp))
        val shown = list.filter { n ->
            !settings.hideDead || !n.has("test_err") || n.optString("id") == pin?.optString("id")
        }
        if (shown.isEmpty()) {
            GlassCard { Text("暂无中继", color = cs.onSurfaceVariant) }
        } else {
            GlassCard(padding = 8.dp) {
                shown.take(120).forEach { n ->
                    val sel = pin?.optString("id") == n.optString("id")
                    val tms = n.optLong("test_ms")
                    val terr = n.optString("test_err")
                    val tested = n.has("test_ms") || n.has("test_err")
                    val lat = n.optLong("latency_ms")
                    val sub = buildString {
                        append(n.optString("country_long")).append(" · ").append(n.optString("transport").uppercase())
                        when {
                            terr == "AUTH_FAILED" -> append(" · 拒绝认证")
                            terr.isNotEmpty() -> append(" · 不通")
                            tms > 0 -> append(" · ${n.optLong("test_bps") / 1024} KB/s")
                        }
                    }
                    val (right, color) = when {
                        terr.isNotEmpty() -> "✕" to cs.error
                        tested && tms > 0 -> "%.1fs".format(tms / 1000.0) to msColor(tms, 5000, 12000, cs.error, cs.onSurfaceVariant)
                        lat > 0 -> "$lat ms" to cs.onSurfaceVariant
                        else -> "—" to cs.onSurfaceVariant
                    }
                    NodeRow(flagOf(n.optString("country_short")), "${n.optString("ip")}:${n.optInt("port")}", sub, right, color, sel) {
                        if (!locked) {
                            vm.pinVPNGate(n)
                            if (settings.mode == "sub") vm.update { it.copy(subExit = true) }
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
        Spacer(Modifier.height(2.dp))
        ActionButton("导入节点（链接 / 文件 / 扫码）", Icons.Rounded.Add, Modifier.fillMaxWidth()) { show = true }
        var manual by remember { mutableStateOf(false) }
        if (show) ImportDialog(vm, onDismiss = { show = false }, onManual = { show = false; manual = true })
        if (manual) NodeEditorDialog(vm, null, null) { manual = false }
    }
    item {
        val subs by vm.subs.collectAsStateWithLifecycle()
        val settings by vm.settings.collectAsStateWithLifecycle()
        val pings by vm.pings.collectAsStateWithLifecycle()
        val cs = MaterialTheme.colorScheme
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (subs.isEmpty()) GlassCard { Text("暂无订阅", color = cs.onSurfaceVariant) }
            subs.forEach { sub ->
                var expanded by rememberSaveable(sub.id) { mutableStateOf(sub.id == settings.subId) }
                val okCount = sub.nodes.count { (pings["${sub.id}/${it.name}"] ?: -1) >= 0 }
                GlassCard(padding = 12.dp) {
                    Row(
                        Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(sub.name, color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${sub.nodes.size} 个节点" + (if (okCount > 0) " · $okCount 可用" else "") + (if (sub.local) " · 本地" else "") + (sub.via?.let { " · 经 " + it.optString("Name") } ?: ""), maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onSurfaceVariant, fontSize = 12.sp)
                        }
                        var renameSub by remember { mutableStateOf(false) }
                        IconButton(onClick = { renameSub = true }) { Icon(Icons.Rounded.Edit, "重命名", tint = cs.onSurfaceVariant) }
                        if (renameSub) RenameDialog("重命名订阅", sub.name, "", { renameSub = false }) { vm.renameSub(sub.id, it) }
                        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = cs.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ActionButton("测可用", Icons.Rounded.Speed, Modifier.weight(1f)) { vm.pingSub(sub.id, true) }
                        ActionButton("测全部", Icons.Rounded.NetworkCheck, Modifier.weight(1f)) { vm.pingSub(sub.id, false) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ActionButton("更新", Icons.Rounded.Refresh, Modifier.weight(1f)) { vm.refreshSub(sub.id) }
                        ActionButton("清缓存", Icons.Rounded.CleaningServices, Modifier.weight(1f), enabled = !locked || settings.subId != sub.id) { vm.clearSubCache(sub.id) }
                        ActionButton("删除", Icons.Rounded.Delete, Modifier.weight(1f), enabled = !locked || settings.subId != sub.id) { vm.deleteSub(sub.id) }
                    }
                    if (expanded) {
                        Spacer(Modifier.height(6.dp))
                        val types = remember(sub.nodes) { sub.nodes.groupingBy { it.type }.eachCount().toList().sortedByDescending { it.second } }
                        var filter by rememberSaveable(sub.id + "/f") { mutableStateOf("") }
                        if (types.size > 1) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(filter.isEmpty(), { filter = "" }, label = { Text("全部 ${sub.nodes.size}") })
                                types.forEach { (t, c) ->
                                    FilterChip(filter == t, { filter = if (filter == t) "" else t }, label = { Text("${protoName(t)} $c") })
                                }
                            }
                        }
                        var query by rememberSaveable(sub.id + "/q") { mutableStateOf("") }
                        var sortMs by rememberSaveable(sub.id + "/s") { mutableStateOf(false) }
                        if (sub.nodes.size > 12) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    query, { query = it }, singleLine = true, placeholder = { Text("搜索节点", fontSize = 13.sp) },
                                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                                )
                                Spacer(Modifier.size(6.dp))
                                FilterChip(sortMs, { sortMs = !sortMs }, label = { Text("按延迟") })
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("长按节点：测试、编辑、改名、分享、删除", color = cs.onSurfaceVariant, fontSize = 11.sp, modifier = Modifier.weight(1f).padding(start = 6.dp, top = 2.dp))
                            if (sub.hidden.isNotEmpty()) TextButton(onClick = { vm.unhideAll(sub.id) }) { Text("恢复已删除 ${sub.hidden.size}", fontSize = 12.sp) }
                        }
                        var menuFor by remember { mutableStateOf<String?>(null) }
                        var renaming by remember { mutableStateOf<String?>(null) }
                        var editing by remember { mutableStateOf<String?>(null) }
                        var sharing by remember { mutableStateOf<String?>(null) }
                        menuFor?.let { cur ->
                            sub.nodes.firstOrNull { it.name == cur }?.let { nd ->
                                NodeMenuDialog(
                                    vm, sub, nd, onDismiss = { menuFor = null },
                                    onEdit = { menuFor = null; editing = cur },
                                    onRename = { menuFor = null; renaming = cur },
                                    onShare = { menuFor = null; sharing = cur },
                                )
                            }
                        }
                        renaming?.let { cur ->
                            RenameDialog("重命名节点", cur, "更新订阅后仍保留新名字", { renaming = null }) { vm.renameNode(sub.id, cur, it) }
                        }
                        editing?.let { cur ->
                            sub.nodes.firstOrNull { it.name == cur }?.let { nd -> NodeEditorDialog(vm, sub.id, nd) { editing = null } }
                        }
                        sharing?.let { cur ->
                            sub.nodes.firstOrNull { it.name == cur }?.let { nd -> ShareNodeDialog(vm, nd) { sharing = null } }
                        }
                        val shownNodes = sub.nodes
                            .filter { query.isBlank() || it.name.contains(query.trim(), true) || it.server.contains(query.trim(), true) }
                            .let { l -> if (sortMs) l.sortedBy { (pings["${sub.id}/${it.name}"] ?: -1L).let { ms -> if (ms <= 0) Long.MAX_VALUE else ms } } else l }
                        shownNodes.forEach { n ->
                            if (filter.isNotEmpty() && n.type != filter) return@forEach
                            val sel = settings.subId == sub.id && settings.nodeName == n.name
                            val ms = pings["${sub.id}/${n.name}"]
                            if (settings.hideDead && ms != null && ms < 0 && !sel) return@forEach
                            val subtitle = protoName(n.type) + (if (n.edited) " · 已修改" else "") + (if (n.orig != n.name) " · 原名 ${n.orig}" else "")
                            NodeRow(
                                flagOf(n.cc), n.name, subtitle,
                                when { ms == null -> ""; ms < 0 -> "超时"; else -> "$ms ms" },
                                msColor(ms ?: 0L, 200, 500, cs.error, cs.onSurfaceVariant),
                                sel && settings.mode == "sub",
                                onLongClick = { menuFor = n.name },
                            ) { if (!locked) vm.selectNode(sub.id, n.name) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RegisterDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val node = vm.selectedNode()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("注册 WARP 账号") },
        text = {
            Text(if (node != null) "订阅节点：${node.name}" else "未选订阅节点")
        },
        confirmButton = {
            TextButton(enabled = node != null, onClick = { onDismiss(); vm.register(false, viaNode = true) }) { Text("经节点注册") }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss(); vm.register(false) }) { Text("直接注册") }
        },
    )
}

/** Display label for a node type. */
fun protoName(t: String): String = when (t.lowercase()) {
    "ss" -> "SS"
    "ssr" -> "SSR"
    "vmess" -> "VMess"
    "vless" -> "VLESS"
    "trojan" -> "Trojan"
    "anytls" -> "AnyTLS"
    "naive" -> "Naive"
    "mieru" -> "Mieru"
    "sudoku" -> "Sudoku"
    "snell" -> "Snell"
    "hysteria" -> "Hysteria"
    "hysteria2" -> "Hy2"
    "tuic" -> "TUIC"
    "shadowquic" -> "ShadowQUIC"
    "wireguard" -> "WireGuard"
    "ssh" -> "SSH"
    "masque" -> "MASQUE"
    "trusttunnel" -> "TrustTunnel"
    "openvpn" -> "OpenVPN"
    "http" -> "HTTP"
    "socks5" -> "SOCKS5"
    else -> t
}
