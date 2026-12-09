package com.haris.clipai.ai

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class WhisperModel(
    val label: String,
    val fileName: String,
    val sizeLabel: String,
    val note: String
) {
    TINY("Tiny", "ggml-tiny.bin", "75 MB", "Fastest, rough accuracy (weak for Urdu/Hindi)"),
    BASE("Base", "ggml-base.bin", "142 MB", "Good balance, recommended"),
    SMALL("Small", "ggml-small.bin", "466 MB", "Best accuracy, slow, needs 3 GB+ RAM");

    val url: String get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"
}

/** Downloads (with resume) and stores Whisper model files in app-private storage. */
class ModelManager(private val app: Application) {

    private val dir: File get() = File(app.filesDir, "models").apply { mkdirs() }

    fun file(model: WhisperModel) = File(dir, model.fileName)

    fun isReady(model: WhisperModel): Boolean {
        val f = file(model)
        return f.exists() && f.length() > 10_000_000L
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun deleteAll() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Real byte-level progress. Throws IOException with a readable message on failure. */
    suspend fun download(model: WhisperModel, onProgress: (fraction: Float, megabytes: Long) -> Unit) {
        withContext(Dispatchers.IO) {
            val part = File(dir, model.fileName + ".part")
            val dest = file(model)
            var existing = if (part.exists()) part.length() else 0L

            val conn = URL(model.url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
            try {
                conn.connect()
                val code = conn.responseCode
                if (code == 416) {
                    part.delete()
                    throw IOException("Download state was reset, please tap Generate again")
                }
                if (code != 200 && code != 206) throw IOException("Server returned HTTP $code")
                val append = code == 206
                if (!append) existing = 0L
                val length = conn.contentLengthLong
                val total = if (length > 0) existing + length else -1L

                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = existing
                        var lastReport = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 250) {
                                lastReport = now
                                val frac = if (total > 0) (done.toFloat() / total) else 0f
                                onProgress(frac.coerceIn(0f, 1f), done / (1024 * 1024))
                            }
                        }
                    }
                }
                if (part.length() < 10_000_000L || looksLikeHtml(part)) {
                    part.delete()
                    throw IOException("Downloaded file is not a valid model")
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) throw IOException("Could not save the model file")
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun looksLikeHtml(f: File): Boolean = try {
        f.inputStream().use { it.read() == '<'.code }
    } catch (e: IOException) {
        false
    }
}
