package com.haris.clipai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.data.VideoProject
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.EmptyState
import com.haris.clipai.ui.components.ProjectRow
import com.haris.clipai.ui.theme.Danger

@Composable
fun HistoryScreen(vm: AppViewModel, onImport: () -> Unit, onOpenProject: (String) -> Unit) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    var toDelete by remember { mutableStateOf<VideoProject?>(null) }

    Column(Modifier.fillMaxSize()) {
        if (projects.isEmpty()) {
            EmptyState(
                Icons.Filled.History, "No project history",
                "Videos you import appear here.", "Import video", onImport
            )
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { Text("Project history", style = MaterialTheme.typography.headlineMedium) }
                items(projects, key = { it.id }) { p ->
                    ProjectRow(p, onClick = { onOpenProject(p.id) }) {
                        IconButton(onClick = { toDelete = p }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = Danger)
                        }
                    }
                }
            }
        }
    }

    toDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete project?") },
            text = { Text("\"${p.name}\" is removed from the app. Your original file is not deleted.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteProject(p.id); toDelete = null }) {
                    Text("Delete", color = Danger)
                }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } }
        )
    }
}
