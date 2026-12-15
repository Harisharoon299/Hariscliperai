package com.haris.clipai.studio

import com.haris.clipai.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

/** Google Gemini with the user's own free key. Throws on any problem. */
object GeminiClient {
    @Volatile private var failedModel: String? = null
    @Volatile private var replacement: String? = null

    private fun call(key: String, model: String, prompt: String): JSONObject {
        val body = JSONObject().put(
            "contents",
            JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
        ).toString()
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${enc(model)}:generateContent?key=${enc(key)}"
        val resp = Http.post(url, body, "application/json", timeoutMs = 90_000)
        val text = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
        val a = text.indexOf('{')
        val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) throw IOException("The AI answer was not in the expected format.")
        return JSONObject(text.substring(a, b + 1))
    }

    /** Uses the configured model; if Google says it is retired, switches to the newest Flash model. */
    fun generateJson(key: String, model: String, prompt: String): JSONObject {
        val first = if (failedModel == model && replacement != null) replacement!! else model
        try {
            return call(key, first, prompt)
        } catch (e: com.haris.clipai.net.HttpException) {
            val msg = e.message ?: ""
            val retired = e.code == 404 || msg.contains("no longer available", true) ||
                msg.contains("not found", true) || msg.contains("not supported", true)
            if (!retired) throw e
            val next = pickModel(key) ?: throw e
            if (next == first) throw e
            failedModel = model
            replacement = next
            return call(key, next, prompt)
        }
    }

    /** Asks Google which models this key can use and picks the newest plain "gemini-N-flash". */
    private fun pickModel(key: String): String? {
        val json = Http.getJson("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200&key=${enc(key)}")
        val arr = json.optJSONArray("models") ?: return null
        val plain = Regex("^gemini-(\\d+(?:\\.\\d+)?)-flash$")
        val ok = ArrayList<Pair<Double, String>>()
        val loose = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val name = m.optString("name").removePrefix("models/")
            val methods = m.optJSONArray("supportedGenerationMethods") ?: continue
            val canGenerate = (0 until methods.length()).any { methods.getString(it) == "generateContent" }
            if (!canGenerate) continue
            val match = plain.find(name)
            if (match != null) ok.add(match.groupValues[1].toDouble() to name)
            else if (name.contains("flash") && listOf("image", "tts", "live", "audio", "embed").none { name.contains(it) }) {
                loose.add(name)
            }
        }
        return ok.maxByOrNull { it.first }?.second ?: loose.firstOrNull()
    }
}

/** Free stock videos from Pexels (free commercial use, API key is free). */
object PexelsClient {
    data class Clip(val url: String, val durationSec: Int)

    fun search(key: String, query: String, minSeconds: Int): List<Clip> {
        val url = "https://api.pexels.com/videos/search?query=${enc(query)}&orientation=portrait&size=medium&per_page=10"
        val json = JSONObject(Http.get(url, mapOf("Authorization" to key)))
        val videos = json.optJSONArray("videos") ?: return emptyList()
        val out = ArrayList<Clip>()
        for (i in 0 until videos.length()) {
            val v = videos.getJSONObject(i)
            val dur = v.optInt("duration")
            if (dur < minSeconds) continue
            val files = v.optJSONArray("video_files") ?: continue
            var bestUrl: String? = null
            var bestW = 0
            for (j in 0 until files.length()) {
                val f = files.getJSONObject(j)
                val w = f.optInt("width")
                val h = f.optInt("height")
                if (f.optString("file_type") == "video/mp4" && h > w && w in 540..1080 && w > bestW) {
                    bestW = w
                    bestUrl = f.optString("link")
                }
            }
            if (bestUrl != null) out.add(Clip(bestUrl, dur))
        }
        return out
    }

    /** Downloads with a 40 MB safety cap. */
    fun download(url: String, dest: File, isActive: () -> Boolean) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode !in 200..299) throw IOException("Stock video download failed (HTTP ${conn.responseCode})")
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        if (!isActive()) throw kotlinx.coroutines.CancellationException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 40L * 1024 * 1024) throw IOException("Stock video is too large")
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
}

/** Free stock videos from Pixabay (free API key, free to use). Alternative to Pexels. */
object PixabayClient {
    fun search(key: String, query: String, minSeconds: Int): List<PexelsClient.Clip> {
        val url = "https://pixabay.com/api/videos/?key=${enc(key)}&q=${enc(query)}&per_page=10&safesearch=true"
        val hits = JSONObject(Http.get(url)).optJSONArray("hits") ?: return emptyList()
        val out = ArrayList<PexelsClient.Clip>()
        for (i in 0 until hits.length()) {
            val h = hits.getJSONObject(i)
            val dur = h.optInt("duration")
            if (dur < minSeconds) continue
            val vids = h.optJSONObject("videos") ?: continue
            val link = listOf("medium", "small", "large", "tiny").map { vids.optJSONObject(it)?.optString("url").orEmpty() }
                .firstOrNull { it.isNotBlank() } ?: continue
            out.add(PexelsClient.Clip(link, dur))
        }
        return out
    }
}

/** Works out the hour (Pakistan time) when this channel's recent videos got the most views. */
object PostingTime {
    fun bestHourPkt(accessToken: String): Int? {
        val h = mapOf("Authorization" to "Bearer $accessToken")
        val ch = Http.getJson("https://www.googleapis.com/youtube/v3/channels?part=contentDetails&mine=true", h)
        val uploads = ch.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("contentDetails")
            ?.optJSONObject("relatedPlaylists")?.optString("uploads").orEmpty()
        if (uploads.isBlank()) return null
        val pl = Http.getJson(
            "https://www.googleapis.com/youtube/v3/playlistItems?part=contentDetails&maxResults=50&playlistId=${enc(uploads)}", h
        )
        val items = pl.optJSONArray("items") ?: return null
        val ids = (0 until items.length()).mapNotNull {
            items.getJSONObject(it).optJSONObject("contentDetails")?.optString("videoId")?.takeIf { id -> id.isNotBlank() }
        }
        if (ids.size < 5) return null
        val vids = Http.getJson(
            "https://www.googleapis.com/youtube/v3/videos?part=snippet,statistics&id=${enc(ids.joinToString(","))}", h
        )
        val arr = vids.optJSONArray("items") ?: return null
        val weights = LongArray(24)
        val zone = java.time.ZoneId.of("Asia/Karachi")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val at = o.optJSONObject("snippet")?.optString("publishedAt").orEmpty()
            val views = o.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull() ?: 0L
            try {
                val hour = java.time.Instant.parse(at).atZone(zone).hour
                weights[hour] += views + 1
            } catch (e: Exception) {
            }
        }
        val best = weights.indices.maxByOrNull { weights[it] } ?: return null
        return if (weights[best] > 0) best else null
    }
}

/** Reads the signed-in YouTube channel's best videos so new shorts follow what already works. */
object ChannelInsights {
    fun topTitles(accessToken: String): List<String> {
        val h = mapOf("Authorization" to "Bearer $accessToken")
        val ch = Http.getJson("https://www.googleapis.com/youtube/v3/channels?part=contentDetails&mine=true", h)
        val uploads = ch.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("contentDetails")
            ?.optJSONObject("relatedPlaylists")?.optString("uploads").orEmpty()
        if (uploads.isBlank()) return emptyList()
        val pl = Http.getJson(
            "https://www.googleapis.com/youtube/v3/playlistItems?part=contentDetails&maxResults=50&playlistId=${enc(uploads)}", h
        )
        val items = pl.optJSONArray("items") ?: return emptyList()
        val ids = (0 until items.length()).mapNotNull {
            items.getJSONObject(it).optJSONObject("contentDetails")?.optString("videoId")?.takeIf { id -> id.isNotBlank() }
        }
        if (ids.isEmpty()) return emptyList()
        val vids = Http.getJson(
            "https://www.googleapis.com/youtube/v3/videos?part=snippet,statistics&id=${enc(ids.joinToString(","))}", h
        )
        val arr = vids.optJSONArray("items") ?: return emptyList()
        val scored = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val views = o.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull() ?: 0L
            o.optJSONObject("snippet")?.optString("title").orEmpty() to views
        }.filter { it.first.isNotBlank() }
        return scored.sortedByDescending { it.second }.take(8).map { it.first }
    }
}
