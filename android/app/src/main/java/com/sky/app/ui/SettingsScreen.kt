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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
fun SettingsScreen(vm: MainViewModel, pad: PaddingValues) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current

    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenTitle("设置") }

        item {
            SectionTitle("外观")
            GlassCard {
                SwitchRow("液态玻璃效果", "关闭后使用原始平面主题，更省电", s.glass) { v -> vm.update { it.copy(glass = v) } }
                Divider()
                Text("主题", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("跟随系统", s.theme == "system", { vm.update { it.copy(theme = "system") } })
                    Pill("浅色", s.theme == "light", { vm.update { it.copy(theme = "light") } })
                    Pill("深色", s.theme == "dark", { vm.update { it.copy(theme = "dark") } })
                }
            }
        }

        item {
            SectionTitle("节点异常策略（不会自动切换节点）")
            GlassCard {
                Text("节点不可用时", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("仅通知", s.failAction == "notify", { vm.update { it.copy(failAction = "notify") } })
                    Pill("通知并自动断开", s.failAction == "disconnect", { vm.update { it.copy(failAction = "disconnect") } })
                }
                Divider()
                Text("出口 IP 变化时", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("仅通知", s.ipChangeAction == "notify", { vm.update { it.copy(ipChangeAction = "notify") } })
                    Pill("通知并自动断开", s.ipChangeAction == "disconnect", { vm.update { it.copy(ipChangeAction = "disconnect") } })
                }
                Divider()
                Text("节点检测间隔", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 20, 30).forEach { v ->
                        Pill("${v} 秒", s.checkInterval == v, { vm.update { it.copy(checkInterval = v) } })
                    }
                }
                Divider()
                Text("连续失败几次判定不可用", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 3, 5).forEach { v ->
                        Pill("$v 次", s.failLimit == v, { vm.update { it.copy(failLimit = v) } })
                    }
                }
                Divider()
                Text("出口 IP 检查间隔", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 120).forEach { v ->
                        Pill("$v 秒", s.ipInterval == v, { vm.update { it.copy(ipInterval = v) } })
                    }
                }
            }
        }

        item {
            SectionTitle("路由")
            GlassCard {
                Text("代理模式", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("全局", s.proxyMode == "global", { vm.update { it.copy(proxyMode = "global") } })
                    Pill("绕过大陆", s.proxyMode == "bypass", { vm.update { it.copy(proxyMode = "bypass") } })
                }
                Text("IPv6", color = cs.onSurface, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("拦截（推荐）", !s.warpV6, { vm.update { it.copy(warpV6 = false) } })
                    Pill("经 WARP 传输", s.warpV6, { vm.update { it.copy(warpV6 = true) } })
                }
                Text("拦截：IPv6 连接会被立即拒绝，应用自动改用 IPv4，不会绕过 VPN 泄露。订阅节点模式始终拦截。", color = cs.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Text("「绕过大陆」需要 geo 数据，初版若缺失会按全局处理。", color = cs.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Divider()
                var dns by remember { mutableStateOf(s.dns) }
                OutlinedTextField(
                    dns, { dns = it; vm.update { st -> st.copy(dns = it) } },
                    label = { Text("自定义 DNS（留空用默认）") }, singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                var ua by remember { mutableStateOf(s.userAgent) }
                OutlinedTextField(
                    ua, { ua = it; vm.update { st -> st.copy(userAgent = it) } },
                    label = { Text("订阅 User-Agent") }, singleLine = true,
                )
            }
        }

        item {
            SectionTitle("后台与通知")
            GlassCard(onClick = {
                val pm = ctx.getSystemService(PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                    runCatching {
                        ctx.startActivity(
                            Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:${ctx.packageName}")),
                        )
                    }
                }
            }) {
                Text("关闭电池优化", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Text("保证后台检测与告警通知及时。小米、华为、OPPO 等还需在系统设置里允许自启动 / 后台运行。", color = cs.onSurfaceVariant, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            GlassCard(onClick = {
                runCatching {
                    ctx.startActivity(
                        Intent(SysSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(SysSettings.EXTRA_APP_PACKAGE, ctx.packageName),
                    )
                }
            }) {
                Text("通知设置", color = cs.onSurface, fontWeight = FontWeight.Medium)
                Text("「节点告警」通道为高优先级横幅 + 震动，可在这里单独调整。", color = cs.onSurfaceVariant, fontSize = 12.sp)
            }
        }

        item {
            SectionTitle("关于")
            GlassCard {
                Text("Sky ${BuildConfigShim.versionName(ctx)}", color = cs.onSurface, fontWeight = FontWeight.SemiBold)
                Text("基于开源项目 xehn（GPL-3.0）移植，内置 mihomo 核心（GPL-3.0）。", color = cs.onSurfaceVariant, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(LICENCE_NOTICE, color = cs.error, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = cs.onSurface, fontWeight = FontWeight.Medium)
            Text(sub, color = cs.onSurfaceVariant, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
}
