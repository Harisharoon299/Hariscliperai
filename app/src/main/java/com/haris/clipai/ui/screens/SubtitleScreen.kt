package com.haris.clipai.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.haris.clipai.ai.SubState
import com.haris.clipai.ai.WhisperModel
import com.haris.clipai.captions.CaptionGroup
import com.haris.clipai.captions.CaptionGrouper
import com.haris.clipai.captions.CaptionOps
import com.haris.clipai.captions.CaptionRenderer
import com.haris.clipai.captions.SrtWriter
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.data.VideoProject
import com.haris.clipai.export.CropMath
import com.haris.clipai.export.OutputRatio
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.util.formatDuration
import kotlinx.coroutines.delay

private const val MAX_RANGE_MS = 180_000L

private val palette = listOf(
    0xFFFFFFFF.toInt(), 0xFFFFEB3B.toInt(), 0xFF39FF14.toInt(),
    0xFF00E5FF.toInt(), 0xFFFF9100.toInt(), 0xFFFF4081.toInt()
)

@Composable
fun SubtitleScreen(
    vm: AppViewModel,
    id: String,
    startMs: Long,
    endMs: Long,
    ratioName: String,
    onBack: () -> Unit
) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val project = projects.firstOrNull { it.id == id }
    LaunchedEffect(loaded, project) { if (loaded && project == null) onBack() }
    if (project == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Neon)
        }
        return
    }
    val end = minOf(endMs, startMs + MAX_RANGE_MS)
    SubtitleContent(vm, project, startMs, end, ratioName, onBack)
}

@Composable
private fun SubtitleContent(
    vm: AppViewModel,
    project: VideoProject,
    startMs: Long,
    endMs: Long,
    ratioName: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val docs by vm.captionDocs.collectAsStateWithLifecycle()
    val style by vm.captionStyle.collectAsStateWithLifecycle()
    val subState by vm.subtitles.state.collectAsStateWithLifecycle()
    val doc = docs[project.id]

    LaunchedEffect(project.id) { vm.loadCaptions(project.id) }

    var language by remember { mutableStateOf(settings.language) }
    var model by remember { mutableStateOf(WhisperModel.BASE) }
    var offsetLocal by remember(doc?.offsetMs) { mutableLongStateOf(doc?.offsetMs ?: 0L) }
    var editing by remember { mutableStateOf<CaptionGroup?>(null) }
    var position by remember { mutableLongStateOf(startMs) }
    var playing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val ratio = remember(ratioName) {
        OutputRatio.values().firstOrNull { it.name == ratioName } ?: OutputRatio.VERTICAL
    }
    val plan = remember(project.id, ratio) {
        CropMath.plan(project.width, project.height, ratio, 0.5f, 0.5f)
    }
    val outW = plan?.outW ?: project.width
    val outH = plan?.outH ?: project.height
    val renderer = remember(doc, offsetLocal, style, outW, outH) {
        doc?.let { CaptionRenderer(it.copy(offsetMs = offsetLocal), style, outW, outH) }
    }
    val rendererState = rememberUpdatedState(renderer)

    val player = remember(project.uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(project.uri))
            prepare()
            seekTo(startMs)
            playWhenReady = false
        }
    }
    DisposableEffect(player, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        player.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            if (player.isPlaying && position >= endMs) {
                player.pause()
                player.seekTo(startMs)
            }
            delay(100)
        }
    }

    val srtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-subrip")
    ) { uri ->
        val d = doc
        if (uri != null && d != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(SrtWriter.build(d.copy(offsetMs = offsetLocal), startMs, endMs).toByteArray(Charsets.UTF_8))
                }
            } catch (e: Exception) {
            }
        }
    }

    val working = (subState as? SubState.Working)?.takeIf { it.projectId == project.id }
    val failed = (subState as? SubState.Failed)?.takeIf { it.projectId == project.id }
    val groups = remember(doc?.words) { doc?.let { CaptionGrouper.group(it.words, 4) } ?: emptyList() }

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
                Text("Subtitles", style = MaterialTheme.typography.titleLarge)
            }
        }

        item {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val srcAr = project.width.toFloat() / project.height
                val h = minOf(320.dp, maxWidth / srcAr)
                Box(Modifier.size(width = h * srcAr, height = h).clip(RoundedCornerShape(12.dp))) {
                    AndroidView(
                        factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = false } },
                        update = { it.player = player },
                        modifier = Modifier.fillMaxSize()
                    )
                    val bmp = rendererState.value?.bitmapAt(position)
                    Canvas(Modifier.fillMaxSize()) {
                        val p = plan
                        val cl = if (p != null) size.width * p.left else 0f
                        val ct = if (p != null) size.height * p.top else 0f
                        val cw = if (p != null) size.width * p.w else size.width
                        val ch = if (p != null) size.height * p.h else size.height
                        if (p != null) {
                            val dim = Color(0xB3000000)
                            drawRect(dim, Offset(0f, 0f), Size(size.width, ct))
                            drawRect(dim, Offset(0f, ct + ch), Size(size.width, size.height - (ct + ch)))
                            drawRect(dim, Offset(0f, ct), Size(cl, ch))
                            drawRect(dim, Offset(cl + cw, ct), Size(size.width - (cl + cw), ch))
                        }
                        if (bmp != null) {
                            val scale = cw / outW
                            val dw = bmp.width * scale
                            val dh = bmp.height * scale
                            val cx = cl + cw / 2f
                            val cy = ct + ch * (0.5f - style.positionY / 2f)
                            drawImage(
                                bmp.asImageBitmap(),
                                dstOffset = IntOffset((cx - dw / 2f).toInt(), (cy - dh / 2f).toInt()),
                                dstSize = IntSize(dw.toInt().coerceAtLeast(1), dh.toInt().coerceAtLeast(1))
                            )
                        }
                    }
                }
            }
        }

        item {
            NeonButton(
                if (playing) "Pause" else "Play range",
                Modifier.fillMaxWidth(),
                icon = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow
            ) {
                if (playing) player.pause() else {
                    if (player.currentPosition < startMs || player.currentPosition >= endMs) player.seekTo(startMs)
                    player.play()
                }
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Generate", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Range ${formatDuration(startMs)}–${formatDuration(endMs)} " +
                        "(${formatDuration(endMs - startMs)}, max 3:00)",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text("Language", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                ChipScroller {
                    SubtitleLanguage.values().forEach { l ->
                        SubChip(l.label, language == l) { language = l }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("Model", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                ChipScroller {
                    WhisperModel.values().forEach { m ->
                        SubChip("${m.label} · ${m.sizeLabel}", model == m) { model = m }
                    }
                }
                Text(model.note, color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(10.dp))

                if (working != null) {
                    Text(working.stage, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    val prog = working.progress
                    if (prog != null) {
                        LinearProgressIndicator(
                            progress = { prog }, color = Neon, trackColor = NeonDim,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(
                            color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Runs on your phone and may take a few minutes. Keep the app open.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(onClick = { vm.subtitles.cancel() }) { Text("Cancel", color = Danger) }
                } else {
                    failed?.let {
                        Text(it.message, color = Danger, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                    }
                    val ready = vm.models.isReady(model)
                    NeonButton(
                        if (ready) (if (doc == null) "Generate subtitles" else "Regenerate subtitles")
                        else "Download ${model.label} (${model.sizeLabel}) & generate",
                        Modifier.fillMaxWidth(),
                        icon = Icons.Filled.AutoAwesome
                    ) {
                        vm.subtitles.dismissError()
                        vm.generateSubtitles(project, startMs, endMs, language, model)
                    }
                }
            }
        }

        if (doc != null) {
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("Style", style = MaterialTheme.typography.titleMedium)
                    Text("Size", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = style.sizePct, valueRange = 0.03f..0.10f,
                        onValueChange = { vm.updateStyle(style.copy(sizePct = it)) }, colors = sliderColors()
                    )
                    Text("Vertical position", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = style.positionY, valueRange = -0.9f..0.9f,
                        onValueChange = { vm.updateStyle(style.copy(positionY = it)) }, colors = sliderColors()
                    )
                    Text("Words per line", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    ChipScroller {
                        (1..4).forEach { n ->
                            SubChip("$n", style.wordsPerLine == n) { vm.updateStyle(style.copy(wordsPerLine = n)) }
                        }
                    }
                    Text("Font", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    ChipScroller {
                        listOf("Bold sans", "Bold serif", "Mono").forEachIndexed { i, label ->
                            SubChip(label, style.font == i) { vm.updateStyle(style.copy(font = i)) }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Text colour", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    ColorRow(style.textColor) { vm.updateStyle(style.copy(textColor = it)) }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Word-by-word highlight", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = style.animated,
                            onCheckedChange = { vm.updateStyle(style.copy(animated = it)) },
                            colors = SwitchDefaults.colors(checkedTrackColor = Neon, checkedThumbColor = Ink)
                        )
                    }
                    if (style.animated) {
                        Text("Highlight colour", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                        ColorRow(style.highlightColor) { vm.updateStyle(style.copy(highlightColor = it)) }
                    }
                }
            }

            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("Timing correction", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Shift all subtitles: " + (if (offsetLocal >= 0) "+" else "") +
                            "%.2f s".format(offsetLocal / 1000f),
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = offsetLocal.toFloat(), valueRange = -1500f..1500f,
                        onValueChange = { offsetLocal = (it / 50f).toLong() * 50 },
                        onValueChangeFinished = { vm.saveCaptions(doc.copy(offsetMs = offsetLocal)) },
                        colors = sliderColors()
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { srtLauncher.launch("subtitles.srt") }) {
                            Text("Save .srt file", color = Neon)
                        }
                        OutlinedButton(onClick = { confirmDelete = true }) {
                            Text("Delete subtitles", color = Danger)
                        }
                    }
                }
            }

            item { Text("Lines (tap to edit)", style = MaterialTheme.typography.titleMedium) }
            items(groups, key = { it.firstIndex }) { g ->
                AppCard(Modifier.fillMaxWidth(), onClick = { editing = g }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(formatDuration(maxOf(0L, g.startMs + offsetLocal)), color = Neon,
                                style = MaterialTheme.typography.labelMedium)
                            Text(g.text, style = MaterialTheme.typography.bodyMedium)
                        }
                        IconButton(onClick = {
                            vm.saveCaptions(doc.copy(words = CaptionOps.removeGroup(doc.words, g)))
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete line", tint = Danger)
                        }
                    }
                }
            }
        }
    }

    editing?.let { g ->
        var text by remember(g) { mutableStateOf(g.text) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit line") },
            text = {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = {
                    val d = doc
                    if (d != null) vm.saveCaptions(d.copy(words = CaptionOps.editGroup(d.words, g, text)))
                    editing = null
                }) { Text("Save", color = Neon) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete subtitles?") },
            text = { Text("The generated subtitles for this video will be removed.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteCaptions(project.id); confirmDelete = false }) {
                    Text("Delete", color = Danger)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun sliderColors() =
    SliderDefaults.colors(thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim)

@Composable
private fun ChipScroller(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun SubChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Neon, selectedLabelColor = Ink)
    )
}

@Composable
private fun ColorRow(selected: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        palette.forEach { c ->
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                    .border(
                        if (c == selected) 3.dp else 1.dp,
                        if (c == selected) Neon else TextSecondary,
                        CircleShape
                    )
                    .clickable { onPick(c) }
            )
        }
    }
}
