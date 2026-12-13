package com.haris.clipai.studio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class StudioLang(val label: String, val promptName: String, val tag: String, val country: String) {
    ENGLISH("English", "English", "en", "US"),
    ROMAN("Roman Urdu", "Urdu written in English letters (Roman Urdu), natural spoken style", "en", "IN"),
    URDU("Urdu", "Urdu in Arabic script", "ur", "PK"),
    HINDI("Hindi", "Hindi in Devanagari script", "hi", "IN");

    fun locale(): Locale = Locale(tag, country)
}

enum class VisualMode(val label: String) {
    GAMEPLAY("My gameplay"),
    STOCK("Stock footage"),
    MIX("Mix")
}

data class StudioOptions(
    val count: Int,
    val language: StudioLang,
    val visuals: VisualMode,
    val topic: String
)

data class StudioShort(
    val id: String,
    val topic: String,
    val title: String,
    val hook: String,
    val description: String,
    val tags: List<String>,
    val script: String,
    val filePath: String,
    val durationSec: Long,
    val createdAt: Long,
    val language: String
)

class StudioStore(context: Context) {
    val dir: File = File(context.filesDir, "studio").apply { mkdirs() }
    private val file = File(dir, "shorts.json")

    @Synchronized
    fun load(): List<StudioShort> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val tagsArr = o.optJSONArray("tags") ?: JSONArray()
                StudioShort(
                    id = o.getString("id"),
                    topic = o.optString("topic"),
                    title = o.optString("title"),
                    hook = o.optString("hook"),
                    description = o.optString("description"),
                    tags = (0 until tagsArr.length()).map { tagsArr.getString(it) },
                    script = o.optString("script"),
                    filePath = o.getString("filePath"),
                    durationSec = o.optLong("durationSec"),
                    createdAt = o.optLong("createdAt"),
                    language = o.optString("language")
                )
            }.filter { File(it.filePath).exists() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun save(list: List<StudioShort>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(
                JSONObject()
                    .put("id", s.id).put("topic", s.topic).put("title", s.title).put("hook", s.hook)
                    .put("description", s.description).put("tags", JSONArray(s.tags))
                    .put("script", s.script).put("filePath", s.filePath)
                    .put("durationSec", s.durationSec).put("createdAt", s.createdAt)
                    .put("language", s.language)
            )
        }
        file.writeText(arr.toString())
    }
}
