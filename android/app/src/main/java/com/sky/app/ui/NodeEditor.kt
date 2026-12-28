package com.sky.app.ui

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.sky.app.MainViewModel
import com.sky.app.Node
import com.sky.app.Subscription
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// Long-press menu
// ---------------------------------------------------------------------------

@Composable
fun NodeMenuDialog(
    vm: MainViewModel, sub: Subscription, node: Node, onDismiss: () -> Unit,
    onEdit: () -> Unit, onRename: () -> Unit, onShare: () -> Unit,
) {
    var err by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(protoName(node.type) + " · " + node.server + (if (node.port.isNotEmpty()) ":" + node.port else ""), color = cs.onSurfaceVariant, fontSize = 12.sp)
                MenuItem("测试此节点", Icons.Rounded.Speed) { vm.testNode(sub.id, node.name); onDismiss() }
                MenuItem("编辑配置", Icons.Rounded.Edit) { onEdit() }
                MenuItem("重命名", Icons.Rounded.TextFields) { onRename() }
                MenuItem("分享 / 导出", Icons.Rounded.Share) { onShare() }
                if (!sub.manual) MenuItem("复制到「我的节点」", Icons.Rounded.LibraryAdd) {
                    val e = vm.copyToManual(node)
                    if (e == null) onDismiss() else err = e
                }
                if (node.edited || node.orig != node.name) MenuItem("恢复原始配置", Icons.Rounded.Restore) {
                    val e = vm.resetNode(sub.id, node.name)
                    if (e == null) onDismiss() else err = e
                }
                MenuItem(if (confirmDelete) "再点一次确认删除" else "删除节点", Icons.Rounded.Delete, danger = true) {
                    if (!confirmDelete) confirmDelete = true
                    else {
                        val e = vm.deleteNode(sub.id, node.name)
                        if (e == null) onDismiss() else err = e
                    }
                }
                if (!sub.manual && confirmDelete) Text("删除的节点在更新订阅后也不会回来，可在订阅菜单里恢复", color = cs.onSurfaceVariant, fontSize = 11.sp)
                if (err.isNotEmpty()) Text(err, color = cs.error, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, danger: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val c = if (danger) cs.error else cs.onSurface
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, null, tint = c, modifier = Modifier.size(20.dp))
        Spacer(Modifier.size(10.dp))
        Text(text, color = c, modifier = Modifier.weight(1f))
    }
}

// ---------------------------------------------------------------------------
// Share / export
// ---------------------------------------------------------------------------

@Composable
fun ShareNodeDialog(vm: MainViewModel, node: Node, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val cs = MaterialTheme.colorScheme
    val formats = buildList {
        add("link" to "链接")
        add("qr" to "二维码")
        add("yaml" to "YAML")
        if (node.type == "wireguard") add("wgconf" to ".conf")
    }
    var fmt by remember { mutableStateOf(if (node.type == "wireguard") "wgconf" else "link") }
    var text by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    LaunchedEffect(fmt) {
        err = ""; text = ""
        val want = if (fmt == "qr") "auto" else fmt
        vm.exportNode(node, want) { t, f, e ->
            if (t != null) { text = t; shown = f } else err = e ?: "导出失败"
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("分享「${node.name}」", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Segmented(formats, fmt) { fmt = it }
                if (err.isNotEmpty()) Text(err, color = cs.error, fontSize = 12.sp)
                if (text.isNotEmpty()) {
                    if (fmt == "qr") {
                        val bmp = remember(text) { qrBitmap(text, 720) }
                        if (bmp != null) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Image(bmp.asImageBitmap(), "二维码", modifier = Modifier.size(240.dp).background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(8.dp)).padding(8.dp))
                            }
                            Text(if (shown == "link") "内容：分享链接" else if (shown == "wgconf") "内容：WireGuard 配置" else "内容：Clash YAML", color = cs.onSurfaceVariant, fontSize = 11.sp)
                        } else {
                            Text("内容太长，无法生成二维码，请用文本分享", color = cs.error, fontSize = 12.sp)
                        }
                    } else {
                        Surface(shape = RoundedCornerShape(10.dp), color = cs.surfaceVariant.copy(alpha = 0.5f)) {
                            Text(
                                text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = cs.onSurface,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()).padding(10.dp),
                            )
                        }
                    }
                    Text("包含密钥等敏感信息，只分享给信任的人", color = cs.onSurfaceVariant, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(enabled = text.isNotEmpty(), onClick = { clip.setText(AnnotatedString(text)) }) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.size(4.dp)); Text("复制")
                }
                TextButton(enabled = text.isNotEmpty(), onClick = {
                    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        .putExtra(Intent.EXTRA_SUBJECT, node.name)
                    i.clipData = ClipData.newPlainText(node.name, text)
                    ctx.startActivity(Intent.createChooser(i, "分享节点"))
                }) { Text("发送") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun qrBitmap(text: String, size: Int): Bitmap? = runCatching {
    val m = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, size, size,
        mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L),
    )
    val px = IntArray(m.width * m.height)
    for (y in 0 until m.height) for (x in 0 until m.width) px[y * m.width + x] = if (m.get(x, y)) AColor.BLACK else AColor.WHITE
    Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
}.getOrNull()

// ---------------------------------------------------------------------------
// Editor
// ---------------------------------------------------------------------------

private enum class K { TEXT, INT, BOOL, LIST, SECRET }

private data class F(val key: String, val label: String, val kind: K = K.TEXT, val hint: String = "")

private val TLS = listOf(F("tls", "TLS", K.BOOL), F("servername", "SNI / servername"), F("skip-cert-verify", "跳过证书验证", K.BOOL), F("client-fingerprint", "uTLS 指纹", hint = "chrome / firefox / safari"))

private fun formFor(type: String): List<F> = when (type) {
    "ss" -> listOf(F("cipher", "加密方式", hint = "aes-128-gcm / 2022-blake3-aes-128-gcm …"), F("password", "密码", K.SECRET), F("udp", "UDP", K.BOOL), F("plugin", "插件"))
    "ssr" -> listOf(F("cipher", "加密方式"), F("password", "密码", K.SECRET), F("protocol", "协议"), F("protocol-param", "协议参数"), F("obfs", "混淆"), F("obfs-param", "混淆参数"))
    "vmess" -> listOf(F("uuid", "UUID"), F("alterId", "alterId", K.INT), F("cipher", "加密", hint = "auto"), F("network", "传输", hint = "tcp / ws / grpc / h2 / http")) + TLS
    "vless" -> listOf(F("uuid", "UUID"), F("flow", "flow", hint = "xtls-rprx-vision"), F("network", "传输", hint = "tcp / ws / grpc / xhttp / h2"), F("encryption", "encryption")) + TLS
    "trojan" -> listOf(F("password", "密码", K.SECRET), F("sni", "SNI"), F("network", "传输"), F("skip-cert-verify", "跳过证书验证", K.BOOL), F("client-fingerprint", "uTLS 指纹"))
    "anytls" -> listOf(F("password", "密码", K.SECRET), F("sni", "SNI"), F("skip-cert-verify", "跳过证书验证", K.BOOL), F("client-fingerprint", "uTLS 指纹"), F("udp", "UDP", K.BOOL))
    "hysteria2" -> listOf(F("password", "密码", K.SECRET), F("sni", "SNI"), F("ports", "端口跳跃", hint = "20000-30000"), F("obfs", "混淆", hint = "salamander"), F("obfs-password", "混淆密码", K.SECRET), F("up", "上行带宽"), F("down", "下行带宽"), F("skip-cert-verify", "跳过证书验证", K.BOOL))
    "hysteria" -> listOf(F("auth-str", "认证", K.SECRET), F("protocol", "协议", hint = "udp / wechat-video / faketcp"), F("up", "上行带宽"), F("down", "下行带宽"), F("sni", "SNI"), F("obfs", "混淆"), F("skip-cert-verify", "跳过证书验证", K.BOOL))
    "tuic" -> listOf(F("uuid", "UUID"), F("password", "密码", K.SECRET), F("sni", "SNI"), F("congestion-controller", "拥塞控制", hint = "bbr / cubic"), F("udp-relay-mode", "UDP 模式", hint = "native / quic"), F("alpn", "ALPN", K.LIST), F("skip-cert-verify", "跳过证书验证", K.BOOL))
    "naive" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("protocol", "协议", hint = "https / quic"), F("sni", "SNI"))
    "ssh" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("private-key", "私钥", K.SECRET), F("host-key", "主机公钥", K.LIST))
    "mieru" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("transport", "传输", hint = "TCP / UDP"), F("port-range", "端口范围"), F("multiplexing", "多路复用"))
    "snell" -> listOf(F("psk", "PSK", K.SECRET), F("version", "版本", K.INT))
    "openvpn" -> listOf(F("proto", "传输", hint = "tcp / udp"), F("username", "用户名"), F("password", "密码", K.SECRET), F("cipher", "cipher"), F("data-ciphers", "data-ciphers", K.LIST), F("auth", "auth"))
    "socks5" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("udp", "UDP", K.BOOL), F("tls", "TLS", K.BOOL))
    "http" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("tls", "TLS", K.BOOL), F("sni", "SNI"))
    "masque" -> listOf(F("private-key", "私钥", K.SECRET), F("public-key", "公钥"), F("ip", "IPv4 地址"), F("ipv6", "IPv6 地址"), F("mtu", "MTU", K.INT))
    "sudoku" -> listOf(F("key", "Key", K.SECRET), F("aead-method", "AEAD"), F("table-type", "表类型"))
    "shadowquic" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("sni", "SNI"))
    "trusttunnel" -> listOf(F("username", "用户名"), F("password", "密码", K.SECRET), F("sni", "SNI"), F("quic", "QUIC", K.BOOL))
    else -> emptyList()
}

val EDITABLE_TYPES = listOf(
    "vless", "vmess", "trojan", "ss", "ssr", "hysteria2", "hysteria", "tuic", "anytls", "naive", "wireguard",
    "openvpn", "ssh", "mieru", "snell", "sudoku", "shadowquic", "trusttunnel", "masque", "socks5", "http",
)

private fun str(v: Any?): String = when (v) {
    null, JSONObject.NULL -> ""
    is JSONArray -> (0 until v.length()).joinToString(", ") { v.opt(it).toString() }
    else -> v.toString()
}

private fun csvArray(s: String): JSONArray = JSONArray().apply { s.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.forEach { put(it) } }

/** Node fields as editor strings; WireGuard is presented like the official app. */
private fun fieldsToForm(base: JSONObject, type: String): Map<String, String> {
    val v = HashMap<String, String>()
    base.keys().forEach { k -> v[k] = str(base.opt(k)) }
    if (type == "wireguard") {
        v["#address"] = kotlin.collections.listOf(str(base.opt("ip")), str(base.opt("ipv6"))).filter { it.isNotEmpty() }.joinToString(", ")
        val h = str(base.opt("server")); val p = str(base.opt("port"))
        v["#endpoint"] = if (h.isNotEmpty()) (if (h.contains(':')) "[$h]" else h) + (if (p.isNotEmpty()) ":$p" else "") else ""
        base.optJSONObject("amnezia-wg-option")?.let { a -> a.keys().forEach { k -> v["awg.$k"] = str(a.opt(k)) } }
    }
    return v
}

/**
 * Full-screen node editor. [subId]/[node] null = a new node for 「我的节点」.
 * The form covers the everyday fields; the YAML tab edits everything else.
 * Saving runs the engine's check (whitelist + core parse) first.
 */
@Composable
fun NodeEditorDialog(vm: MainViewModel, subId: String?, node: Node?, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val isNew = node == null
    var type by remember { mutableStateOf(node?.type ?: "vless") }
    var name by remember { mutableStateOf(node?.name ?: "") }
    val base = remember { node?.raw?.optJSONObject("Fields")?.let { JSONObject(it.toString()) } ?: JSONObject() }
    val v = remember { mutableStateMapOf<String, String>().apply { putAll(fieldsToForm(base, node?.type ?: "vless")) } }
    var tab by remember { mutableStateOf("form") }
    var yaml by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pickType by remember { mutableStateOf(false) }
    var wgPub by remember { mutableStateOf("") }

    fun load() {
        v.clear()
        v.putAll(fieldsToForm(base, type))
    }

    LaunchedEffect(v["private-key"], type) {
        val pk = v["private-key"].orEmpty()
        wgPub = ""
        if (type == "wireguard" && pk.length == 44) vm.wgKey(pk) { _, pub, _ -> wgPub = pub.orEmpty() }
    }

    fun buildNode(): JSONObject {
        val f = JSONObject(base.toString())
        val form = formFor(type)
        for (fd in form) {
            val s = v[fd.key].orEmpty().trim()
            if (s.isEmpty() && fd.kind != K.BOOL) { f.remove(fd.key); continue }
            when (fd.kind) {
                K.INT -> s.toIntOrNull()?.let { f.put(fd.key, it) } ?: f.put(fd.key, s)
                K.BOOL -> if (s == "true") f.put(fd.key, true) else f.remove(fd.key)
                K.LIST -> f.put(fd.key, csvArray(s))
                else -> f.put(fd.key, s)
            }
        }
        if (type == "wireguard") {
            listOf("private-key", "public-key", "pre-shared-key").forEach { k ->
                val s = v[k].orEmpty().trim(); if (s.isEmpty()) f.remove(k) else f.put(k, s)
            }
            f.remove("ip"); f.remove("ipv6")
            v["#address"].orEmpty().split(',').map { it.trim().substringBefore('/') }.filter { it.isNotEmpty() }.forEach { a ->
                if (a.contains(':')) f.put("ipv6", a) else f.put("ip", a)
            }
            val ep = v["#endpoint"].orEmpty().trim()
            if (ep.isNotEmpty()) {
                val host = if (ep.startsWith("[")) ep.substringAfter('[').substringBefore(']') else ep.substringBeforeLast(':')
                val port = ep.substringAfterLast(':').toIntOrNull()
                f.put("server", host); if (port != null) f.put("port", port)
            }
            mapOf("dns" to K.LIST, "allowed-ips" to K.LIST, "mtu" to K.INT, "persistent-keepalive" to K.INT, "reserved" to K.LIST).forEach { (k, kind) ->
                val s = v[k].orEmpty().trim()
                if (s.isEmpty()) f.remove(k) else when (kind) {
                    K.INT -> s.toIntOrNull()?.let { f.put(k, it) }
                    else -> f.put(k, if (k == "reserved") JSONArray().apply { s.split(',').mapNotNull { it.trim().toIntOrNull() }.forEach { put(it) } } else csvArray(s))
                }
            }
            val awg = JSONObject()
            v.keys.filter { it.startsWith("awg.") }.forEach { k ->
                val s = v[k].orEmpty().trim()
                if (s.isNotEmpty()) awg.put(k.removePrefix("awg."), s.toLongOrNull() ?: s)
            }
            if (awg.length() > 0) f.put("amnezia-wg-option", awg) else f.remove("amnezia-wg-option")
            f.put("udp", true)
        } else {
            val srv = v["server"].orEmpty().trim(); if (srv.isEmpty()) f.remove("server") else f.put("server", srv)
            v["port"].orEmpty().trim().toIntOrNull()?.let { f.put("port", it) }
        }
        return JSONObject().put("Name", name.trim()).put("Type", type).put("Fields", f)
    }

    fun save(clean: JSONObject) {
        val e = if (isNew || subId == null) vm.addManualNode(clean) else vm.saveNodeEdit(subId, node!!.name, clean)
        if (e == null) onDismiss() else err = e
    }

    fun submit() {
        err = ""; busy = true
        if (tab == "yaml") vm.checkNode(null, yaml) { n, e -> busy = false; if (n != null) save(n) else err = e ?: "校验失败" }
        else vm.checkNode(buildNode(), null) { n, e -> busy = false; if (n != null) save(n) else err = e ?: "校验失败" }
    }

    fun toYaml() {
        busy = true
        val tmp = Node.from(buildNode())
        vm.exportNode(tmp, "yaml") { t, _, e -> busy = false; if (t != null) { yaml = t; tab = "yaml" } else err = e ?: "" }
    }

    fun fromYaml() {
        busy = true
        vm.checkNode(null, yaml) { n, e ->
            busy = false
            if (n == null) { err = e ?: "YAML 无效"; return@checkNode }
            type = n.optString("Type"); name = n.optString("Name")
            val nf = n.optJSONObject("Fields") ?: JSONObject()
            base.keys().asSequence().toList().forEach { base.remove(it) }
            nf.keys().forEach { k -> base.put(k, nf.get(k)) }
            load(); tab = "form"
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = cs.background) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "关闭") }
                    Text(if (isNew) "新建节点" else "编辑节点", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = { submit() }) { Text(if (busy) "校验中…" else "保存") }
                }
                Segmented(listOf("form" to "表单", "yaml" to "YAML"), tab) { t ->
                    if (t == "yaml" && tab == "form") toYaml() else if (t == "form" && tab == "yaml") fromYaml()
                }
                if (err.isNotEmpty()) Text(err, color = cs.error, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(8.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tab == "yaml") {
                        Text("Clash/mihomo 单个节点格式，所有字段都能改；危险字段（dialer-proxy、interface-name 等）会被去掉。", color = cs.onSurfaceVariant, fontSize = 12.sp)
                        OutlinedTextField(
                            yaml, { yaml = it }, modifier = Modifier.fillMaxWidth(), minLines = 14,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    } else {
                        OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Box {
                            OutlinedTextField(
                                protoName(type), {}, readOnly = true, enabled = isNew, label = { Text("协议") }, modifier = Modifier.fillMaxWidth(),
                                trailingIcon = { if (isNew) TextButton(onClick = { pickType = true }) { Text("选择") } },
                            )
                            DropdownMenu(expanded = pickType, onDismissRequest = { pickType = false }, modifier = Modifier.heightIn(max = 400.dp)) {
                                EDITABLE_TYPES.forEach { t ->
                                    DropdownMenuItem(text = { Text(protoName(t)) }, onClick = { type = t; pickType = false; base.keys().asSequence().toList().forEach { base.remove(it) }; load() })
                                }
                            }
                        }
                        if (type == "wireguard") WireGuardForm(vm, v, wgPub) else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Field(v, F("server", "服务器"), Modifier.weight(2f))
                                Field(v, F("port", "端口", K.INT), Modifier.weight(1f))
                            }
                            formFor(type).forEach { fd -> Field(v, fd, Modifier.fillMaxWidth()) }
                            if (type in listOf("vless", "vmess", "trojan")) Text("Reality、ws/grpc/xhttp 路径等嵌套参数请在 YAML 里改", color = cs.onSurfaceVariant, fontSize = 11.sp)
                        }
                        if (node?.front?.isNotEmpty() == true) Text("此节点在订阅里经「${node.front}」中转，前置关系保持不变", color = cs.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Field(v: MutableMap<String, String>, fd: F, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    when (fd.kind) {
        K.BOOL -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text(fd.label, color = cs.onSurface, modifier = Modifier.weight(1f))
            Switch(checked = v[fd.key] == "true", onCheckedChange = { v[fd.key] = it.toString() })
        }
        else -> OutlinedTextField(
            v[fd.key].orEmpty(), { v[fd.key] = it }, label = { Text(fd.label) },
            placeholder = { if (fd.hint.isNotEmpty()) Text(fd.hint, fontSize = 12.sp) },
            singleLine = fd.kind != K.LIST, modifier = modifier,
            keyboardOptions = if (fd.kind == K.INT) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        )
    }
}

@Composable
private fun WireGuardForm(vm: MainViewModel, v: MutableMap<String, String>, pub: String) {
    val cs = MaterialTheme.colorScheme
    var awgOpen by remember { mutableStateOf(v.keys.any { it.startsWith("awg.") }) }
    SectionTitle("接口")
    OutlinedTextField(
        v["private-key"].orEmpty(), { v["private-key"] = it }, label = { Text("私钥") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            IconButton(onClick = { vm.wgKey(null) { priv, _, _ -> if (priv != null) v["private-key"] = priv } }) { Icon(Icons.Rounded.Key, "生成密钥对") }
        },
    )
    if (pub.isNotEmpty()) Text("本机公钥：$pub", color = cs.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    Field(v, F("#address", "地址", hint = "172.16.0.2/32, fd00::2/128"), Modifier.fillMaxWidth())
    Field(v, F("dns", "DNS", K.LIST, "1.1.1.1, 2606:4700:4700::1111"), Modifier.fillMaxWidth())
    Field(v, F("mtu", "MTU", K.INT, "1280"), Modifier.fillMaxWidth())
    SectionTitle("对端")
    Field(v, F("public-key", "公钥"), Modifier.fillMaxWidth())
    Field(v, F("pre-shared-key", "预共享密钥（可选）"), Modifier.fillMaxWidth())
    Field(v, F("#endpoint", "Endpoint", hint = "1.2.3.4:51820"), Modifier.fillMaxWidth())
    Field(v, F("allowed-ips", "AllowedIPs", K.LIST, "0.0.0.0/0, ::/0"), Modifier.fillMaxWidth())
    Field(v, F("persistent-keepalive", "保活间隔（秒）", K.INT, "25"), Modifier.fillMaxWidth())
    Field(v, F("reserved", "Reserved（可选）", K.LIST, "0, 0, 0"), Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("AmneziaWG 参数", color = cs.onSurface, modifier = Modifier.weight(1f))
        Switch(checked = awgOpen, onCheckedChange = { awgOpen = it; if (!it) v.keys.filter { k -> k.startsWith("awg.") }.forEach { k -> v.remove(k) } })
    }
    if (awgOpen) {
        listOf(listOf("jc", "jmin", "jmax"), listOf("s1", "s2", "s3", "s4"), listOf("h1", "h2", "h3", "h4")).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { k -> Field(v, F("awg.$k", k.uppercase(), K.INT), Modifier.weight(1f)) }
            }
        }
        listOf("i1", "i2", "i3", "i4", "i5").forEach { k -> Field(v, F("awg.$k", k.uppercase() + "（可选）"), Modifier.fillMaxWidth()) }
    }
}
