package com.haris.clipai.ui.screens

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.NeonDim
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.upload.MetaGenerator
import com.haris.clipai.upload.UploadDraft
import com.haris.clipai.upload.UploadMeta
import com.haris.clipai.upload.UploadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.Instant
import java.util.Calendar
import java.util.Date

@Composable
fun PublishScreen(vm: AppViewModel, onBack: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val cfg by vm.integrations.collectAsStateWithLifecycle()
    val state by vm.upload.state.collectAsStateWithLifecycle()

    var draft by remember { mutableStateOf(vm.uploadDraft) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf("private") }
    var scheduleAt by remember { mutableStateOf<Long?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun suggest(d: UploadDraft) {
        val m = MetaGenerator.generate(d.transcript, d.name, d.durationSec, d.vertical)
        title = m.title
        description = m.description
        tags = m.tags.joinToString(", ")
    }

    LaunchedEffect(draft?.uri) {
        draft?.let { d ->
            val sched = d.presetScheduleAt
            if (sched != null && sched > System.currentTimeMillis() + 10 * 60_000L) scheduleAt = sched
            val pt = d.presetTitle
            if (pt != null) {
                title = pt
                description = d.presetDescription ?: ""
                tags = d.presetTags?.joinToString(", ") ?: ""
            } else {
                suggest(d)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Keep read access after the picker closes, so upload stays possible later.
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // Some providers give only a temporary grant; the upload works while the app stays open.
            }
            scope.launch {
                val d = withContext(Dispatchers.IO) { probe(context, uri) }
                if (d != null) {
                    draft = d
                    vm.uploadDraft = d
                    note = null
                } else {
                    note = "Could not read that video."
                }
            }
        }
    }

    fun pickTime() {
        val now = Calendar.getInstance()
        DatePickerDialog(context, { _, y, m, d ->
            TimePickerDialog(context, { _, h, min ->
                val c = Calendar.getInstance()
                c.set(y, m, d, h, min, 0)
                if (c.timeInMillis > System.currentTimeMillis() + 10 * 60_000L) {
                    scheduleAt = c.timeInMillis
                    note = null
                } else {
                    note = "Pick a time at least 10 minutes from now."
                }
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    fun approve() {
        val d = draft ?: return
        if (title.isBlank()) {
            note = "Write a title first."
            return
        }
        val iso = scheduleAt?.let { Instant.ofEpochMilli(it).toString() }
        val meta = UploadMeta(
            title = title.trim(),
            description = description,
            tags = tags.split(',').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() },
            privacy = if (iso != null) "private" else privacy,
            publishAtIso = iso
        )
        note = null
        vm.upload.dismiss()
        vm.upload.start(d, meta)
    }

    fun shareOther() {
        val d = draft ?: return
        // A file:// link makes Android 7+ throw. Share a content:// link through FileProvider instead.
        val uri = try {
            if (d.uri.scheme == "file") {
                val path = d.uri.path ?: throw IllegalArgumentException("missing path")
                FileProvider.getUriForFile(context, context.packageName + ".fileprovider", File(path))
            } else d.uri
        } catch (e: Exception) {
            note = "Could not prepare this clip for sharing (${e.message ?: "file missing"})."
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, description.ifBlank { title })
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(Intent.createChooser(send, "Share clip"))
        } catch (e: ActivityNotFoundException) {
            note = "No app can handle sharing right now."
        }
    }

    val busy = state is UploadState.Login || state is UploadState.Working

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
                Text("Upload & post", style = MaterialTheme.typography.titleLarge)
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("1. Choose the clip", style = MaterialTheme.typography.titleMedium)
                val d = draft
                Text(
                    if (d == null) "Pick an exported clip (saved under Movies/HarisClipAI)."
                    else "${d.name} · ${d.durationSec}s · " + (if (d.vertical) "vertical" else "landscape"),
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { picker.launch(arrayOf("video/*")) }) {
                    Text(if (d == null) "Choose clip" else "Change clip", color = Neon)
                }
            }
        }

        if (draft != null) {
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("2. Check the text", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Suggested from your clip's subtitles by simple rules (no AI model). Edit anything.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") },
                        modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = description, onValueChange = { description = it },
                        label = { Text("Description") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = tags, onValueChange = { tags = it },
                        label = { Text("Tags (comma separated)") }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { draft?.let { suggest(it) } }) { Text("Suggest again", color = Neon) }
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString("$title\n\n$description\n\n$tags"))
                        }) { Text("Copy all", color = Neon) }
                    }
                }
            }

            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("3. When", style = MaterialTheme.typography.titleMedium)
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("private" to "Private", "unlisted" to "Unlisted", "public" to "Public").forEach { (k, label) ->
                            FilterChip(
                                selected = scheduleAt == null && privacy == k,
                                onClick = { privacy = k; scheduleAt = null },
                                label = { Text(label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Neon, selectedLabelColor = Ink
                                )
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { pickTime() }) { Text("Schedule for…", color = Neon) }
                        if (scheduleAt != null) TextButton(onClick = { scheduleAt = null }) { Text("Clear", color = Danger) }
                    }
                    scheduleAt?.let {
                        Text(
                            "YouTube will publish it on " +
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) +
                                ". The phone does not need to stay on after the upload finishes.",
                            color = Neon, style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("4. Approve", style = MaterialTheme.typography.titleMedium)
                    note?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodyMedium) }

                    when (val s = state) {
                        is UploadState.Login -> {
                            Text("Sign in to YouTube", style = MaterialTheme.typography.titleMedium)
                            Text("1. Open ${s.url}\n2. Enter this code:", style = MaterialTheme.typography.bodyMedium)
                            Text(s.userCode, style = MaterialTheme.typography.headlineMedium, color = Neon)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { openUrl(context, s.url) }) { Text("Open page", color = Neon) }
                                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(s.userCode)) }) {
                                    Text("Copy code", color = Neon)
                                }
                            }
                            Text("Waiting for you to finish signing in…", color = TextSecondary,
                                style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { vm.upload.cancel() }) { Text("Cancel", color = Danger) }
                        }
                        is UploadState.Working -> {
                            Text(s.stage, style = MaterialTheme.typography.titleMedium)
                            val p = s.progress
                            if (p != null) {
                                LinearProgressIndicator(progress = { p }, color = Neon, trackColor = NeonDim,
                                    modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth())
                            }
                            Text("Keep the app open until the upload finishes.", color = TextSecondary,
                                style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { vm.upload.cancel() }) { Text("Cancel", color = Danger) }
                        }
                        is UploadState.Done -> {
                            Text(
                                if (s.scheduled) "Uploaded. YouTube will publish it at your chosen time."
                                else "Uploaded to YouTube.",
                                color = Neon, style = MaterialTheme.typography.titleMedium
                            )
                            Text("https://youtu.be/${s.videoId}", style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { openUrl(context, "https://youtu.be/${s.videoId}") }) {
                                    Text("Open", color = Neon)
                                }
                                OutlinedButton(onClick = { clipboard.setText(AnnotatedString("https://youtu.be/${s.videoId}")) }) {
                                    Text("Copy link", color = Neon)
                                }
                            }
                            Text(
                                "If it shows as private and cannot be made public: new Google projects are locked to " +
                                    "private until Google audits them. Change it to public inside the YouTube app.",
                                color = TextSecondary, style = MaterialTheme.typography.labelMedium
                            )
                        }
                        is UploadState.Failed -> Text(s.message, color = Danger, style = MaterialTheme.typography.bodyMedium)
                        UploadState.Idle -> {}
                    }

                    if (!busy) {
                        Spacer(Modifier.height(8.dp))
                        if (cfg.uploadReady) {
                            NeonButton("Approve & upload to YouTube", Modifier.fillMaxWidth(), onClick = { approve() })
                        } else {
                            Text(
                                "One-time setup needed to upload straight to YouTube:\n" +
                                    "1. On console.cloud.google.com create a project and enable \"YouTube Data API v3\".\n" +
                                    "2. OAuth consent screen: External; add your own Google account as a Test user.\n" +
                                    "3. Credentials → Create OAuth client ID → type \"TVs and Limited Input devices\".\n" +
                                    "4. Paste its Client ID and Secret in Settings → Integrations.\n" +
                                    "While the project is in Testing, Google asks you to sign in again every 7 days.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(8.dp))
                            NeonButton("Open Settings", Modifier.fillMaxWidth(), onClick = onSettings)
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { shareOther() }) { Text("Share to TikTok / Instagram / other apps", color = Neon) }
                    }
                }
            }
        }
    }
}

private fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
    }
}

private fun probe(context: Context, uri: Uri): UploadDraft? {
    var name = "clip.mp4"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
    }
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) {
            val t = w; w = h; h = t
        }
        UploadDraft(uri, name, h > w, dur / 1000, "")
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}
