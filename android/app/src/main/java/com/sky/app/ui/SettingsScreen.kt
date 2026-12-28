package com.sky.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as SysSettings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.BuildConfigShim
import com.sky.app.MainViewModel

@Composable
fun SettingsScreen(vm: MainViewModel, pad: PaddingValues, open: (String) -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current

    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle("设置") }

        item {
            SectionTitle("自动更新")
            GlassCard {
                SwitchRow("自动刷新并测试节点", "", s.autoUpdate) { v -> vm.update { it.copy(autoUpdate = v) } }
                if (s.autoUpdate) {
                    Divider()
                    Segmented(
                        listOf("interval" to "按间隔", "usage" to "按使用时长", "open" to "重新打开时"), s.autoMode,
                    ) { m -> vm.update { it.copy(autoMode = m) } }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("时间", color = cs.onSurface, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        var h by remember(s.autoHours) { mutableStateOf(s.autoHours.toString()) }
                        OutlinedTextField(
                            h,
                            { v ->
                                h = v.filter { it.isDigit() }.take(3)
                                h.toIntOrNull()?.takeIf { it in 1..720 }?.let { n -> vm.update { it.copy(autoHours = n) } }
                            },
                            suffix = { Text("小时") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(130.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    val last = vm.lastAuto()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (last > 0) "上次 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(last)) else "尚未运行",
                            color = cs.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.weight(1f),
                        )
                        ActionButton("立即更新", Icons.Rounded.Sync, enabled = busy.isEmpty()) { vm.runAuto() }
                    }
                }
                Divider()
                SwitchRow("隐藏不可用节点", "", s.hideDead) { v -> vm.update { it.copy(hideDead = v) } }
                Divider()
                var confirm by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("节点缓存", color = cs.onSurface, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    ActionButton("全部清除并更新", Icons.Rounded.CleaningServices, enabled = busy.isEmpty()) { confirm = true }
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("清除全部节点缓存") },
                    text = { Text("清除订阅、WARP 端点、VPN Gate 的缓存和测速结果，然后重新获取。已选节点不变。") },
                    confirmButton = { TextButton(onClick = { confirm = false; vm.clearAllCaches() }) { Text("清除") } },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
                )
            }
        }

        item {
            SectionTitle("异常处理")
            GlassCard {
                Label("节点不可用")
                Segmented(listOf("notify" to "仅通知", "disconnect" to "通知并断开"), s.failAction) { v -> vm.update { it.copy(failAction = v) } }
                Divider()
                Label("出口 IP 变化")
                Segmented(listOf("notify" to "仅通知", "disconnect" to "通知并断开"), s.ipChangeAction) { v -> vm.update { it.copy(ipChangeAction = v) } }
                Divider()
                Label("检测间隔")
                Segmented(listOf(5, 10, 20, 30).map { "$it" to "${it}s" }, s.checkInterval.toString()) { v -> vm.update { it.copy(checkInterval = v.toInt()) } }
                Divider()
                Label("失败判定次数")
                Segmented(listOf(2, 3, 5).map { "$it" to "$it 次" }, s.failLimit.toString()) { v -> vm.update { it.copy(failLimit = v.toInt()) } }
                Divider()
                Label("出口 IP 检查")
                Segmented(listOf(30, 60, 120).map { "$it" to "${it}s" }, s.ipInterval.toString()) { v -> vm.update { it.copy(ipInterval = v.toInt()) } }
            }
        }

        item {
            SectionTitle("路由")
            GlassCard {
                Label("代理模式")
                Segmented(listOf("global" to "全局", "bypass" to "绕过大陆"), s.proxyMode) { v -> vm.update { it.copy(proxyMode = v) } }
                Divider()
                Label("IPv6")
                Segmented(listOf("block" to "关闭", "warp" to "开启"), if (s.warpV6) "warp" else "block") { v -> vm.update { it.copy(warpV6 = v == "warp") } }
                Text(
                    if (s.warpV6) "IPv4 和 IPv6 都经节点（双栈）。节点本身不支持 IPv6 时，IPv6 网站会打不开。"
                    else "拦截 IPv6，应用自动改走 IPv4，避免 IPv6 绕过代理。",
                    color = cs.onSurfaceVariant, fontSize = 12.sp,
                )
                Divider()
                SwitchRow(
                    "WireGuard 按 AllowedIPs 分流",
                    if (s.wgSplit) "跟官方客户端一样：只有 AllowedIPs 里的地址走节点（例如纯 IPv6 节点只走 IPv6，IPv4 直连）"
                    else "所有流量都经节点；纯 IPv6 节点要靠 NAT64/DNS64 才能访问 IPv4 网站",
                    s.wgSplit,
                ) { v -> vm.update { it.copy(wgSplit = v) } }
                Divider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("分应用代理", color = cs.onSurface, fontWeight = FontWeight.Medium)
                        Text(
                            when (s.appMode) {
                                "exclude" -> "${s.apps.size} 个应用不走代理"
                                "include" -> "仅 ${s.apps.size} 个应用走代理"
                                else -> "关闭"
                            },
                            color = cs.onSurfaceVariant, fontSize = 12.sp,
                        )
                    }
                    ActionButton("选择应用", Icons.Rounded.Apps) { open("apps") }
                }
                Divider()
                var dns by remember { mutableStateOf(s.dns) }
                OutlinedTextField(
                    dns, { dns = it; vm.update { st -> st.copy(dns = it) } },
                    label = { Text("自定义 DNS") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                var ua by remember { mutableStateOf(s.userAgent) }
                OutlinedTextField(
                    ua, { ua = it; vm.update { st -> st.copy(userAgent = it) } },
                    label = { Text("订阅 User-Agent") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item {
            SectionTitle("外观")
            GlassCard {
                SwitchRow("液态玻璃", "", s.glass) { v -> vm.update { it.copy(glass = v) } }
                Divider()
                Segmented(listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"), s.theme) { v -> vm.update { it.copy(theme = v) } }
            }
        }

        item {
            SectionTitle("其他")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("日志", Icons.Rounded.ReceiptLong, Modifier.weight(1f)) { open("logs") }
                ActionButton("电池优化", Icons.Rounded.BatterySaver, Modifier.weight(1f)) {
                    val pm = ctx.getSystemService(PowerManager::class.java)
                    if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                        runCatching {
                            ctx.startActivity(
                                Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .setData(Uri.parse("package:${ctx.packageName}")),
                            )
                        }
                    }
                }
                ActionButton("通知", Icons.Rounded.Notifications, Modifier.weight(1f)) {
                    runCatching {
                        ctx.startActivity(
                            Intent(SysSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(SysSettings.EXTRA_APP_PACKAGE, ctx.packageName),
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(10.dp))
            Text("Sky ${BuildConfigShim.versionName(ctx)} · 基于 xehn / mihomo（GPL-3.0）", color = cs.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
            Text(LICENCE_NOTICE, color = cs.error, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp, top = 4.dp))
        }
    }
}

@Composable
private fun Label(t: String) {
    Text(t, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 8.dp))
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = cs.onSurface, fontWeight = FontWeight.Medium)
            if (sub.isNotEmpty()) Text(sub, color = cs.onSurfaceVariant, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
}
