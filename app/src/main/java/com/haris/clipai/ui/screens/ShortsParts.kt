package com.haris.clipai.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.haris.clipai.shorts.MediaKind
import com.haris.clipai.shorts.SceneMedia
import com.haris.clipai.shorts.ShortProject
import com.haris.clipai.shorts.ShortScene
import com.haris.clipai.shorts.Stage
import com.haris.clipai.shorts.manualScenes
import com.haris.clipai.shorts.resetFrom
import com.haris.clipai.ui.components.VideoThumb
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

@Composable
fun SceneThumb(media: SceneMedia?, modifier: Modifier = Modifier) {
    if (media == null) {
        Box(modifier.background(Ink), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Movie, null, tint = TextSecondary)
        }
    } else if (media.kind == MediaKind.VIDEO) {
        VideoThumb(media.uri, modifier)
    } else {
        val bmp by produceState<Bitmap?>(initialValue = null, media.uri) {
            value = withContext(Dispatchers.IO) {
                try {
                    BitmapFactory.decodeFile(media.uri, BitmapFactory.Options().apply { inSampleSize = 4 })
                } catch (e: Exception) {
                    null
                }
            }
        }
        Box(modifier.background(Ink), contentAlignment = Alignment.Center) {
            val b = bmp
            if (b != null) {
                Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
fun FilePlayer(path: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val player = remember(path) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(
        factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = true } },
        update = { it.player = player },
        modifier = modifier
    )
}

@Composable
fun PlayerDialog(title: String, path: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title, maxLines = 2) },
        text = { Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f)) { FilePlayer(path, Modifier.fillMaxSize()) } },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = Neon) } }
    )
}

@Composable
fun ManualScriptDialog(
    initialText: String,
    initialTitle: String,
    onSave: (text: String, title: String) -> Unit,
    onClose: () -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    var title by remember { mutableStateOf(initialTitle) }
    var note by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Paste your script") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Paste your own narration. One line or one paragraph makes one scene. No AI key is needed.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                OutlinedTextField(
                    value = title, onValueChange = { title = it }, label = { Text("Title (optional)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = text, onValueChange = { text = it; note = null },
                    label = { Text("Script text") }, minLines = 6, modifier = Modifier.fillMaxWidth()
                )
                if (text.isNotBlank()) {
                    val scenes = manualScenes(text)
                    val words = scenes.sumOf { it.text.split(Regex("\\s+")).count { w -> w.isNotBlank() } }
                    Text(
                        "${scenes.size} scenes · $words words · about ${(words / 2.2).toInt()}s of narration",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                }
                note?.let { Text(it, color = com.haris.clipai.ui.theme.Danger, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (text.isBlank()) {
                    note = "Paste the script text first."
                } else onSave(text, title)
            }) { Text("Use script", color = Neon) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
fun ScriptEditDialog(p: ShortProject, onSave: (ShortProject) -> Unit, onClose: () -> Unit) {
    var title by remember(p.id) { mutableStateOf(p.title) }
    var hook by remember(p.id) { mutableStateOf(p.hook) }
    val texts = remember(p.id, p.scenes.size) { mutableStateListOf<String>().apply { addAll(p.scenes.map { it.text }) } }
    val visuals = remember(p.id, p.scenes.size) { mutableStateListOf<String>().apply { addAll(p.scenes.map { it.visual }) } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Edit script") },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = hook, onValueChange = { hook = it }, label = { Text("On-screen hook") },
                    modifier = Modifier.fillMaxWidth())
                texts.indices.forEach { i ->
                    OutlinedTextField(
                        value = texts[i], onValueChange = { texts[i] = it },
                        label = { Text("Scene ${i + 1} narration") }, minLines = 2, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = visuals[i], onValueChange = { visuals[i] = it },
                        label = { Text("Scene ${i + 1} picture idea") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val scenes = p.scenes.mapIndexed { i, s ->
                    s.copy(text = texts[i].trim().ifBlank { s.text }, visual = visuals[i].trim().ifBlank { s.visual })
                }
                onSave(
                    p.copy(title = title.trim().ifBlank { p.title }, hook = hook.trim(), scenes = scenes, scriptApproved = false)
                        .resetFrom(Stage.VOICE)
                )
            }) { Text("Save", color = Neon) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

private fun copyImage(context: Context, uri: Uri, dir: File, index: Int): String? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val src = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val scale = 1920f / max(src.width, src.height)
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(
            src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true
        ) else src
        dir.mkdirs()
        val f = File(dir, "user_${index}_${System.currentTimeMillis()}.jpg")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        f.absolutePath
    } catch (e: Exception) {
        null
    }
}

private fun videoLengthMs(context: Context, uri: Uri): Long {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (e: Exception) {
        0L
    } finally {
        r.release()
    }
}

@Composable
fun ScenesDialog(p: ShortProject, onChange: (ShortProject) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(-1) }
    var note by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val idx = target
        if (uri == null || idx !in p.scenes.indices) return@rememberLauncherForActivityResult
        scope.launch {
            val type = context.contentResolver.getType(uri) ?: ""
            val scene = p.scenes[idx]
            val words = scene.text.split(Regex("\\s+")).count { it.isNotBlank() }
            val need = max(scene.durMs, ((words / 2.2) * 1000).toLong()) + 500L
            var media: SceneMedia? = null
            if (type.startsWith("image/")) {
                val path = withContext(Dispatchers.IO) {
                    copyImage(context, uri, File(context.filesDir, "shorts/${p.id}"), idx)
                }
                if (path != null) media = SceneMedia(MediaKind.IMAGE, path)
            } else if (type.startsWith("video/")) {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                }
                val len = withContext(Dispatchers.IO) { videoLengthMs(context, uri) }
                if (len >= need) media = SceneMedia(MediaKind.VIDEO, uri.toString(), 0L)
                else note = "That video is shorter than the scene (${need / 1000}s needed)."
            }
            if (media == null) {
                if (note == null) note = "Could not use that file."
            } else {
                note = null
                val scenes = p.scenes.mapIndexed { i, s -> if (i == idx) s.copy(media = media, locked = true) else s }
                onChange(p.copy(scenes = scenes).resetFrom(Stage.EDIT))
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Scenes & media") },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                note?.let { Text(it, color = com.haris.clipai.ui.theme.Danger, style = MaterialTheme.typography.bodyMedium) }
                p.scenes.forEachIndexed { i, s: ShortScene ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SceneThumb(s.media, Modifier.size(width = 54.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)))
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Scene ${i + 1}" + if (s.durMs > 0) " · ${s.durMs / 1000}s" else "",
                                style = MaterialTheme.typography.titleMedium)
                            Text(s.text.take(70), color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { target = i; picker.launch(arrayOf("image/*", "video/*")) }) {
                                    Text("Replace", color = Neon)
                                }
                                if (s.locked) {
                                    OutlinedButton(onClick = {
                                        val scenes = p.scenes.mapIndexed { k, sc -> if (k == i) sc.copy(locked = false, media = null) else sc }
                                        onChange(p.copy(scenes = scenes).resetFrom(Stage.FOOTAGE))
                                    }) { Text("Auto", color = Neon) }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done", color = Neon) } }
    )
}
