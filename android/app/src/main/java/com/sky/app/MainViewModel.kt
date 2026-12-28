package com.sky.app

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/** Thin UI facade over [Repo], plus session start/stop. */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    init { Repo.init(app) }

    val settings: StateFlow<Settings> = Repo.settings
    val subs: StateFlow<List<Subscription>> = Repo.subs
    val endpoints: StateFlow<List<Endpoint>> = Repo.endpoints
    val pings: StateFlow<Map<String, Long>> = Repo.pings
    val vpngate: StateFlow<List<JSONObject>> = Repo.vpngate
    val vpngatePin: StateFlow<JSONObject?> = Repo.vpngatePin
    val busy: StateFlow<String> = Repo.busy
    val toast: StateFlow<String> = Repo.toast

    fun consumeToast() = Repo.consumeToast()
    fun update(f: (Settings) -> Settings) = Repo.update(f)
    fun scan() = Repo.scan()
    fun clearWarpCache() = Repo.clearWarpCache()
    fun clearVPNGateCache() = Repo.clearVPNGateCache()
    fun clearSubCache(id: String) = Repo.clearSubCache(id)
    fun clearAllCaches() = Repo.clearAllCaches()
    fun selectedNode(): Node? = Repo.selectedNode()
    fun register(fresh: Boolean, viaNode: Boolean = false) = Repo.register(fresh, viaNode)
    fun fetchVPNGate(refresh: Boolean) = Repo.fetchVPNGate(refresh)
    fun testVPNGate(sel: Repo.TestScope) = Repo.testVPNGate(sel)
    fun pinVPNGate(node: JSONObject?) = Repo.pinVPNGate(node)
    fun addSubscription(name: String, url: String, via: Node? = null) = Repo.addSubscription(name, url, via)
    fun importFile(name: String, uri: android.net.Uri, fileName: String, ovpnUser: String, ovpnPass: String) =
        Repo.importFile(name, uri, fileName, ovpnUser, ovpnPass)
    fun renameNode(subId: String, current: String, wanted: String): String? = Repo.renameNode(subId, current, wanted)
    fun renameSub(subId: String, wanted: String): String? = Repo.renameSub(subId, wanted)
    fun checkNode(node: JSONObject?, yaml: String?, cb: (JSONObject?, String?) -> Unit) = Repo.checkNode(node, yaml, cb)
    fun exportNode(node: Node, format: String, cb: (String?, String, String?) -> Unit) = Repo.exportNode(node, format, cb)
    fun wgKey(private: String?, cb: (String?, String?, String?) -> Unit) = Repo.wgKey(private, cb)
    fun saveNodeEdit(subId: String, current: String, clean: JSONObject): String? = Repo.saveNodeEdit(subId, current, clean)
    fun resetNode(subId: String, current: String): String? = Repo.resetNode(subId, current)
    fun deleteNode(subId: String, current: String): String? = Repo.deleteNode(subId, current)
    fun unhideAll(subId: String) = Repo.unhideAll(subId)
    fun addManualNode(clean: JSONObject): String? = Repo.addManualNode(clean)
    fun copyToManual(node: Node): String? = Repo.copyToManual(node)
    fun testNode(subId: String, name: String) = Repo.testNode(subId, name)
    fun refreshSub(id: String) = Repo.refreshSub(id)
    fun deleteSub(id: String) = Repo.deleteSub(id)
    fun pingSub(id: String, onlyOk: Boolean) = Repo.pingSub(id, onlyOk)
    fun selectNode(subId: String, node: String) = Repo.selectNode(subId, node)
    fun selectEndpoint(ep: String) = Repo.selectEndpoint(ep)
    fun runAuto() = Repo.runAuto()
    fun lastAuto() = Repo.lastAuto()

    private fun ctx() = getApplication<Application>()

    /** Builds the session spec, or returns an error message. */
    fun buildSpec(): Pair<JSONObject?, String> {
        val s = settings.value
        val spec = JSONObject()
            .put("mode", s.mode)
            .put("proxy_mode", s.proxyMode)
            .put("fail_action", s.failAction)
            .put("ip_change_action", s.ipChangeAction)
            .put("check_interval", s.checkInterval)
            .put("ip_interval", s.ipInterval)
            .put("fail_limit", s.failLimit)
            .put("mtu", 1280)
            .put("mixed_port", SESSION_MIXED_PORT)
            .put("api_port", 17891)
            .put("warp_v6", s.warpV6)
        if (s.dns.isNotBlank()) spec.put("dns", s.dns)
        if (s.appMode != "off" && s.apps.isNotEmpty()) {
            spec.put("app_mode", s.appMode).put("apps", org.json.JSONArray(s.apps.toList()))
        }
        var label: String
        if (s.mode == "sub") {
            val sub = subs.value.firstOrNull { it.id == s.subId } ?: return null to "先选一个订阅节点"
            val node = sub.nodes.firstOrNull { it.name == s.nodeName } ?: return null to "所选节点已不存在"
            spec.put("node", node.raw)
            label = node.name
            // A front node only applies to nodes the subscription itself chains
            // (dialer-proxy); every other node connects directly.
            if (node.front.isNotEmpty()) {
                if (s.subVia.isBlank()) return null to "该节点需要前置节点，请先在首页选择"
                val viaSub = subs.value.firstOrNull { it.id == s.subViaSub } ?: sub
                val via = viaSub.nodes.firstOrNull { it.name == s.subVia } ?: return null to "前置节点已不存在"
                spec.put("via", via.raw)
                label = "${via.name} → ${node.name}"
            }
        } else {
            if (s.endpoint.isBlank()) return null to "先扫描并选择 WARP 端点"
            spec.put("proto", s.proto).put("endpoint", s.endpoint)
            label = "${protoLabel(s.proto)} · ${s.endpoint}"
        }
        val pin = vpngatePin.value?.takeIf { s.mode != "sub" || s.subExit }
        if (pin != null) {
            spec.put("vpngate", pin)
            spec.put("label", "$label → ${pin.optString("country_short")} ${pin.optString("ip")}")
        } else {
            spec.put("label", label)
        }
        return spec to ""
    }

    fun startVpn(): String {
        val (spec, err) = buildSpec()
        if (spec == null) return err
        val i = Intent(ctx(), SkyVpnService::class.java)
            .setAction(SkyVpnService.ACTION_START)
            .putExtra(SkyVpnService.EXTRA_SPEC, spec.toString())
        VpnState.log("连接方式：" + if (settings.value.mode == "sub") "订阅节点" else "WARP（${protoLabel(settings.value.proto)}）")
        ContextCompat.startForegroundService(ctx(), i)
        return ""
    }

    fun stopVpn() {
        val i = Intent(ctx(), SkyVpnService::class.java).setAction(SkyVpnService.ACTION_STOP)
        ctx().startService(i)
    }
}

/** The live session's local HTTP/SOCKS port (also used to fetch subscriptions while connected). */
const val SESSION_MIXED_PORT = 17890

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
