package com.haris.clipai.ui.screens

import android.content.Context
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.haris.clipai.ui.components.NeonButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.data.AspectRatio
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.TextSecondary
import com.haris.clipai.util.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }

    val copiesSize by produceState(0L, projects) {
        value = withContext(Dispatchers.IO) {
            File(context.filesDir, "imports").listFiles()?.sumOf { it.length() } ?: 0L
        }
    }
    val version = remember { appVersion(context) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Text("Settings", style = MaterialTheme.typography.headlineMedium) }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Defaults for new clips", style = MaterialTheme.typography.titleMedium)
                Text("Saved now and used by the clipping and export modules as they are added.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Text("Aspect ratio", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                ChipRow {
                    AspectRatio.values().forEach { r ->
                        NeonChip(r.label, settings.ratio == r) { vm.setRatio(r) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Maximum clip length", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                ChipRow {
                    listOf(30, 60, 90, 120, 180).forEach { s ->
                        NeonChip(if (s < 60) "${s}s" else "${s / 60}m${if (s % 60 != 0) " ${s % 60}s" else ""}",
                            settings.maxClipSeconds == s) { vm.setMaxClipSeconds(s) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Subtitle language", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                ChipRow {
                    SubtitleLanguage.values().forEach { l ->
                        NeonChip(l.label, settings.language == l) { vm.setLanguage(l) }
                    }
                }
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Storage", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text("Projects: ${projects.size}", style = MaterialTheme.typography.bodyMedium)
                Text("Copies stored by the app: ${formatSize(copiesSize)}",
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { confirmClear = true },
                    enabled = projects.isNotEmpty()
                ) { Text("Delete all projects", color = if (projects.isNotEmpty()) Danger else TextSecondary) }
            }
        }

        item {
            val cfg by vm.integrations.collectAsStateWithLifecycle()
            var yt by remember(cfg) { mutableStateOf(cfg.ytApiKey) }
            var region by remember(cfg) { mutableStateOf(cfg.region) }
            var tid by remember(cfg) { mutableStateOf(cfg.twitchId) }
            var tsec by remember(cfg) { mutableStateOf(cfg.twitchSecret) }
            var oid by remember(cfg) { mutableStateOf(cfg.oauthId) }
            var osec by remember(cfg) { mutableStateOf(cfg.oauthSecret) }
            var gem by remember(cfg) { mutableStateOf(cfg.geminiKey) }
            var gmodel by remember(cfg) { mutableStateOf(cfg.geminiModel) }
            var pex by remember(cfg) { mutableStateOf(cfg.pexelsKey) }
            var pix by remember(cfg) { mutableStateOf(cfg.pixabayKey) }
            var eleven by remember(cfg) { mutableStateOf(cfg.elevenKey) }
            var groq by remember(cfg) { mutableStateOf(cfg.groqKey) }
            var groqM by remember(cfg) { mutableStateOf(cfg.groqModel) }
            var oai by remember(cfg) { mutableStateOf(cfg.openaiKey) }
            var oaiM by remember(cfg) { mutableStateOf(cfg.openaiModel) }
            var poll by remember(cfg) { mutableStateOf(cfg.pollinationsKey) }
            AppCard(Modifier.fillMaxWidth()) {
                Text("Integrations (optional, free)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Paste your own free keys. They stay on this phone. They are sent only to the services you use: " +
                        "YouTube/Google, Twitch, Gemini, Pexels, Pixabay, ElevenLabs, Groq, OpenAI and Pollinations.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                KeyField("Pollinations API key (optional, makes AI scene pictures faster)", poll) { poll = it }
                KeyField("YouTube Data API key (trending)", yt) { yt = it }
                KeyField("Trending region code (US, PK, IN…)", region) { region = it }
                KeyField("Twitch Client ID (trending)", tid) { tid = it }
                KeyField("Twitch Client Secret", tsec) { tsec = it }
                KeyField("Google OAuth Client ID (upload)", oid) { oid = it }
                KeyField("Google OAuth Client Secret", osec) { osec = it }
                KeyField("Gemini API key (AI Studio scripts)", gem) { gem = it }
                KeyField("Gemini model name", gmodel) { gmodel = it }
                KeyField("Pexels API key (stock footage)", pex) { pex = it }
                KeyField("Pixabay API key (stock footage, alternative)", pix) { pix = it }
                KeyField("ElevenLabs API key (optional, human voices)", eleven) { eleven = it }
                KeyField("Groq API key (FREE, fast script writer)", groq) { groq = it }
                KeyField("Groq model name", groqM) { groqM = it }
                KeyField("OpenAI / ChatGPT API key (paid, optional)", oai) { oai = it }
                KeyField("OpenAI model name", oaiM) { oaiM = it }
                Spacer(Modifier.height(8.dp))
                NeonButton("Save keys", Modifier.fillMaxWidth()) {
                    vm.setIntegrations(
                        cfg.copy(
                            ytApiKey = yt.trim(),
                            region = region.trim().uppercase().ifBlank { "US" },
                            twitchId = tid.trim(),
                            twitchSecret = tsec.trim(),
                            oauthId = oid.trim(),
                            oauthSecret = osec.trim(),
                            geminiKey = gem.trim(),
                            geminiModel = gmodel.trim().ifBlank { "gemini-2.0-flash" },
                            pexelsKey = pex.trim(),
                            pixabayKey = pix.trim(),
                            elevenKey = eleven.trim(),
                            groqKey = groq.trim(),
                            groqModel = groqM.trim().ifBlank { "llama-3.3-70b-versatile" },
                            openaiKey = oai.trim(),
                            openaiModel = oaiM.trim().ifBlank { "gpt-4o-mini" },
                            pollinationsKey = poll.trim()
                        )
                    )
                }
                if (cfg.connected) {
                    Spacer(Modifier.height(6.dp))
                    Text("YouTube account: signed in ✓", color = Neon, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { vm.setIntegrations(cfg.copy(refreshToken = "")) }) {
                        Text("Sign out of YouTube", color = Danger)
                    }
                }
            }
        }

        item {
            var modelsRefresh by remember { mutableIntStateOf(0) }
            val modelsSize by produceState(0L, projects, modelsRefresh) {
                value = withContext(Dispatchers.IO) { vm.models.totalBytes() }
            }
            AppCard(Modifier.fillMaxWidth()) {
                Text("Subtitle models", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text("Downloaded: ${formatSize(modelsSize)}", style = MaterialTheme.typography.bodyMedium)
                Text("Models are downloaded once from Hugging Face (free, no account) and stay on your phone.",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { vm.models.deleteAll(); modelsRefresh++ },
                    enabled = modelsSize > 0
                ) { Text("Delete downloaded models", color = if (modelsSize > 0) Danger else TextSecondary) }
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("About", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text("HARIS CLIP AI $version", style = MaterialTheme.typography.bodyMedium)
                Text("No account, no ads, no watermark, no subscription. " +
                    "Built with Jetpack Compose and AndroidX Media3 (Apache 2.0).",
                    color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete all projects?") },
            text = { Text("Projects are removed from the app and copies stored by the app are deleted. Your original video files are not touched.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteAllProjects(); confirmClear = false }) {
                    Text("Delete all", color = Danger)
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun KeyField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true,
        label = { Text(label) }, modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun NeonChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Neon,
            selectedLabelColor = Ink
        )
    )
}

private fun appVersion(context: Context): String = try {
    "v" + (context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "")
} catch (e: Exception) {
    ""
}
