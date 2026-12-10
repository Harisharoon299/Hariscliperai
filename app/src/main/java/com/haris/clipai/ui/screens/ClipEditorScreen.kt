package com.haris.clipai.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.mutableStateListOf
import com.haris.clipai.overlay.OverlayItem
import com.haris.clipai.overlay.OverlayRenderer
import com.haris.clipai.ui.components.ThumbStrip
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.haris.clipai.data.AspectRatio
import com.haris.clipai.data.VideoProject
import com.haris.clipai.captions.CaptionRenderer
import com.haris.clipai.export.CaptionExport
import com.haris.clipai.export.ClipParams
import com.haris.clipai.export.CropMath
import com.haris.clipai.export.ExportState
import com.haris.clipai.export.OutputRatio
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.vision.FaceKind
import com.haris.clipai.vision.FaceState
import com.haris.clipai.vision.FaceTrack
import com.haris.clipai.vision.SmartCrop
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.util.formatDuration
import kotlinx.coroutines.delay

private const val MAX_CLIP_MS = 180_000L

@Composable
fun ClipEditorScreen(
    vm: AppViewModel,
    id: String,
    onBack: () -> Unit,
    onSubtitles: (Long, Long, String) -> Unit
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
    ClipEditorContent(vm, project, onBack, onSubtitles)
}

@Composable
private fun ClipEditorContent(
    vm: AppViewModel,
    project: VideoProject,
    onBack: () -> Unit,
    onSubtitles: (Long, Long, String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val exportState by vm.exporter.state.collectAsStateWithLifecycle()
    val docs by vm.captionDocs.collectAsStateWithLifecycle()
    val capStyle by vm.captionStyle.collectAsStateWithLifecycle()
    val capDoc = docs[project.id]
    val tracks by vm.faceTracks.collectAsStateWithLifecycle()
    val faceState by vm.faces.state.collectAsStateWithLifecycle()
    val track = tracks[project.id]
    LaunchedEffect(project.id) { vm.loadCaptions(project.id) }

    val duration = project.durationMs
    val minLen = minOf(1000L, duration)
    val maxLen = minOf(duration, MAX_CLIP_MS)

    var startMs by remember { mutableLongStateOf(0L) }
    var endMs by remember { mutableLongStateOf(minOf(maxLen, settings.maxClipSeconds * 1000L)) }
    var ratio by remember {
        mutableStateOf(
            when (settings.ratio) {
                AspectRatio.VERTICAL -> OutputRatio.VERTICAL
                AspectRatio.LANDSCAPE -> OutputRatio.LANDSCAPE
                AspectRatio.SQUARE -> OutputRatio.SQUARE
            }
        )
    }
    var focusX by remember { mutableFloatStateOf(0.5f) }
    var focusY by remember { mutableFloatStateOf(0.5f) }
    var speed by remember { mutableFloatStateOf(1f) }
    var mute by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var burn by remember { mutableStateOf(true) }
    var follow by remember(track) { mutableStateOf(track != null) }
    val overlays = remember { mutableStateListOf<OverlayItem>() }

    val player = remember(project.uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(project.uri))
            prepare()
            playWhenReady = false
        }
    }
    val startState = rememberUpdatedState(startMs)
    val endState = rememberUpdatedState(endMs)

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
            if (player.isPlaying && position >= endState.value) {
                player.pause()
                player.seekTo(startState.value)
            }
            delay(100)
        }
    }
    LaunchedEffect(player, speed) { player.setPlaybackSpeed(speed) }

    val running = exportState is ExportState.Running
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    val plan = remember(project.width, project.height, ratio, focusX, focusY) {
        CropMath.plan(project.width, project.height, ratio, focusX, focusY)
    }
    val srcAr = project.width.toFloat() / project.height
    val targetAr = if (ratio == OutputRatio.ORIGINAL) srcAr else ratio.w.toFloat() / ratio.h
    val cropsWidth = srcAr > targetAr + 0.001f
    val cropsHeight = srcAr < targetAr - 0.001f
    val path = remember(track, ratio, startMs, endMs, follow) {
        if (follow && track != null && ratio != OutputRatio.ORIGINAL) {
            SmartCrop.build(track, project.width, project.height, ratio, startMs, endMs)
        } else null
    }
    val shownPlan = path?.planAt(position) ?: plan

    fun begin() {
        player.pause()
        notice = null
        val captions = if (burn && capDoc != null && capDoc.words.isNotEmpty()) {
            val outW = plan?.outW ?: project.width
            val outH = plan?.outH ?: project.height
            CaptionExport(CaptionRenderer(capDoc, capStyle, outW, outH), capStyle.positionY)
        } else null
        vm.exporter.start(
            project,
            ClipParams(startMs, endMs, ratio, focusX, focusY, speed, mute, captions, path, overlays.toList())
        )
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin() else notice = "Storage permission is needed to save the clip on Android 8–9."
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
                Text("Trim, crop & export", style = MaterialTheme.typography.titleLarge)
            }
        }

        item {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val h = minOf(320.dp, maxWidth / srcAr)
                Box(Modifier.size(width = h * srcAr, height = h).clip(RoundedCornerShape(12.dp))) {
                    AndroidView(
                        factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = false } },
                        update = { it.player = player },
                        modifier = Modifier.fillMaxSize()
                    )
                    val p = shownPlan
                    if (p != null) {
                        Canvas(Modifier.fillMaxSize()) {
                            val l = size.width * p.left
                            val t = size.height * p.top
                            val w = size.width * p.w
                            val hh = size.height * p.h
                            val dim = Color(0xB3000000)
                            drawRect(dim, Offset(0f, 0f), Size(size.width, t))
                            drawRect(dim, Offset(0f, t + hh), Size(size.width, size.height - (t + hh)))
                            drawRect(dim, Offset(0f, t), Size(l, hh))
                            drawRect(dim, Offset(l + w, t), Size(size.width - (l + w), hh))
                            drawRect(Neon, Offset(l, t), Size(w, hh), style = Stroke(width = 3f))
                        }
                    }
                    val overlayBitmaps = remember(overlays.toList(), plan?.outW, plan?.outH) {
                        overlays.map { o ->
                            o to OverlayRenderer.render(o, plan?.outW ?: project.width, plan?.outH ?: project.height)
                        }
                    }
                    if (overlayBitmaps.isNotEmpty()) {
                        Canvas(Modifier.fillMaxSize()) {
                            val sp = shownPlan
                            val cl = if (sp != null) size.width * sp.left else 0f
                            val ct = if (sp != null) size.height * sp.top else 0f
                            val cw = if (sp != null) size.width * sp.w else size.width
                            val ch = if (sp != null) size.height * sp.h else size.height
                            val outWf = (plan?.outW ?: project.width).toFloat()
                            val rel = position - startMs
                            for ((item, bmp) in overlayBitmaps) {
                                if (rel < item.startMs || rel > item.endMs) continue
                                val scale = cw / outWf
                                val dw = bmp.width * scale
                                val dh = bmp.height * scale
                                val cx = cl + cw * (0.5f + item.x / 2f)
                                val cy = ct + ch * (0.5f - item.y / 2f)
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
        }

        item {
            NeonButton(
                if (playing) "Pause" else "Play selection",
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
                Text("Trim", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Start ${formatDuration(startMs)}  ·  End ${formatDuration(endMs)}  ·  " +
                        "Length ${formatDuration(endMs - startMs)} (max 3:00)",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                ThumbStrip(project.uri, duration, startMs, endMs, Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                RangeSlider(
                    value = startMs.toFloat()..endMs.toFloat(),
                    onValueChange = { r ->
                        var s = r.start.toLong()
                        var e = r.endInclusive.toLong()
                        val startMoved = s != startMs
                        if (e - s > MAX_CLIP_MS) {
                            if (startMoved) e = s + MAX_CLIP_MS else s = e - MAX_CLIP_MS
                        }
                        if (e - s >= minLen) {
                            startMs = s
                            endMs = e
                            player.seekTo(if (startMoved) s else maxOf(s, e - 500))
                        }
                    },
                    valueRange = 0f..duration.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim
                    )
                )
                Text("Playhead ${formatDuration(position)}", color = TextSecondary,
                    style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val p = player.currentPosition.coerceIn(0L, maxOf(0L, endMs - minLen))
                        startMs = p
                        if (endMs - startMs > MAX_CLIP_MS) endMs = startMs + MAX_CLIP_MS
                    }) { Text("Start = playhead", color = Neon) }
                    OutlinedButton(onClick = {
                        val p = player.currentPosition.coerceIn(minOf(duration, startMs + minLen), duration)
                        endMs = p
                        if (endMs - startMs > MAX_CLIP_MS) startMs = endMs - MAX_CLIP_MS
                    }) { Text("End = playhead", color = Neon) }
                }
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Format", style = MaterialTheme.typography.titleMedium)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutputRatio.values().forEach { r ->
                        EditorChip(r.label, ratio == r) { ratio = r }
                    }
                }
                if (cropsWidth && path == null) {
                    Spacer(Modifier.height(8.dp))
                    Text("Crop position (left ↔ right)", color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium)
                    Slider(value = focusX, onValueChange = { focusX = it }, colors = sliderColors())
                }
                if (cropsHeight && path == null) {
                    Spacer(Modifier.height(8.dp))
                    Text("Crop position (top ↔ bottom)", color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium)
                    Slider(value = focusY, onValueChange = { focusY = it }, colors = sliderColors())
                }
                Text(
                    "Output: " + (plan?.let { "${it.outW}×${it.outH}" } ?: "${project.width}×${project.height}") +
                        (if (path != null) "  ·  auto-following the subject" else ""),
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Speed & audio", style = MaterialTheme.typography.titleMedium)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0.5f, 1f, 1.5f, 2f).forEach { s ->
                        EditorChip("${s}x", speed == s) { speed = s }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Remove audio", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = mute, onCheckedChange = { mute = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = Neon, checkedThumbColor = Ink)
                    )
                }
                Text(
                    "Final length: " + formatDuration(((endMs - startMs) / speed).toLong()),
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Smart framing", style = MaterialTheme.typography.titleMedium)
                val working = (faceState as? FaceState.Working)?.takeIf { it.projectId == project.id }
                val failed = (faceState as? FaceState.Failed)?.takeIf { it.projectId == project.id }
                if (ratio == OutputRatio.ORIGINAL) {
                    Text(
                        "Choose 9:16, 16:9 or 1:1 above to use smart framing.",
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                    )
                } else if (working != null) {
                    Text("Analyzing frames…", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { working.progress }, color = Neon, trackColor = NeonDim,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { vm.faces.cancel() }) { Text("Cancel", color = Danger) }
                } else {
                    if (track == null) {
                        Text(
                            "Detect the facecam or speaker and keep them framed automatically.",
                            color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        Text(describeTrack(track), color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Analyzed ${formatDuration(track.startMs)}–${formatDuration(track.endMs)}",
                            color = TextSecondary, style = MaterialTheme.typography.labelMedium
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Auto-follow subject", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = follow, onCheckedChange = { follow = it },
                                colors = SwitchDefaults.colors(checkedTrackColor = Neon, checkedThumbColor = Ink)
                            )
                        }
                    }
                    failed?.let {
                        Text(it.message, color = Danger, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        player.pause()
                        vm.analyzeFaces(project, startMs, endMs)
                    }) { Text(if (track == null) "Analyze faces" else "Analyze again", color = Neon) }
                }
            }
        }

        item { OverlayPanel(overlays, endMs - startMs) }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Subtitles", style = MaterialTheme.typography.titleMedium)
                if (capDoc == null) {
                    Text(
                        "No subtitles yet. Generate them with on-device Whisper (Urdu, Hindi, English).",
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    val covered = capDoc.words.count { it.endMs > startMs && it.startMs < endMs }
                    Text(
                        "${capDoc.words.size} words · ${formatDuration(capDoc.rangeStartMs)}–" +
                            "${formatDuration(capDoc.rangeEndMs)} · $covered inside this clip",
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Burn subtitles into video", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = burn, onCheckedChange = { burn = it },
                            colors = SwitchDefaults.colors(checkedTrackColor = Neon, checkedThumbColor = Ink)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { player.pause(); onSubtitles(startMs, endMs, ratio.name) }) {
                    Text(if (capDoc == null) "Generate subtitles" else "Edit subtitles", color = Neon)
                }
            }
        }

        item {
            notice?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(6.dp))
            NeonButton("Export MP4", Modifier.fillMaxWidth(), icon = Icons.Filled.Save, enabled = !running) {
                val needsLegacyPermission = Build.VERSION.SDK_INT < 29 &&
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
                if (needsLegacyPermission) permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else begin()
            }
        }
    }

    when (val s = exportState) {
        is ExportState.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Exporting…") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinearProgressIndicator(
                        progress = { s.progress }, color = Neon, trackColor = NeonDim,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("${(s.progress * 100).toInt()}%  ·  keep the app open until it finishes")
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { vm.exporter.cancel() }) { Text("Cancel", color = Danger) } }
        )
        is ExportState.Done -> AlertDialog(
            onDismissRequest = { vm.exporter.reset() },
            title = { Text("Clip saved") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Saved to Movies/HarisClipAI as ${s.name}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { openClip(context, s.uri) }) { Text("Open", color = Neon) }
                        OutlinedButton(onClick = { shareClip(context, s.uri) }) { Text("Share", color = Neon) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.exporter.reset() }) { Text("Done", color = Neon) } }
        )
        is ExportState.Failed -> AlertDialog(
            onDismissRequest = { vm.exporter.reset() },
            title = { Text("Export problem") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = { vm.exporter.reset() }) { Text("OK", color = Neon) } }
        )
        ExportState.Idle -> {}
    }
}

@Composable
private fun sliderColors() =
    SliderDefaults.colors(thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim)

@Composable
private fun EditorChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Neon, selectedLabelColor = Ink)
    )
}

private fun openClip(context: Context, uri: Uri) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: ActivityNotFoundException) {
    }
}

private fun shareClip(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, "Share clip"))
    } catch (e: ActivityNotFoundException) {
    }
}

private fun describeTrack(t: FaceTrack): String {
    val share = t.hits.size * 100 / t.sampleCount.coerceAtLeast(1)
    return if (t.kind == FaceKind.OVERLAY) {
        "Facecam overlay found (${positionLabel(t.centerX, t.centerY)}) · seen in $share% of frames"
    } else {
        "Speaker face tracked · seen in $share% of frames"
    }
}

private fun positionLabel(cx: Float, cy: Float): String {
    val v = when {
        cy < 0.33f -> "top"
        cy > 0.66f -> "bottom"
        else -> "middle"
    }
    val h = when {
        cx < 0.33f -> "left"
        cx > 0.66f -> "right"
        else -> "center"
    }
    return if (v == "middle" && h == "center") "center" else "$v-$h"
}
