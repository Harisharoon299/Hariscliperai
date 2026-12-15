package com.haris.clipai.shorts

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.haris.clipai.captions.CaptionDoc
import com.haris.clipai.captions.CaptionOverlay
import com.haris.clipai.captions.CaptionRenderer
import com.haris.clipai.captions.CaptionStyle
import com.haris.clipai.captions.CaptionWord
import com.haris.clipai.data.Integrations
import com.haris.clipai.data.VideoProject
import com.haris.clipai.overlay.ItemOverlay
import com.haris.clipai.overlay.OverlayItem
import com.haris.clipai.overlay.OverlayKind
import com.haris.clipai.overlay.OverlayRenderer
import com.haris.clipai.studio.GeminiClient
import com.haris.clipai.studio.PexelsClient
import com.haris.clipai.studio.PixabayClient
import com.haris.clipai.studio.StudioLang
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

sealed interface RunState {
    object Idle : RunState
    data class Running(val projectId: String, val stage: Stage, val text: String, val progress: Float?) : RunState
}

/** Dips each scene in from black and out again: a simple fade transition between scenes. */
class FadeOverlay(
    private val black: Bitmap,
    private val blank: Bitmap,
    private val durMs: Long,
    private val inMs: Long = 250L,
    private val outMs: Long = 150L
) : BitmapOverlay() {
    private fun alpha(tUs: Long): Float {
        val t = tUs / 1000f
        val a = when {
            t < inMs -> 1f - t / inMs
            t > durMs - outMs -> (t - (durMs - outMs)) / outMs
            else -> 0f
        }
        return a.coerceIn(0f, 1f)
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap =
        if (alpha(presentationTimeUs) < 0.02f) blank else black

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
        OverlaySettings.Builder().setAlphaScale(alpha(presentationTimeUs)).build()
}

/**
 * Runs the five production stages one by one. Every stage saves its result, so a failed stage
 * can be retried without losing what is already finished.
 */
class ShortsEngine(
    private val app: Application,
    private val scope: CoroutineScope,
    private val integrations: () -> Integrations,
    private val library: () -> List<VideoProject>,
    private val style: () -> CaptionStyle,
    private val store: ShortsStore,
    private val onUpdate: (ShortProject) -> Unit
) {
    private val _state = MutableStateFlow<RunState>(RunState.Idle)
    val state: StateFlow<RunState> = _state.asStateFlow()
    private var job: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun report(p: ShortProject, stage: Stage, text: String, progress: Float?) {
        _state.value = RunState.Running(p.id, stage, text, progress)
    }

    fun generateScript(p: ShortProject) = launchStages(p, listOf(Stage.SCRIPT))

    fun runFrom(p: ShortProject, from: Stage) =
        launchStages(p, Stage.values().filter { it.ordinal >= from.ordinal && it != Stage.SCRIPT })

    fun runStage(p: ShortProject, stage: Stage) = launchStages(p, listOf(stage))

    fun cancel() {
        job?.cancel()
    }

    private fun launchStages(start: ShortProject, stages: List<Stage>) {
        if (_state.value is RunState.Running) return
        job = scope.launch {
            var p = start
            try {
                for (st in stages) {
                    p = p.copy(status = p.status + (st to StageStatus.PROCESSING), errors = p.errors - st)
                    onUpdate(p)
                    try {
                        p = when (st) {
                            Stage.SCRIPT -> doScript(p)
                            Stage.FOOTAGE -> doFootage(p)
                            Stage.VOICE -> doVoice(p)
                            Stage.EDIT -> doEdit(p)
                            Stage.SUBTITLES -> doSubs(p)
                        }
                        p = markDone(p, st)
                        onUpdate(p)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        p = p.copy(
                            status = p.status + (st to StageStatus.FAILED),
                            errors = p.errors + (st to (e.message ?: e.javaClass.simpleName))
                        )
                        onUpdate(p)
                        break
                    }
                }
            } catch (e: CancellationException) {
                val reset = p.status.mapValues { if (it.value == StageStatus.PROCESSING) StageStatus.PENDING else it.value }
                onUpdate(p.copy(status = reset))
                throw e
            } finally {
                _state.value = RunState.Idle
            }
        }
    }

    private fun markDone(p: ShortProject, st: Stage): ShortProject {
        val status = p.status.toMutableMap()
        status[st] = StageStatus.DONE
        for (later in Stage.values()) if (later.ordinal > st.ordinal) status[later] = StageStatus.PENDING
        return p.copy(
            status = status,
            editPath = if (st.ordinal < Stage.EDIT.ordinal) null else p.editPath,
            finalPath = if (st.ordinal < Stage.SUBTITLES.ordinal) null else p.finalPath,
            finalSec = if (st.ordinal < Stage.SUBTITLES.ordinal) 0L else p.finalSec,
            approved = if (st == Stage.SUBTITLES) false else p.approved && st.ordinal > Stage.SUBTITLES.ordinal
        )
    }

    // ------------------------------------------------------------------ 1. script

    private suspend fun doScript(p: ShortProject): ShortProject {
        val cfg = integrations()
        report(p, Stage.SCRIPT, "Writing the script", null)
        val sceneCount = (p.targetSec / 9).coerceIn(3, 20)
        val words = (p.targetSec * 2.2).toInt()
        var note: String? = null
        if (cfg.geminiKey.isNotBlank()) {
            try {
                val prompt = "You are a professional YouTube Shorts scriptwriter. Language: ${p.language.promptName}. " +
                    "Category: ${p.category.ifBlank { "general" }}. Tone: ${p.tone.hint}. Topic: ${p.topic}. " +
                    "The finished narration must last about ${p.targetSec} seconds: about $words words in total, " +
                    "split into exactly $sceneCount scenes. Structure: 1) a powerful viral hook in the very first sentence, " +
                    "2) the main story with interesting true facts, 3) emotional moments where they fit, " +
                    "4) a short call to action at the end. Only state facts you are sure are true; never invent quotes, " +
                    "statistics or religious rulings. Reply ONLY JSON: {\"title\": \"max 70 chars\", " +
                    "\"hook\": \"max 6 words for on-screen text\", \"description\": \"2 short lines then hashtags\", " +
                    "\"tags\": [\"10 to 15 lowercase tags\"], \"scenes\": [{\"text\": \"the spoken words of this scene\", " +
                    "\"visual\": \"3 to 6 English words describing one concrete picture\"}]}"
                val j = withContext(Dispatchers.IO) { GeminiClient.generateJson(cfg.geminiKey, cfg.geminiModel, prompt) }
                val sc = j.getJSONArray("scenes")
                val scenes = (0 until sc.length()).map {
                    val s = sc.getJSONObject(it)
                    ShortScene(s.getString("text").trim(), s.optString("visual").ifBlank { p.topic })
                }.filter { it.text.isNotEmpty() }
                if (scenes.size >= 3) {
                    val tagArr = j.optJSONArray("tags")
                    val tags = if (tagArr == null) emptyList() else (0 until tagArr.length()).map {
                        tagArr.getString(it).trim().removePrefix("#")
                    }
                    return p.copy(
                        title = j.optString("title").ifBlank { p.topic }.take(95),
                        hook = j.optString("hook").ifBlank { p.topic.take(30) },
                        description = j.optString("description"),
                        tags = tags,
                        scenes = scenes,
                        scriptApproved = false,
                        errors = p.errors - Stage.SCRIPT
                    )
                }
                note = "The AI answer had too few scenes; a simple template was used."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note = "AI script failed (${e.message ?: "error"}); a simple template was used."
            }
        } else {
            note = "No Gemini key: a simple template was used. Add a free key in Settings for real AI scripts."
        }
        val t = templateProject(p)
        return t.copy(errors = if (note != null) t.errors + (Stage.SCRIPT to note) else t.errors)
    }

    private fun templateProject(p: ShortProject): ShortProject {
        val topic = p.topic
        val lines = when (p.language) {
            StudioLang.ENGLISH -> listOf(
                "Did you know this about $topic?", "Most people never notice this, but it changes everything.",
                "Here is the part that surprises almost everyone.", "Think about it for a moment.",
                "Which part touched you the most? Tell me in the comments.", "Follow for more every single day."
            )
            StudioLang.ROMAN -> listOf(
                "Kya aap ko $topic ke bare me ye pata hai?", "Zyada tar log ye cheez notice hi nahi karte.",
                "Ye wo hissa hai jo sab ko hairan kar deta hai.", "Zara is par ghaur karo.",
                "Aap ko kaunsa hissa pasand aaya? Comment me batao.", "Roz aise aur videos ke liye follow karo."
            )
            StudioLang.URDU -> listOf(
                "کیا آپ کو $topic کے بارے میں یہ معلوم ہے؟", "زیادہ تر لوگ یہ بات نوٹس ہی نہیں کرتے۔",
                "یہ وہ حصہ ہے جو سب کو حیران کر دیتا ہے۔", "ذرا اس پر غور کریں۔",
                "آپ کو کون سا حصہ پسند آیا؟ کمنٹ میں بتائیں۔", "روزانہ ایسی ویڈیوز کے لیے فالو کریں۔"
            )
            StudioLang.HINDI -> listOf(
                "क्या आपको $topic के बारे में यह पता है?", "ज़्यादातर लोग यह बात नोटिस ही नहीं करते।",
                "यह वह हिस्सा है जो सबको हैरान कर देता है।", "ज़रा इस पर ग़ौर कीजिए।",
                "आपको कौन सा हिस्सा पसंद आया? कमेंट में बताइए।", "रोज़ ऐसे वीडियो के लिए फॉलो करें।"
            )
        }
        val visuals = listOf("$topic cinematic scene", "dramatic sky clouds", "peaceful landscape", "close up detail", "sunrise golden light", "city lights night")
        val tags = (listOf("shorts", "viral", p.category.lowercase().replace(" ", "")) +
            topic.lowercase().split(" ").filter { it.length > 3 }).filter { it.isNotBlank() }.distinct()
        return p.copy(
            title = "🔥 $topic".take(70),
            hook = topic.take(30),
            description = "Watch till the end!\n\n" + tags.joinToString(" ") { "#$it" },
            tags = tags,
            scenes = lines.mapIndexed { i, t -> ShortScene(t, visuals[i % visuals.size]) },
            scriptApproved = false
        )
    }

    // ------------------------------------------------------------------ 2. footage

    private fun estimateMs(text: String): Long {
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        return ((words / 2.2) * 1000).toLong().coerceAtLeast(2500L)
    }

    private suspend fun doFootage(p: ShortProject): ShortProject {
        val dir = store.dirFor(p.id)
        val cfg = integrations()
        val out = ArrayList<ShortScene>()
        for ((i, sc) in p.scenes.withIndex()) {
            report(p, Stage.FOOTAGE, "Scene ${i + 1} of ${p.scenes.size}", i.toFloat() / p.scenes.size)
            if (sc.locked && sc.media != null) {
                out.add(sc)
                continue
            }
            val est = estimateMs(sc.text)
            val media = fetchMedia(p, sc, i, est, dir, cfg)
                ?: throw IOException(
                    "Could not get footage for scene ${i + 1}. Check your internet and keys, or pick \"My own media\" " +
                        "and import a video first."
                )
            out.add(sc.copy(media = media, voice = null, durMs = 0L))
        }
        return p.copy(scenes = out)
    }

    private suspend fun fetchMedia(
        p: ShortProject,
        sc: ShortScene,
        i: Int,
        estMs: Long,
        dir: File,
        cfg: Integrations
    ): SceneMedia? {
        val order = when (p.footage) {
            FootageMode.AI_IMAGES -> listOf("ai", "stock", "library")
            FootageMode.STOCK -> listOf("stock", "ai", "library")
            FootageMode.OWN -> listOf("library")
        }
        for (src in order) {
            val m = when (src) {
                "ai" -> aiImage(sc.visual, p.tone, i, dir)
                "stock" -> stockVideo(sc.visual, estMs, i, dir, cfg)
                else -> libraryVideo(estMs)
            }
            if (m != null) return m
        }
        return null
    }

    private suspend fun aiImage(visual: String, tone: Tone, i: Int, dir: File): SceneMedia? {
        val safe = if (tone == Tone.ISLAMIC) {
            ", no people, no human faces, no depiction of prophets, peaceful scenery or architecture"
        } else ""
        val prompt = "$visual, cinematic lighting, highly detailed, vertical composition$safe"
        val url = "https://image.pollinations.ai/prompt/" + URLEncoder.encode(prompt, "UTF-8") +
            "?width=1080&height=1920&nologo=true&seed=" + Random.nextInt(1_000_000)
        val f = File(dir, "img_$i.jpg")
        for (attempt in 0 until 2) {
            try {
                withContext(Dispatchers.IO) { downloadFile(url, f, 90_000) { isActive } }
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, b)
                if (b.outWidth > 0) return SceneMedia(MediaKind.IMAGE, f.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // try again, then fall back to another source
            }
        }
        return null
    }

    private suspend fun stockVideo(visual: String, estMs: Long, i: Int, dir: File, cfg: Integrations): SceneMedia? {
        if (cfg.pexelsKey.isBlank() && cfg.pixabayKey.isBlank()) return null
        try {
            val need = ((estMs * 1.4 + 2000) / 1000).toInt()
            val clips = withContext(Dispatchers.IO) {
                var found = if (cfg.pexelsKey.isNotBlank()) PexelsClient.search(cfg.pexelsKey, visual, need) else emptyList()
                if (found.isEmpty() && cfg.pixabayKey.isNotBlank()) found = PixabayClient.search(cfg.pixabayKey, visual, need)
                found
            }
            val clip = clips.firstOrNull() ?: return null
            val f = File(dir, "stock_$i.mp4")
            withContext(Dispatchers.IO) { PexelsClient.download(clip.url, f) { isActive } }
            return SceneMedia(MediaKind.VIDEO, Uri.fromFile(f).toString(), 0L)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
    }

    private fun libraryVideo(estMs: Long): SceneMedia? {
        val need = (estMs * 1.5).toLong() + 2000L
        val pool = library().filter { it.durationMs >= need }
        if (pool.isEmpty()) return null
        val v = pool.random()
        val maxStart = (v.durationMs - need).coerceAtLeast(0L)
        return SceneMedia(MediaKind.VIDEO, v.uri, if (maxStart > 0) Random.nextLong(maxStart) else 0L)
    }

    private fun downloadFile(url: String, dest: File, readTimeoutMs: Int, isActive: () -> Boolean) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = readTimeoutMs
        conn.setRequestProperty("User-Agent", "HarisClipAI/1.0")
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        if (!isActive()) throw CancellationException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 30L * 1024 * 1024) throw IOException("file too large")
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            dest.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    // ------------------------------------------------------------------ 3. voice

    private suspend fun doVoice(p: ShortProject): ShortProject {
        if (!p.scriptApproved) throw IOException("Approve the script first.")
        val cfg = integrations()
        val dir = store.dirFor(p.id)
        val synth = VoiceSynth(app)
        try {
            val err = synth.prepare(p)
            if (err != null) throw IOException(err)
            val files = synth.synthScenes(p, cfg, dir) { text, prog -> report(p, Stage.VOICE, text, prog) }
            val scenes = p.scenes.mapIndexed { i, sc ->
                val d = audioDurationMs(files[i])
                if (d < 300L) throw IOException("The voice for scene ${i + 1} came out empty. Try again.")
                sc.copy(voice = files[i].absolutePath, durMs = d)
            }
            val total = scenes.sumOf { it.durMs }
            if (total > 180_000L) {
                throw IOException("The narration is ${total / 1000}s. YouTube Shorts allow at most 3 minutes: shorten the script.")
            }
            return p.copy(scenes = scenes)
        } finally {
            synth.close()
        }
    }

    // ------------------------------------------------------------------ 4. editing

    private fun videoDurationMs(uri: String): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(app, Uri.parse(uri))
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            r.release()
        }
    }

    private suspend fun doEdit(p: ShortProject): ShortProject {
        val dir = store.dirFor(p.id)
        if (p.scenes.isEmpty() || p.scenes.any { it.media == null }) {
            throw IOException("Some scenes have no footage. Run FOOTAGE & VISUALS first.")
        }
        if (p.scenes.any { it.voice == null || it.durMs <= 0L }) {
            throw IOException("The voiceover is missing. Run AI VOICEOVER first.")
        }
        report(p, Stage.EDIT, "Checking footage", 0f)
        withContext(Dispatchers.IO) {
            p.scenes.forEachIndexed { i, s ->
                val m = s.media!!
                if (m.kind == MediaKind.VIDEO) {
                    val d = videoDurationMs(m.uri)
                    if (d > 0 && d < m.startMs + s.durMs - 200) {
                        throw IOException("Footage for scene ${i + 1} is shorter than its narration. Run FOOTAGE again.")
                    }
                }
            }
        }

        val black = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val blank = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val hook = OverlayItem(
            id = 1L, kind = OverlayKind.TEXT, text = p.hook, sizePct = 0.07f,
            x = 0f, y = 0.62f, startMs = 0L, endMs = 2800L
        )
        val hookOverlay = ItemOverlay(hook, OverlayRenderer.render(hook, 1080, 1920), 1f)

        val videoItems = p.scenes.mapIndexed { idx, s ->
            val m = s.media!!
            val dur = s.durMs
            val effects = mutableListOf<Effect>()
            effects += Presentation.createForWidthAndHeight(1080, 1920, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            effects += MatrixTransformation { tUs ->
                val prog = (tUs / 1000f / dur).coerceIn(0f, 1f)
                val z = 1f + 0.10f * prog
                Matrix().apply { setScale(z, z) }
            }
            val overlays = mutableListOf<TextureOverlay>(FadeOverlay(black, blank, dur))
            if (idx == 0 && p.hook.isNotBlank()) overlays.add(hookOverlay)
            effects += OverlayEffect(ImmutableList.copyOf(overlays))

            val builder = if (m.kind == MediaKind.IMAGE) {
                EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(File(m.uri))))
                    .setDurationUs(dur * 1000L)
                    .setFrameRate(30)
            } else {
                val clip = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(m.startMs).setEndPositionMs(m.startMs + dur).build()
                EditedMediaItem.Builder(
                    MediaItem.Builder().setUri(m.uri).setClippingConfiguration(clip).build()
                )
            }
            builder.setRemoveAudio(true)
                .setEffects(Effects(emptyList<AudioProcessor>(), effects))
                .build()
        }
        val audioItems = p.scenes.map { s ->
            EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(File(s.voice!!)))).build()
        }
        val composition = Composition.Builder(
            ImmutableList.of(
                EditedMediaItemSequence(ImmutableList.copyOf(videoItems)),
                EditedMediaItemSequence(ImmutableList.copyOf(audioItems))
            )
        ).build()

        val out = File(dir, "edit.mp4")
        if (out.exists()) out.delete()
        report(p, Stage.EDIT, "Assembling scenes, voice and transitions", 0f)
        runTransformer(out, { pr -> report(p, Stage.EDIT, "Assembling scenes, voice and transitions", pr) }) { t ->
            t.start(composition, out.absolutePath)
        }
        return p.copy(editPath = out.absolutePath)
    }

    // ------------------------------------------------------------------ 5. subtitles

    private suspend fun doSubs(p: ShortProject): ShortProject {
        val dir = store.dirFor(p.id)
        val edit = p.editPath?.let { File(it) }?.takeIf { it.exists() }
            ?: throw IOException("Run VIDEO EDITING first.")
        val words = ArrayList<CaptionWord>()
        var offset = 0L
        for (s in p.scenes) {
            val toks = s.text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val chars = toks.sumOf { it.length + 1 }.coerceAtLeast(1)
            var t = offset
            for (w in toks) {
                val d = (s.durMs * (w.length + 1).toDouble() / chars).toLong()
                words.add(CaptionWord(w, t, t + d))
                t += d
            }
            offset += s.durMs
        }
        val doc = CaptionDoc(p.id, p.language.tag, "script", 0L, offset, 0L, words)
        val st = style()
        val renderer = CaptionRenderer(doc, st, 1080, 1920)
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(edit)))
            .setEffects(
                Effects(
                    emptyList<AudioProcessor>(),
                    listOf<Effect>(
                        OverlayEffect(ImmutableList.of<TextureOverlay>(CaptionOverlay(renderer, 0L, 1f, st.positionY)))
                    )
                )
            ).build()
        val out = File(dir, "final.mp4")
        if (out.exists()) out.delete()
        report(p, Stage.SUBTITLES, "Adding synchronized subtitles", 0f)
        runTransformer(out, { pr -> report(p, Stage.SUBTITLES, "Adding synchronized subtitles", pr) }) { t ->
            t.start(item, out.absolutePath)
        }
        return p.copy(finalPath = out.absolutePath, finalSec = offset / 1000)
    }

    // ------------------------------------------------------------------ transformer helper

    private suspend fun runTransformer(out: File, onProgress: (Float) -> Unit, begin: (Transformer) -> Unit) {
        suspendCancellableCoroutine<Unit> { cont ->
            val holder = ProgressHolder()
            val t = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (cont.isActive) {
                            cont.resumeWithException(
                                IOException("Video processing failed (${exportException.errorCodeName}).")
                            )
                        }
                    }
                })
                .build()
            cont.invokeOnCancellation { handler.post { t.cancel() } }
            begin(t)
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                    }
                    handler.postDelayed(this, 400)
                }
            }, 400)
        }
    }
}
