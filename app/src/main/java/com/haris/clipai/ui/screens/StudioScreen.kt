package com.haris.clipai.ui.screens

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.haris.clipai.export.MediaSaver
import com.haris.clipai.studio.StudioLang
import com.haris.clipai.studio.StudioOptions
import com.haris.clipai.studio.StudioShort
import com.haris.clipai.studio.StudioState
import com.haris.clipai.studio.VisualMode
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.upload.UploadDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun StudioScreen(vm: AppViewModel, onBack: () -> Unit, onUpload: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val cfg by vm.integrations.collectAsStateWithLifecycle()
    val state by vm.studio.state.collectAsStateWithLifecycle()
    val shorts by vm.studioShorts.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()

    var language by remember { mutableStateOf(StudioLang.ENGLISH) }
    var visuals by remember { mutableStateOf(VisualMode.GAMEPLAY) }
    var count by remember { mutableIntStateOf(3) }
    var topic by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<StudioShort?>(null) }
    var editing by remember { mutableStateOf<StudioShort?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { vm.loadStudio() }

    val working = state as? StudioState.Working
    DisposableEffect(working != null) {
        view.keepScreenOn = working != null
        onDispose { view.keepScreenOn = false }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text("AI Studio", style = MaterialTheme.typography.titleLarge)
            }
        }
        item {
            Text(
                "Makes brand-new shorts for you: it checks your channel's best videos and what is trending, " +
                    "writes a script with a hook, records a voice, adds footage, motion and captions, and saves " +
                    "each finished short here. Nothing is uploaded until you approve it.",
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium
            )
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Language of the voice", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                StudioChips { StudioLang.values().forEach { l -> StudioChip(l.label, language == l) { language = l } } }
                Spacer(Modifier.height(6.dp))
                Text("Footage", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                StudioChips { VisualMode.values().forEach { v -> StudioChip(v.label, visuals == v) { visuals = v } } }
                Spacer(Modifier.height(6.dp))
                Text("How many shorts", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                StudioChips { (1..4).forEach { n -> StudioChip("$n", count == n) { count = n } } }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = topic, onValueChange = { topic = it }, singleLine = true,
                    label = { Text("Topic (optional, empty = automatic)") }, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                if (cfg.geminiKey.isBlank()) {
                    Text(
                        "No Gemini key: scripts use a simple template. A free Gemini key gives real, topic-aware scripts.",
                        color = Danger, style = MaterialTheme.typography.labelMedium
                    )
                }
                if (visuals != VisualMode.GAMEPLAY && cfg.pexelsKey.isBlank() && cfg.pixabayKey.isBlank()) {
                    Text(
                        "No stock-footage key (Pexels or Pixabay): your own gameplay is used instead.",
                        color = Danger, style = MaterialTheme.typography.labelMedium
                    )
                }
                if (projects.isEmpty() && (visuals != VisualMode.STOCK || (cfg.pexelsKey.isBlank() && cfg.pixabayKey.isBlank()))) {
                    Text(
                        "Import at least one gameplay video first: it is used as footage.",
                        color = Danger, style = MaterialTheme.typography.labelMedium
                    )
                }
                if (!cfg.connected) {
                    Text(
                        "Sign in to YouTube (Upload screen) so topics can follow your best videos.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                }
                TextButton(onClick = onSettings) { Text("Open Settings (keys)", color = Neon) }
            }
        }

        item {
            if (working != null) {
                AppCard(Modifier.fillMaxWidth()) {
                    Text(working.stage, style = MaterialTheme.typography.titleMedium)
                    if (working.total > 0 && working.current > 0) {
                        Text("Short ${working.current} of ${working.total}", color = TextSecondary,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    val p = working.progress
                    if (p != null) {
                        LinearProgressIndicator(progress = { p }, color = Neon, trackColor = NeonDim,
                            modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Each short takes several minutes. Keep the app open and the screen on.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(onClick = { vm.studio.cancel() }) { Text("Cancel", color = Danger) }
                }
            } else {
                when (val s = state) {
                    is StudioState.Failed -> {
                        Text(s.message, color = Danger, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(8.dp))
                    }
                    is StudioState.Done -> {
                        Text("Created ${s.created} short(s).", color = Neon, style = MaterialTheme.typography.titleMedium)
                        s.notes.forEach {
                            Text(it, color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    else -> {}
                }
                NeonButton("Create shorts now", Modifier.fillMaxWidth(), icon = Icons.Filled.AutoAwesome) {
                    vm.studio.dismiss()
                    vm.studio.start(StudioOptions(count, language, visuals, topic.trim()))
                }
            }
        }

        note?.let { item { Text(it, color = Neon, style = MaterialTheme.typography.bodyMedium) } }

        if (shorts.isNotEmpty()) {
            item { Text("Ready for your approval (${shorts.size})", style = MaterialTheme.typography.titleMedium) }
            items(shorts, key = { it.id }) { s ->
                AppCard(Modifier.fillMaxWidth()) {
                    Text(s.title, style = MaterialTheme.typography.titleMedium)
                    Text("Topic: ${s.topic}", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Text("${s.durationSec}s · ${s.language}", color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = { preview = s }) { Text("Preview", color = Neon) }
                        OutlinedButton(onClick = { editing = s }) { Text("Edit text", color = Neon) }
                        OutlinedButton(onClick = {
                            vm.uploadDraft = UploadDraft(
                                uri = Uri.fromFile(File(s.filePath)),
                                name = "short-${s.id}.mp4",
                                vertical = true,
                                durationSec = s.durationSec,
                                transcript = s.script,
                                presetTitle = s.title,
                                presetDescription = s.description,
                                presetTags = s.tags
                            )
                            onUpload()
                        }) { Text("Approve & upload", color = Neon) }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                note = try {
                                    withContext(Dispatchers.IO) {
                                        MediaSaver.saveToGallery(context, File(s.filePath), "studio_${s.id}.mp4")
                                    }
                                    "Saved to Movies/HarisClipAI."
                                } catch (e: Exception) {
                                    "Could not save to the gallery: ${e.message ?: "error"}"
                                }
                            }
                        }) { Text("Save to gallery", color = Neon) }
                        OutlinedButton(onClick = { vm.deleteStudioShort(s) }) { Text("Delete", color = Danger) }
                    }
                }
            }
        }
    }

    preview?.let { s ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(s.title, maxLines = 2) },
            text = {
                Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f)) {
                    ShortPlayer(s.filePath)
                }
            },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("Close", color = Neon) } }
        )
    }

    editing?.let { s ->
        var title by remember(s.id) { mutableStateOf(s.title) }
        var desc by remember(s.id) { mutableStateOf(s.description) }
        var tags by remember(s.id) { mutableStateOf(s.tags.joinToString(", ")) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit text") },
            text = {
                androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") })
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, minLines = 3)
                    OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("Tags (comma separated)") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.updateStudioShort(
                        s.copy(
                            title = title.trim().ifBlank { s.title },
                            description = desc,
                            tags = tags.split(',').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }
                        )
                    )
                    editing = null
                }) { Text("Save", color = Neon) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ShortPlayer(path: String) {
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
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun StudioChips(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun StudioChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Neon, selectedLabelColor = Ink)
    )
}
