package com.sky.app.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sky.app.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppItem(val pkg: String, val label: String, val system: Boolean)

@Composable
fun AppsScreen(vm: MainViewModel, pad: PaddingValues, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val s by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }

    val all by produceState<List<AppItem>?>(null) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { it.packageName != ctx.packageName }
                .map {
                    AppItem(
                        it.packageName,
                        it.loadLabel(pm).toString(),
                        (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0,
                    )
                }
                .sortedBy { it.label.lowercase() }
        }
    }

    val shown = remember(all, query, showSystem, s.apps) {
        (all ?: emptyList())
            .filter { showSystem || !it.system || it.pkg in s.apps }
            .filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
            .sortedBy { if (it.pkg in s.apps) 0 else 1 }
    }

    LazyColumn(contentPadding = pad, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenTitle(
                "分应用代理",
                when (s.appMode) {
                    "exclude" -> "已选 ${s.apps.size} 个 · 不走代理"
                    "include" -> "已选 ${s.apps.size} 个 · 仅这些走代理"
                    else -> "已关闭"
                },
            )
        }
        item {
            Segmented(
                listOf("off" to "关闭", "exclude" to "选中不走代理", "include" to "仅选中走代理"), s.appMode,
            ) { m -> vm.update { it.copy(appMode = m) } }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("返回", Icons.Rounded.ArrowBack, Modifier.weight(1f)) { onBack() }
                ActionButton(if (showSystem) "隐藏系统" else "显示系统", Icons.Rounded.Search, Modifier.weight(1f)) { showSystem = !showSystem }
                ActionButton("清空", Icons.Rounded.ClearAll, Modifier.weight(1f)) { vm.update { it.copy(apps = emptySet()) } }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索应用") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
            )
        }
        if (all == null) {
            item { Text("加载中…", color = cs.onSurfaceVariant, modifier = Modifier.padding(8.dp)) }
        }
        items(shown, key = { it.pkg }) { app ->
            val checked = app.pkg in s.apps
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (checked) cs.primary.copy(alpha = 0.12f) else cs.onSurface.copy(alpha = 0.04f))
                    .clickable {
                        vm.update { st -> st.copy(apps = if (checked) st.apps - app.pkg else st.apps + app.pkg) }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(app.pkg)
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.label, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(app.pkg, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Checkbox(checked = checked, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
        }
    }
    Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Color.Gray.copy(alpha = 0.15f))) {
        bmp?.let { Image(it, null, Modifier.size(38.dp)) }
    }
}
