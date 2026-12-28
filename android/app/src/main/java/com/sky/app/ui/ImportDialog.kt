package com.sky.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.sky.app.MainViewModel
import com.sky.app.Node
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Import: a subscription URL or node links (typed, pasted or scanned from a QR
 * code), or a file (Clash YAML, base64, links, WireGuard .conf, OpenVPN .ovpn).
 */
@Composable
fun ImportDialog(vm: MainViewModel, onDismiss: () -> Unit, onManual: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("text") }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var via by remember { mutableStateOf<Node?>(null) }
    var pick by remember { mutableStateOf(false) }
    var fileUri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var ovpnUser by remember { mutableStateOf("") }
    var ovpnPass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val subs by vm.subs.collectAsStateWithLifecycle()
    // Only nodes that dial out on their own can carry the fetch.
    val carriers = remember(subs) { subs.flatMap { it.nodes }.filter { it.front.isEmpty() } }
    val clip = LocalClipboardManager.current
    val cs = MaterialTheme.colorScheme

    fun gotScan(text: String?) {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) {
            msg = "没有识别到二维码"
            return
        }
        url = t
        msg = "已识别，确认后导入"
        tab = "text"
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { r -> if (r.contents != null) gotScan(r.contents) }
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            msg = "识别中…"
            gotScan(withContext(Dispatchers.Default) { decodeQrFromImage(ctx, uri) })
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            fileUri = uri
            fileName = displayName(ctx, uri)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入节点") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Segmented(listOf("text" to "链接", "file" to "文件", "scan" to "扫码", "manual" to "手动"), tab) { tab = it; msg = "" }
                if (tab != "manual") OutlinedTextField(name, { name = it }, label = { Text("名称（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                when (tab) {
                    "text" -> {
                        OutlinedTextField(
                            url, { url = it }, label = { Text("订阅地址、节点链接或配置文本") }, minLines = 2, maxLines = 6,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                IconButton(onClick = { clip.getText()?.text?.let { url = it } }) { Icon(Icons.Rounded.ContentPaste, "粘贴") }
                            },
                        )
                        val remote = url.trim().let { (it.startsWith("http://", true) || it.startsWith("https://", true)) && !it.contains('\n') }
                        if (remote) Column {
                            Text("获取方式", color = cs.onSurfaceVariant, fontSize = 12.sp)
                            Box {
                                TextButton(onClick = { pick = true }, enabled = carriers.isNotEmpty()) {
                                    Text(via?.let { "经节点：${it.name}" } ?: "自动（已连接时经当前连接）", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                DropdownMenu(expanded = pick, onDismissRequest = { pick = false }, modifier = Modifier.heightIn(max = 360.dp)) {
                                    DropdownMenuItem(text = { Text("自动") }, onClick = { via = null; pick = false })
                                    carriers.forEach { n ->
                                        DropdownMenuItem(text = { Text(n.name, maxLines = 1) }, onClick = { via = n; pick = false })
                                    }
                                }
                            }
                        }
                    }
                    "file" -> {
                        ActionButton(
                            if (fileName.isEmpty()) "选择文件" else fileName,
                            Icons.Rounded.FolderOpen, Modifier.fillMaxWidth(),
                        ) { fileLauncher.launch(arrayOf("*/*")) }
                        Text("支持 Clash YAML、Base64 订阅、节点链接文本、WireGuard .conf、OpenVPN .ovpn", color = cs.onSurfaceVariant, fontSize = 12.sp)
                        if (fileName.endsWith(".ovpn", true)) {
                            OutlinedTextField(ovpnUser, { ovpnUser = it }, label = { Text("OpenVPN 用户名（需要时填）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(
                                ovpnPass, { ovpnPass = it }, label = { Text("OpenVPN 密码") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    "manual" -> {
                        Text("手动填写一个节点（像 WireGuard 客户端那样逐项填写，也可以直接粘贴 YAML），保存到「我的节点」。", color = cs.onSurfaceVariant, fontSize = 12.sp)
                        ActionButton("打开节点编辑器", Icons.Rounded.Edit, Modifier.fillMaxWidth()) { onManual() }
                    }
                    "scan" -> {
                        ActionButton("相机扫码", Icons.Rounded.QrCodeScanner, Modifier.fillMaxWidth()) {
                            scanLauncher.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("对准节点或订阅二维码")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false),
                            )
                        }
                        ActionButton("从相册识别", Icons.Rounded.Image, Modifier.fillMaxWidth()) { imageLauncher.launch("image/*") }
                    }
                }
                if (msg.isNotEmpty()) Text(msg, color = cs.primary, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(
                enabled = (tab == "text" && url.isNotBlank()) || (tab == "file" && fileUri != null),
                onClick = {
                    when (tab) {
                        "text" -> vm.addSubscription(name, url, via)
                        "file" -> fileUri?.let { vm.importFile(name, it, fileName, ovpnUser, ovpnPass) }
                    }
                    onDismiss()
                },
            ) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** Rename dialog shared by nodes and subscriptions; [onSave] returns an error or null. */
@Composable
fun RenameDialog(title: String, initial: String, hint: String, onDismiss: () -> Unit, onSave: (String) -> String?) {
    var text by remember { mutableStateOf(initial) }
    var err by remember { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it; err = "" }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (hint.isNotEmpty()) Text(hint, color = cs.onSurfaceVariant, fontSize = 12.sp)
                if (err.isNotEmpty()) Text(err, color = cs.error, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val e = onSave(text)
                if (e == null) onDismiss() else err = e
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun displayName(ctx: Context, uri: Uri): String = runCatching {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

/** Decodes a QR code from a picked image, trying a few scales and both binarizers. */
private fun decodeQrFromImage(ctx: Context, uri: Uri): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 2000 || bounds.outHeight / sample > 2000) sample *= 2
    val bmp = ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )
    for (scale in listOf(1.0, 0.5, 0.25)) {
        val b = if (scale == 1.0) bmp else Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val src = RGBLuminanceSource(b.width, b.height, px)
        for (bin in listOf(HybridBinarizer(src), GlobalHistogramBinarizer(src))) {
            val r = runCatching { MultiFormatReader().decode(BinaryBitmap(bin), hints) }.getOrNull()
            if (r != null) return r.text
        }
    }
    return null
}
