package com.haris.clipai.captions

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class CaptionStore(context: Context) {
    private val dir = File(context.filesDir, "captions").apply { mkdirs() }

    private fun fileFor(id: String) = File(dir, "$id.json")

    fun load(projectId: String): CaptionDoc? {
        val f = fileFor(projectId)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            val arr = o.getJSONArray("words")
            val words = (0 until arr.length()).map { i ->
                val w = arr.getJSONObject(i)
                CaptionWord(w.getString("t"), w.getLong("s"), w.getLong("e"))
            }
            CaptionDoc(
                projectId = projectId,
                language = o.optString("language", "auto"),
                model = o.optString("model", ""),
                rangeStartMs = o.getLong("rangeStartMs"),
                rangeEndMs = o.getLong("rangeEndMs"),
                offsetMs = o.optLong("offsetMs", 0L),
                words = words
            )
        } catch (e: Exception) {
            null
        }
    }

    fun save(doc: CaptionDoc) {
        val arr = JSONArray()
        doc.words.forEach { w ->
            arr.put(JSONObject().put("t", w.text).put("s", w.startMs).put("e", w.endMs))
        }
        val o = JSONObject()
            .put("language", doc.language)
            .put("model", doc.model)
            .put("rangeStartMs", doc.rangeStartMs)
            .put("rangeEndMs", doc.rangeEndMs)
            .put("offsetMs", doc.offsetMs)
            .put("words", arr)
        fileFor(doc.projectId).writeText(o.toString())
    }

    fun delete(projectId: String) {
        fileFor(projectId).delete()
    }
}
