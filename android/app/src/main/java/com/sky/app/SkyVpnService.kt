package com.sky.app

import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.LocalServerSocket
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File

/**
 * The VPN session. It owns the TUN interface and the engine process; it never
 * picks a node: it runs exactly the one in the spec and reports what happens.
 */
class SkyVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.sky.app.START"
        const val ACTION_STOP = "com.sky.app.STOP"
        const val EXTRA_SPEC = "spec"
        @Volatile var running = false
    }

    private var tun: ParcelFileDescriptor? = null
    private var engine: Process? = null
    private var fdServer: LocalServerSocket? = null
    private var userStopped = false
    private var nodeLabel = ""
    private var lastUp = 0L
    private var lastDown = 0L
    private val lock = Any()
    /** Set once the session has been torn down, so late callbacks cannot revive a stale phase. */
    private var finished = true

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                userStopped = true
                stopSession("已断开")
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val spec = intent.getStringExtra(EXTRA_SPEC) ?: return START_NOT_STICKY
                goForeground("正在连接…", "")
                if (!running) startSession(JSONObject(spec))
            }
        }
        // Never restart on our own: a restarted service would reconnect without
        // the user asking, which is exactly what Sky must not do.
        return START_NOT_STICKY
    }

    private fun goForeground(title: String, text: String) {
        val n = Notifier.status(this, title, text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notifier.ID_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifier.ID_STATUS, n)
        }
    }

    private fun startSession(spec: JSONObject) {
        synchronized(lock) { finished = false }
        running = true
        userStopped = false
        nodeLabel = spec.optString("label")
        VpnState.update { Session(phase = Phase.CONNECTING, stage = "建立 VPN 接口", node = nodeLabel) }
        VpnState.log("开始连接：$nodeLabel")

        val appMode = spec.optString("app_mode", "off")
        val apps = spec.optJSONArray("apps")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            .filter { it != packageName }
        val pfd = try {
            val b = Builder()
            if (appMode == "include" && apps.isNotEmpty()) {
                // Only the chosen apps use the tunnel; everything else (Sky included) goes direct.
                apps.forEach { runCatching { b.addAllowedApplication(it) } }
                VpnState.log("分应用：仅代理 ${apps.size} 个应用")
            } else {
                b.addDisallowedApplication(packageName) // the core's own traffic goes out directly
                if (appMode == "exclude") {
                    apps.forEach { runCatching { b.addDisallowedApplication(it) } }
                    VpnState.log("分应用：${apps.size} 个应用不走代理")
                }
            }
            b
                .setSession("Sky")
                .setMtu(spec.optInt("mtu", 1280).takeIf { it > 0 } ?: 1280)
                .addAddress("198.18.0.1", 30)
                .addAddress("fd53:6b79::1", 126) // outside other apps' fake-ip range fdfe:dcba:9876::/48
                .addDnsServer("198.18.0.2")
            // A WireGuard node may ask for only part of the address space
            // (AllowedIPs); everything else stays on the normal network.
            val r4 = spec.optJSONArray("routes4")?.let { a -> (0 until a.length()).map { a.getString(it) } }
            val r6 = spec.optJSONArray("routes6")?.let { a -> (0 until a.length()).map { a.getString(it) } }
            if (r4 == null) b.addRoute("0.0.0.0", 0) else {
                b.addRoute("198.18.0.2", 32) // Sky's resolver is always inside the tunnel
                r4.forEach { r -> runCatching { b.addRoute(r.substringBefore('/'), r.substringAfter('/').toInt()) } }
            }
            if (r6 == null) b.addRoute("::", 0) else {
                r6.forEach { r -> runCatching { b.addRoute(r.substringBefore('/'), r.substringAfter('/').toInt()) } }
            }
            if (r4 != null || r6 != null) VpnState.log("按 AllowedIPs 分流：IPv4 " + (r4?.joinToString().takeUnless { it.isNullOrEmpty() } ?: "直连") + "；IPv6 " + (r6?.joinToString().takeUnless { it.isNullOrEmpty() } ?: "直连"))
            b.establish()
        } catch (e: Exception) {
            null
        }
        if (pfd == null) {
            fail("无法建立 VPN 接口（未授权或被其它 VPN 占用）")
            return
        }
        tun = pfd

        val sockName = "sky_tun_${android.os.Process.myPid()}_${System.nanoTime()}"
        spec.put("fd_socket", sockName)
        spec.put("core_path", Engine.coreBin(this))
        val specFile = File(Engine.home(this), "session-spec.json")
        specFile.writeText(spec.toString())

        // Hand the TUN fd to the engine over an abstract unix socket.
        val server = LocalServerSocket(sockName)
        fdServer = server
        Thread {
            try {
                server.accept().use { s ->
                    s.setFileDescriptorsForSend(arrayOf(pfd.fileDescriptor))
                    s.outputStream.write(1)
                    s.outputStream.flush()
                    Thread.sleep(300)
                }
            } catch (_: Exception) {
            }
        }.start()

        val p = try {
            Engine.process(this, "run", "-spec", specFile.absolutePath)
        } catch (e: Exception) {
            fail("无法启动引擎：${e.message}")
            return
        }
        engine = p
        if (synchronized(lock) { finished }) {
            // The user stopped while we were still starting.
            p.destroy()
            engine = null
            return
        }
        Thread { runCatching { p.errorStream.bufferedReader().forEachLine { VpnState.log(it) } } }.start()
        Thread {
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    runCatching { onEvent(JSONObject(line)) }
                }
            }
            val code = runCatching { p.waitFor() }.getOrDefault(-1)
            VpnState.log("引擎退出（$code）")
            onEngineExit()
        }.start()
    }

    private fun onEvent(e: JSONObject) {
        when (e.optString("event")) {
            "log" -> VpnState.log(e.optString("msg"))
            "core_log" -> VpnState.log("[core] " + e.optString("msg"))
            "state" -> {
                val stage = when (e.optString("state")) {
                    "preparing" -> "生成配置"
                    "waiting_tun" -> "接入 VPN 接口"
                    "starting_core" -> "启动核心"
                    "verifying" -> "验证节点连通"
                    else -> e.optString("state")
                }
                VpnState.update { it.copy(stage = stage) }
            }
            "connected" -> {
                val ip = e.optString("ip")
                VpnState.update {
                    it.copy(
                        phase = Phase.CONNECTED, stage = "", node = e.optString("node", nodeLabel),
                        ip = ip, country = e.optString("country"), colo = e.optString("colo"),
                        startedAt = System.currentTimeMillis(), fails = 0, lastError = "",
                    )
                }
                VpnState.log("已连接：$nodeLabel，出口 $ip")
                Notifier.updateStatus(this, "已连接 · $nodeLabel", "出口 IP $ip")
            }
            "traffic" -> {
                val up = e.optLong("up"); val down = e.optLong("down")
                val upRate = ((up - lastUp).coerceAtLeast(0)) / 2
                val downRate = ((down - lastDown).coerceAtLeast(0)) / 2
                lastUp = up; lastDown = down
                VpnState.update { it.copy(up = up, down = down, upRate = upRate, downRate = downRate) }
                val s = VpnState.session.value
                if (s.phase == Phase.CONNECTED) {
                    Notifier.updateStatus(this, "已连接 · $nodeLabel", "出口 ${s.ip}  ↑${fmtRate(upRate)} ↓${fmtRate(downRate)}")
                }
            }
            "health" -> {
                if (e.optBoolean("ok")) {
                    VpnState.update { it.copy(rttMs = e.optLong("rtt_ms"), fails = 0) }
                } else {
                    VpnState.update { it.copy(fails = e.optInt("fails")) }
                    VpnState.log("检测失败（第 ${e.optInt("fails")} 次）")
                }
            }
            "unavailable" -> {
                VpnState.update { it.copy(phase = Phase.DEGRADED, lastError = e.optString("reason")) }
                Notifier.alert(this, "节点不可用", e.optString("reason"), withStop = true)
            }
            "recovered" -> {
                VpnState.update { it.copy(phase = Phase.CONNECTED, lastError = "") }
                Notifier.alert(this, "节点已恢复", "$nodeLabel 重新可用（未切换节点）", withStop = false)
            }
            "ip_changed" -> {
                val msg = "${e.optString("old")} → ${e.optString("new")}"
                VpnState.update { it.copy(ip = e.optString("new"), country = e.optString("country", it.country)) }
                Notifier.alert(this, "出口 IP 已变化", msg, withStop = true)
            }
            "disconnected" -> {
                val reason = e.optString("reason")
                if (!userStopped) Notifier.alert(this, "Sky 已断开", reason, withStop = false)
                VpnState.update { it.copy(lastError = if (userStopped) "" else reason) }
            }
            "error" -> {
                val msg = e.optString("msg")
                VpnState.update { it.copy(lastError = msg) }
                if (!userStopped) Notifier.alert(this, "连接失败", msg, withStop = false)
            }
        }
    }

    private fun onEngineExit() {
        engine = null
        finish(null)
    }

    private fun fail(msg: String) {
        VpnState.log(msg)
        Notifier.alert(this, "连接失败", msg, withStop = false)
        finish(msg)
    }

    /** The one way a session ends: idempotent, whichever path gets here first. */
    private fun finish(error: String?) {
        synchronized(lock) {
            if (finished) return
            finished = true
        }
        cleanup()
        VpnState.update { Session(lastError = error ?: it.lastError) }
        running = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun stopSession(reason: String) {
        synchronized(lock) {
            if (finished) {
                // Nothing is running (or it already ended): never leave the UI on "断开中".
                VpnState.update { if (it.phase == Phase.DISCONNECTING) Session(lastError = it.lastError) else it }
                running = false
                stopSelf()
                return
            }
        }
        VpnState.update { it.copy(phase = Phase.DISCONNECTING) }
        VpnState.log(reason)
        // Drop the tunnel right away so traffic stops even if the engine is slow to exit.
        cleanup()
        val p = engine
        if (p == null) {
            finish(null)
            return
        }
        p.destroy() // SIGTERM: the engine stops the core and exits
        Thread {
            Thread.sleep(3000)
            if (p.isAlive) p.destroyForcibly()
            Thread.sleep(2000)
            // Whatever happened to the engine's pipes, the session is over.
            finish(null)
        }.start()
    }

    private fun cleanup() {
        runCatching { fdServer?.close() }
        fdServer = null
        runCatching { tun?.close() }
        tun = null
    }

    override fun onRevoke() {
        // Another VPN took over or the user revoked us in system settings.
        userStopped = false
        Notifier.alert(this, "Sky 已断开", "VPN 权限被系统收回或被其它 VPN 占用", withStop = false)
        stopSession("VPN 被系统收回")
    }

    override fun onDestroy() {
        engine?.destroy()
        cleanup()
        running = false
        VpnState.update { if (it.phase == Phase.DISCONNECTING) Session(lastError = it.lastError) else it }
        super.onDestroy()
    }
}

fun fmtRate(bps: Long): String = when {
    bps >= 1 shl 20 -> String.format("%.1f MB/s", bps / 1048576.0)
    bps >= 1 shl 10 -> String.format("%.0f KB/s", bps / 1024.0)
    else -> "$bps B/s"
}

fun fmtBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.2f GB", b / 1073741824.0)
    b >= 1L shl 20 -> String.format("%.1f MB", b / 1048576.0)
    b >= 1L shl 10 -> String.format("%.0f KB", b / 1024.0)
    else -> "$b B"
}
