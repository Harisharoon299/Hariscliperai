package com.haris.clipai.shorts

import android.content.Context
import com.haris.clipai.studio.StudioLang
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Stage(val label: String) {
    SCRIPT("SCRIPT"),
    FOOTAGE("FOOTAGE & VISUALS"),
    VOICE("AI VOICEOVER"),
    EDIT("VIDEO EDITING"),
    SUBTITLES("SUBTITLES")
}

enum class StageStatus(val label: String) {
    PENDING("Pending"),
    PROCESSING("Processing"),
    DONE("Completed"),
    FAILED("Failed")
}

enum class Tone(val label: String, val hint: String) {
    EMOTIONAL("Emotional", "emotional, touching and heartfelt"),
    DOCUMENTARY("Documentary", "calm documentary narration full of interesting facts"),
    ISLAMIC(
        "Islamic",
        "respectful Islamic reminder; only well-known authentic teachings; no fatwas; no depiction of prophets"
    ),
    MOTIVATIONAL("Motivational", "motivational, energetic and uplifting"),
    STORYTELLING("Storytelling", "gripping storytelling with a beginning, a turn and an ending"),
    EDUCATIONAL("Educational", "clear, simple and educational")
}

enum class VoiceType(val label: String, val geminiVoice: String, val style: String) {
    MALE_DEEP("Male · Deep storyteller", "Charon", "a deep, slow, storyteller male voice"),
    MALE_EMOTIONAL("Male · Emotional", "Algieba", "a warm, emotional male voice"),
    MALE_DOC("Male · Documentary", "Rasalgethi", "a calm, authoritative documentary male voice"),
    FEMALE_NATURAL("Female · Natural", "Sulafat", "a warm, natural female voice"),
    FEMALE_STORY("Female · Storyteller", "Gacrux", "a mature, expressive female storyteller voice")
}

enum class VoiceEngine(val label: String) {
    GEMINI("Gemini voice"),
    ELEVEN("ElevenLabs"),
    PHONE("Phone voice")
}

enum class FootageMode(val label: String) {
    WEB("Free web videos"),
    AI_IMAGES("AI images"),
    STOCK("Stock footage"),
    OWN("My own media")
}

enum class MediaKind { IMAGE, VIDEO }

/** IMAGE: uri is a file path. VIDEO: uri is a content/file uri string and startMs the cut point. */
data class SceneMedia(val kind: MediaKind, val uri: String, val startMs: Long = 0L)

data class ShortScene(
    val text: String,
    val visual: String,
    val media: SceneMedia? = null,
    val voice: String? = null,
    val durMs: Long = 0L,
    /** True when the user picked this media, so re-running footage keeps it. */
    val locked: Boolean = false
)

data class ShortProject(
    val id: String,
    val topic: String,
    val category: String,
    val targetSec: Int,
    val language: StudioLang,
    val tone: Tone,
    val voiceType: VoiceType,
    val engine: VoiceEngine,
    val footage: FootageMode,
    val title: String = "",
    val hook: String = "",
    val description: String = "",
    val tags: List<String> = emptyList(),
    val scenes: List<ShortScene> = emptyList(),
    val scriptApproved: Boolean = false,
    val status: Map<Stage, StageStatus> = Stage.values().associateWith { StageStatus.PENDING },
    val errors: Map<Stage, String> = emptyMap(),
    val voiceSpeed: Float = 1.0f,
    val editPath: String? = null,
    val finalPath: String? = null,
    val finalSec: Long = 0L,
    val scheduledAt: Long? = null,
    val approved: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val credits: List<String> = emptyList()
) {
    fun statusOf(s: Stage): StageStatus = status[s] ?: StageStatus.PENDING
    val narration: String get() = scenes.joinToString(" ") { it.text }

    /** Description plus the footage credits that Creative Commons licenses ask for. */
    fun fullDescription(): String =
        if (credits.isEmpty()) description
        else description + "\n\nFootage credits:\n" + credits.joinToString("\n") { "- $it" }
    val wordCount: Int get() = narration.split(Regex("\\s+")).count { it.isNotBlank() }
}

/** Best posting time. [fromChannel] is true only when it was worked out from the channel's own videos. */
data class SuggestedTime(val hour: Int, val minute: Int, val fromChannel: Boolean)

/** Splits a pasted manual script into scenes: one per line, or per paragraph. Long lines are cut into pairs of sentences. */
fun manualScenes(raw: String): List<ShortScene> {
    val lines = raw.replace("\r\n", "\n").split("\n").map { it.trim() }.filter { it.isNotBlank() }
    val blocks = ArrayList<String>()
    for (line in lines) {
        val sentences = line.split(Regex("(?<=[.!?۔؟])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.size > 4) sentences.chunked(2).forEach { blocks.add(it.joinToString(" ")) }
        else blocks.add(line)
    }
    return blocks.map { text ->
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        val dur = ((words / 2.2) * 1000).toLong().coerceIn(1500L, 15000L)
        ShortScene(text, text.take(60), durMs = dur)
    }
}

/** Replaces the AI script with the user's own pasted text. It counts as approved, so the next steps work at once. */
fun ShortProject.withManualScript(raw: String, newTitle: String): ShortProject {
    val scenes = manualScenes(raw)
    val text = raw.trim()
    val tagWords = (this.category.lowercase().replace(" ", "") + " " + this.topic.lowercase())
        .split(Regex("\\s+")).filter { it.length > 2 }.distinct()
    val tags = this.tags.ifEmpty { (listOf("shorts", "viral") + tagWords).filter { it.isNotBlank() }.distinct() }
    val st = Stage.values().associateWith { if (it == Stage.SCRIPT) StageStatus.DONE else StageStatus.PENDING }
    return copy(
        title = newTitle.trim().ifBlank { this.title.ifBlank { text.take(45) } }.take(95),
        hook = scenes.firstOrNull()?.text?.take(40).orEmpty(),
        description = this.description.ifBlank { "Watch till the end!\n\n" + tags.joinToString(" ") { "#$it" } },
        tags = tags,
        scenes = scenes,
        scriptApproved = true,
        status = st,
        errors = emptyMap(),
        editPath = null,
        finalPath = null,
        finalSec = 0L,
        approved = false,
        credits = emptyList()
    )
}

/** Marks [stage] and everything after it as not done, and drops what depended on it. */
fun ShortProject.resetFrom(stage: Stage): ShortProject {
    val st = status.toMutableMap()
    Stage.values().forEach { if (it.ordinal >= stage.ordinal) st[it] = StageStatus.PENDING }
    return copy(
        status = st,
        scenes = if (stage.ordinal <= Stage.VOICE.ordinal) scenes.map { it.copy(voice = null, durMs = 0L) } else scenes,
        editPath = if (stage.ordinal <= Stage.EDIT.ordinal) null else editPath,
        finalPath = if (stage.ordinal <= Stage.SUBTITLES.ordinal) null else finalPath,
        finalSec = if (stage.ordinal <= Stage.SUBTITLES.ordinal) 0L else finalSec,
        approved = false
    )
}

class ShortsStore(context: Context) {
    val root: File = File(context.filesDir, "shorts").apply { mkdirs() }
    private val file = File(root, "projects.json")

    fun dirFor(id: String): File = File(root, id).apply { mkdirs() }

    @Synchronized
    fun load(): List<ShortProject> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun save(list: List<ShortProject>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        file.writeText(arr.toString())
    }

    private inline fun <reified T : Enum<T>> enumOf(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default

    private fun toJson(p: ShortProject): JSONObject {
        val scenes = JSONArray()
        p.scenes.forEach { s ->
            val o = JSONObject().put("text", s.text).put("visual", s.visual)
                .put("voice", s.voice ?: JSONObject.NULL).put("durMs", s.durMs).put("locked", s.locked)
            s.media?.let {
                o.put("mediaKind", it.kind.name).put("mediaUri", it.uri).put("mediaStart", it.startMs)
            }
            scenes.put(o)
        }
        val status = JSONObject()
        p.status.forEach { (k, v) -> status.put(k.name, v.name) }
        val errors = JSONObject()
        p.errors.forEach { (k, v) -> errors.put(k.name, v) }
        return JSONObject()
            .put("id", p.id).put("topic", p.topic).put("category", p.category).put("targetSec", p.targetSec)
            .put("language", p.language.name).put("tone", p.tone.name).put("voiceType", p.voiceType.name)
            .put("engine", p.engine.name).put("footage", p.footage.name)
            .put("title", p.title).put("hook", p.hook).put("description", p.description)
            .put("tags", JSONArray(p.tags)).put("scenes", scenes).put("scriptApproved", p.scriptApproved)
            .put("status", status).put("errors", errors).put("voiceSpeed", p.voiceSpeed.toDouble())
            .put("editPath", p.editPath ?: JSONObject.NULL).put("finalPath", p.finalPath ?: JSONObject.NULL)
            .put("finalSec", p.finalSec).put("scheduledAt", p.scheduledAt ?: JSONObject.NULL)
            .put("approved", p.approved).put("createdAt", p.createdAt).put("credits", JSONArray(p.credits))
    }

    private fun fromJson(o: JSONObject): ShortProject {
        val scenesArr = o.optJSONArray("scenes") ?: JSONArray()
        val scenes = (0 until scenesArr.length()).map { i ->
            val s = scenesArr.getJSONObject(i)
            val media = if (s.has("mediaUri")) {
                SceneMedia(enumOf(s.optString("mediaKind"), MediaKind.IMAGE), s.getString("mediaUri"), s.optLong("mediaStart"))
            } else null
            ShortScene(
                text = s.optString("text"),
                visual = s.optString("visual"),
                media = media,
                voice = if (s.isNull("voice")) null else s.optString("voice"),
                durMs = s.optLong("durMs"),
                locked = s.optBoolean("locked")
            )
        }
        val tagsArr = o.optJSONArray("tags") ?: JSONArray()
        val statusObj = o.optJSONObject("status") ?: JSONObject()
        val errorsObj = o.optJSONObject("errors") ?: JSONObject()
        val status = Stage.values().associateWith { st ->
            enumOf(statusObj.optString(st.name), StageStatus.PENDING).let {
                if (it == StageStatus.PROCESSING) StageStatus.PENDING else it
            }
        }
        val errors = Stage.values().filter { errorsObj.has(it.name) }.associateWith { errorsObj.getString(it.name) }
        return ShortProject(
            id = o.getString("id"),
            topic = o.optString("topic"),
            category = o.optString("category"),
            targetSec = o.optInt("targetSec", 30),
            language = enumOf(o.optString("language"), StudioLang.ENGLISH),
            tone = enumOf(o.optString("tone"), Tone.STORYTELLING),
            voiceType = enumOf(o.optString("voiceType"), VoiceType.MALE_DEEP),
            engine = enumOf(o.optString("engine"), VoiceEngine.GEMINI),
            footage = enumOf(o.optString("footage"), FootageMode.AI_IMAGES),
            title = o.optString("title"),
            hook = o.optString("hook"),
            description = o.optString("description"),
            tags = (0 until tagsArr.length()).map { tagsArr.getString(it) },
            scenes = scenes,
            scriptApproved = o.optBoolean("scriptApproved"),
            status = status,
            errors = errors,
            voiceSpeed = o.optDouble("voiceSpeed", 1.0).toFloat(),
            editPath = if (o.isNull("editPath")) null else o.optString("editPath"),
            finalPath = if (o.isNull("finalPath")) null else o.optString("finalPath"),
            finalSec = o.optLong("finalSec"),
            scheduledAt = if (o.isNull("scheduledAt")) null else o.optLong("scheduledAt"),
            approved = o.optBoolean("approved"),
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            credits = (o.optJSONArray("credits") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) } }
        )
    }
}
