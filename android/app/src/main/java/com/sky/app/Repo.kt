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

    const val MAX_IMPORT_BYTES = 4 * 1024 * 1024
    val RESERVED_NAMES = setOf(
        "warp", "psiphon", "openvpn exit", "direct", "reject", "global", "pass",
        "compatible", "probe", "sub-base", "sub-exit", "sky-delay",
    )

    /** Mirrors the engine's sanitizeName: names go into YAML and rule targets. */
    fun cleanNodeName(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            sb.append(if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '_' || ch == '.' || ch == ' ') ch else ' ')
        }
        return sb.toString().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(44)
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

    fun addSubscription(name: String, url: String, via: Node? = null) = launchOp {
        val t = url.trim()
        val remote = t.startsWith("http://", true) || t.startsWith("https://", true)
        if (remote && !t.contains('\n')) {
            doFetchSub(null, name, t, via?.raw)
        } else {
            // Pasted / scanned node links or config text: kept on the device.
            importLocal(name, t.toByteArray(), "", "", null)
        }
    }

    /** Imports a file the user picked (Clash YAML, base64, links, WireGuard .conf, OpenVPN .ovpn). */
    fun importFile(name: String, uri: android.net.Uri, fileName: String, ovpnUser: String, ovpnPass: String) = launchOp {
        _busy.value = "读取文件…"
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openInputStream(uri)?.use { ins ->
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val n = ins.read(chunk)
                        if (n < 0) break
                        buf.write(chunk, 0, n)
                        if (buf.size() > MAX_IMPORT_BYTES) return@runCatching null
                    }
                    buf.toByteArray()
                }
            }.getOrNull()
        }
        if (bytes == null) {
            _toast.value = "无法读取文件，或文件超过 4 MB"
            return@launchOp
        }
        importLocal(name.ifBlank { fileName.substringBeforeLast('.').ifBlank { fileName } }, bytes, ovpnUser, ovpnPass, fileName)
    }

    private suspend fun importLocal(name: String, bytes: ByteArray, ovpnUser: String, ovpnPass: String, fileName: String?) {
        val id = UUID.randomUUID().toString().take(8)
        val f = localFile(id)
        withContext(Dispatchers.IO) { f.parentFile?.mkdirs(); f.writeBytes(bytes) }
        val display = name.ifBlank { fileName ?: "导入 ${_subs.value.size + 1}" }
        val ok = doFetchSub(null, display, Subscription.LOCAL_PREFIX + id, null, newId = id, ovpnUser = ovpnUser, ovpnPass = ovpnPass)
        if (!ok) withContext(Dispatchers.IO) { f.delete() }
    }

    private fun localFile(id: String) = File(File(app.filesDir, "subs"), "$id.txt")

    fun refreshSub(id: String) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        launchOp { doFetchSub(s.id, s.name, s.url, s.via) }
    }

    fun deleteSub(id: String) {
        val s = _subs.value.firstOrNull { it.id == id }
        _subs.value = _subs.value.filterNot { it.id == id }
        prefs.saveSubs(_subs.value)
        if (s?.local == true) localFile(id).delete()
        if (_settings.value.subId == id) update { it.copy(subId = "", nodeName = "") }
    }

    private suspend fun doFetchSub(
        id: String?, name: String, url: String, via: JSONObject? = null,
        newId: String? = null, ovpnUser: String? = null, ovpnPass: String? = null,
    ): Boolean {
        val old = id?.let { i -> _subs.value.firstOrNull { it.id == i } }
        if (old?.manual == true || url.startsWith(Subscription.MANUAL_PREFIX)) {
            _toast.value = "手动添加的节点无需更新"
            return true
        }
        val subId = id ?: newId ?: UUID.randomUUID().toString().take(8)
        val user = ovpnUser ?: old?.ovpnUser ?: ""
        val pass = ovpnPass ?: old?.ovpnPass ?: ""
        val args = mutableListOf<String>()
        val isLocal = url.startsWith(Subscription.LOCAL_PREFIX)
        val isUrl = !isLocal && (url.trim().startsWith("http://", true) || url.trim().startsWith("https://", true))
        if (isLocal) {
            val f = localFile(url.removePrefix(Subscription.LOCAL_PREFIX))
            if (!f.exists()) {
                _toast.value = "本地导入的原文件已丢失，无法更新"
                return false
            }
            args += listOf("sub-fetch", "-file", f.absolutePath, "-name", name)
            _busy.value = "解析「$name」…"
        } else {
            args += listOf("sub-fetch", "-url", url.trim(), "-ua", _settings.value.userAgent, "-name", name)
        }
        if (user.isNotEmpty()) args += listOf("-ovpn-user", user, "-ovpn-pass", pass)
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
        } else if (isUrl) {
            _busy.value = "获取订阅…"
        }
        val r = Engine.call(app, *args.toTypedArray()) { VpnState.log(it) }
        if (r.optString("event") != "nodes") {
            _toast.value = "订阅失败：" + r.optString("msg")
            return false
        }
        val arr = r.optJSONArray("nodes") ?: JSONArray()
        val renames = old?.renames ?: emptyMap()
        val edits = old?.edits ?: emptyMap()
        val hidden = old?.hidden ?: emptySet()
        val fetched = (0 until arr.length()).map { Node.from(arr.getJSONObject(it)) }.filter { it.name !in hidden }
        val nodes = applyRenames(applyEdits(fetched, edits), renames)
        val displayName = name.ifBlank { defaultSubName(url) }
        val sub = Subscription(subId, displayName, url.trim(), nodes, System.currentTimeMillis(), via, renames, user, pass, edits, hidden)
        _subs.value = if (old == null) _subs.value + sub else _subs.value.map { if (it.id == subId) sub else it }
        prefs.saveSubs(_subs.value)
        val cur = _settings.value
        val skipped = r.optInt("skipped")
        _toast.value = when {
            cur.subId == subId && nodes.none { it.name == cur.nodeName } -> "所选节点「${cur.nodeName}」已不在订阅中"
            skipped > 0 -> "${nodes.size} 个节点（跳过 $skipped 个不支持的）"
            else -> "${nodes.size} 个节点"
        }
        return true
    }

    /** Re-applies the user's edits after an update; the fresh provider copy becomes the new base. */
    private fun applyEdits(nodes: List<Node>, edits: Map<String, JSONObject>): List<Node> {
        if (edits.isEmpty()) return nodes
        return nodes.map { n ->
            val e = edits[n.name] ?: return@map n
            val o = JSONObject(e.toString())
            o.put("orig", n.name)
            o.put("base", JSONObject(n.raw.toString()).apply { remove("base") })
            if (n.front.isNotEmpty()) o.put("front", n.front) else o.remove("front")
            Node.from(o)
        }
    }

    /** Re-applies the user's renames after an update; a rename that would collide is skipped. */
    private fun applyRenames(nodes: List<Node>, renames: Map<String, String>): List<Node> {
        if (renames.isEmpty()) return nodes
        val used = nodes.map { it.name }.toMutableSet()
        return nodes.map { n ->
            val want = renames[n.name] ?: return@map n
            if (want == n.name || want in used) return@map n
            used.remove(n.name); used.add(want)
            n.renamed(want)
        }
    }

    /** Renames one node. Returns an error message, or null when done. */
    fun renameNode(subId: String, current: String, wanted: String): String? {
        val s = _subs.value.firstOrNull { it.id == subId } ?: return "订阅不存在"
        val node = s.nodes.firstOrNull { it.name == current } ?: return "节点不存在"
        val cur = _settings.value
        val inUse = VpnState.session.value.phase != Phase.IDLE &&
            ((cur.subId == subId && cur.nodeName == current) || (cur.subViaSub == subId && cur.subVia == current))
        if (inUse) return "节点正在使用，断开后再改名"
        val name = cleanNodeName(wanted)
        if (name.isEmpty()) return "名称不能为空（只保留文字、数字、空格和 - _ .）"
        if (name.lowercase() in RESERVED_NAMES) return "「$name」是保留名，换一个"
        if (name != current && s.nodes.any { it.name == name }) return "同一订阅里已有「$name」"
        if (name == current) return null
        val nodes = s.nodes.map { if (it.name == current) it.renamed(name) else it }
        val renames = s.renames.toMutableMap().apply { put(node.orig, name) }
        val edits = s.edits.toMutableMap().apply { get(node.orig)?.let { e -> put(node.orig, JSONObject(e.toString()).put("Name", name)) } }
        _subs.value = _subs.value.map { if (it.id == subId) it.copy(nodes = nodes, renames = renames, edits = edits) else it }
        prefs.saveSubs(_subs.value)
        val m = _pings.value.toMutableMap()
        m.remove("$subId/$current")?.let { m["$subId/$name"] = it }
        _pings.value = m
        prefs.savePings(m)
        if (cur.subId == subId && cur.nodeName == current) update { it.copy(nodeName = name) }
        if (cur.subViaSub == subId && cur.subVia == current) update { it.copy(subVia = name) }
        return null
    }

    // ---- Node editing / sharing ----

    private fun nodeInUse(subId: String, name: String): Boolean {
        val cur = _settings.value
        return VpnState.session.value.phase != Phase.IDLE &&
            ((cur.subId == subId && cur.nodeName == name) || (cur.subViaSub == subId && cur.subVia == name))
    }

    /** Validates an edited node with the engine (whitelist + core parse). cb(cleanNode, error) on the main thread. */
    fun checkNode(node: JSONObject?, yaml: String?, cb: (JSONObject?, String?) -> Unit) {
        scope.launch {
            val args = mutableListOf("node-check", "-core", Engine.coreBin(app))
            val f = File(app.cacheDir, if (yaml != null) "edit-node.yaml" else "edit-node.json")
            withContext(Dispatchers.IO) { f.writeText(yaml ?: node.toString()) }
            args += listOf(if (yaml != null) "-yaml" else "-node", f.absolutePath)
            val r = Engine.call(app, *args.toTypedArray())
            if (r.optString("event") == "node") cb(r.optJSONObject("node"), null) else cb(null, r.optString("msg").ifEmpty { "校验失败" })
        }
    }

    fun exportNode(node: Node, format: String, cb: (String?, String, String?) -> Unit) {
        scope.launch {
            val f = File(app.cacheDir, "export-node.json")
            withContext(Dispatchers.IO) { f.writeText(node.raw.toString()) }
            val r = Engine.call(app, "node-export", "-node", f.absolutePath, "-format", format)
            if (r.optString("event") == "export") cb(r.optString("text"), r.optString("format"), null)
            else cb(null, format, r.optString("msg"))
        }
    }

    /** WireGuard keys: generate a pair (private = null) or derive the public key. cb(private, public, error). */
    fun wgKey(private: String?, cb: (String?, String?, String?) -> Unit) {
        scope.launch {
            val args = mutableListOf("wg-key")
            if (!private.isNullOrBlank()) args += listOf("-private", private.trim())
            val r = Engine.call(app, *args.toTypedArray())
            if (r.optString("event") == "wg_key") cb(r.optString("private"), r.optString("public"), null)
            else cb(null, null, r.optString("msg"))
        }
    }

    /** Saves an engine-checked node over [current] in [subId]. Returns an error or null. */
    fun saveNodeEdit(subId: String, current: String, clean: JSONObject): String? {
        val s = _subs.value.firstOrNull { it.id == subId } ?: return "订阅不存在"
        val old = s.nodes.firstOrNull { it.name == current } ?: return "节点不存在"
        if (nodeInUse(subId, current)) return "节点正在使用，断开后再修改"
        val name = cleanNodeName(clean.optString("Name"))
        if (name.isEmpty()) return "名称不能为空"
        if (name.lowercase() in RESERVED_NAMES) return "「$name」是保留名，换一个"
        if (name != current && s.nodes.any { it.name == name }) return "同一订阅里已有「$name」"
        val o = JSONObject(clean.toString()).put("Name", name)
        old.raw.optString("cc").takeIf { it.isNotEmpty() }?.let { o.put("cc", it) }
        if (old.front.isNotEmpty()) o.put("front", old.front)
        val edits = s.edits.toMutableMap()
        val renames = s.renames.toMutableMap()
        if (!s.manual) {
            o.put("orig", old.orig)
            o.put("base", if (old.edited) old.raw.getJSONObject("base") else JSONObject(old.raw.toString()))
            edits[old.orig] = JSONObject(o.toString()).apply { remove("base"); remove("orig") }
            renames.remove(old.orig)
        }
        val node = Node.from(o)
        val nodes = s.nodes.map { if (it.name == current) node else it }
        _subs.value = _subs.value.map { if (it.id == subId) it.copy(nodes = nodes, edits = edits, renames = renames) else it }
        prefs.saveSubs(_subs.value)
        movePing(subId, current, name, clear = true)
        followRename(subId, current, name)
        return null
    }

    /** Drops the user's edit and rename of one node. */
    fun resetNode(subId: String, current: String): String? {
        val s = _subs.value.firstOrNull { it.id == subId } ?: return "订阅不存在"
        val n = s.nodes.firstOrNull { it.name == current } ?: return "节点不存在"
        if (!n.edited && n.orig == n.name) return null
        if (nodeInUse(subId, current)) return "节点正在使用，断开后再恢复"
        val base = if (n.edited) Node.from(n.raw.getJSONObject("base")) else n.renamed(n.orig)
        val restored = if (base.name != n.orig) base.renamed(n.orig) else base
        if (s.nodes.any { it.name == restored.name && it.name != current }) return "订阅里已有同名节点「${restored.name}」"
        val nodes = s.nodes.map { if (it.name == current) restored else it }
        _subs.value = _subs.value.map {
            if (it.id == subId) it.copy(nodes = nodes, edits = it.edits - n.orig, renames = it.renames - n.orig) else it
        }
        prefs.saveSubs(_subs.value)
        movePing(subId, current, restored.name, clear = true)
        followRename(subId, current, restored.name)
        return null
    }

    fun deleteNode(subId: String, current: String): String? {
        val s = _subs.value.firstOrNull { it.id == subId } ?: return "订阅不存在"
        val n = s.nodes.firstOrNull { it.name == current } ?: return "节点不存在"
        if (nodeInUse(subId, current)) return "节点正在使用，断开后再删除"
        _subs.value = _subs.value.map {
            if (it.id != subId) it
            else it.copy(
                nodes = it.nodes.filterNot { x -> x.name == current },
                hidden = if (it.manual) it.hidden else it.hidden + n.orig,
                edits = it.edits - n.orig, renames = it.renames - n.orig,
            )
        }
        prefs.saveSubs(_subs.value)
        movePing(subId, current, null, clear = true)
        val cur = _settings.value
        if (cur.subId == subId && cur.nodeName == current) update { it.copy(nodeName = "") }
        return null
    }

    /** Restores every node the user deleted from a subscription (takes effect on the next update). */
    fun unhideAll(subId: String) {
        _subs.value = _subs.value.map { if (it.id == subId) it.copy(hidden = emptySet()) else it }
        prefs.saveSubs(_subs.value)
        refreshSub(subId)
    }

    /** Adds an engine-checked node to the manual list ("我的节点"); returns an error or null. */
    fun addManualNode(clean: JSONObject): String? {
        var s = _subs.value.firstOrNull { it.manual }
        if (s == null) {
            s = Subscription(UUID.randomUUID().toString().take(8), "我的节点", Subscription.MANUAL_PREFIX, emptyList(), System.currentTimeMillis())
            _subs.value = _subs.value + s
        }
        val used = s.nodes.map { it.name }.toSet()
        var name = cleanNodeName(clean.optString("Name")).ifEmpty { clean.optJSONObject("Fields")?.optString("server").orEmpty().ifEmpty { "节点" } }
        if (name.lowercase() in RESERVED_NAMES) name += "-1"
        var i = 2
        val base = name
        while (name in used) name = "$base-${i++}"
        val o = JSONObject(clean.toString()).put("Name", name)
        listOf("orig", "base", "front").forEach { o.remove(it) }
        val sub = s
        _subs.value = _subs.value.map { if (it.id == sub.id) it.copy(nodes = it.nodes + Node.from(o), updatedAt = System.currentTimeMillis()) else it }
        prefs.saveSubs(_subs.value)
        _toast.value = "已添加到「${sub.name}」：$name"
        return null
    }

    fun copyToManual(node: Node): String? {
        if (node.front.isNotEmpty()) return "这个节点依赖订阅里的前置，不能单独复制"
        return addManualNode(JSONObject(node.raw.toString()))
    }

    fun testNode(subId: String, name: String) = launchOp { doPing(subId, onlyOk = false, only = name) }

    private fun movePing(subId: String, from: String, to: String?, clear: Boolean) {
        val m = _pings.value.toMutableMap()
        val v = m.remove("$subId/$from")
        if (to != null && v != null && !clear) m["$subId/$to"] = v
        _pings.value = m
        prefs.savePings(m)
    }

    private fun followRename(subId: String, from: String, to: String) {
        if (from == to) return
        val cur = _settings.value
        if (cur.subId == subId && cur.nodeName == from) update { it.copy(nodeName = to) }
        if (cur.subViaSub == subId && cur.subVia == from) update { it.copy(subVia = to) }
    }

    fun renameSub(subId: String, wanted: String): String? {
        val name = wanted.trim().take(40)
        if (name.isEmpty()) return "名称不能为空"
        _subs.value = _subs.value.map { if (it.id == subId) it.copy(name = name) else it }
        prefs.saveSubs(_subs.value)
        return null
    }

    fun pingSub(id: String, onlyOk: Boolean) = launchOp { doPing(id, onlyOk) }

    /** Real handshake test through a throwaway core; falls back to a TCP connect test. */
    private suspend fun doPing(id: String, onlyOk: Boolean, only: String? = null) {
        val s = _subs.value.firstOrNull { it.id == id } ?: return
        val okNodes = s.nodes.filter { (_pings.value["$id/${it.name}"] ?: -1) >= 0 }
        val nodes = when {
            only != null -> s.nodes.filter { it.name == only }
            onlyOk && okNodes.isNotEmpty() -> okNodes
            else -> s.nodes
        }
        if (nodes.isEmpty()) return
        _busy.value = "测试 ${nodes.size} 个节点…"
        val f = File(app.cacheDir, "ping-nodes.json")
        withContext(Dispatchers.IO) { f.writeText(JSONArray().apply { nodes.forEach { put(it.raw) } }.toString()) }
        val args = mutableListOf("delay", "-nodes", f.absolutePath, "-core", Engine.coreBin(app))
        val cur = _settings.value
        if (cur.subVia.isNotEmpty() && nodes.any { it.front.isNotEmpty() }) {
            val viaSub = _subs.value.firstOrNull { it.id == cur.subViaSub } ?: s
            viaSub.nodes.firstOrNull { it.name == cur.subVia }?.let { v ->
                val vf = File(app.cacheDir, "ping-via.json")
                withContext(Dispatchers.IO) { vf.writeText(v.raw.toString()) }
                args += listOf("-via", vf.absolutePath)
            }
        }
        var r = Engine.call(
            app, *args.toTypedArray(),
            onProgress = { p -> _busy.value = "测试节点 ${p.optInt("done")}/${p.optInt("total")}" },
        ) { VpnState.log(it) }
        if (r.optString("event") != "ping") {
            VpnState.log("真实测试失败，改用 TCP 测试：" + r.optString("msg"))
            r = Engine.call(app, "ping", "-nodes", f.absolutePath)
        }
        val res = r.optJSONObject("result") ?: JSONObject()
        val m = _pings.value.toMutableMap()
        res.keys().forEach { k -> m["$id/$k"] = res.optLong(k, -1) }
        _pings.value = m
        prefs.savePings(m)
        val ok = res.keys().asSequence().count { res.optLong(it, -1) > 0 }
        _toast.value = if (only != null) {
            val v = res.optLong(only, -1)
            if (v > 0) "$only：$v ms" else "$only：不通"
        } else "$ok/${res.length()} 可用"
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
            if (!sub.manual) doFetchSub(sub.id, sub.name, sub.url, sub.via)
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
