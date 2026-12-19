package com.haris.clipai.studio

import android.app.Application
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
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
import com.haris.clipai.trending.TrendingManager
import com.haris.clipai.upload.YouTubeAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

sealed interface StudioState {
    object Idle : StudioState
    data class Working(val stage: String, val progress: Float?, val current: Int, val total: Int) : StudioState
    data class Done(val created: Int, val notes: List<String>) : StudioState
    data class Failed(val message: String) : StudioState
}

private data class Scene(val text: String, val visual: String)

private data class Script(
    val title: String,
    val hook: String,
    val description: String,
    val tags: List<String>,
    val scenes: List<Scene>
)

private data class Planned(
    val text: String,
    val wav: File,
    val durMs: Long,
    val uri: String,
    val startMs: Long,
    val offsetMs: Long
)

/**
 * Makes brand-new shorts: picks topics from your channel and trends, writes a script, records a
 * voice with the phone's text-to-speech, picks footage, animates it, adds captions and a hook,
 * and saves the finished MP4 for your approval. Nothing is uploaded here.
 */
class StudioEngine(
    private val app: Application,
    private val scope: CoroutineScope,
    private val integrations: () -> Integrations,
    private val projects: () -> List<VideoProject>,
    private val trending: TrendingManager,
    private val style: () -> CaptionStyle,
    private val store: StudioStore,
    private val onNew: (StudioShort) -> Unit
) {
    private val _state = MutableStateFlow<StudioState>(StudioState.Idle)
    val state: StateFlow<StudioState> = _state.asStateFlow()
    private var job: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun report(stage: String, p: Float?, cur: Int, total: Int) {
        _state.value = StudioState.Working(stage, p, cur, total)
    }

    fun start(o: StudioOptions) {
        if (_state.value is StudioState.Working) return
        job = scope.launch {
            val notes = mutableListOf<String>()
            var created = 0
            val tts = TtsSynth(app)
            try {
                val cfg = integrations()
                report("Checking your channel and what is trending", null, 0, o.count)
                val channel = withContext(Dispatchers.IO) { loadChannelTitles(cfg, notes) }
                val trend = loadTrendTitles(cfg)
                report("Choosing topics", null, 0, o.count)
                val topics = planTopics(cfg, o, channel, trend, notes)

                val voiceError = tts.init(o.language.locale())
                if (voiceError != null) {
                    _state.value = StudioState.Failed(voiceError)
                    return@launch
                }

                for ((i, topic) in topics.withIndex()) {
                    try {
                        val short = makeShort(topic, i + 1, topics.size, o, cfg, tts, notes)
                        onNew(short)
                        created++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        notes.add("Short ${i + 1} (${topic.take(40)}): ${e.message ?: e.javaClass.simpleName}")
                    }
                }
                _state.value = StudioState.Done(created, notes)
            } catch (e: CancellationException) {
                _state.value = StudioState.Idle
                throw e
            } catch (e: Exception) {
                _state.value = StudioState.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                tts.shutdown()
            }
        }
    }

    fun cancel() {
        job?.cancel()
        _state.value = StudioState.Idle
    }

    fun dismiss() {
        if (_state.value !is StudioState.Working) _state.value = StudioState.Idle
    }

    // ---------------------------------------------------------------- topics

    private fun loadChannelTitles(cfg: Integrations, notes: MutableList<String>): List<String> {
        if (!cfg.connected || !cfg.uploadReady) return emptyList()
        return try {
            val access = YouTubeAuth.refresh(cfg.oauthId, cfg.oauthSecret, cfg.refreshToken)
            ChannelInsights.topTitles(access)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notes.add("Could not read your channel (${e.message ?: "error"}); trends were used instead.")
            emptyList()
        }
    }

    private suspend fun loadTrendTitles(cfg: Integrations): List<String> {
        if (!cfg.youtubeReady && !cfg.twitchReady) return emptyList()
        var data = trending.state.value.data
        if (data == null) {
            trending.refresh(cfg)
            data = withTimeoutOrNull(25_000L) { trending.state.first { !it.loading && it.data != null }.data }
        }
        return data?.youtube?.map { it.title }?.take(10).orEmpty()
    }

    private suspend fun planTopics(
        cfg: Integrations,
        o: StudioOptions,
        channel: List<String>,
        trend: List<String>,
        notes: MutableList<String>
    ): List<String> {
        val n = o.count.coerceIn(1, 5)
        if (cfg.geminiKey.isNotBlank()) {
            try {
                val prompt = "You plan YouTube Shorts for a gaming channel. " +
                    (if (channel.isNotEmpty()) "The channel's best videos so far: ${channel.joinToString(" | ")}. " else "") +
                    (if (trend.isNotEmpty()) "Gaming videos trending right now: ${trend.joinToString(" | ")}. " else "") +
                    (if (o.topic.isNotBlank()) "The owner wants this theme: ${o.topic}. " else "") +
                    "Give $n different short-video topics that fit this channel and could do well now. " +
                    "Reply ONLY JSON: {\"topics\": [\"topic 1\", \"topic 2\"]}"
                val json = withContext(Dispatchers.IO) {
                    GeminiClient.generateJson(cfg.geminiKey, cfg.geminiModel, prompt)
                }
                val arr = json.getJSONArray("topics")
                val list = (0 until arr.length()).map { arr.getString(it).trim() }.filter { it.isNotEmpty() }.take(n)
                if (list.isNotEmpty()) return list
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notes.add("AI topic planning failed (${e.message ?: "error"}); simple rules were used.")
            }
        }
        val base = buildList {
            if (o.topic.isNotBlank()) add(o.topic)
            addAll(channel)
            addAll(trend)
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val fallback = listOf(
            "Gaming secrets nobody tells you", "The funniest gaming moments", "Pro tips for beginners",
            "Gaming facts that will surprise you", "Unbelievable gaming moments"
        )
        return (base + fallback).distinct().take(n)
    }

    // ---------------------------------------------------------------- script

    private suspend fun writeScript(
        cfg: Integrations,
        topic: String,
        lang: StudioLang,
        notes: MutableList<String>
    ): Script {
        if (cfg.geminiKey.isNotBlank()) {
            try {
                val prompt = "You are a viral YouTube Shorts scriptwriter for a gaming channel. Language: ${lang.promptName}. " +
                    "Write ONE short about: $topic. Rules: the first sentence is a curiosity hook (max 12 words); " +
                    "total spoken text 80 to 110 words; short simple spoken sentences; end with a question or a call to follow. " +
                    "Reply ONLY JSON: {\"title\": \"max 70 chars\", \"hook\": \"max 6 words shown on screen\", " +
                    "\"description\": \"2 short lines then hashtags\", \"tags\": [\"10 to 15 lowercase tags\"], " +
                    "\"scenes\": [{\"text\": \"1-2 spoken sentences\", \"visual\": \"2-4 English words to search stock video\"}]} " +
                    "with 6 to 9 scenes."
                val j = withContext(Dispatchers.IO) { GeminiClient.generateJson(cfg.geminiKey, cfg.geminiModel, prompt) }
                val sc = j.getJSONArray("scenes")
                val scenes = (0 until sc.length()).map {
                    val s = sc.getJSONObject(it)
                    Scene(s.getString("text").trim(), s.optString("visual"))
                }.filter { it.text.isNotEmpty() }
                if (scenes.size >= 3) {
                    val tagArr = j.optJSONArray("tags")
                    val tags = if (tagArr == null) emptyList() else (0 until tagArr.length()).map {
                        tagArr.getString(it).trim().removePrefix("#")
                    }
                    return Script(
                        title = j.optString("title").ifBlank { topic }.take(95),
                        hook = j.optString("hook").ifBlank { topic.take(30) },
                        description = j.optString("description"),
                        tags = tags,
                        scenes = scenes
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notes.add("AI script failed (${e.message ?: "error"}); the simple template was used.")
            }
        } else if (notes.none { it.startsWith("Tip:") }) {
            notes.add("Tip: add a free Gemini key in Settings for much better scripts and topics.")
        }
        return templateScript(topic, lang)
    }

    private fun templateScript(topic: String, lang: StudioLang): Script {
        val lines: List<String> = when (lang) {
            StudioLang.ENGLISH -> listOf(
                "Did you know this about $topic?",
                "Most people never notice this, but it changes everything.",
                "$topic is blowing up right now, and here is why.",
                "Watch closely, because the next part is the best one.",
                "Which part surprised you the most? Tell me in the comments.",
                "Follow for more every single day."
            )
            StudioLang.ROMAN -> listOf(
                "Kya aap ko $topic ke bare me ye pata hai?",
                "Zyada tar log ye cheez notice hi nahi karte.",
                "$topic aaj kal bohat trend kar raha hai, aur is ki wajah ye hai.",
                "Dhyan se dekhna, agla hissa sab se zabardast hai.",
                "Aap ko kaunsa hissa pasand aaya? Comment me batao.",
                "Roz aise aur videos ke liye follow karo."
            )
            StudioLang.URDU -> listOf(
                "کیا آپ کو $topic کے بارے میں یہ معلوم ہے؟",
                "زیادہ تر لوگ یہ بات نوٹس ہی نہیں کرتے۔",
                "$topic آج کل بہت ٹرینڈ کر رہا ہے، اور اس کی وجہ یہ ہے۔",
                "غور سے دیکھیں، اگلا حصہ سب سے زبردست ہے۔",
                "آپ کو کون سا حصہ پسند آیا؟ کمنٹ میں بتائیں۔",
                "روزانہ ایسی ویڈیوز کے لیے فالو کریں۔"
            )
            StudioLang.HINDI -> listOf(
                "क्या आपको $topic के बारे में यह पता है?",
                "ज़्यादातर लोग यह बात नोटिस ही नहीं करते।",
                "$topic आजकल बहुत ट्रेंड कर रहा है, और इसकी वजह यह है।",
                "ध्यान से देखिए, अगला हिस्सा सबसे ज़बरदस्त है।",
                "आपको कौन सा हिस्सा पसंद आया? कमेंट में बताइए।",
                "रोज़ ऐसे वीडियो के लिए फॉलो करें।"
            )
        }
        val visuals = listOf("gaming", "video game controller", "esports", "gamer", "neon lights", "gaming setup")
        val tags = listOf("gaming", "gamer", "shorts", "viral", "gameplay") + topic.lowercase().split(" ").filter { it.length > 3 }
        return Script(
            title = ("🔥 $topic").take(70),
            hook = topic.take(30),
            description = "Watch till the end!\n\n" + tags.distinct().joinToString(" ") { "#" + it.replace(" ", "") },
            tags = tags.distinct(),
            scenes = lines.mapIndexed { i, t -> Scene(t, visuals[i % visuals.size]) }
        )
    }

    // ---------------------------------------------------------------- one short

    private suspend fun makeShort(
        topic: String,
        number: Int,
        total: Int,
        o: StudioOptions,
        cfg: Integrations,
        tts: TtsSynth,
        notes: MutableList<String>
    ): StudioShort {
        val id = UUID.randomUUID().toString().take(8)
        val work = File(app.cacheDir, "studio_$id").apply { mkdirs() }
        val label = "Short $number of $total"
        try {
            report("$label: writing the script", null, number, total)
            val script = writeScript(cfg, topic, o.language, notes)

            val planned = ArrayList<Planned>()
            var offset = 0L
            for ((k, sc) in script.scenes.withIndex()) {
                report("$label: recording the voice", k.toFloat() / script.scenes.size, number, total)
                val wav = File(work, "v$k.wav")
                tts.synthesize(sc.text, wav)
                val dur = tts.durationMs(wav)
                if (dur < 400L) throw IOException("A voice line came out empty.")
                report("$label: choosing footage", k.toFloat() / script.scenes.size, number, total)
                val (uri, start) = pickVisual(o.visuals, sc.visual, dur, k, cfg, work)
                planned.add(Planned(sc.text, wav, dur, uri, start, offset))
                offset += dur
            }
            val totalMs = offset

            val words = ArrayList<CaptionWord>()
            for (s in planned) {
                val toks = s.text.split(Regex("\\s+")).filter { it.isNotBlank() }
                val chars = toks.sumOf { it.length + 1 }.coerceAtLeast(1)
                var t = s.offsetMs
                for (w in toks) {
                    val d = (s.durMs * (w.length + 1).toDouble() / chars).toLong()
                    words.add(CaptionWord(w, t, t + d))
                    t += d
                }
            }
            val doc = CaptionDoc(id, o.language.tag, "script", 0L, totalMs, 0L, words)
            val renderer = CaptionRenderer(doc, style(), 1080, 1920)

            val hook = OverlayItem(
                id = 1L, kind = OverlayKind.TEXT, text = script.hook, sizePct = 0.07f,
                x = 0f, y = 0.62f, startMs = 0L, endMs = 2800L
            )
            val hookOverlay = ItemOverlay(hook, OverlayRenderer.render(hook, 1080, 1920), 1f)

            val videoItems = planned.mapIndexed { idx, s ->
                val clip = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(s.startMs).setEndPositionMs(s.startMs + s.durMs).build()
                val mi = MediaItem.Builder().setUri(s.uri).setClippingConfiguration(clip).build()
                val durMs = s.durMs
                val effects = mutableListOf<Effect>()
                effects += Presentation.createForWidthAndHeight(1080, 1920, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                // Media3 gives every scene the time from the start of the whole video.
                effects += MatrixTransformation { tUs ->
                    val p = ((tUs / 1000f - s.offsetMs) / durMs).coerceIn(0f, 1f)
                    val z = 1f + 0.12f * p
                    Matrix().apply { setScale(z, z) }
                }
                val overlays = mutableListOf<TextureOverlay>(
                    CaptionOverlay(renderer, 0L, 1f, style().positionY)
                )
                if (idx == 0) overlays.add(hookOverlay)
                effects += OverlayEffect(ImmutableList.copyOf(overlays))
                EditedMediaItem.Builder(mi)
                    .setRemoveAudio(true)
                    .setEffects(Effects(emptyList<AudioProcessor>(), effects))
                    .build()
            }
            val audioItems = planned.map { s ->
                EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(s.wav))).build()
            }
            val composition = Composition.Builder(
                ImmutableList.of(
                    EditedMediaItemSequence(ImmutableList.copyOf(videoItems)),
                    EditedMediaItemSequence(ImmutableList.copyOf(audioItems))
                )
            ).build()

            val out = File(store.dir, "$id.mp4")
            report("$label: assembling the video", 0f, number, total)
            export(composition, out) { p -> report("$label: assembling the video", p, number, total) }

            val finalTags = script.tags.ifEmpty { listOf("gaming", "shorts", "viral") }
            return StudioShort(
                id = id,
                topic = topic,
                title = script.title,
                hook = script.hook,
                description = script.description.ifBlank { "Watch till the end!\n\n#gaming #shorts" },
                tags = finalTags,
                script = planned.joinToString(" ") { it.text },
                filePath = out.absolutePath,
                durationSec = totalMs / 1000,
                createdAt = System.currentTimeMillis(),
                language = o.language.label
            )
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun pickVisual(
        mode: VisualMode,
        query: String,
        durMs: Long,
        k: Int,
        cfg: Integrations,
        work: File
    ): Pair<String, Long> {
        val wantStock = when (mode) {
            VisualMode.STOCK -> true
            VisualMode.GAMEPLAY -> false
            VisualMode.MIX -> k % 2 == 0
        }
        val order = if (wantStock) listOf(true, false) else listOf(false, true)
        for (useStock in order) {
            val r = if (useStock) stockVisual(query, durMs, k, cfg, work) else gameplayVisual(durMs)
            if (r != null) return r
        }
        throw IOException(
            "No footage found. Import a gameplay video, or add a free Pexels or Pixabay key in Settings."
        )
    }

    private suspend fun stockVisual(
        query: String,
        durMs: Long,
        k: Int,
        cfg: Integrations,
        work: File
    ): Pair<String, Long>? {
        if (cfg.pexelsKey.isBlank() && cfg.pixabayKey.isBlank()) return null
        try {
            val need = ((durMs + 999) / 1000).toInt()
            val q = query.ifBlank { "gaming" }
            val clips = withContext(Dispatchers.IO) {
                var found = if (cfg.pexelsKey.isNotBlank()) PexelsClient.search(cfg.pexelsKey, q, need) else emptyList()
                if (found.isEmpty() && cfg.pixabayKey.isNotBlank()) {
                    found = PixabayClient.search(cfg.pixabayKey, q, need)
                }
                found
            }
            val clip = clips.firstOrNull() ?: return null
            val f = File(work, "s$k.mp4")
            withContext(Dispatchers.IO) { PexelsClient.download(clip.url, f) { isActive } }
            return Uri.fromFile(f).toString() to 0L
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
    }

    private fun gameplayVisual(durMs: Long): Pair<String, Long>? {
        val pool = projects().filter { it.durationMs >= durMs + 1000L }
        if (pool.isEmpty()) return null
        val p = pool.random()
        val maxStart = (p.durationMs - durMs).coerceAtLeast(0L)
        val start = if (maxStart > 0L) Random.nextLong(maxStart) else 0L
        return p.uri to start
    }

    private suspend fun export(comp: Composition, out: File, onProgress: (Float) -> Unit) {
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
                                IOException("Video assembly failed (${exportException.errorCodeName}).")
                            )
                        }
                    }
                })
                .build()
            cont.invokeOnCancellation { handler.post { t.cancel() } }
            t.start(comp, out.absolutePath)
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
