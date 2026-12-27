package com.sky.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Process-wide node data and operations, shared by the UI and the auto-updater
 * (which keeps running while the VPN service holds the process). Nothing here
 * ever changes the node, endpoint or relay the user picked.
 */
object Repo {
    private lateinit var app: Application
    private lateinit var prefs: Prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val opLock = Mutex()

    private val _settings = MutableStateFlow<Settings>(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _subs = MutableStateFlow<List<Subscription>>(emptyList())
    val subs: StateFlow<List<Subscription>> = _subs.asStateFlow()

    private val _endpoints = MutableStateFlow<List<Endpoint>>(emptyList())
    val endpoints: StateFlow<List<Endpoint>> = _endpoints.asStateFlow()

    private val _pings = MutableStateFlow<Map<String, Long>>(emptyMap())
    val pings: StateFlow<Map<String, Long>> = _pings.asStateFlow()

    private val _vpngate = MutableStateFlow<List<JSONObject>>(emptyList())
    val vpngate: StateFlow<List<JSONObject>> = _vpngate.asStateFlow()

    private val _vpngatePin = MutableStateFlow<JSONObject?>(null)
    val vpngatePin: StateFlow<JSONObject?> = _vpngatePin.asStateFlow()

    private val _busy = MutableStateFlow("")
    val busy: StateFlow<String> = _busy.asStateFlow()

    private val _toast = MutableStateFlow("")
    val toast: StateFlow<String> = _toast.asStateFlow()

    private var started = false

    fun init(a: Application) {
        if (started) return
        started = true
        app = a
        prefs = Prefs(a)
        _settings.value = prefs.load()
        _subs.value = prefs.loadSubs()
        _endpoints.value = prefs.loadEndpoints(_settings.value.proto)
        _pings.value = prefs.loadPings()
        _vpngate.value = prefs.loadVPNGate()
        _vpngatePin.value = prefs.loadVPNGatePin()
        scope.launch { autoTicker() }
    }

    fun consumeToast() { _toast.value = "" }

    fun update(f: (Settings) -> Settings) {
        val old = _settings.value
        val s = f(old)
        _settings.value = s
        prefs.save(s)
        if (s.proto != old.proto) _endpoints.value = prefs.loadEndpoints(s.proto)
    }

    /** Runs one foreground operation; refuses while another one runs. */
    private fun launchOp(block: suspend () -> Unit) {
        if (_busy.value.isNotEmpty() || opLock.isLocked) return
        scope.launch { opLock.withLock { try { block() } finally { _busy.value = "" } } }
    }

    // ---- WARP ----

    fun scan() = launchOp { doScan() }

    private suspend fun doScan(): Boolean {
        val proto = _settings.value.proto
        _busy.value = "扫描 ${protoLabel(proto)} 端点…"
        VpnState.log("扫描 $proto 端点")
        val r = Engine.call(app, "scan", "-p", proto) { VpnState.log(it) }
        if (r.optString("event") == "endpoints") {
            val arr = r.optJSONArray("endpoints") ?: JSONArray()
            val list = (0 until arr.length()).map { Endpoint.from(arr.getJSONObject(it)) }
            prefs.saveEndpoints(proto, list)
            if (_settings.value.proto == proto) _endpoints.value = list
            _toast.value = "${list.size} 个端点"
            return true
        }
        _toast.value = "扫描失败：" + r.optString("msg")
        return false
    }

    // ---- Cache clearing: drop stale data, then fetch it again. Never changes a selection. ----

    private fun connected(): Boolean = VpnState.session.value.phase.let { it != Phase.IDLE }

    private suspend fun clearCoreCache() {
        if (!connected()) Engine.call(app, "clear-cache", "-what", "core") { VpnState.log(it) }
    }

    fun clearWarpCache() = launchOp {
        val proto = _settings.value.proto
        _busy.value = "清除 ${protoLabel(proto)} 端点缓存…"
        Engine.call(app, "clear-cache", "-what", "warp", "-p", proto) { VpnState.log(it) }
        prefs.saveEndpoints(proto, emptyList())
        _endpoints.value = emptyList()
        clearCoreCache()
        VpnState.log("已清除 $proto 端点缓存，重新扫描")
        doScan()
    }

    fun clearVPNGateCache() = launchOp { doClearVPNGate() }

    private suspend fun doClearVPNGate() {
        _busy.value = "清除 VPN Gate 缓存…"
        Engine.call(app, "clear-cache", "-what", "vpngate") { VpnState.log(it) }
        prefs.saveVPNGate(emptyList())
        _vpngate.value = emptyList()
        VpnState.log("已清除 VPN Gate 缓存，重新获取")
        if (doFetchVPNGate(true) && carrierArgs() != null) doTestVPNGate(TestScope.TOP)
    }

    fun clearSubCache(id: String) = launchOp { doClearSub(id) }

    private suspend fun doClearSub(id: String) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        _busy.value = "清除「${s.name}」缓存…"
        val m = _pings.value.filterKeys { !it.startsWith("$id/") }
        _pings.value = m
        prefs.savePings(m)
        clearCoreCache()
        VpnState.log("已清除订阅「${s.name}」缓存，重新获取")
        if (!doFetchSub(s.id, s.name, s.url, s.via)) {
            _toast.value = "缓存已清除，但更新失败，保留原节点：" + _toast.value.removePrefix("订阅失败：").take(80)
        }
    }

    fun clearAllCaches() = launchOp {
        _busy.value = "清除全部缓存…"
        Engine.call(app, "clear-cache", "-what", "warp") { VpnState.log(it) }
        listOf("awg", "wg", "masque", "masque-h2").forEach { prefs.saveEndpoints(it, emptyList()) }
        _endpoints.value = emptyList()
        clearCoreCache()
        _subs.value.toList().forEach { doClearSub(it.id) }
        doClearVPNGate()
        doScan()
        _toast.value = "全部缓存已清除并重新获取"
    }

    fun selectedNode(): Node? {
        val s = _settings.value
        return _subs.value.firstOrNull { it.id == s.subId }?.nodes?.firstOrNull { it.name == s.nodeName }
    }

    fun register(fresh: Boolean, viaNode: Boolean) = launchOp {
        val args = mutableListOf("register")
        if (fresh) args += "-fresh"
        if (viaNode) {
            val node = selectedNode()
            if (node == null) {
                _toast.value = "先选一个订阅节点"
                return@launchOp
            }
            val f = File(app.cacheDir, "carrier-node.json")
            withContext(Dispatchers.IO) { f.writeText(node.raw.toString()) }
            args += listOf("-via-node", f.absolutePath, "-core", Engine.coreBin(app))
            _busy.value = "经「${node.name}」注册…"
        } else {
            _busy.value = "注册 WARP 账号…"
        }
        val r = Engine.call(app, *args.toTypedArray()) { VpnState.log(it) }
        _toast.value = if (r.optString("event") == "registered") "WARP 账号已就绪"
        else "注册失败：" + r.optString("msg").take(120)
    }

    // ---- VPN Gate exit ----

    fun fetchVPNGate(refresh: Boolean) = launchOp {
        if (doFetchVPNGate(refresh) && carrierArgs() != null) doTestVPNGate(TestScope.TOP)
    }

    private suspend fun doFetchVPNGate(refresh: Boolean): Boolean {
        _busy.value = "获取 VPN Gate 列表…"
        val args = mutableListOf("vpngate", "-p", _settings.value.proto)
        if (refresh) args += "-refresh"
        val r = Engine.call(app, *args.toTypedArray()) { VpnState.log(it) }
        if (r.optString("event") != "vpngate") {
            _toast.value = r.optString("msg").ifEmpty { "获取失败" }
            return false
        }
        val arr = r.optJSONArray("nodes") ?: JSONArray()
        // Keep earlier test results for relays that are still listed.
        val old = _vpngate.value.associateBy { it.optString("id") }
        val list = (0 until arr.length()).map { i ->
            val n = arr.getJSONObject(i)
            old[n.optString("id")]?.let { o ->
                listOf("test_ms", "test_bps", "test_err").forEach { k -> if (o.has(k)) n.put(k, o.get(k)) }
            }
            n
        }
        val sorted = sortRelays(list)
        prefs.saveVPNGate(sorted)
        _vpngate.value = sorted
        return true
    }

    enum class TestScope { TOP, OK, ALL }

    fun testVPNGate(scopeSel: TestScope) = launchOp { doTestVPNGate(scopeSel) }

    /** The carrier the relays are tested through: the active subscription node or WARP endpoint. */
    private suspend fun carrierArgs(): List<String>? {
        val s = _settings.value
        if (s.mode == "sub") {
            val node = selectedNode() ?: return null
            val f = File(app.cacheDir, "probe-node.json")
            withContext(Dispatchers.IO) { f.writeText(node.raw.toString()) }
            return listOf("-node", f.absolutePath)
        }
        if (s.endpoint.isEmpty()) return null
        return listOf("-endpoint", s.endpoint)
    }

    private suspend fun doTestVPNGate(sel: TestScope): Boolean {
        val carrier = carrierArgs()
        if (carrier == null) {
            _toast.value = "先选 WARP 端点或订阅节点"
            return false
        }
        var list = _vpngate.value
        if (list.isEmpty()) {
            if (!doFetchVPNGate(false)) return false
            list = _vpngate.value
        }
        val targets = when (sel) {
            TestScope.ALL -> list
            TestScope.TOP -> list.take(30)
            TestScope.OK -> list.filter { it.optLong("test_ms") > 0 && !it.has("test_err") }.ifEmpty { list.take(30) }
        }
        _busy.value = "测试 ${targets.size} 个中继…"
        val r = Engine.call(
            app, "vpngate-test", "-p", _settings.value.proto, "-core", Engine.coreBin(app),
            "-ids", targets.joinToString(",") { it.optString("id") }, "-c", "5", *carrier.toTypedArray(),
            onProgress = { p -> _busy.value = "测试中继 ${p.optInt("done")}/${p.optInt("total")}" },
        ) { VpnState.log(it) }
        if (r.optString("event") != "vpngate_test") {
            _toast.value = r.optString("msg").ifEmpty { "测试失败" }
            return false
        }
        val res = r.optJSONArray("results") ?: JSONArray()
        val byId = (0 until res.length()).map { res.getJSONObject(it) }.associateBy { it.optString("id") }
        val merged = sortRelays(
            _vpngate.value.map { n ->
                val t = byId[n.optString("id")] ?: return@map n
                JSONObject(n.toString()).apply {
                    put("test_ms", t.optLong("ms"))
                    put("test_bps", t.optLong("bps"))
                    if (t.has("err")) put("test_err", t.optString("err")) else remove("test_err")
                }
            },
        )
        prefs.saveVPNGate(merged)
        _vpngate.value = merged
        _vpngatePin.value?.let { pin ->
            merged.firstOrNull { it.optString("id") == pin.optString("id") }?.let {
                prefs.saveVPNGatePin(it); _vpngatePin.value = it
            }
        }
        _toast.value = "${r.optInt("ok")}/${r.optInt("total")} 可用"
        return true
    }

    private fun sortRelays(list: List<JSONObject>) = list.sortedWith(
        compareBy<JSONObject>(
            {
                when {
                    it.has("test_err") -> 2
                    it.optLong("test_ms") > 0 -> 0
                    else -> 1
                }
            },
            {
                when {
                    it.optLong("test_ms") > 0 -> it.optLong("test_ms")
                    it.optLong("latency_ms") > 0 -> it.optLong("latency_ms")
                    else -> Long.MAX_VALUE
                }
            },
        ),
    )

    /** Pins one relay as the exit (null = no relay). Never changed automatically. */
    fun pinVPNGate(node: JSONObject?) {
        prefs.saveVPNGatePin(node)
        _vpngatePin.value = node
    }

    // ---- Subscriptions ----

    fun addSubscription(name: String, url: String, via: Node? = null) = launchOp { doFetchSub(null, name, url, via?.raw) }

    fun refreshSub(id: String) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        launchOp { doFetchSub(s.id, s.name, s.url, s.via) }
    }

    fun deleteSub(id: String) {
        _subs.value = _subs.value.filterNot { it.id == id }
        prefs.saveSubs(_subs.value)
        if (_settings.value.subId == id) update { it.copy(subId = "", nodeName = "") }
    }

    private suspend fun doFetchSub(id: String?, name: String, url: String, via: JSONObject? = null): Boolean {
        val args = mutableListOf("sub-fetch", "-url", url.trim(), "-ua", _settings.value.userAgent)
        val isUrl = url.trim().startsWith("http://", true) || url.trim().startsWith("https://", true)
        val phase = VpnState.session.value.phase
        if (isUrl && via != null) {
            // Fetched through the node the user chose for this subscription.
            val f = File(app.cacheDir, "fetch-via-node.json")
            withContext(Dispatchers.IO) { f.writeText(via.toString()) }
            args += listOf("-via-node", f.absolutePath, "-core", Engine.coreBin(app))
            _busy.value = "经「${via.optString("Name")}」获取订阅…"
        } else if (isUrl && (phase == Phase.CONNECTED || phase == Phase.DEGRADED)) {
            // Sky itself is excluded from its tunnel; go through the live session.
            args += listOf("-proxy", "http://127.0.0.1:$SESSION_MIXED_PORT")
            _busy.value = "经当前连接获取订阅…"
        } else {
            _busy.value = "获取订阅…"
        }
        val r = Engine.call(app, *args.toTypedArray()) { VpnState.log(it) }
        if (r.optString("event") != "nodes") {
            _toast.value = "订阅失败：" + r.optString("msg")
            return false
        }
        val arr = r.optJSONArray("nodes") ?: JSONArray()
        val nodes = (0 until arr.length()).map { Node.from(arr.getJSONObject(it)) }
        val subId = id ?: UUID.randomUUID().toString().take(8)
        val displayName = name.ifBlank { defaultSubName(url) }
        val sub = Subscription(subId, displayName, url.trim(), nodes, System.currentTimeMillis(), via)
        _subs.value = if (id == null) _subs.value + sub else _subs.value.map { if (it.id == id) sub else it }
        prefs.saveSubs(_subs.value)
        val cur = _settings.value
        _toast.value = if (cur.subId == subId && nodes.none { it.name == cur.nodeName })
            "所选节点「${cur.nodeName}」已不在订阅中" else "${nodes.size} 个节点"
        return true
    }

    fun pingSub(id: String, onlyOk: Boolean) = launchOp { doPing(id, onlyOk) }

    private suspend fun doPing(id: String, onlyOk: Boolean) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        val okNodes = s.nodes.filter { (_pings.value["$id/${it.name}"] ?: -1) >= 0 }
        val nodes = if (onlyOk && okNodes.isNotEmpty()) okNodes else s.nodes
        _busy.value = "测试 ${nodes.size} 个节点…"
        val f = File(app.cacheDir, "ping-nodes.json")
        withContext(Dispatchers.IO) { f.writeText(JSONArray().apply { nodes.forEach { put(it.raw) } }.toString()) }
        val r = Engine.call(app, "ping", "-nodes", f.absolutePath)
        val res = r.optJSONObject("result") ?: JSONObject()
        val m = _pings.value.toMutableMap()
        res.keys().forEach { k -> m["$id/$k"] = res.optLong(k, -1) }
        _pings.value = m
        prefs.savePings(m)
    }

    fun selectNode(subId: String, node: String) = update { it.copy(mode = "sub", subId = subId, nodeName = node) }
    fun selectEndpoint(ep: String) = update { it.copy(mode = "warp", endpoint = ep) }

    private fun defaultSubName(url: String): String =
        runCatching { java.net.URI(url.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "订阅 ${_subs.value.size + 1}"

    // ---- Auto update ----

    /** Called when the app comes to the foreground. */
    fun onAppOpened() {
        val s = _settings.value
        if (s.autoUpdate && s.autoMode == "open" && due(prefs.lastAuto())) runAuto()
    }

    private fun due(since: Long) = System.currentTimeMillis() - since >= _settings.value.autoHours * 3_600_000L

    private suspend fun autoTicker() {
        while (true) {
            delay(60_000)
            val s = _settings.value
            if (VpnState.session.value.phase == Phase.CONNECTED) prefs.addUsage(60_000)
            if (!s.autoUpdate) continue
            when (s.autoMode) {
                "interval" -> if (due(prefs.lastAuto())) runAuto()
                "usage" -> if (prefs.usage() >= s.autoHours * 3_600_000L) runAuto()
            }
        }
    }

    fun runAuto() = launchOp {
        VpnState.log("自动更新开始")
        _subs.value.toList().forEach { sub ->
            doFetchSub(sub.id, sub.name, sub.url, sub.via)
            doPing(sub.id, onlyOk = false)
        }
        doScan()
        if (doFetchVPNGate(true) && carrierArgs() != null) doTestVPNGate(TestScope.ALL)
        prefs.markAuto()
        VpnState.log("自动更新完成")
        _toast.value = "自动更新完成"
    }

    fun lastAuto(): Long = prefs.lastAuto()
}
