package com.haris.clipai.chat

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class ChatException(message: String) : Exception(message)

/**
 * Reads a chat log the user exported from their own Twitch broadcast
 * (JSON from tools like TwitchDownloader, or a text file with [h:mm:ss] time stamps)
 * and turns it into message counts per time window.
 */
object ChatActivity {
    private val KEYS = listOf("content_offset_seconds", "offset_seconds", "time_in_seconds", "offset", "timestamp_seconds")

    fun parse(context: Context, uri: Uri): List<Double> {
        val text = context.contentResolver.openInputStream(uri)?.use {
            it.bufferedReader(Charsets.UTF_8).readText()
        } ?: throw ChatException("Cannot open the file")
        if (text.length > 80_000_000) throw ChatException("This chat file is too large")

        val out = ArrayList<Double>()
        val trimmed = text.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                val arr: JSONArray? = if (trimmed.startsWith("[")) JSONArray(trimmed) else {
                    val root = JSONObject(trimmed)
                    root.optJSONArray("comments") ?: root.optJSONArray("messages")
                }
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        for (k in KEYS) {
                            if (o.has(k)) {
                                out.add(o.optDouble(k))
                                break
                            }
                        }
                    }
                }
            } catch (e: JSONException) {
                throw ChatException("The file is not valid JSON")
            }
        } else {
            val re = Regex("""^\s*\[?(?:(\d{1,2}):)?(\d{1,2}):(\d{2})\]?""")
            for (line in text.lineSequence()) {
                val m = re.find(line) ?: continue
                val h = m.groupValues[1].toIntOrNull() ?: 0
                val mi = m.groupValues[2].toIntOrNull() ?: continue
                val s = m.groupValues[3].toIntOrNull() ?: continue
                out.add(h * 3600.0 + mi * 60 + s)
            }
        }
        val clean = out.filter { !it.isNaN() && it >= 0 }
        if (clean.size < 10) {
            throw ChatException("Could not find chat time stamps in this file. Use a JSON export of your own VOD chat or a text log with [h:mm:ss] times.")
        }
        return clean
    }

    /** Message counts per window, aligned with the audio loudness windows. */
    fun windows(seconds: List<Double>, windowMs: Int, n: Int): FloatArray {
        val counts = FloatArray(n)
        for (s in seconds) {
            val idx = (s * 1000.0 / windowMs).toInt()
            if (idx in 0 until n) counts[idx] += 1f
        }
        return counts
    }
}
