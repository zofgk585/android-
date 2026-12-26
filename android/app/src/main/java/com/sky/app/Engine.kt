package com.sky.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Runs the Go engine (libsky.so) as a child process. Every command prints JSON
 * lines on stdout; each line has an "event" key.
 */
object Engine {
    fun home(ctx: Context): File = File(ctx.filesDir, "sky").apply { mkdirs() }
    fun skyBin(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libsky.so").absolutePath
    fun coreBin(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libmihomo.so").absolutePath

    fun process(ctx: Context, vararg args: String): Process {
        val pb = ProcessBuilder(listOf(skyBin(ctx), "sky") + args)
        pb.environment()["WARP_CLIENT_HOME"] = home(ctx).absolutePath
        pb.environment()["HOME"] = home(ctx).absolutePath
        pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
        pb.environment()["SKY_DNS"] = systemDns(ctx)
        pb.directory(home(ctx))
        pb.redirectErrorStream(false)
        return pb.start()
    }

    /**
     * DNS servers of the underlying (non-VPN) networks. The engine is excluded
     * from Sky's own VPN, so it must resolve through the real network.
     */
    fun systemDns(ctx: Context): String = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val nets = buildList {
            cm.activeNetwork?.let { add(it) }
            @Suppress("DEPRECATION")
            addAll(cm.allNetworks)
        }.distinct()
        nets.filter { n ->
            val caps = cm.getNetworkCapabilities(n)
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }.flatMap { n -> cm.getLinkProperties(n)?.dnsServers.orEmpty() }
            .mapNotNull { it.hostAddress }
            .distinct()
            .joinToString(",")
    }.getOrDefault("")

    /**
     * Runs a short command and returns the last event other than "log", or an
     * "error" event. [onLog] receives progress lines.
     */
    suspend fun call(
        ctx: Context,
        vararg args: String,
        onProgress: (JSONObject) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val p = try {
                process(ctx, *args)
            } catch (e: Exception) {
                return@withContext JSONObject().put("event", "error").put("msg", "无法启动引擎：${e.message}")
            }
            Thread { runCatching { p.errorStream.bufferedReader().forEachLine { onLog(it) } } }.start()
            var last: JSONObject? = null
            p.inputStream.bufferedReader().forEachLine { line ->
                val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                when (o.optString("event")) {
                    "log" -> onLog(o.optString("msg"))
                    "progress" -> onProgress(o)
                    else -> last = o
                }
            }
            p.waitFor()
            last ?: JSONObject().put("event", "error").put("msg", "引擎没有返回结果（退出码 ${p.exitValue()}）")
        }
}
