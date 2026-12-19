package com.haris.clipai.ui.screens

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.export.MediaSaver
import com.haris.clipai.shorts.ElevenLabs
import com.haris.clipai.shorts.FootageMode
import com.haris.clipai.shorts.RunState
import com.haris.clipai.shorts.ShortProject
import com.haris.clipai.shorts.Stage
import com.haris.clipai.shorts.StageStatus
import com.haris.clipai.shorts.Tone
import com.haris.clipai.shorts.VoiceEngine
import com.haris.clipai.shorts.VoiceType
import com.haris.clipai.shorts.resetFrom
import com.haris.clipai.shorts.withManualScript
import com.haris.clipai.studio.AiWriter
import com.haris.clipai.studio.StudioLang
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
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

private fun isToday(ms: Long): Boolean {
    val a = Calendar.getInstance()
    val b = Calendar.getInstance().apply { timeInMillis = ms }
    return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

private fun nextPkt(hour: Int, minute: Int, plusDays: Int = 0): Long {
    val zone = ZoneId.of("Asia/Karachi")
    var t = ZonedDateTime.now(zone).withHour(hour).withMinute(minute).withSecond(0).withNano(0)
    if (t.toInstant().toEpochMilli() < System.currentTimeMillis() + 15 * 60_000L) t = t.plusDays(1)
    return t.plusDays(plusDays.toLong()).toInstant().toEpochMilli()
}

private fun fmtPkt(ms: Long): String =
    SimpleDateFormat("EEE d MMM, h:mm a", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Karachi") }
        .format(Date(ms)) + " PKT"

@Composable
fun ShortsStudioScreen(vm: AppViewModel, onBack: () -> Unit, onUpload: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val cfg by vm.integrations.collectAsStateWithLifecycle()
    val all by vm.shorts.collectAsStateWithLifecycle()
    val run by vm.shortsEngine.state.collectAsStateWithLifecycle()
    val suggested by vm.suggested.collectAsStateWithLifecycle()
    val style by vm.captionStyle.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.loadShorts() }
    LaunchedEffect(cfg.connected) { vm.loadSuggestedTime() }

    val current = all.firstOrNull { it.id == vm.currentShortId }
    val running = run as? RunState.Running
    val busy = running != null
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    var language by remember { mutableStateOf(StudioLang.ROMAN) }
    var tone by remember { mutableStateOf(Tone.STORYTELLING) }
    var voiceType by remember { mutableStateOf(VoiceType.MALE_DEEP) }
    var durationSec by remember { mutableIntStateOf(30) }
    var category by remember { mutableStateOf("General") }
    var topic by remember { mutableStateOf("") }
    var formNote by remember { mutableStateOf<String?>(null) }
    var showTarget by remember { mutableStateOf(false) }
    var showScript by remember { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(false) }
    var showScenes by remember { mutableStateOf(false) }
    var previewPath by remember { mutableStateOf<String?>(null) }
    var elevenVoices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var info by remember { mutableStateOf<String?>(null) }

    // On Android 8-9 saving to the gallery needs the storage permission. Hold the action until it is granted.
    var pendingSave by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val action = pendingSave
        pendingSave = null
        if (ok && action != null) action()
        else if (!ok) info = "Storage permission is needed to save on Android 8-9."
    }
    fun saveWithPermission(action: () -> Unit) {
        val needs = Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needs) {
            pendingSave = action
            permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else action()
    }

    val audio = remember { arrayOfNulls<MediaPlayer>(1) }
    DisposableEffect(Unit) { onDispose { audio[0]?.release() } }
    fun playAudio(path: String) {
        audio[0]?.release()
        try {
            audio[0] = MediaPlayer().apply {
                setDataSource(path)
                setOnCompletionListener { it.release(); audio[0] = null }
                prepare()
                start()
            }
        } catch (e: Exception) {
            info = "Could not play the voice: ${e.message ?: "error"}"
        }
    }

    val doneToday = all.count { it.finalPath != null && isToday(it.createdAt) }
    val target = vm.dailyTarget
    val suggestedMs = nextPkt(suggested.hour, suggested.minute)

    fun startNew() {
        if (topic.isBlank()) {
            formNote = "Write a topic first."
            return
        }
        formNote = null
        val engine = if (cfg.geminiKey.isNotBlank()) VoiceEngine.GEMINI else VoiceEngine.PHONE
        val p = ShortProject(
            id = UUID.randomUUID().toString().take(8), topic = topic.trim(), category = category.trim(),
            targetSec = durationSec, language = language, tone = tone, voiceType = voiceType,
            engine = engine, footage = FootageMode.AI_IMAGES
        )
        vm.upsertShort(p)
        vm.currentShortId = p.id
        vm.shortsEngine.generateScript(p)
    }

    fun saveManualScript(raw: String, manualTitle: String) {
        val base = if (current != null) current!! else ShortProject(
            id = UUID.randomUUID().toString().take(8), topic = topic.trim().ifBlank { manualTitle.trim().ifBlank { "Manual script" } },
            category = category.trim(), targetSec = durationSec, language = language, tone = tone,
            voiceType = voiceType, engine = if (cfg.geminiKey.isNotBlank()) VoiceEngine.GEMINI else VoiceEngine.PHONE,
            footage = FootageMode.AI_IMAGES
        )
        val updated = base.withManualScript(raw, manualTitle)
        vm.upsertShort(updated)
        vm.currentShortId = updated.id
        formNote = null
        showManual = false
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                Column {
                    Text("SHORTS AI STUDIO", style = MaterialTheme.typography.titleLarge, color = Neon)
                    Text("Your daily Shorts, from idea to approval", color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()) {
                    Text("DAILY SHORTS", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    OutlinedButton(onClick = { showTarget = true }) { Text("Daily target: $target", color = Neon) }
                }
                Text("$doneToday / $target created today", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (doneToday.toFloat() / target.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (doneToday >= target) "Daily target reached" else "${target - doneToday} remaining today",
                    color = TextSecondary, style = MaterialTheme.typography.labelMedium
                )
            }
        }

        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("1 · Idea", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = topic, onValueChange = { topic = it }, label = { Text("Topic / main idea") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = category, onValueChange = { category = it }, singleLine = true,
                    label = { Text("Video category (Gaming, Islamic, Facts…)") }, modifier = Modifier.fillMaxWidth()
                )
                LabelText("Language")
                ChipLine { StudioLang.values().forEach { l -> Pick(l.label, language == l) { language = l } } }
                LabelText("Tone")
                ChipLine { Tone.values().forEach { t -> Pick(t.label, tone == t) { tone = t } } }
                LabelText("Duration (YouTube Shorts allow up to 3 minutes)")
                ChipLine { listOf(15, 30, 45, 60, 90, 120, 180).forEach { d -> Pick("${d}s", durationSec == d) { durationSec = d } } }
                LabelText("Voice")
                ChipLine { VoiceType.values().forEach { v -> Pick(v.label, voiceType == v) { voiceType = v } } }
                formNote?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodyMedium) }
                if (!AiWriter.available(cfg)) {
                    Text(
                        "No AI key: the script would be a simple template. Add a free Groq key (fastest) or a Gemini " +
                            "key in Settings for real AI scripts.",
                        color = Danger, style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(onClick = onSettings) { Text("Open Settings (keys)", color = Neon) }
                }
                Spacer(Modifier.height(6.dp))
                NeonButton("GENERATE SCRIPT", Modifier.fillMaxWidth(), icon = Icons.Filled.AutoAwesome, enabled = !busy) {
                    startNew()
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { showManual = true }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("PASTE MANUAL SCRIPT", color = Neon) }
                Text(
                    "Have your own script? Skip AI and paste it here.",
                    color = TextSecondary, style = MaterialTheme.typography.labelMedium
                )
            }
        }

        if (running != null) {
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("${running.stage.label}: ${running.text}", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    val pr = running.progress
                    if (pr != null) {
                        LinearProgressIndicator(progress = { pr }, color = Neon, trackColor = NeonDim,
                            modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth())
                    }
                    Text("Keep the app open. Finished stages are saved even if you cancel.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { vm.shortsEngine.cancel() }) { Text("Cancel", color = Danger) }
                }
            }
        }

        info?.let { item { Text(it, color = Neon, style = MaterialTheme.typography.bodyMedium) } }

        if (current != null) {
            val p = current
            val active = running?.takeIf { it.projectId == p.id }

            // ------------------------------------------------ 1 script
            item {
                StageCard(1, Stage.SCRIPT, p, active) {
                    if (p.scenes.isEmpty()) {
                        Text("Write a topic above and press GENERATE SCRIPT, or paste your own script.", color = TextSecondary,
                            style = MaterialTheme.typography.bodyMedium)
                        if (p.statusOf(Stage.SCRIPT) == StageStatus.FAILED) {
                            Spacer(Modifier.height(6.dp))
                            NeonButton("Try again", enabled = !busy) { vm.shortsEngine.generateScript(p) }
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(onClick = { showManual = true }, enabled = !busy) {
                            Text("Paste manual script", color = Neon)
                        }
                    } else {
                        Text(p.title, style = MaterialTheme.typography.titleMedium)
                        if (p.hook.isNotBlank()) Text("HOOK: ${p.hook}", style = MaterialTheme.typography.bodyMedium)
                        p.scenes.take(3).forEach {
                            Text("• " + it.text.take(110), color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                        }
                        Text("${p.scenes.size} scenes · ${p.wordCount} words · about ${(p.wordCount / 2.2).toInt()}s of narration",
                            color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    }
                    p.errors[Stage.SCRIPT]?.let { Text(it, color = Danger, style = MaterialTheme.typography.labelMedium) }
                    if (p.scenes.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { showScript = true }, enabled = !busy) { Text("Edit script", color = Neon) }
                            OutlinedButton(onClick = { vm.shortsEngine.generateScript(p) }, enabled = !busy) {
                                Text("Regenerate", color = Neon)
                            }
                            OutlinedButton(onClick = { showManual = true }, enabled = !busy) {
                                Text("Paste manual script", color = Neon)
                            }
                            if (!p.scriptApproved) {
                                NeonButton("Approve script", enabled = !busy) { vm.upsertShort(p.copy(scriptApproved = true)) }
                            } else {
                                Text("Script approved ✓", color = Neon, style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(top = 10.dp))
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------ 2 footage
            item {
                StageCard(2, Stage.FOOTAGE, p, active) {
                    ChipLine {
                        FootageMode.values().forEach { m ->
                            Pick(m.label, p.footage == m) { vm.upsertShort(p.copy(footage = m)) }
                        }
                    }
                    if (p.footage == FootageMode.WEB) {
                        Text("Makes an AI picture for every scene that matches the scene text (free, no key). " +
                            "Free web videos are used only if the picture service is busy. Video credits are added to the description automatically.",
                            color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    }
                    if (p.footage == FootageMode.AI_IMAGES) {
                        Text("Every scene gets its own AI picture made from the scene text and visual, then animated with zoom and pan. Free, no key, and fast: the pictures are made at the same time.",
                            color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    }
                    if (p.footage == FootageMode.STOCK && cfg.pexelsKey.isBlank() && cfg.pixabayKey.isBlank()) {
                        Text("Stock footage needs a free Pexels or Pixabay key in Settings (AI pictures are used meanwhile).",
                            color = Danger, style = MaterialTheme.typography.labelMedium)
                    }
                    if (p.scenes.any { it.media != null }) {
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            p.scenes.take(8).forEach { s ->
                                SceneThumb(s.media, Modifier.size(width = 54.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)))
                            }
                        }
                    }
                    p.errors[Stage.FOOTAGE]?.let { Text(it, color = Danger, style = MaterialTheme.typography.labelMedium) }
                    if (!p.scriptApproved) Text("Approve the script first.", color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showScenes = true }, enabled = p.scenes.isNotEmpty()) {
                            Text("Scenes & media", color = Neon)
                        }
                        NeonButton(
                            if (p.statusOf(Stage.FOOTAGE) == StageStatus.FAILED) "Retry" else "Generate footage",
                            enabled = p.scriptApproved && !busy
                        ) { vm.shortsEngine.runStage(p, Stage.FOOTAGE) }
                    }
                }
            }

            // ------------------------------------------------ 3 voice
            item {
                StageCard(3, Stage.VOICE, p, active) {
                    LabelText("Voice engine")
                    ChipLine { VoiceEngine.values().forEach { e -> Pick(e.label, p.engine == e) { vm.upsertShort(p.copy(engine = e).resetFrom(Stage.VOICE)) } } }
                    LabelText("Voice style")
                    ChipLine { VoiceType.values().forEach { v -> Pick(v.label, p.voiceType == v) { vm.upsertShort(p.copy(voiceType = v).resetFrom(Stage.VOICE)) } } }
                    LabelText("Speed")
                    Slider(
                        value = p.voiceSpeed, valueRange = 0.8f..1.2f,
                        onValueChange = { vm.upsertShort(p.copy(voiceSpeed = it)) },
                        colors = SliderDefaults.colors(thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim)
                    )
                    if (p.engine == VoiceEngine.GEMINI) {
                        if (cfg.geminiKey.isBlank()) {
                            Text("Add your free Gemini key in Settings for natural voices.", color = Danger,
                                style = MaterialTheme.typography.labelMedium)
                        } else {
                            Text("Free Gemini voice: about 10 videos a day, 1 request per video. " +
                                "For the most human voice with no daily limit, add a free ElevenLabs key in Settings.",
                                color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (p.engine == VoiceEngine.ELEVEN) {
                        if (cfg.elevenKey.isBlank()) {
                            Text("Add your ElevenLabs key in Settings.", color = Danger, style = MaterialTheme.typography.labelMedium)
                        } else {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    try {
                                        elevenVoices = withContext(Dispatchers.IO) { ElevenLabs.voices(cfg.elevenKey) }
                                        info = null
                                    } catch (e: Exception) {
                                        info = "Could not load ElevenLabs voices: ${e.message ?: "error"}"
                                    }
                                }
                            }) { Text("Load my ElevenLabs voices", color = Neon) }
                            if (elevenVoices.isNotEmpty()) {
                                ChipLine {
                                    elevenVoices.forEach { (id, name) ->
                                        Pick(name, cfg.elevenVoice == id) { vm.setIntegrations(cfg.copy(elevenVoice = id)) }
                                    }
                                }
                            }
                        }
                    }
                    if (p.scenes.any { it.durMs > 0 }) {
                        Text("Voiceover ready · ${p.scenes.sumOf { it.durMs } / 1000}s (target ${p.targetSec}s)", color = TextSecondary,
                            style = MaterialTheme.typography.labelMedium)
                    }
                    p.errors[Stage.VOICE]?.let { Text(it, color = Danger, style = MaterialTheme.typography.labelMedium) }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val firstVoice = p.scenes.firstOrNull()?.voice
                        OutlinedButton(onClick = { firstVoice?.let { playAudio(it) } }, enabled = firstVoice != null) {
                            Text("Preview voice", color = Neon)
                        }
                        NeonButton(
                            if (p.statusOf(Stage.VOICE) == StageStatus.DONE) "Regenerate voice" else "Generate voice",
                            enabled = p.scriptApproved && !busy
                        ) { vm.shortsEngine.runStage(p, Stage.VOICE) }
                    }
                }
            }

            // ------------------------------------------------ 4 edit
            item {
                StageCard(4, Stage.EDIT, p, active) {
                    Text("Joins your scenes and voice with zoom motion and fade transitions into one 9:16 (1080×1920) video.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                    p.errors[Stage.EDIT]?.let { Text(it, color = Danger, style = MaterialTheme.typography.labelMedium) }
                    Spacer(Modifier.height(6.dp))
                    val ready = p.scenes.isNotEmpty() && p.scenes.all { it.media != null && it.voice != null }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { previewPath = p.editPath ?: p.finalPath }, enabled = (p.editPath ?: p.finalPath) != null) {
                            Text("Preview edit", color = Neon)
                        }
                        NeonButton(
                            if (p.statusOf(Stage.EDIT) == StageStatus.DONE) "Edit again" else "Assemble video",
                            enabled = ready && !busy
                        ) { vm.shortsEngine.runStage(p, Stage.EDIT) }
                    }
                    if (!ready) Text("Needs footage and voiceover first.", color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium)
                }
            }

            // ------------------------------------------------ 5 subtitles
            item {
                StageCard(5, Stage.SUBTITLES, p, active) {
                    LabelText("Caption style")
                    ChipLine {
                        Pick("Neon pop", false) { vm.updateStyle(style.copy(textColor = 0xFFFFFFFF.toInt(), highlightColor = 0xFF39FF14.toInt(), sizePct = 0.065f)) }
                        Pick("Yellow", false) { vm.updateStyle(style.copy(textColor = 0xFFFFFFFF.toInt(), highlightColor = 0xFFFFEB3B.toInt(), sizePct = 0.065f)) }
                        Pick("Clean", false) { vm.updateStyle(style.copy(textColor = 0xFFFFFFFF.toInt(), highlightColor = 0xFF00E5FF.toInt(), sizePct = 0.05f)) }
                    }
                    LabelText("Size")
                    Slider(
                        value = style.sizePct, valueRange = 0.03f..0.10f, onValueChange = { vm.updateStyle(style.copy(sizePct = it)) },
                        colors = SliderDefaults.colors(thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim)
                    )
                    LabelText("Position")
                    Slider(
                        value = style.positionY, valueRange = -0.9f..0.9f, onValueChange = { vm.updateStyle(style.copy(positionY = it)) },
                        colors = SliderDefaults.colors(thumbColor = Neon, activeTrackColor = Neon, inactiveTrackColor = NeonDim)
                    )
                    p.errors[Stage.SUBTITLES]?.let { Text(it, color = Danger, style = MaterialTheme.typography.labelMedium) }
                    Spacer(Modifier.height(6.dp))
                    NeonButton(
                        if (p.statusOf(Stage.SUBTITLES) == StageStatus.DONE) "Redo subtitles" else "Add subtitles",
                        Modifier.fillMaxWidth(), enabled = (p.editPath != null || p.statusOf(Stage.EDIT) == StageStatus.DONE) && !busy
                    ) { vm.shortsEngine.runStage(p, Stage.SUBTITLES) }
                }
            }

            item {
                val from = Stage.values().firstOrNull { it != Stage.SCRIPT && p.statusOf(it) != StageStatus.DONE }
                NeonButton(
                    if (from == null) "ALL STAGES DONE" else "RUN ALL REMAINING STAGES",
                    Modifier.fillMaxWidth(), icon = Icons.Filled.AutoAwesome,
                    enabled = p.scriptApproved && from != null && !busy
                ) { if (from != null) vm.shortsEngine.runFrom(p, from) }
            }

            // ------------------------------------------------ schedule
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    Text("UPLOAD SCHEDULE (Pakistan time)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Suggested: ${fmtPkt(suggestedMs)}",
                        color = Color(0xFFFFC107), style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        if (suggested.fromChannel) "Based on when your own recent videos got the most views. Not a guarantee."
                        else "A general evening time. Connect YouTube on the Upload screen to base it on your channel. Not a guarantee.",
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    p.scheduledAt?.let {
                        Text("Scheduled: ${fmtPkt(it)}", color = Neon, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.upsertShort(p.copy(scheduledAt = suggestedMs)) }) {
                            Text("Use suggested", color = Neon)
                        }
                        OutlinedButton(onClick = {
                            val now = Calendar.getInstance()
                            DatePickerDialog(context, { _, y, m, d ->
                                TimePickerDialog(context, { _, h, min ->
                                    val c = Calendar.getInstance()
                                    c.set(y, m, d, h, min, 0)
                                    if (c.timeInMillis > System.currentTimeMillis() + 10 * 60_000L) {
                                        vm.upsertShort(p.copy(scheduledAt = c.timeInMillis))
                                    } else info = "Pick a time at least 10 minutes from now."
                                }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
                            }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
                        }) { Text("Custom date & time", color = Neon) }
                        if (p.scheduledAt != null) {
                            TextButton(onClick = { vm.upsertShort(p.copy(scheduledAt = null)) }) { Text("Clear", color = Danger) }
                        }
                    }
                    OutlinedButton(onClick = {
                        val ready = all.filter { it.finalPath != null && it.scheduledAt == null }
                        ready.forEachIndexed { i, s -> vm.upsertShort(s.copy(scheduledAt = nextPkt(suggested.hour, suggested.minute, i))) }
                        info = if (ready.isEmpty()) "No finished shorts waiting for a time." else "${ready.size} short(s) scheduled, one per day."
                    }) { Text("Schedule all finished shorts, one per day", color = Neon) }
                }
            }

            // ------------------------------------------------ preview + approval
            item {
                AppCard(Modifier.fillMaxWidth()) {
                    val fin = p.finalPath
                    if (fin == null) {
                        Text("FINAL PREVIEW", style = MaterialTheme.typography.titleMedium)
                        Text("Finish all five stages to see your Short here.", color = TextSecondary,
                            style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Text("PREVIEW READY", style = MaterialTheme.typography.titleMedium, color = Neon)
                        Text("${p.finalSec}s · 1080×1920 · ${p.language.label} · ${p.voiceType.label}",
                            color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                        Text("Title: ${p.title}", style = MaterialTheme.typography.bodyMedium)
                        Text(if (p.approved) "Approved ✓ (nothing is published until you confirm on the Upload screen)"
                            else "Not approved yet. Nothing is published automatically.",
                            color = if (p.approved) Neon else TextSecondary, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(8.dp))
                        NeonButton("PLAY PREVIEW", Modifier.fillMaxWidth()) { previewPath = fin }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { showScenes = true }) { Text("EDIT VIDEO", color = Neon) }
                            OutlinedButton(onClick = { vm.shortsEngine.runFrom(p, Stage.FOOTAGE) }, enabled = !busy && p.scriptApproved) {
                                Text("REGENERATE", color = Neon)
                            }
                            OutlinedButton(onClick = {
                                saveWithPermission {
                                    scope.launch {
                                        info = try {
                                            withContext(Dispatchers.IO) { MediaSaver.saveToGallery(context, File(fin), "short_${p.id}.mp4") }
                                            "Saved to Movies/HarisClipAI."
                                        } catch (e: Exception) {
                                            "Could not save: ${e.message ?: "error"}"
                                        }
                                    }
                                }
                            }) { Text("DOWNLOAD MP4", color = Neon) }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NeonButton("APPROVE & SAVE") {
                                vm.upsertShort(p.copy(approved = true))
                                saveWithPermission {
                                    scope.launch {
                                        info = try {
                                            withContext(Dispatchers.IO) { MediaSaver.saveToGallery(context, File(fin), "short_${p.id}.mp4") }
                                            "Approved and saved to Movies/HarisClipAI."
                                        } catch (e: Exception) {
                                            "Approved. Saving to the gallery failed: ${e.message ?: "error"}"
                                        }
                                    }
                                }
                            }
                            NeonButton("APPROVE & SCHEDULE") {
                                vm.upsertShort(p.copy(approved = true))
                                vm.uploadDraft = UploadDraft(
                                    uri = Uri.fromFile(File(fin)), name = "short-${p.id}.mp4", vertical = true,
                                    durationSec = p.finalSec, transcript = p.narration,
                                    presetTitle = p.title, presetDescription = p.fullDescription(), presetTags = p.tags,
                                    presetScheduleAt = p.scheduledAt ?: suggestedMs
                                )
                                onUpload()
                            }
                        }
                    }
                }
            }
        }

        if (all.isNotEmpty()) {
            item { Text("MY PROJECTS (${all.size})", style = MaterialTheme.typography.titleMedium) }
            items(all, key = { it.id }) { s ->
                AppCard(Modifier.fillMaxWidth(), onClick = { vm.currentShortId = s.id }) {
                    Text(s.title.ifBlank { s.topic }, style = MaterialTheme.typography.titleMedium)
                    Text(
                        Stage.values().joinToString("  ") { st ->
                            when (s.statusOf(st)) {
                                StageStatus.DONE -> "✓"
                                StageStatus.FAILED -> "✗"
                                StageStatus.PROCESSING -> "…"
                                StageStatus.PENDING -> "·"
                            }
                        } + "   " + (if (s.approved) "approved" else if (s.finalPath != null) "ready" else "in progress"),
                        color = TextSecondary, style = MaterialTheme.typography.labelMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.currentShortId = s.id }) { Text("Open", color = Neon) }
                        OutlinedButton(onClick = {
                            if (vm.currentShortId == s.id) vm.currentShortId = null
                            vm.deleteShort(s)
                        }, enabled = !busy) { Text("Delete", color = Danger) }
                    }
                }
            }
        }
    }

    if (showTarget) {
        var custom by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTarget = false },
            title = { Text("Daily target") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipLine { listOf(1, 2, 3, 4, 5, 10).forEach { n -> Pick("$n", target == n) { vm.saveDailyTarget(n); showTarget = false } } }
                    OutlinedTextField(value = custom, onValueChange = { custom = it.filter { c -> c.isDigit() }.take(3) },
                        label = { Text("Custom number") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    custom.toIntOrNull()?.let { if (it in 1..100) vm.saveDailyTarget(it) }
                    showTarget = false
                }) { Text("Set", color = Neon) }
            }
        )
    }

    val cp = current
    if (showScript && cp != null) {
        ScriptEditDialog(cp, onSave = { vm.upsertShort(it); showScript = false }, onClose = { showScript = false })
    }
    if (showManual) {
        val existing = cp
        ManualScriptDialog(
            initialText = existing?.scenes?.joinToString("\n") { it.text }.orEmpty(),
            initialTitle = existing?.title.orEmpty(),
            onSave = { raw, manualTitle -> saveManualScript(raw, manualTitle) },
            onClose = { showManual = false }
        )
    }
    if (showScenes && cp != null) {
        ScenesDialog(cp, onChange = { vm.upsertShort(it) }, onClose = { showScenes = false })
    }
    previewPath?.let { PlayerDialog("Preview", it) { previewPath = null } }
}

@Composable
private fun StageCard(n: Int, stage: Stage, p: ShortProject, active: RunState.Running?, content: @Composable ColumnScope.() -> Unit) {
    val status = p.statusOf(stage)
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(CircleShape).background(Neon), contentAlignment = Alignment.Center) {
                Text("$n", color = Ink, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.width(10.dp))
            Text(stage.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            val (txt, col) = when (status) {
                StageStatus.DONE -> "✓ Ready" to Neon
                StageStatus.PROCESSING -> "Processing…" to Color(0xFFFFC107)
                StageStatus.FAILED -> "Failed" to Danger
                StageStatus.PENDING -> "Pending" to TextSecondary
            }
            Text(
                txt, color = col, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(col.copy(alpha = 0.15f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        if (active != null && active.stage == stage) {
            val pr = active.progress
            if (pr != null) {
                LinearProgressIndicator(progress = { pr }, color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(color = Neon, trackColor = NeonDim, modifier = Modifier.fillMaxWidth())
            }
            Text(active.text, color = TextSecondary, style = MaterialTheme.typography.labelMedium)
        }
        content()
    }
}

@Composable
private fun LabelText(text: String) {
    Text(text, color = TextSecondary, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun ChipLine(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun Pick(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Neon, selectedLabelColor = Ink)
    )
}
