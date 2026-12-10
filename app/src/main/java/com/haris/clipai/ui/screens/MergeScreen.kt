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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.data.AspectRatio
import com.haris.clipai.export.ExportState
import com.haris.clipai.export.OutputRatio
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.components.ProjectRow
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.util.formatDuration

@Composable
fun MergeScreen(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val projects by vm.projects.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val exportState by vm.exporter.state.collectAsStateWithLifecycle()

    val selected = remember { mutableStateListOf<String>() }
    var ratio by remember {
        mutableStateOf(
            when (settings.ratio) {
                AspectRatio.VERTICAL -> OutputRatio.VERTICAL
                AspectRatio.LANDSCAPE -> OutputRatio.LANDSCAPE
                AspectRatio.SQUARE -> OutputRatio.SQUARE
            }
        )
    }
    var mute by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    val running = exportState is ExportState.Running
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    val chosen = selected.mapNotNull { id -> projects.firstOrNull { it.id == id } }
    val totalMs = chosen.sumOf { it.durationMs }

    fun begin() {
        notice = null
        vm.exporter.startMerge(chosen, ratio, mute)
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin() else notice = "Storage permission is needed to save the video on Android 8–9."
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text("Merge videos", style = MaterialTheme.typography.titleLarge)
            }
        }
        item {
            Text(
                "Tap videos in the order you want them joined. They are combined into one MP4.",
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium
            )
        }
        if (projects.size < 2) {
            item {
                Text("Import at least two videos first.", color = Danger, style = MaterialTheme.typography.bodyMedium)
            }
        }
        items(projects, key = { it.id }) { p ->
            val order = selected.indexOf(p.id)
            ProjectRow(
                p,
                onClick = { if (order >= 0) selected.remove(p.id) else selected.add(p.id) },
                trailing = {
                    if (order >= 0) Text("#${order + 1}", color = Neon, style = MaterialTheme.typography.titleMedium)
                }
            )
        }
        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Output", style = MaterialTheme.typography.titleMedium)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutputRatio.values().filter { it != OutputRatio.ORIGINAL }.forEach { r ->
                        FilterChip(
                            selected = ratio == r, onClick = { ratio = r }, label = { Text(r.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Neon, selectedLabelColor = Ink
                            )
                        )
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
                    "${chosen.size} selected · total ${formatDuration(totalMs)}. " +
                        "Videos are fitted to the chosen format (centre crop). " +
                        "If a merge fails, turn on Remove audio: all videos need an audio track otherwise.",
                    color = TextSecondary, style = MaterialTheme.typography.labelMedium
                )
            }
        }
        item {
            notice?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(4.dp))
            NeonButton(
                "Merge ${chosen.size} videos", Modifier.fillMaxWidth(),
                icon = Icons.Filled.Save, enabled = chosen.size >= 2 && !running
            ) {
                val needsPermission = Build.VERSION.SDK_INT < 29 &&
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
                if (needsPermission) permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else begin()
            }
        }
    }

    when (val s = exportState) {
        is ExportState.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Merging…") },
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
            title = { Text("Video saved") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Saved to Movies/HarisClipAI as ${s.name}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { openMerged(context, s.uri) }) { Text("Open", color = Neon) }
                        OutlinedButton(onClick = { shareMerged(context, s.uri) }) { Text("Share", color = Neon) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.exporter.reset() }) { Text("Done", color = Neon) } }
        )
        is ExportState.Failed -> AlertDialog(
            onDismissRequest = { vm.exporter.reset() },
            title = { Text("Merge problem") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = { vm.exporter.reset() }) { Text("OK", color = Neon) } }
        )
        ExportState.Idle -> {}
    }
}

private fun openMerged(context: Context, uri: Uri) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: ActivityNotFoundException) {
    }
}

private fun shareMerged(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, "Share video"))
    } catch (e: ActivityNotFoundException) {
    }
}
