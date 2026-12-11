package com.haris.clipai.upload

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.haris.clipai.net.Http
import com.haris.clipai.net.HttpException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class UploadMeta(
    val title: String,
    val description: String,
    val tags: List<String>,
    /** private, unlisted or public */
    val privacy: String,
    /** ISO-8601 UTC time for YouTube to publish a private upload, or null */
    val publishAtIso: String?
)

/** Resumable-session upload with the official YouTube Data API (videos.insert). */
object YouTubeUploader {

    fun upload(
        context: Context,
        accessToken: String,
        uri: Uri,
        meta: UploadMeta,
        onProgress: (Float) -> Unit,
        isActive: () -> Boolean
    ): String {
        val resolver = context.contentResolver
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) size = c.getLong(0)
        }
        if (size <= 0) size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
        if (size <= 0) throw IOException("Could not read the video file")

        val location = openSession(accessToken, meta, size)

        val put = URL(location).openConnection() as HttpURLConnection
        try {
            put.requestMethod = "PUT"
            put.doOutput = true
            put.setFixedLengthStreamingMode(size)
            put.connectTimeout = 30_000
            put.readTimeout = 180_000
            put.setRequestProperty("Content-Type", "video/mp4")
            val input = resolver.openInputStream(uri) ?: throw IOException("Could not open the video file")
            input.use { ins ->
                put.outputStream.use { out ->
                    val buf = ByteArray(256 * 1024)
                    var sent = 0L
                    while (true) {
                        if (!isActive()) throw CancellationException("cancelled")
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        onProgress((sent.toFloat() / size).coerceIn(0f, 1f))
                    }
                }
            }
            val code = put.responseCode
            val resp = Http.readBody(put, code)
            if (code !in 200..201) throw HttpException(code, Http.errorMessage(resp, code))
            return JSONObject(resp).getString("id")
        } finally {
            put.disconnect()
        }
    }

    private fun openSession(accessToken: String, meta: UploadMeta, size: Long): String {
        val snippet = JSONObject()
            .put("title", meta.title.take(100))
            .put("description", meta.description.take(4900))
            .put("tags", JSONArray(meta.tags))
            .put("categoryId", "20")
        val status = JSONObject()
            .put("privacyStatus", meta.privacy)
            .put("selfDeclaredMadeForKids", false)
        meta.publishAtIso?.let { status.put("publishAt", it) }
        val body = JSONObject().put("snippet", snippet).put("status", status)
            .toString().toByteArray(Charsets.UTF_8)

        val c = URL("https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status")
            .openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 30_000
            c.readTimeout = 30_000
            c.setRequestProperty("Authorization", "Bearer $accessToken")
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.setRequestProperty("X-Upload-Content-Length", size.toString())
            c.setRequestProperty("X-Upload-Content-Type", "video/mp4")
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code != 200) throw HttpException(code, Http.errorMessage(Http.readBody(c, code), code))
            return c.getHeaderField("Location") ?: throw IOException("YouTube did not return an upload address")
        } finally {
            c.disconnect()
        }
    }
}
