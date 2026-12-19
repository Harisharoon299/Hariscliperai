package com.haris.clipai.shorts

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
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
import com.haris.clipai.studio.CommonsClient
import com.haris.clipai.studio.AiWriter
import com.haris.clipai.studio.PexelsClient
import com.haris.clipai.studio.PixabayClient
import com.haris.clipai.studio.StudioLang
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicInteger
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
    // Media3 gives every scene the time from the start of the whole video, not from the
    // start of the scene. startMs is where this scene begins.
    private val startMs: Long = 0L,
    private val inMs: Long = 250L,
    private val outMs: Long = 150L
) : BitmapOverlay() {
    private fun alpha(tUs: Long): Float {
        val t = tUs / 1000f - startMs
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

/** A stage that saved part of its work before it failed. Carries the newest project state. */
class PartialProjectFailure(val project: ShortProject, message: String) : IOException(message)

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
    private val aiGate = Mutex()
    private var aiLastAt = 0L
    // The fast free image service allows many pictures at once, so scenes run side by side.
    private val fastAiSlots = Semaphore(8)
    // Backup picture service is rate limited. After a few refusals it is skipped for 5 minutes.
    private val pollFails = AtomicInteger(0)
    @Volatile private var pollBlockedUntil = 0L
    // Why a scene got no picture, shown to the user in the error message.
    private val aiFailures = java.util.concurrent.ConcurrentHashMap<Int, String>()
    @Volatile private var latest: ShortProject? = null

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
            latest = start
            val fast = stages.contains(Stage.EDIT) && stages.contains(Stage.SUBTITLES)
            try {
                for (st in stages) {
                    if (fast && st == Stage.SUBTITLES) continue
                    p = p.copy(status = p.status + (st to StageStatus.PROCESSING), errors = p.errors - st)
                    onUpdate(p)
                    try {
                        p = when (st) {
                            Stage.SCRIPT -> doScript(p)
                            Stage.FOOTAGE -> doFootage(p)
                            Stage.VOICE -> doVoice(p)
                            Stage.EDIT -> doEdit(p, fast)
                            Stage.SUBTITLES -> doSubs(p)
                        }
                        p = if (fast && st == Stage.EDIT) {
                            val r = p
                            var q = markDone(r, Stage.EDIT)
                            q = q.copy(finalPath = r.finalPath, finalSec = r.finalSec, editPath = null)
                            markDone(q, Stage.SUBTITLES)
                        } else markDone(p, st)
                        onUpdate(p)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val base = (e as? PartialProjectFailure)?.project ?: latest ?: p
                        p = base.copy(
                            status = base.status + (st to StageStatus.FAILED),
                            errors = base.errors + (st to (e.message ?: e.javaClass.simpleName))
                        )
                        onUpdate(p)
                        break
                    }
                }
            } catch (e: CancellationException) {
                val base = latest ?: p
                val reset = base.status.mapValues { if (it.value == StageStatus.PROCESSING) StageStatus.PENDING else it.value }
                onUpdate(base.copy(status = reset))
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
            // A new script must be approved again, and errors of later stages no longer apply.
            scriptApproved = if (st == Stage.SCRIPT) false else p.scriptApproved,
            errors = p.errors.filterKeys { it.ordinal <= st.ordinal },
            editPath = if (st.ordinal < Stage.EDIT.ordinal) null else p.editPath,
            finalPath = if (st.ordinal < Stage.SUBTITLES.ordinal) null else p.finalPath,
            finalSec = if (st.ordinal < Stage.SUBTITLES.ordinal) 0L else p.finalSec,
            approved = if (st == Stage.SUBTITLES) false else p.approved && st.ordinal > Stage.SUBTITLES.ordinal
        )
    }

    // ------------------------------------------------------------------ 1. script

    private fun header(p: ShortProject) =
        "You are a professional YouTube Shorts scriptwriter. Language: ${p.language.promptName}. " +
            "Category: ${p.category.ifBlank { "general" }}. Tone: ${p.tone.hint}. Topic: ${p.topic}."

    private suspend fun gem(cfg: Integrations, prompt: String): org.json.JSONObject =
        withContext(Dispatchers.IO) { AiWriter.generateJson(cfg, prompt) }

    private fun countWords(t: String) = t.split(Regex("\\s+")).count { it.isNotBlank() }

    /** Up to 60 seconds: one request, retried until it is long enough. */
    private suspend fun aiScriptShort(
        p: ShortProject,
        cfg: Integrations,
        sceneCount: Int,
        words: Int
    ): Pair<org.json.JSONObject, List<ShortScene>> {
        val basePrompt = header(p) +
            " The finished narration must last ${p.targetSec} seconds when read aloud: write AT LEAST $words words " +
            "in total, split into exactly $sceneCount scenes of about ${words / sceneCount} words each. " +
            "Structure: 1) a powerful viral hook in the very first sentence, 2) the main story with interesting true facts, " +
            "3) emotional moments where they fit, 4) a short call to action at the end. Only state facts you are sure are " +
            "true; never invent quotes, statistics or religious rulings. Reply ONLY JSON: {\"title\": \"max 70 chars\", " +
            "\"hook\": \"max 6 words for on-screen text\", \"description\": \"2 short lines then hashtags\", " +
            "\"tags\": [\"10 to 15 lowercase tags\"], \"scenes\": [{\"text\": \"the spoken words of this scene\", " +
            "\"visual\": \"10 to 16 English words: the exact picture for this scene, showing the same person, action, place and objects as the spoken words\"}]}"
        var prompt = basePrompt
        var best: org.json.JSONObject? = null
        var bestScenes: List<ShortScene> = emptyList()
        var bestWords = 0
        for (attempt in 0 until 3) {
            report(p, Stage.SCRIPT, "Writing the script", attempt / 3f)
            val j = gem(cfg, prompt)
            val sc = j.getJSONArray("scenes")
            val scenes = (0 until sc.length()).map {
                val o = sc.getJSONObject(it)
                ShortScene(o.getString("text").trim(), o.optString("visual").ifBlank { p.topic })
            }.filter { it.text.isNotEmpty() }
            val w = scenes.sumOf { countWords(it.text) }
            if (scenes.size >= 3 && w > bestWords) {
                best = j
                bestScenes = scenes
                bestWords = w
            }
            if (scenes.size >= 3 && w >= (words * 0.85).toInt()) break
            prompt = basePrompt + " IMPORTANT: your previous answer had only $w words. It MUST have at least $words " +
                "words and $sceneCount scenes. Write more story, facts and detail in every scene."
        }
        return (best ?: throw IOException("The AI answer was incomplete.")) to bestScenes
    }

    /** Over 60 seconds: first a plan, then the narration in batches of five scenes (fast, reliable, long enough). */
    private suspend fun aiScriptLong(
        p: ShortProject,
        cfg: Integrations,
        sceneCount: Int,
        words: Int
    ): Pair<org.json.JSONObject, List<ShortScene>> {
        val per = (words / sceneCount).coerceAtLeast(20)
        report(p, Stage.SCRIPT, "Planning the story", 0f)
        val outline = gem(
            cfg,
            header(p) + " Plan a ${p.targetSec}-second video with exactly $sceneCount scenes. Beat 1 is the viral hook " +
                "and the last beat is a short call to action. Only true facts; never invent quotes, statistics or religious " +
                "rulings. Reply ONLY JSON: {\"title\": \"max 70 chars\", \"hook\": \"max 6 words for on-screen text\", " +
                "\"description\": \"2 short lines then hashtags\", \"tags\": [\"10 to 15 lowercase tags\"], " +
                "\"beats\": [{\"point\": \"one English sentence: what this scene covers\", " +
                "\"visual\": \"10 to 16 English words: the exact picture for this scene, showing the same person, action, place and objects as the scene\"}]}"
        )
        val arr = outline.getJSONArray("beats")
        val points = (0 until arr.length()).map {
            val b = arr.getJSONObject(it)
            b.optString("point") to b.optString("visual").ifBlank { p.topic }
        }.filter { it.first.isNotBlank() }
        if (points.size < 3) throw IOException("The AI outline was incomplete.")
        val outlineText = points.mapIndexed { i, pt -> "${i + 1}. ${pt.first}" }.joinToString("\n")
        val scenes = ArrayList<ShortScene>()
        var idx = 0
        var prevEnd = ""
        while (idx < points.size) {
            val end = minOf(idx + 5, points.size)
            report(p, Stage.SCRIPT, "Writing scenes ${idx + 1} to $end of ${points.size}", idx.toFloat() / points.size)
            val prompt = header(p) + " This is a ${p.targetSec}-second Short. Full outline:\n$outlineText\n" +
                "Now write the spoken narration for scenes ${idx + 1} to $end. Write about $per words for EACH scene, " +
                "in the same language, flowing naturally" +
                (if (prevEnd.isNotEmpty()) " after this previous sentence: \"$prevEnd\"" else "") + ". " +
                "Only true facts; never invent quotes, statistics or religious rulings. " +
                "Reply ONLY JSON: {\"scenes\": [{\"text\": \"the spoken words\"}]} with exactly ${end - idx} items."
            var texts: List<String> = emptyList()
            for (tryNo in 0 until 2) {
                val j = gem(cfg, prompt)
                val a2 = j.optJSONArray("scenes")
                texts = if (a2 == null) emptyList() else (0 until a2.length()).map {
                    a2.getJSONObject(it).optString("text").trim()
                }.filter { it.isNotEmpty() }
                if (texts.size == end - idx) break
            }
            if (texts.size != end - idx) throw IOException("The AI returned the wrong number of scenes.")
            texts.forEachIndexed { k, t -> scenes.add(ShortScene(t, points[idx + k].second)) }
            prevEnd = texts.last().takeLast(160)
            idx = end
        }
        return outline to scenes
    }

    private suspend fun doScript(p: ShortProject): ShortProject {
        val cfg = integrations()
        report(p, Stage.SCRIPT, "Writing the script", null)
        val sceneCount = (p.targetSec / 9).coerceIn(3, 20)
        val words = (p.targetSec * 2.3).toInt()
        var note: String? = null
        if (AiWriter.available(cfg)) {
            try {
                val (j, scenes) = if (p.targetSec > 60) aiScriptLong(p, cfg, sceneCount, words)
                else aiScriptShort(p, cfg, sceneCount, words)
                val tagArr = j.optJSONArray("tags")
                val tags = if (tagArr == null) emptyList() else (0 until tagArr.length()).map {
                    tagArr.getString(it).trim().removePrefix("#")
                }
                val total = scenes.sumOf { countWords(it.text) }
                val short = total < (words * 0.7).toInt()
                return p.copy(
                    title = j.optString("title").ifBlank { p.topic }.take(95),
                    hook = j.optString("hook").ifBlank { p.topic.take(30) },
                    description = j.optString("description"),
                    tags = tags,
                    scenes = scenes,
                    scriptApproved = false,
                    errors = if (short) p.errors + (Stage.SCRIPT to
                        "The script has $total words, shorter than the $words needed for ${p.targetSec}s. " +
                        "Press Regenerate, or edit the script to make it longer.") else p.errors - Stage.SCRIPT
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IOException(
                    "The AI could not write the script right now (${e.message ?: "error"}). " +
                        "Press Regenerate in a minute."
                )
            }
        } else {
            note = "No AI key: a simple template was used. Add a free Groq key (fast) or a Gemini key in Settings."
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

    private class WebClip(val file: File, val durMs: Long)

    /** Shared by the parallel scene workers, so every access goes through one lock. */
    private class WebContext {
        private val pool = ArrayList<WebClip>()
        private val usedUrls = HashSet<String>()
        private val credits = LinkedHashSet<String>()

        @Synchronized fun poolSize(): Int = pool.size
        @Synchronized fun claimUrl(url: String): Boolean = usedUrls.add(url)
        @Synchronized fun add(clip: WebClip, credit: String) {
            pool.add(clip)
            credits.add(credit)
        }
        @Synchronized fun creditsList(): List<String> = credits.toList()
        @Synchronized fun pickUsable(needMs: Long): WebClip? {
            val usable = pool.filter { it.durMs >= needMs }
            return if (usable.isEmpty()) null else usable[Random.nextInt(usable.size)]
        }
        @Synchronized fun newFileName(ext: String): String =
            "web_${pool.size}_${Random.nextInt(1_000_000_000)}.$ext"
    }

    private suspend fun doFootage(p: ShortProject): ShortProject {
        val dir = store.dirFor(p.id)
        val cfg = integrations()
        val ctx = WebContext()
        aiFailures.clear()
        val sem = Semaphore(8)
        val n = p.scenes.size
        val ready = AtomicInteger(0)
        // Clear the old footage of unlocked scenes at once. Saved cards from an older run
        // must not stay on screen while the new pictures are made one by one.
        val start = p.copy(scenes = p.scenes.map { sc ->
            if (sc.locked && sc.media != null) sc else sc.copy(media = null, voice = null, durMs = 0L)
        })
        latest = start
        onUpdate(start)
        // Write one clear English picture description for each scene from its spoken line,
        // so the AI picture shows the same people, action and place as the text.
        report(p, Stage.FOOTAGE, "Writing picture descriptions", 0f)
        val visuals = sceneVisuals(p, cfg)
        report(p, Stage.FOOTAGE, "Making AI pictures", 0f)
        val out = arrayOfNulls<ShortScene>(n)
        val missing = java.util.Collections.synchronizedList(ArrayList<Int>())
        coroutineScope {
            p.scenes.mapIndexed { i, sc ->
                async {
                    val result = if (sc.locked && sc.media != null) {
                        sc
                    } else {
                        val media = try {
                            sem.withPermit { fetchMedia(p, sc, visuals[i], i, estimateMs(sc.text), dir, cfg, ctx) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        if (media == null) {
                            missing.add(i)
                            start.scenes[i]
                        } else {
                            start.scenes[i].copy(media = media, voice = null, durMs = 0L)
                        }
                    }
                    out[i] = result
                    // Save every finished scene right away, so the user sees each picture appear.
                    synchronized(this@ShortsEngine) {
                        val snapshot = p.copy(
                            scenes = start.scenes.mapIndexed { k, s -> out[k] ?: s },
                            credits = ctx.creditsList()
                        )
                        latest = snapshot
                        onUpdate(snapshot)
                    }
                    val count = ready.incrementAndGet()
                    report(p, Stage.FOOTAGE, "Scene $count of $n ready", count.toFloat() / n)
                    result
                }
            }.awaitAll()
        }
        val merged = p.copy(
            scenes = out.mapIndexed { i, s -> s ?: start.scenes[i] },
            credits = ctx.creditsList()
        )
        latest = merged
        if (missing.isNotEmpty()) {
            val list = missing.sorted().joinToString(", ") { (it + 1).toString() }
            val why = missing.sorted().mapNotNull { aiFailures[it] }.firstOrNull()
                ?.let { " The free picture service said: $it." } ?: ""
            throw PartialProjectFailure(
                merged,
                "Could not make pictures for scene $list.$why Check your internet and tap Retry in a minute."
            )
        }
        return merged
    }

    /** One AI call: turns every scene's spoken line into a detailed English picture prompt. */
    private suspend fun sceneVisuals(p: ShortProject, cfg: Integrations): List<String> {
        val fallback = p.scenes.map { it.visual.replace(Regex("\\s+"), " ").trim().ifBlank { p.topic } }
        if (p.scenes.isEmpty() || !AiWriter.available(cfg)) return fallback
        try {
            val lines = p.scenes.mapIndexed { i, sc ->
                val text = sc.text.replace(Regex("\\s+"), " ").trim().take(300)
                "${i + 1}. Spoken line: $text | Note: ${sc.visual}"
            }.joinToString("\n")
            val prompt = "You write prompts for an AI image generator for a YouTube Shorts video. " +
                "Story topic: ${p.topic}. Tone: ${p.tone.hint}. Narration language: ${p.language.promptName}.\n" +
                "For each scene below write ONE English picture prompt of 18 to 30 words that shows exactly what the spoken " +
                "line says: the same people, their action, the place and the important objects. Describe each main person's " +
                "age, clothes and look the same way in every scene so the character stays the same. " +
                "Make it a concrete cinematic vertical photo description. Never ask for any text, letters, captions, " +
                "subtitles, logos or watermarks in the picture. Do not mention 'scene' or 'video'. " +
                "If a line is only a question or comment, show the matching story moment.\n" +
                "Scenes:\n$lines\n" +
                "Reply ONLY JSON: {\"prompts\": [\"prompt for scene 1\", \"prompt for scene 2\", ...]} " +
                "with exactly ${p.scenes.size} items."
            // This step is optional: give it a hard 25 second limit, then use the scene notes.
            // A slow or stuck AI call must never stop the video from being made.
            val j = withContext(Dispatchers.IO) {
                val ex = java.util.concurrent.Executors.newSingleThreadExecutor()
                try {
                    val fut = ex.submit<org.json.JSONObject> { AiWriter.generateJson(cfg, prompt) }
                    try {
                        fut.get(25, java.util.concurrent.TimeUnit.SECONDS)
                    } catch (e: java.util.concurrent.TimeoutException) {
                        fut.cancel(true)
                        null
                    } catch (e: java.util.concurrent.ExecutionException) {
                        null
                    }
                } catch (e: Exception) {
                    null
                } finally {
                    ex.shutdownNow()
                }
            } ?: return fallback
            val arr = j.optJSONArray("prompts") ?: return fallback
            return p.scenes.indices.map { i ->
                val v = if (i < arr.length()) arr.optString(i).replace(Regex("\\s+"), " ").trim() else ""
                if (v.length in 12..600) v else fallback[i]
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fallback
        }
    }

    private fun cleanQuery(text: String, fallback: String): String {
        val words = text.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }
        return words.take(5).joinToString(" ").ifBlank { fallback }
    }

    private suspend fun fetchMedia(
        p: ShortProject,
        sc: ShortScene,
        visualPrompt: String,
        i: Int,
        estMs: Long,
        dir: File,
        cfg: Integrations,
        ctx: WebContext
    ): SceneMedia? {
        val query = cleanQuery(sc.visual, p.category.ifBlank { "nature" })
        val hasStockKeys = cfg.pexelsKey.isNotBlank() || cfg.pixabayKey.isNotBlank()
        // AI pictures come first so every scene shows a picture that matches its text.
        val order = when (p.footage) {
            FootageMode.WEB -> listOf("ai", "stock", "web", "library", "card")
            FootageMode.AI_IMAGES -> listOf("ai", "stock", "library")
            FootageMode.STOCK -> if (hasStockKeys) listOf("stock", "ai", "web", "library", "card")
                else listOf("ai", "stock", "web", "library", "card")
            FootageMode.OWN -> listOf("library")
        }
        for (src in order) {
            val m = when (src) {
                "ai" -> aiImage(p, sc, visualPrompt, i, dir, cfg.pollinationsKey)
                "stock" -> stockVideo(query, estMs, i, dir, cfg)
                "web" -> webVideo(query, estMs, dir, ctx)
                "library" -> libraryVideo(estMs)
                else -> localCard(i, dir)
            }
            if (m != null) return m
        }
        return null
    }

    /** Finds a free-to-use video on Wikimedia Commons, downloads it and cuts a piece for this scene. */
    private suspend fun webVideo(query: String, estMs: Long, dir: File, ctx: WebContext): SceneMedia? {
        val need = (estMs * 1.5).toLong() + 2000L
        fun pick(c: WebClip): SceneMedia {
            val maxStart = (c.durMs - need).coerceAtLeast(0L)
            return SceneMedia(MediaKind.VIDEO, Uri.fromFile(c.file).toString(), if (maxStart > 0) Random.nextLong(maxStart) else 0L)
        }
        try {
            if (ctx.poolSize() < 4) {
                val queries = listOf(query, query.split(" ").take(2).joinToString(" "), "nature landscape")
                    .filter { it.isNotBlank() }.distinct()
                for (q in queries) {
                    val found = withContext(Dispatchers.IO) { CommonsClient.search(q) }
                    for (c in found.take(3)) {
                        if (!ctx.claimUrl(c.url)) continue
                        val ext = c.url.substringAfterLast('.', "webm").take(4)
                        val f = File(dir, ctx.newFileName(ext))
                        try {
                            withContext(Dispatchers.IO) { downloadFile(c.url, f, 60_000) { isActive } }
                            val d = withContext(Dispatchers.IO) { videoDurationMs(Uri.fromFile(f).toString()) }
                            if (d >= need) {
                                val clip = WebClip(f, d)
                                ctx.add(clip, c.credit)
                                return pick(clip)
                            }
                            f.delete()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            f.delete()
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // fall through to clips already downloaded
        }
        return ctx.pickUsable(need)?.let { pick(it) }
    }

    /**
     * Draws a new picture for one scene with a free AI image service.
     * The prompt uses the scene's spoken text and its visual note, so the picture shows that moment.
     */
    private suspend fun aiImage(p: ShortProject, sc: ShortScene, visualPrompt: String, i: Int, dir: File, key: String): SceneMedia? {
        val visual = visualPrompt.replace(Regex("\\s+"), " ").trim().ifBlank { p.topic.trim() }
        val sceneText = sc.text.replace(Regex("\\s+"), " ").trim()
            .replace(Regex("^(ending text|ending|outro)\\s*:?\\s*", RegexOption.IGNORE_CASE), "")
            .ifBlank { visual }
            .take(240)
        val topic = p.topic.replace(Regex("\\s+"), " ").trim().take(120)
        val mood = when (p.tone) {
            Tone.EMOTIONAL -> "Emotional, touching, heartfelt mood."
            Tone.DOCUMENTARY -> "Realistic documentary mood."
            Tone.ISLAMIC -> "Peaceful, respectful atmosphere."
            Tone.MOTIVATIONAL -> "Inspiring, bright, hopeful mood."
            Tone.STORYTELLING -> "Gripping, suspenseful cinematic storytelling mood."
            Tone.EDUCATIONAL -> "Clear, bright, interesting mood."
        }
        val safe = if (p.tone == Tone.ISLAMIC) {
            " No people, no human faces, no depiction of prophets; show peaceful scenery or architecture only."
        } else ""
        val prompt = buildString {
            append("Cinematic realistic vertical photograph, 9:16 portrait. ")
            append("Show this exact scene: $visual. ")
            append("It must match this moment of the story: $sceneText. ")
            if (topic.isNotEmpty()) append("Story topic: $topic. ")
            append("$mood Professional photography, rich colours, dramatic lighting, sharp focus, high detail. ")
            append("Do not put any text, letters, words, captions, subtitles, watermark, logo or border in the image.")
            append(safe)
        }
        val f = File(dir, "img_$i.jpg")
        // Fast free picture service first: no key and many pictures at the same time.
        val fastErr = fastAiImage(prompt, f)
        if (fastErr == null) {
            if (validImage(f)) return SceneMedia(MediaKind.IMAGE, f.absolutePath)
            f.delete()
        }
        // Backup: Pollinations. The free service allows only one picture every 45 seconds,
        // so give it two tries at most. If it keeps refusing, stop at once instead of
        // keeping the user waiting for many minutes.
        var pollErr = "not tried"
        for (attempt in 0 until 2) {
            if (System.currentTimeMillis() < pollBlockedUntil) {
                pollErr = "limit reached, wait a few minutes"
                break
            }
            // A new seed on every try gives a fresh picture if the service was busy.
            val seed = Random.nextInt(1_000_000)
            val encPrompt = URLEncoder.encode(prompt, "UTF-8")
            val url = if (key.isNotBlank()) {
                "https://gen.pollinations.ai/image/$encPrompt?width=720&height=1280&model=flux&nologo=true&seed=$seed"
            } else {
                "https://image.pollinations.ai/prompt/$encPrompt?width=720&height=1280&model=flux&nologo=true&referrer=harisclipai&seed=$seed"
            }
            val waitMs = aiGate.withLock {
                if (System.currentTimeMillis() < pollBlockedUntil) return@withLock Long.MIN_VALUE
                // The free image service allows only one picture every 45 seconds from one network.
                // Requests go one by one with a small gap, so no scene falls back to a text card.
                if (key.isBlank() && aiLastAt > 0L) {
                    val gap = 47_000L - (System.currentTimeMillis() - aiLastAt)
                    if (gap > 0L) delay(gap)
                }
                aiLastAt = System.currentTimeMillis()
                withContext(Dispatchers.IO) { aiFetch(url, f, key) { isActive } }
            }
            if (waitMs == Long.MIN_VALUE) {
                pollErr = "limit reached, wait a few minutes"
                break
            }
            if (waitMs == null) {
                if (validImage(f)) {
                    pollFails.set(0)
                    return SceneMedia(MediaKind.IMAGE, f.absolutePath)
                }
                f.delete()
                pollErr = "bad image"
                delay(4000L)
            } else {
                f.delete()
                pollErr = if (waitMs >= 30_000L) "rate limit" else "busy"
                if (key.isBlank() && pollFails.incrementAndGet() >= 2) {
                    pollBlockedUntil = System.currentTimeMillis() + 5 * 60_000L
                }
                if (waitMs > 0L) delay(waitMs)
            }
        }
        aiFailures[i] = "fast service $fastErr, backup $pollErr"
        return null
    }

    private fun validImage(f: File): Boolean {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, b)
        return b.outWidth > 0 && b.outHeight > 0 && f.length() > 2000L
    }

    /**
     * Fast keyless picture service. Many scenes can be made at the same time, so the whole
     * footage stage finishes in a minute or two instead of many minutes.
     */
    private suspend fun fastAiImage(prompt: String, dest: File): String? {
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        var reason = "no answer"
        for (attempt in 0 until 2) {
            val wait = try {
                fastAiSlots.withPermit {
                    withContext(Dispatchers.IO) {
                        val conn = URL("https://www.grexlabs.in/api/v1/images/generations")
                            .openConnection() as HttpURLConnection
                        conn.requestMethod = "POST"
                        conn.doOutput = true
                        conn.connectTimeout = 15_000
                        conn.readTimeout = 100_000
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.setRequestProperty("User-Agent", "HarisClipAI/1.0")
                        try {
                            val body = org.json.JSONObject()
                                .put("prompt", prompt)
                                .put("n", 1)
                                .put("size", "720x1280")
                                .put("response_format", "url")
                                .toString()
                            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                            val code = conn.responseCode
                            if (code in 200..299) {
                                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                                val item = org.json.JSONObject(text).optJSONArray("data")?.optJSONObject(0)
                                val url = item?.optString("url").orEmpty()
                                val b64 = item?.optString("b64_json").orEmpty()
                                var ok = false
                                if (url.startsWith("http")) {
                                    try {
                                        downloadFile(url, tmp, 60_000) { isActive }
                                        ok = saveAsJpeg(tmp, dest)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        ok = false
                                    } finally {
                                        tmp.delete()
                                    }
                                } else if (b64.isNotBlank()) {
                                    try {
                                        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                        tmp.writeBytes(bytes)
                                        ok = saveAsJpeg(tmp, dest)
                                    } catch (e: Exception) {
                                        ok = false
                                    } finally {
                                        tmp.delete()
                                    }
                                }
                                if (ok) 0L else { reason = "bad image"; 4000L }
                            } else {
                                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                                val secs = conn.getHeaderField("retry-after")?.trim()?.toLongOrNull()
                                reason = "HTTP $code"
                                when (code) {
                                    429 -> ((secs ?: 8L).coerceIn(1L, 20L)) * 1000L
                                    in 500..599 -> 4000L
                                    else -> if (err.contains("busy", true)) 4000L else 0L
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: IOException) {
                            reason = "network error"
                            3000L
                        } finally {
                            conn.disconnect()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reason = "network error"
                0L
            }
            if (wait == 0L) return null
            if (attempt == 1) return reason
            delay(wait)
        }
        return reason
    }

    /** Decodes any downloaded picture (webp, png, jpeg) and saves it as a clean JPEG. */
    private fun saveAsJpeg(src: File, dest: File): Boolean {
        return try {
            if (!src.exists() || src.length() < 1000L) return false
            val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return false
            val ok = dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp.recycle()
            ok && dest.length() > 2000L
        } catch (e: Exception) {
            false
        }
    }

    /** Downloads one AI picture. Returns null on success, or how long to wait before the next try. */
    private fun aiFetch(url: String, dest: File, key: String, isActive: () -> Boolean): Long? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 150_000
        conn.setRequestProperty("User-Agent", "HarisClipAI/1.0")
        conn.setRequestProperty("Accept", "image/*")
        if (key.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $key")
        return try {
            val code = conn.responseCode
            if (code in 200..299) {
                val type = conn.contentType ?: ""
                if (!type.startsWith("image/")) {
                    conn.inputStream?.close()
                    6000L
                } else {
                    conn.inputStream.use { input ->
                        dest.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                if (!isActive()) throw CancellationException("cancelled")
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > 25L * 1024 * 1024) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    null
                }
            } else {
                val body = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val secs = conn.getHeaderField("retry-after")?.trim()?.toLongOrNull()
                    ?: Regex("retry after (\\d+)", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.toLongOrNull()
                when (code) {
                    402, 429 -> ((secs ?: 45L).coerceIn(1L, 70L)) * 1000L + 2000L
                    in 500..599 -> 8000L
                    else -> 6000L
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // Network hiccup or timeout: wait and try again.
            6000L
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun stockVideo(visual: String, estMs: Long, i: Int, dir: File, cfg: Integrations): SceneMedia? {
        if (cfg.pexelsKey.isBlank() && cfg.pixabayKey.isBlank()) return null
        try {
            val need = ((estMs * 1.4 + 2000) / 1000).toInt()
            val queries = listOf(visual, visual.split(" ").take(2).joinToString(" "), "nature landscape")
                .filter { it.isNotBlank() }.distinct()
            val clips = withContext(Dispatchers.IO) {
                var found: List<PexelsClient.Clip> = emptyList()
                for (q in queries) {
                    if (cfg.pexelsKey.isNotBlank()) found = PexelsClient.search(cfg.pexelsKey, q, need)
                    if (found.isEmpty() && cfg.pixabayKey.isNotBlank()) found = PixabayClient.search(cfg.pixabayKey, q, need)
                    if (found.isNotEmpty()) break
                }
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

    /** Last resort that needs no internet: a clean coloured picture with no text on it. */
    private fun localCard(i: Int, dir: File): SceneMedia? {
        return try {
            val w = 1080
            val h = 1920
            val pairs = listOf(
                0xFF0F2027.toInt() to 0xFF2C5364.toInt(), 0xFF141E30.toInt() to 0xFF243B55.toInt(),
                0xFF200122.toInt() to 0xFF6F0000.toInt(), 0xFF0B3D2E.toInt() to 0xFF1D976C.toInt(),
                0xFF1A1A2E.toInt() to 0xFF533483.toInt()
            )
            val (top, bottom) = pairs[i % pairs.size]
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val bg = Paint().apply { shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP) }
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2239FF14 }
            c.drawCircle(w * 0.2f, h * 0.25f, 320f, glow)
            c.drawCircle(w * 0.85f, h * 0.7f, 420f, glow)
            val f = File(dir, "card_$i.jpg")
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            SceneMedia(MediaKind.IMAGE, f.absolutePath)
        } catch (e: Exception) {
            null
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
            val target = p.targetSec * 1000L
            val warn = if (total < target * 0.75) {
                "The voiceover is ${total / 1000}s, shorter than your ${p.targetSec}s target. " +
                    "Edit the script to make it longer, then regenerate the voice."
            } else null
            return p.copy(scenes = scenes, errors = if (warn != null) p.errors + (Stage.VOICE to warn) else p.errors - Stage.VOICE)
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

    private fun captionDoc(p: ShortProject): CaptionDoc {
        val words = ArrayList<CaptionWord>()
        var offset = 0L
        for (sc in p.scenes) {
            val toks = sc.text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val chars = toks.sumOf { it.length + 1 }.coerceAtLeast(1)
            var t = offset
            for (w in toks) {
                val d = (sc.durMs * (w.length + 1).toDouble() / chars).toLong()
                words.add(CaptionWord(w, t, t + d))
                t += d
            }
            offset += sc.durMs
        }
        return CaptionDoc(p.id, p.language.tag, "script", 0L, offset, 0L, words)
    }

    private suspend fun doEdit(p: ShortProject, withCaptions: Boolean = false): ShortProject {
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

        val capStyle = style()
        val renderer = if (withCaptions) CaptionRenderer(captionDoc(p), capStyle, 1080, 1920) else null
        val offsets = ArrayList<Long>()
        var accOffset = 0L
        p.scenes.forEach {
            offsets.add(accOffset)
            accOffset += it.durMs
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
            val variant = idx % 4
            effects += MatrixTransformation { tUs ->
                val prog = ((tUs / 1000f - offsets[idx]) / dur).coerceIn(0f, 1f)
                val m = Matrix()
                when (variant) {
                    0 -> {
                        val z = 1f + 0.12f * prog
                        m.setScale(z, z)
                    }
                    1 -> {
                        val z = 1.12f - 0.12f * prog
                        m.setScale(z, z)
                    }
                    2 -> {
                        m.setScale(1.12f, 1.12f)
                        m.postTranslate(-0.10f + 0.20f * prog, 0f)
                    }
                    else -> {
                        m.setScale(1.12f, 1.12f)
                        m.postTranslate(0.10f - 0.20f * prog, 0f)
                    }
                }
                m
            }
            val overlays = mutableListOf<TextureOverlay>(FadeOverlay(black, blank, dur, offsets[idx]))
            // Caption times are already from the start of the video, so no extra offset is added.
            if (renderer != null) overlays.add(CaptionOverlay(renderer, 0L, 1f, capStyle.positionY))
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

        val out = File(dir, if (withCaptions) "final.mp4" else "edit.mp4")
        if (out.exists()) out.delete()
        report(p, Stage.EDIT, "Assembling scenes, voice and transitions", 0f)
        runTransformer(out, { pr -> report(p, Stage.EDIT, "Assembling scenes, voice and transitions", pr) }) { t ->
            t.start(composition, out.absolutePath)
        }
        return if (withCaptions) {
            p.copy(finalPath = out.absolutePath, finalSec = accOffset / 1000, editPath = null)
        } else {
            p.copy(editPath = out.absolutePath)
        }
    }

    // ------------------------------------------------------------------ 5. subtitles

    private suspend fun doSubs(p: ShortProject): ShortProject {
        val dir = store.dirFor(p.id)
        val ep = p.editPath
        if (ep == null || !File(ep).exists()) {
            if (p.scenes.isEmpty() || p.scenes.any { it.media == null || it.voice == null }) {
                throw IOException("Run FOOTAGE and VOICE first.")
            }
            return doEdit(p, true)
        }
        val edit = File(ep)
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
