package com.sky.app

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)

    private val _settings = MutableStateFlow(prefs.load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _subs = MutableStateFlow(prefs.loadSubs())
    val subs: StateFlow<List<Subscription>> = _subs.asStateFlow()

    private val _endpoints = MutableStateFlow(prefs.loadEndpoints(_settings.value.proto))
    val endpoints: StateFlow<List<Endpoint>> = _endpoints.asStateFlow()

    private val _pings = MutableStateFlow<Map<String, Long>>(emptyMap())
    val pings: StateFlow<Map<String, Long>> = _pings.asStateFlow()

    private val _vpngate = MutableStateFlow(prefs.loadVPNGate())
    val vpngate: StateFlow<List<JSONObject>> = _vpngate.asStateFlow()

    private val _vpngatePin = MutableStateFlow(prefs.loadVPNGatePin())
    val vpngatePin: StateFlow<JSONObject?> = _vpngatePin.asStateFlow()

    private val _busy = MutableStateFlow("")
    val busy: StateFlow<String> = _busy.asStateFlow()

    private val _toast = MutableStateFlow("")
    val toast: StateFlow<String> = _toast.asStateFlow()

    fun consumeToast() { _toast.value = "" }

    fun update(f: (Settings) -> Settings) {
        val old = _settings.value
        val s = f(old)
        _settings.value = s
        prefs.save(s)
        if (s.proto != old.proto) _endpoints.value = prefs.loadEndpoints(s.proto)
    }

    private fun ctx() = getApplication<Application>()

    // ---- WARP ----

    fun scan() {
        if (_busy.value.isNotEmpty()) return
        val proto = _settings.value.proto
        viewModelScope.launch {
            _busy.value = "正在扫描 ${protoLabel(proto)} 端点（约 1–2 分钟）…"
            VpnState.log("扫描 $proto 端点")
            val r = Engine.call(ctx(), "scan", "-p", proto) { VpnState.log(it) }
            _busy.value = ""
            if (r.optString("event") == "endpoints") {
                val arr = r.optJSONArray("endpoints") ?: JSONArray()
                val list = (0 until arr.length()).map { Endpoint.from(arr.getJSONObject(it)) }
                prefs.saveEndpoints(proto, list)
                _endpoints.value = list
                _toast.value = "找到 ${list.size} 个可用端点，请手动选择"
            } else {
                _toast.value = "扫描失败：" + r.optString("msg")
            }
        }
    }

    /** The subscription node the user picked, if any (used to register WARP through it). */
    fun selectedNode(): Node? {
        val s = _settings.value
        return _subs.value.firstOrNull { it.id == s.subId }?.nodes?.firstOrNull { it.name == s.nodeName }
    }

    fun register(fresh: Boolean, viaNode: Boolean = false) {
        if (_busy.value.isNotEmpty()) return
        viewModelScope.launch {
            val args = mutableListOf("register")
            if (fresh) args += "-fresh"
            if (viaNode) {
                val node = selectedNode()
                if (node == null) {
                    _toast.value = "请先在「订阅」里选择一个能用的节点"
                    return@launch
                }
                val f = File(ctx().cacheDir, "carrier-node.json")
                withContext(Dispatchers.IO) { f.writeText(node.raw.toString()) }
                args += listOf("-via-node", f.absolutePath, "-core", Engine.coreBin(ctx()))
                _busy.value = "正在通过节点「${node.name}」注册 WARP 账号…"
            } else {
                _busy.value = "正在注册 WARP 账号…"
            }
            val r = Engine.call(ctx(), *args.toTypedArray()) { VpnState.log(it) }
            _busy.value = ""
            _toast.value = if (r.optString("event") == "registered") "WARP 账号已就绪，可以扫描端点了"
            else "注册失败：" + r.optString("msg").take(120) + if (!viaNode) "。可改用订阅节点注册" else ""
        }
    }

    // ---- VPN Gate exit ----

    fun fetchVPNGate(refresh: Boolean) {
        if (_busy.value.isNotEmpty()) return
        val proto = _settings.value.proto
        viewModelScope.launch {
            _busy.value = "正在获取 VPN Gate 中继列表…"
            val args = mutableListOf("vpngate", "-p", proto)
            if (refresh) args += "-refresh"
            val r = Engine.call(ctx(), *args.toTypedArray()) { VpnState.log(it) }
            _busy.value = ""
            if (r.optString("event") != "vpngate") {
                _toast.value = r.optString("msg").ifEmpty { "获取失败" }
                return@launch
            }
            val arr = r.optJSONArray("nodes") ?: JSONArray()
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }
                .sortedWith(compareBy({ if (it.optLong("latency_ms") > 0) 0 else 1 }, { it.optLong("latency_ms") }))
            prefs.saveVPNGate(list)
            _vpngate.value = list
            _toast.value = "共 ${list.size} 个中继，开始自动测试…"
            if (_settings.value.endpoint.isNotEmpty()) testVPNGate()
        }
    }

    /**
     * Real OpenVPN handshake + download test of the relays through the chosen
     * WARP entry endpoint. Results only rank the list; nothing is selected.
     */
    fun testVPNGate(all: Boolean = false) {
        if (_busy.value.isNotEmpty()) return
        val s = _settings.value
        if (s.endpoint.isEmpty()) {
            _toast.value = "请先选择 WARP 入口端点，测试走同一条路径"
            return
        }
        val list = _vpngate.value
        if (list.isEmpty()) {
            fetchVPNGate(false)
            return
        }
        val targets = if (all) list else list.take(30)
        val core = ctx().applicationInfo.nativeLibraryDir + "/libmihomo.so"
        viewModelScope.launch {
            _busy.value = "正在测试 ${targets.size} 个中继（真实握手，经 ${s.endpoint}）…"
            val r = Engine.call(
                ctx(), "vpngate-test", "-p", s.proto, "-endpoint", s.endpoint, "-core", core,
                "-ids", targets.joinToString(",") { it.optString("id") }, "-c", "5",
                onProgress = { p ->
                    _busy.value = "正在测试中继 ${p.optInt("done")}/${p.optInt("total")}…"
                },
            ) { VpnState.log(it) }
            _busy.value = ""
            if (r.optString("event") != "vpngate_test") {
                _toast.value = r.optString("msg").ifEmpty { "测试失败" }
                return@launch
            }
            val res = r.optJSONArray("results") ?: JSONArray()
            val byId = (0 until res.length()).map { res.getJSONObject(it) }.associateBy { it.optString("id") }
            val merged = _vpngate.value.map { n ->
                val t = byId[n.optString("id")] ?: return@map n
                JSONObject(n.toString()).apply {
                    put("test_ms", t.optLong("ms"))
                    put("test_bps", t.optLong("bps"))
                    if (t.has("err")) put("test_err", t.optString("err")) else remove("test_err")
                }
            }.sortedWith(
                compareBy<JSONObject>(
                    {
                        when {
                            it.has("test_err") -> 2
                            it.optLong("test_ms") > 0 -> 0
                            else -> 1
                        }
                    },
                    { if (it.optLong("test_ms") > 0) it.optLong("test_ms") else it.optLong("latency_ms") },
                ),
            )
            prefs.saveVPNGate(merged)
            _vpngate.value = merged
            // Refresh the pinned copy's test fields without changing the pin itself.
            _vpngatePin.value?.let { pin ->
                merged.firstOrNull { it.optString("id") == pin.optString("id") }?.let {
                    prefs.saveVPNGatePin(it); _vpngatePin.value = it
                }
            }
            _toast.value = "测试完成：${r.optInt("ok")}/${r.optInt("total")} 个可用，请手动选择"
        }
    }

    /** Pins one relay as the exit (null = Cloudflare's own exit). Never changed automatically. */
    fun pinVPNGate(node: JSONObject?) {
        prefs.saveVPNGatePin(node)
        _vpngatePin.value = node
        if (node != null) update { it.copy(mode = "warp") }
    }

    // ---- Subscriptions ----

    fun addSubscription(name: String, url: String) = fetchSub(null, name, url)

    fun refreshSub(id: String) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        fetchSub(s.id, s.name, s.url)
    }

    fun deleteSub(id: String) {
        _subs.value = _subs.value.filterNot { it.id == id }
        prefs.saveSubs(_subs.value)
        if (_settings.value.subId == id) update { it.copy(subId = "", nodeName = "") }
    }

    private fun fetchSub(id: String?, name: String, url: String) {
        if (_busy.value.isNotEmpty()) return
        viewModelScope.launch {
            _busy.value = "正在获取订阅…"
            val r = Engine.call(ctx(), "sub-fetch", "-url", url.trim(), "-ua", _settings.value.userAgent) { VpnState.log(it) }
            _busy.value = ""
            if (r.optString("event") != "nodes") {
                _toast.value = "导入失败：" + r.optString("msg")
                return@launch
            }
            val arr = r.optJSONArray("nodes") ?: JSONArray()
            val nodes = (0 until arr.length()).map { Node.from(arr.getJSONObject(it)) }
            val subId = id ?: UUID.randomUUID().toString().take(8)
            val displayName = name.ifBlank { defaultSubName(url) }
            val sub = Subscription(subId, displayName, url.trim(), nodes, System.currentTimeMillis())
            _subs.value = if (id == null) _subs.value + sub else _subs.value.map { if (it.id == id) sub else it }
            prefs.saveSubs(_subs.value)
            // Updating a subscription never changes the node the user picked.
            val cur = _settings.value
            if (cur.subId == subId && nodes.none { it.name == cur.nodeName }) {
                _toast.value = "已更新 ${nodes.size} 个节点；你选择的节点「${cur.nodeName}」已不在订阅中，请重新选择"
            } else {
                _toast.value = "已导入 ${nodes.size} 个节点"
            }
        }
    }

    fun pingSub(id: String) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        if (_busy.value.isNotEmpty()) return
        viewModelScope.launch {
            _busy.value = "正在测试延迟…"
            val f = File(ctx().cacheDir, "ping-nodes.json")
            withContext(Dispatchers.IO) { f.writeText(JSONArray().apply { s.nodes.forEach { put(it.raw) } }.toString()) }
            val r = Engine.call(ctx(), "ping", "-nodes", f.absolutePath)
            _busy.value = ""
            val res = r.optJSONObject("result") ?: JSONObject()
            val m = _pings.value.toMutableMap()
            res.keys().forEach { k -> m["$id/$k"] = res.optLong(k, -1) }
            _pings.value = m
        }
    }

    fun selectNode(subId: String, node: String) = update { it.copy(mode = "sub", subId = subId, nodeName = node) }
    fun pickNodeOnly(subId: String, node: String) = update { it.copy(subId = subId, nodeName = node) }
    fun selectEndpoint(ep: String) = update { it.copy(mode = "warp", endpoint = ep) }

    // ---- Session ----

    fun currentLabel(): String {
        val s = _settings.value
        return if (s.mode == "sub") s.nodeName else s.endpoint
    }

    /** Builds the session spec, or returns an error message. */
    fun buildSpec(): Pair<JSONObject?, String> {
        val s = _settings.value
        val spec = JSONObject()
            .put("mode", s.mode)
            .put("proxy_mode", s.proxyMode)
            .put("fail_action", s.failAction)
            .put("ip_change_action", s.ipChangeAction)
            .put("check_interval", s.checkInterval)
            .put("ip_interval", s.ipInterval)
            .put("fail_limit", s.failLimit)
            .put("mtu", 1280)
            .put("mixed_port", 17890)
            .put("api_port", 17891)
            .put("warp_v6", s.warpV6)
        if (s.dns.isNotBlank()) spec.put("dns", s.dns)
        if (s.mode == "sub") {
            val sub = _subs.value.firstOrNull { it.id == s.subId }
                ?: return null to "请先在「节点」页选择一个订阅节点"
            val node = sub.nodes.firstOrNull { it.name == s.nodeName }
                ?: return null to "所选节点已不存在，请重新选择"
            spec.put("node", node.raw).put("label", node.name)
        } else {
            if (s.endpoint.isBlank()) return null to "请先在「节点」页扫描并选择一个 WARP 端点"
            spec.put("proto", s.proto).put("endpoint", s.endpoint).put("label", "${protoLabel(s.proto)} · ${s.endpoint}")
            _vpngatePin.value?.let { pin ->
                spec.put("vpngate", pin)
                spec.put("label", "${protoLabel(s.proto)} · ${s.endpoint} → ${pin.optString("country_short")} ${pin.optString("ip")}")
            }
        }
        return spec to ""
    }

    fun startVpn(): String {
        val (spec, err) = buildSpec()
        if (spec == null) return err
        val i = Intent(ctx(), SkyVpnService::class.java)
            .setAction(SkyVpnService.ACTION_START)
            .putExtra(SkyVpnService.EXTRA_SPEC, spec.toString())
        VpnState.log("连接方式：" + if (_settings.value.mode == "sub") "订阅节点" else "WARP（${protoLabel(_settings.value.proto)}）")
        ContextCompat.startForegroundService(ctx(), i)
        return ""
    }

    fun stopVpn() {
        val i = Intent(ctx(), SkyVpnService::class.java).setAction(SkyVpnService.ACTION_STOP)
        ctx().startService(i)
    }

    private fun defaultSubName(url: String): String =
        runCatching { java.net.URI(url.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "订阅 ${_subs.value.size + 1}"
}

fun protoLabel(p: String) = when (p) {
    "awg" -> "AmneziaWG"
    "wg" -> "WireGuard"
    "masque" -> "MASQUE"
    "masque-h2" -> "MASQUE-H2"
    else -> p
}

fun flagOf(cc: String): String {
    if (cc.length != 2) return "🌐"
    val u = cc.uppercase()
    return String(Character.toChars(0x1F1E6 + (u[0] - 'A'))) + String(Character.toChars(0x1F1E6 + (u[1] - 'A')))
}
