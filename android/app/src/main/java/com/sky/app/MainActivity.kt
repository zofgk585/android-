package com.sky.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as SysSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.ui.SkyRoot
import com.sky.app.ui.SkyTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = when (settings.theme) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            SkyTheme(dark = dark, glass = settings.glass) {
                PermissionGate()
                SkyRoot(vm = vm, onConnect = { connectFlow() })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Repo.init(application)
        Repo.onAppOpened()
    }

    private var pendingConnect = false

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK && pendingConnect) {
            pendingConnect = false
            startNow()
        } else {
            pendingConnect = false
            VpnState.update { it.copy(lastError = "未授予 VPN 权限") }
        }
    }

    private fun connectFlow() {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            pendingConnect = true
            vpnPermission.launch(prep)
        } else {
            startNow()
        }
    }

    private fun startNow() {
        val err = vm.startVpn()
        if (err.isNotEmpty()) VpnState.update { it.copy(lastError = err) }
    }

    fun openBatterySettings() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            runCatching {
                startActivity(
                    Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName")),
                )
            }
        }
    }

    @Composable
    private fun PermissionGate() {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
