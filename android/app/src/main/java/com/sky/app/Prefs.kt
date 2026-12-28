package com.sky.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A node from a subscription: the engine's ProxySpec kept as raw JSON. */
data class Node(val name: String, val type: String, val cc: String, val raw: JSONObject) {
    val server: String get() = raw.optJSONObject("Fields")?.optString("server") ?: ""
    val port: String get() = raw.optJSONObject("Fields")?.opt("port")?.toString() ?: ""
    /** The subscription wants this node dialed through another one (its dialer-proxy). */
    val front: String get() = raw.optString("front")
    /** Name the provider shipped (renames are keyed by it so they survive updates). */
    val orig: String get() = raw.optString("orig").ifEmpty { name }

    /** The user edited this node in Sky; [base] holds what the provider shipped. */
    val edited: Boolean get() = raw.has("base")

    fun renamed(newName: String): Node {
        val o = JSONObject(raw.toString())
        if (!o.has("orig")) o.put("orig", name)
        o.put("Name", newName)
        return from(o)
    }

    companion object {
        fun from(o: JSONObject) = Node(
            name = o.optString("Name"),
            type = o.optString("Type"),
            cc = o.optString("cc"),
            raw = o,
        )
    }
}

data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    val nodes: List<Node>,
    val updatedAt: Long,
    /** Node this subscription is fetched through (raw node JSON), or null for auto. */
    val via: JSONObject? = null,
    /** User renames: provider's node name -> the name the user chose. */
    val renames: Map<String, String> = emptyMap(),
    /** Credentials for an imported .ovpn that asks for auth-user-pass. */
    val ovpnUser: String = "",
    val ovpnPass: String = "",
    /** User edits: provider's node name -> the full edited node (raw JSON). */
    val edits: Map<String, JSONObject> = emptyMap(),
    /** Provider node names the user deleted (kept hidden across updates). */
    val hidden: Set<String> = emptySet(),
) {
    /** Imported from a file / QR / pasted text kept on the device (no remote URL). */
    val local: Boolean get() = url.startsWith(LOCAL_PREFIX)
    /** Nodes the user created or copied in Sky; nothing to fetch. */
    val manual: Boolean get() = url.startsWith(MANUAL_PREFIX)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("url", url); put("updatedAt", updatedAt)
        if (via != null) put("via", via)
        if (renames.isNotEmpty()) put("renames", JSONObject().apply { renames.forEach { (k, v) -> put(k, v) } })
        if (ovpnUser.isNotEmpty()) { put("ovpnUser", ovpnUser); put("ovpnPass", ovpnPass) }
        if (edits.isNotEmpty()) put("edits", JSONObject().apply { edits.forEach { (k, v) -> put(k, v) } })
        if (hidden.isNotEmpty()) put("hidden", JSONArray().apply { hidden.forEach { put(it) } })
        put("nodes", JSONArray().apply { nodes.forEach { put(it.raw) } })
    }

    companion object {
        const val LOCAL_PREFIX = "local:"
        const val MANUAL_PREFIX = "manual:"

        fun from(o: JSONObject): Subscription {
            val arr = o.optJSONArray("nodes") ?: JSONArray()
            val nodes = (0 until arr.length()).map { Node.from(arr.getJSONObject(it)) }
            val rn = o.optJSONObject("renames")
            val renames = rn?.keys()?.asSequence()?.associateWith { rn.optString(it) } ?: emptyMap()
            val ed = o.optJSONObject("edits")
            val edits = ed?.keys()?.asSequence()?.mapNotNull { k -> ed.optJSONObject(k)?.let { k to it } }?.toMap() ?: emptyMap()
            val hid = o.optJSONArray("hidden")
            val hidden = (0 until (hid?.length() ?: 0)).map { hid!!.optString(it) }.toSet()
            return Subscription(
                o.optString("id"), o.optString("name"), o.optString("url"), nodes, o.optLong("updatedAt"),
                o.optJSONObject("via"), renames, o.optString("ovpnUser"), o.optString("ovpnPass"), edits, hidden,
            )
        }
    }
}

data class Endpoint(
    val endpoint: String,
    val country: String,
    val colo: String,
    val city: String,
    val iso: String,
    val pingMs: Long,
    val speed: Double,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("endpoint", endpoint); put("country", country); put("colo", colo); put("city", city)
        put("iso", iso); put("ping_ms", pingMs); put("speed", speed)
    }

    companion object {
        fun from(o: JSONObject) = Endpoint(
            o.optString("endpoint"), o.optString("country"), o.optString("colo"),
            o.optString("city"), o.optString("iso"), o.optLong("ping_ms"), o.optDouble("speed", 0.0),
        )
    }
}

/** User preferences. Every field is a plain value so Compose can diff it. */
data class Settings(
    val theme: String = "system",          // system | light | dark
    val glass: Boolean = true,             // liquid glass on/off
    val mode: String = "warp",             // warp | sub
    val proto: String = "awg",             // awg | wg | masque | masque-h2
    val endpoint: String = "",             // the WARP endpoint the user picked
    val subId: String = "",
    val nodeName: String = "",             // the subscription node the user picked
    val proxyMode: String = "global",      // global | bypass
    val failAction: String = "notify",     // notify | disconnect
    val ipChangeAction: String = "notify", // notify | disconnect
    val checkInterval: Int = 10,
    val ipInterval: Int = 30,
    val failLimit: Int = 3,
    val dns: String = "",
    val userAgent: String = "clash.meta",
    val noticeAccepted: Boolean = false,
    val warpV6: Boolean = false,           // carry IPv6 through the tunnel (WARP or node); off = refuse IPv6
    val wgSplit: Boolean = true,           // WireGuard nodes: only route their AllowedIPs (like the official app)
    val autoUpdate: Boolean = false,       // periodic refresh + test of every node list
    val autoMode: String = "interval",     // interval | usage | open
    val autoHours: Int = 4,
    val hideDead: Boolean = false,         // hide nodes whose last test failed
    val subExit: Boolean = false,          // sub mode: chain the pinned VPN Gate relay (off = node exits directly)
    val subVia: String = "",               // front node name for nodes the subscription chains ("" = none)
    val subViaSub: String = "",            // subscription id the front node comes from
    val appMode: String = "off",           // off | exclude | include
    val apps: Set<String> = emptySet(),    // package names for the per-app mode
)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("sky", Context.MODE_PRIVATE)

    fun load(): Settings = Settings(
        theme = sp.getString("theme", "system")!!,
        glass = sp.getBoolean("glass", true),
        mode = sp.getString("mode", "warp")!!,
        proto = sp.getString("proto", "awg")!!,
        endpoint = sp.getString("endpoint", "")!!,
        subId = sp.getString("subId", "")!!,
        nodeName = sp.getString("nodeName", "")!!,
        proxyMode = sp.getString("proxyMode", "global")!!,
        failAction = sp.getString("failAction", "notify")!!,
        ipChangeAction = sp.getString("ipChangeAction", "notify")!!,
        checkInterval = sp.getInt("checkInterval", 10),
        ipInterval = sp.getInt("ipInterval", 30),
        failLimit = sp.getInt("failLimit", 3),
        dns = sp.getString("dns", "")!!,
        userAgent = sp.getString("userAgent", "clash.meta")!!,
        noticeAccepted = sp.getBoolean("noticeAccepted", false),
        warpV6 = sp.getBoolean("warpV6", false),
        wgSplit = sp.getBoolean("wgSplit", true),
        autoUpdate = sp.getBoolean("autoUpdate", false),
        autoMode = sp.getString("autoMode", "interval")!!,
        autoHours = sp.getInt("autoHours", 4),
        hideDead = sp.getBoolean("hideDead", false),
        subExit = sp.getBoolean("subExit", false),
        subVia = sp.getString("subVia", "")!!,
        subViaSub = sp.getString("subViaSub", "")!!,
        appMode = sp.getString("appMode", "off")!!,
        apps = sp.getStringSet("apps", emptySet())!!.toSet(),
    )

    fun save(s: Settings) {
        sp.edit()
            .putString("theme", s.theme).putBoolean("glass", s.glass)
            .putString("mode", s.mode).putString("proto", s.proto)
            .putString("endpoint", s.endpoint).putString("subId", s.subId)
            .putString("nodeName", s.nodeName).putString("proxyMode", s.proxyMode)
            .putString("failAction", s.failAction).putString("ipChangeAction", s.ipChangeAction)
            .putInt("checkInterval", s.checkInterval).putInt("ipInterval", s.ipInterval)
            .putInt("failLimit", s.failLimit).putString("dns", s.dns)
            .putString("userAgent", s.userAgent).putBoolean("noticeAccepted", s.noticeAccepted)
            .putBoolean("warpV6", s.warpV6)
            .putBoolean("wgSplit", s.wgSplit)
            .putBoolean("autoUpdate", s.autoUpdate).putString("autoMode", s.autoMode)
            .putInt("autoHours", s.autoHours).putBoolean("hideDead", s.hideDead)
            .putBoolean("subExit", s.subExit).putString("subVia", s.subVia).putString("subViaSub", s.subViaSub).putString("appMode", s.appMode).putStringSet("apps", s.apps)
            .apply()
    }

    fun loadSubs(): List<Subscription> {
        val arr = runCatching { JSONArray(sp.getString("subs", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { Subscription.from(arr.getJSONObject(it)) }
    }

    fun saveSubs(list: List<Subscription>) {
        sp.edit().putString("subs", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }

    fun loadVPNGate(): List<JSONObject> {
        val arr = runCatching { JSONArray(sp.getString("vpngate_nodes", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun saveVPNGate(list: List<JSONObject>) {
        sp.edit().putString("vpngate_nodes", JSONArray().apply { list.forEach { put(it) } }.toString()).apply()
    }

    /** The relay the user pinned as WARP's exit, or null for Cloudflare's own exit. */
    fun loadVPNGatePin(): JSONObject? = sp.getString("vpngate_pin", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun saveVPNGatePin(o: JSONObject?) {
        sp.edit().apply { if (o == null) remove("vpngate_pin") else putString("vpngate_pin", o.toString()) }.apply()
    }

    fun loadPings(): Map<String, Long> {
        val o = runCatching { JSONObject(sp.getString("pings", "{}")!!) }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { o.optLong(it, -1) }
    }

    fun savePings(m: Map<String, Long>) {
        sp.edit().putString("pings", JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }.toString()).apply()
    }

    fun lastAuto(): Long = sp.getLong("lastAuto", 0)
    fun markAuto() = sp.edit().putLong("lastAuto", System.currentTimeMillis()).putLong("usage", 0).apply()
    fun usage(): Long = sp.getLong("usage", 0)
    fun addUsage(ms: Long) = sp.edit().putLong("usage", usage() + ms).apply()

    fun loadEndpoints(proto: String): List<Endpoint> {
        val arr = runCatching { JSONArray(sp.getString("ep_$proto", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { Endpoint.from(arr.getJSONObject(it)) }
    }

    fun saveEndpoints(proto: String, list: List<Endpoint>) {
        sp.edit().putString("ep_$proto", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }
}
