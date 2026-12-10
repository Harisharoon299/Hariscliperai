package com.haris.clipai.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.haris.clipai.overlay.OverlayItem
import com.haris.clipai.overlay.OverlayKind
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.util.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

private val palette = listOf(
    0xFFFFFFFF.toInt(), 0xFFFFEB3B.toInt(), 0xFF39FF14.toInt(),
    0xFF00E5FF.toInt(), 0xFFFF9100.toInt(), 0xFFFF4081.toInt(), 0xFF000000.toInt()
)

private val emojis = listOf(
    "🔥", "😂", "😎", "💀", "🎮", "🏆", "👑", "💯", "😱", "🤯", "👍", "❤️",
    "⚡", "🎯", "💥", "🚀", "🤣", "😍", "🙏", "✨", "👀", "🥶", "😈", "🤝"
)

/** Add text, emoji stickers and pictures on top of the clip, each with its own time range. */
@Composable
fun OverlayPanel(overlays: SnapshotStateList<OverlayItem>, clipLenMs: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var textDialog by remember { mutableStateOf<Int?>(null) }   // -1 = new, else index
    var textValue by remember { mutableStateOf("") }
    var stickerDialog by remember { mutableStateOf(false) }
    val len = max(clipLenMs, 1000L)

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) { importImage(context, uri) }
                if (path != null) {
                    overlays.add(
                        OverlayItem(
                            id = System.nanoTime(), kind = OverlayKind.IMAGE, sizePct = 0.35f,
                            x = 0f, y = 0.6f, startMs = 0L, endMs = len, imagePath = path
                        )
                    )
                }
            }
        }
    }

    AppCard(Modifier.fillMaxWidth()) {
        Text("Text, stickers & images", style = MaterialTheme.typography.titleMedium)
        Text(
            "Placed on the picture and shown during the time range you choose.",
            color = TextSecondary, style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = { textValue = ""; textDialog = -1 }) { Text("Add text", color = Neon) }
            OutlinedButton(onClick = { stickerDialog = true }) { Text("Add sticker", color = Neon) }
            OutlinedButton(onClick = { imagePicker.launch("image/*") }) { Text("Add image", color = Neon) }
        }

        overlays.forEachIndexed { index, item ->
            Spacer(Modifier.height(12.dp))
            OverlayRow(
                item = item,
                clipLenMs = len,
                onChange = { overlays[index] = it },
                onDelete = { overlays.removeAt(index) },
                onEditText = { textValue = item.text; textDialog = index }
            )
        }
    }

    textDialog?.let { idx ->
        AlertDialog(
            onDismissRequest = { textDialog = null },
            title = { Text(if (idx < 0) "Add text" else "Edit text") },
            text = {
                OutlinedTextField(value = textValue, onValueChange = { textValue = it }, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = textValue.trim()
                    if (v.isNotEmpty()) {
                        if (idx < 0) {
                            overlays.add(
                                OverlayItem(
                                    id = System.nanoTime(), kind = OverlayKind.TEXT, text = v,
                                    sizePct = 0.07f, x = 0f, y = 0.6f, startMs = 0L, endMs = len
                                )
                            )
                        } else if (idx in overlays.indices) {
                            overlays[idx] = overlays[idx].copy(text = v)
                        }
                    }
                    textDialog = null
                }) { Text("OK", color = Neon) }
            },
            dismissButton = { TextButton(onClick = { textDialog = null }) { Text("Cancel") } }
        )
    }

    if (stickerDialog) {
        AlertDialog(
            onDismissRequest = { stickerDialog = false },
            title = { Text("Pick a sticker") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    emojis.chunked(6).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { e ->
                                Text(
                                    e, style = MaterialTheme.typography.headlineMedium,
                                    modifier = Modifier.clickable {
                                        overlays.add(
                                            OverlayItem(
                                                id = System.nanoTime(), kind = OverlayKind.STICKER, text = e,
                                                sizePct = 0.14f, x = 0.6f, y = 0.4f, startMs = 0L, endMs = len
                                            )
                                        )
                                        stickerDialog = false
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { stickerDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun OverlayRow(
    item: OverlayItem,
    clipLenMs: Long,
    onChange: (OverlayItem) -> Unit,
    onDelete: () -> Unit,
    onEditText: () -> Unit
) {
    val e = item.endMs.coerceAtMost(clipLenMs)
    val s = item.startMs.coerceAtMost(e)
    val colors = SliderDefaults.colors(thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim)
    val isImage = item.kind == OverlayKind.IMAGE
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (item.kind) {
                    OverlayKind.TEXT -> "Text: " + item.text.take(20)
                    OverlayKind.STICKER -> "Sticker " + item.text
                    OverlayKind.IMAGE -> "Image"
                },
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)
            )
            if (item.kind == OverlayKind.TEXT) {
                TextButton(onClick = onEditText) { Text("Edit", color = Neon) }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = Danger)
            }
        }
        Text("Size", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
        Slider(
            value = item.sizePct,
            valueRange = if (isImage) 0.1f..1f else 0.03f..0.3f,
            onValueChange = { onChange(item.copy(sizePct = it)) }, colors = colors
        )
        Text("Left ↔ right", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
        Slider(value = item.x, valueRange = -0.9f..0.9f, onValueChange = { onChange(item.copy(x = it)) }, colors = colors)
        Text("Bottom ↔ top", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
        Slider(value = item.y, valueRange = -0.9f..0.9f, onValueChange = { onChange(item.copy(y = it)) }, colors = colors)
        Text(
            "Shown from ${formatDuration(s)} to ${formatDuration(e)}",
            color = TextSecondary, style = MaterialTheme.typography.labelMedium
        )
        RangeSlider(
            value = s.toFloat()..e.toFloat(),
            valueRange = 0f..clipLenMs.toFloat(),
            onValueChange = { r ->
                val ns = r.start.toLong()
                val ne = r.endInclusive.toLong()
                if (ne - ns >= 300) onChange(item.copy(startMs = ns, endMs = ne))
            },
            colors = colors
        )
        if (item.kind == OverlayKind.TEXT) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                palette.forEach { c ->
                    Spacer(
                        Modifier.size(32.dp).clip(CircleShape).background(Color(c))
                            .border(
                                if (c == item.color) 3.dp else 1.dp,
                                if (c == item.color) Neon else TextSecondary, CircleShape
                            )
                            .clickable { onChange(item.copy(color = c)) }
                    )
                }
            }
        }
    }
}

/** Copies a picked picture into app storage, scaled to at most 1024 px, and returns its path. */
private fun importImage(context: android.content.Context, uri: Uri): String? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null
        val scale = 1024f / max(src.width, src.height)
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(
            src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true
        ) else src
        val dir = File(context.filesDir, "overlays").apply { mkdirs() }
        val f = File(dir, "img_${System.currentTimeMillis()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        f.absolutePath
    } catch (e: Exception) {
        null
    }
}
