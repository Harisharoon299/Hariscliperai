package com.haris.clipai.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.components.ProjectRow
import com.haris.clipai.ui.components.SectionTitle
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary

@Composable
fun ImportScreen(vm: AppViewModel, onOpenProject: (String) -> Unit, onMerge: () -> Unit) {
    val state by vm.importState.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> vm.importVideos(uris) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Import video", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Choose gameplay recordings from your phone. The app reads the files in place; nothing is uploaded.",
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium
            )
        }
        item {
            NeonButton(
                "Choose videos", Modifier.fillMaxWidth(),
                icon = Icons.Filled.VideoLibrary, enabled = !state.running
            ) { picker.launch(arrayOf("video/*")) }
        }
        item {
            OutlinedButton(
                onClick = onMerge,
                enabled = projects.size >= 2,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Merge videos into one MP4", color = if (projects.size >= 2) Neon else TextSecondary) }
        }
        if (state.running) {
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("Importing file ${state.done + 1} of ${state.total}",
                        style = MaterialTheme.typography.titleMedium)
                    Text(state.stage, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { state.done.toFloat() / state.total.coerceAtLeast(1) },
                        color = Neon, trackColor = NeonDim,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        } else if (state.messages.isNotEmpty()) {
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    state.messages.forEach { msg ->
                        Text(
                            msg, style = MaterialTheme.typography.bodyMedium,
                            color = if (msg.startsWith("Failed")) Danger
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    TextButton(onClick = vm::clearImportMessages) { Text("Clear", color = Neon) }
                }
            }
        }
        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Online sources", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "YouTube: downloading videos from YouTube is not allowed by its Terms of Service, so this app does not do it. " +
                        "For your own videos, download the original from YouTube Studio and import the file here.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Twitch: save your own past broadcasts from your Creator Dashboard, then import the file here. " +
                        "Chat analysis through Twitch's official API is planned for Phase 7.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        if (projects.isNotEmpty()) {
            item { SectionTitle("Imported videos") }
            items(projects, key = { it.id }) { p ->
                ProjectRow(p, onClick = { onOpenProject(p.id) })
            }
        }
    }
}
