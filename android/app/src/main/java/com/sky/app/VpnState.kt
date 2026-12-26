package com.sky.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Phase { IDLE, CONNECTING, CONNECTED, DEGRADED, DISCONNECTING }

data class Alert(val time: Long, val title: String, val body: String)

data class Session(
    val phase: Phase = Phase.IDLE,
    val stage: String = "",
    val node: String = "",
    val ip: String = "",
    val country: String = "",
    val colo: String = "",
    val startedAt: Long = 0,
    val up: Long = 0,
    val down: Long = 0,
    val upRate: Long = 0,
    val downRate: Long = 0,
    val rttMs: Long = 0,
    val fails: Int = 0,
    val lastError: String = "",
)

/** Process-wide session state shared by the VPN service and the UI. */
object VpnState {
    private val _session = MutableStateFlow(Session())
    val session: StateFlow<Session> = _session.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _alerts = MutableStateFlow<List<Alert>>(emptyList())
    val alerts: StateFlow<List<Alert>> = _alerts.asStateFlow()

    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun update(f: (Session) -> Session) = _session.update(f)

    fun log(line: String) {
        val l = "${fmt.format(Date())}  $line"
        _logs.update { (it + l).takeLast(800) }
    }

    fun alert(title: String, body: String) {
        _alerts.update { (listOf(Alert(System.currentTimeMillis(), title, body)) + it).take(100) }
        log("⚠ $title：$body")
    }

    fun clearLogs() { _logs.value = emptyList() }
}
