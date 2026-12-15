package com.haris.clipai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.EmptyState
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.components.ProjectRow
import com.haris.clipai.ui.components.SectionTitle
import com.haris.clipai.ui.theme.CardColor
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.util.formatDuration

private data class Module(val name: String, val detail: String, val phase: Int, val ready: Boolean)

private val modules = listOf(
    Module("Video import", "Gallery / files, details and preview", 1, true),
    Module("Trim, crop & export", "Cut, 9:16 / 16:9 / 1:1 reframe, speed, MP4", 2, true),
    Module("AI subtitles", "Whisper on-device — Urdu, Hindi, English", 3, true),
    Module("Facecam detection & smart crop", "OpenCV face detection, auto framing", 4, true),
    Module("AI highlight detection & auto shorts", "Finds every strong moment, edits it, adds subtitles", 5, true),
    Module("Editor & export", "Timeline, text, stickers, images, merge", 6, true),
    Module("Trending, upload & link import", "YouTube upload, Twitch trends, chat peaks", 7, true)
)

@Composable
fun HomeScreen(
    vm: AppViewModel,
    onImport: () -> Unit,
    onHistory: () -> Unit,
    onOpenProject: (String) -> Unit,
    onStudio: () -> Unit
) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Bolt, null, tint = Neon, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(8.dp))
                Text("HARIS CLIP AI", style = MaterialTheme.typography.headlineMedium)
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                    .background(Brush.linearGradient(listOf(NeonDim, CardColor)))
                    .padding(20.dp)
            ) {
                Text("Turn long gameplay into clips", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text("Start by importing a recording from your phone.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(16.dp))
                NeonButton("Import video", icon = Icons.Filled.VideoLibrary, onClick = onImport)
            }
        }
        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("SHORTS AI STUDIO", style = MaterialTheme.typography.titleLarge)
                Text(
                    "One topic in. Script, footage, voice, edit and subtitles out. You review and approve every stage.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                NeonButton("Open Shorts AI Studio", icon = Icons.Filled.Bolt, onClick = onStudio)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppCard(Modifier.weight(1f)) {
                    Text("Projects", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Text("${projects.size}", style = MaterialTheme.typography.titleLarge)
                }
                AppCard(Modifier.weight(1f)) {
                    Text("Total footage", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Text(formatDuration(projects.sumOf { it.durationMs }),
                        style = MaterialTheme.typography.titleLarge)
                }
            }
        }
        item { SectionTitle("Recent projects", "See all", onHistory) }
        if (!loaded) {
            item {
                Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(color = Neon)
                }
            }
        } else if (projects.isEmpty()) {
            item {
                EmptyState(
                    Icons.Filled.VideoLibrary, "No videos yet",
                    "Imported videos will appear here.", "Import video", onImport
                )
            }
        } else {
            items(projects.take(5), key = { it.id }) { p ->
                ProjectRow(p, onClick = { onOpenProject(p.id) })
            }
        }
        item { SectionTitle("Build status") }
        items(modules, key = { it.name }) { m ->
            AppCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (m.ready) Icons.Filled.CheckCircle else Icons.Filled.Schedule,
                        null, tint = if (m.ready) Neon else TextSecondary
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = MaterialTheme.typography.titleMedium)
                        Text(m.detail, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        if (m.ready) "Ready" else "Phase ${m.phase}",
                        color = if (m.ready) Neon else TextSecondary,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}
