package com.haris.clipai.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Persists the project list as a small JSON file in app-private storage. */
class ProjectStore(context: Context) {
    private val file = File(context.filesDir, "projects.json")
    private val tmp = File(context.filesDir, "projects.json.tmp")

    @Synchronized
    fun load(): List<VideoProject> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                VideoProject(
                    id = o.getString("id"),
                    uri = o.getString("uri"),
                    name = o.getString("name"),
                    durationMs = o.getLong("durationMs"),
                    width = o.getInt("width"),
                    height = o.getInt("height"),
                    sizeBytes = o.getLong("sizeBytes"),
                    importedAt = o.getLong("importedAt"),
                    ownsCopy = o.optBoolean("ownsCopy", false)
                )
            }
        } catch (e: Exception) {
            // Keep a copy of the broken file, so the next save cannot silently erase it.
            try {
                val bad = File(file.parentFile, "projects.json.bad")
                if (bad.exists()) bad.delete()
                file.renameTo(bad)
            } catch (ignored: Exception) {
            }
            emptyList()
        }
    }

    @Synchronized
    fun save(projects: List<VideoProject>) {
        val arr = JSONArray()
        projects.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("uri", p.uri)
                    .put("name", p.name)
                    .put("durationMs", p.durationMs)
                    .put("width", p.width)
                    .put("height", p.height)
                    .put("sizeBytes", p.sizeBytes)
                    .put("importedAt", p.importedAt)
                    .put("ownsCopy", p.ownsCopy)
            )
        }
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString())
            tmp.delete()
        }
    }
}
