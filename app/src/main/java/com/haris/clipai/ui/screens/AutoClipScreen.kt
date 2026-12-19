package com.haris.clipai.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.rememberCoroutineScope
import com.haris.clipai.chat.ChatActivity
import com.haris.clipai.upload.UploadDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.ai.WhisperModel
import com.haris.clipai.auto.AutoClip
import com.haris.clipai.auto.AutoOptions
import com.haris.clipai.auto.AutoState
import com.haris.clipai.data.AspectRatio
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.data.VideoProject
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

@Composable
fun AutoClipScreen(vm: AppViewModel, id: String, onBack: () -> Unit, onPublish: () -> Unit) {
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
    AutoContent(vm, project, onBack, onPublish)
}

@Composable
private fun AutoContent(vm: AppViewModel, project: VideoProject, onBack: () -> Unit, onPublish: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state by vm.auto.state.collectAsStateWithLifecycle()

    var smart by remember { mutableStateOf(true) }
    var maxClips by remember { mutableIntStateOf(5) }
    var count by remember { mutableIntStateOf(3) }
    var seconds by remember { mutableIntStateOf(settings.maxClipSeconds) }
    var ratio by remember {
        mutableStateOf(
            when (settings.ratio) {
                AspectRatio.VERTICAL -> OutputRatio.VERTICAL
                AspectRatio.LANDSCAPE -> OutputRatio.LANDSCAPE
                AspectRatio.SQUARE -> OutputRatio.SQUARE
            }
        )
    }
    var face by remember { mutableStateOf(true) }
    var subs by remember { mutableStateOf(true) }
    var language by remember { mutableStateOf(settings.language) }
    val model = WhisperModel.BASE
    var chat by remember { mutableStateOf<List<Double>?>(null) }
    var chatNote by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // On Android 8-9 the gallery save needs the storage permission. Hold the request until it is granted.
    var pendingAuto by remember { mutableStateOf<AutoOptions?>(null) }
    var permNote by remember { mutableStateOf<String?>(null) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val options = pendingAuto
        pendingAuto = null
        if (ok && options != null) vm.startAuto(project, options)
        else if (!ok) permNote = "Storage permission is needed to save the clips on Android 8-9."
    }
    fun startAutoWithPermission(options: AutoOptions) {
        val needs = Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needs) {
            pendingAuto = options
            permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            vm.startAuto(project, options)
        }
    }

    val chatPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                var err: String? = null
                val list = withContext(Dispatchers.IO) {
                    try {
                        ChatActivity.parse(context, uri)
                    } catch (e: Exception) {
                        err = e.message ?: "Could not read the chat file."
                        null
                    }
                }
                if (list == null) {
                    chat = null
                    chatNote = err
                } else {
                    chat = list
                    chatNote = "Chat loaded: ${list.size} messages. Busy chat now counts as excitement."
                }
            }
        }
    }

    val running = (state as? AutoState.Running)?.takeIf { it.projectId == project.id }
    val done = (state as? AutoState.Done)?.takeIf { it.projectId == project.id }
    val failed = (state as? AutoState.Failed)?.takeIf { it.projectId == project.id }
    val shownClips: List<AutoClip> = running?.clips ?: done?.clips ?: failed?.clips ?: emptyList()

    LaunchedEffect(project.id) {
        if (vm.autoStartId == project.id) {
            vm.autoStartId = null
            startAutoWithPermission(AutoOptions(5, 60, ratio, true, true, language, model, null, true))
        }
    }

    val busy = running != null
    DisposableEffect(busy) {
        view.keepScreenOn = busy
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
                Text("Auto shorts", style = MaterialTheme.typography.titleLarge)
            }
        }

        item {
            Text(
                "One tap: the app listens for the loudest, most exciting moments, then for each one " +
                    "frames the face, adds subtitles and saves an MP4. Everything runs on your phone.",
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium
            )
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Mode", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                Chips {
                    AutoChip("Smart (all good moments)", smart) { smart = true }
                    AutoChip("Manual", !smart) { smart = false }
                }
                Spacer(Modifier.height(6.dp))
                if (smart) {
                    Text("Up to how many shorts", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Chips { listOf(3, 5, 10).forEach { n -> AutoChip("$n", maxClips == n) { maxClips = n } } }
                    Text(
                        "The app keeps every strong moment (15 to 60 seconds each) and skips weak parts. " +
                            "If the video has none, it says so and exports nothing.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                } else {
                    Text("How many clips", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Chips { listOf(1, 2, 3, 4, 5).forEach { n -> AutoChip("$n", count == n) { count = n } } }
                    Spacer(Modifier.height(6.dp))
                    Text("Clip length", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Chips {
                        listOf(30, 60, 90, 120, 180).forEach { s ->
                            AutoChip(if (s < 60) "${s}s" else "${s / 60}m${if (s % 60 != 0) " ${s % 60}s" else ""}", seconds == s) {
                                seconds = s
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Format", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                Chips { OutputRatio.values().forEach { r -> AutoChip(r.label, ratio == r) { ratio = r } } }
                Spacer(Modifier.height(6.dp))
                SwitchRow("Frame the face automatically", face) { face = it }
                SwitchRow("Add subtitles", subs) { subs = it }
                if (subs) {
                    Text("Subtitle language", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Chips {
                        SubtitleLanguage.values().forEach { l -> AutoChip(l.label, language == l) { language = l } }
                    }
                    if (!vm.models.isReady(model)) {
                        Text(
                            "First time only: downloads the ${model.label} speech model (${model.sizeLabel}).",
                            color = TextSecondary, style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Twitch chat (optional)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Load the chat log of your own stream (a JSON export such as TwitchDownloader's, or a text log " +
                        "with [0:12:34] times). Moments where chat gets busy are added to the loudness score.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                chatNote?.let {
                    Text(it, color = if (chat != null) Neon else Danger, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { chatPicker.launch(arrayOf("*/*")) }) { Text("Choose chat file", color = Neon) }
                    if (chat != null) {
                        TextButton(onClick = { chat = null; chatNote = null }) { Text("Remove", color = Danger) }
                    }
                }
            }
        }

        item {
            if (running != null) {
                AppCard(Modifier.fillMaxWidth()) {
                    Text(running.stage, style = MaterialTheme.typography.titleMedium)
                    if (running.total > 0) {
                        Text("Clip ${running.current} of ${running.total}", color = TextSecondary,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    val p = running.progress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p }, color = Neon, trackColor = NeonDim,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "This takes several minutes per clip. Keep the app open and the screen on.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(onClick = { vm.auto.cancel() }) { Text("Cancel", color = Danger) }
                }
            } else {
                failed?.let {
                    Text(it.message, color = Danger, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                }
                permNote?.let {
                    Text(it, color = Danger, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                }
                NeonButton(
                    if (done != null || failed != null) "Create clips again" else "Create clips automatically",
                    Modifier.fillMaxWidth(),
                    icon = Icons.Filled.AutoAwesome
                ) {
                    vm.auto.dismiss()
                    permNote = null
                    startAutoWithPermission(
                        AutoOptions(if (smart) maxClips else count, seconds, ratio, face, subs, language, model, chat, smart)
                    )
                }
            }
        }

        if (shownClips.isNotEmpty()) {
            item { Text("Moments found", style = MaterialTheme.typography.titleMedium) }
            items(shownClips, key = { it.rank }) { c ->
                AppCard(Modifier.fillMaxWidth()) {
                    Text(
                        "Clip ${c.rank} · ${formatDuration(c.startMs)}–${formatDuration(c.endMs)}",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        (if (c.excessDb >= 12f) "Very strong" else if (c.excessDb >= 8f) "Strong" else "Good") +
                            " moment (score +%.0f)".format(c.excessDb),
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        c.status,
                        color = if (c.status.startsWith("Failed")) Danger else Neon,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    val uri = c.uri
                    if (uri != null) {
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openVideo(context, uri) }) { Text("Open", color = Neon) }
                            OutlinedButton(onClick = { shareVideo(context, uri) }) { Text("Share", color = Neon) }
                            OutlinedButton(onClick = {
                                vm.uploadDraft = UploadDraft(
                                    uri, "clip-${c.rank}.mp4", ratio == OutputRatio.VERTICAL,
                                    (c.endMs - c.startMs) / 1000, c.transcript
                                )
                                onPublish()
                            }) { Text("Upload", color = Neon) }
                        }
                    }
                }
            }
            if (done != null) {
                item {
                    Text(
                        "Saved in your gallery under Movies/HarisClipAI. Weaker parts of the video were skipped.",
                        color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun Chips(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun AutoChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Neon, selectedLabelColor = Ink)
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Neon, checkedThumbColor = Ink)
        )
    }
}

private fun openVideo(context: Context, uri: Uri) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: ActivityNotFoundException) {
    }
}

private fun shareVideo(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, "Share clip"))
    } catch (e: ActivityNotFoundException) {
    }
}
