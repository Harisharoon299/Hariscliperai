package com.haris.clipai.net

import android.app.Application
import android.net.Uri
import com.haris.clipai.data.VideoImporter
import com.haris.clipai.data.VideoProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.UUID

sealed interface LinkState {
    object Idle : LinkState
    data class Working(val stage: String, val progress: Float?) : LinkState
    data class Done(val name: String) : LinkState
    data class Failed(val message: String) : LinkState
}

/**
 * Downloads a video from a direct https file link (or a Dropbox / Google Drive share link to
 * your own file) and imports it. Pages of YouTube, TikTok, Instagram, Twitch, Facebook and X
 * are refused on purpose: their terms do not allow downloading from them.
 */
class LinkImporter(
    private val app: Application,
    private val scope: CoroutineScope,
    private val onProject: suspend (VideoProject) -> Unit
) {
    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()
    private var job: Job? = null

    private val blockedHosts = listOf(
        "youtube.com", "youtu.be", "tiktok.com", "instagram.com", "facebook.com", "fb.watch",
        "twitch.tv", "twitter.com", "x.com"
    )

    private fun normalize(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) throw IllegalArgumentException("Paste a link first.")
        if (text.startsWith("http://")) throw IllegalArgumentException("Please use an https:// link.")
        if (!text.startsWith("https://")) throw IllegalArgumentException("The link must start with https://")
        val host = try {
            URL(text).host.lowercase()
        } catch (e: Exception) {
            throw IllegalArgumentException("That does not look like a valid link.")
        }
        if (blockedHosts.any { host == it || host.endsWith(".$it") }) {
            throw IllegalArgumentException(
                "Videos cannot be downloaded from this site: its terms do not allow it, and the video belongs " +
                    "to its creator. Download your own video from your account (YouTube Studio, Twitch Creator " +
                    "Dashboard), then use \"Choose videos\" to import the file."
            )
        }
        if (host.endsWith("dropbox.com")) {
            return if (text.contains("dl=0")) text.replace("dl=0", "dl=1")
            else if (text.contains("dl=1")) text
            else text + (if (text.contains("?")) "&dl=1" else "?dl=1")
        }
        if (host == "drive.google.com") {
            val m = Regex("/file/d/([^/?]+)").find(text)
            if (m != null) return "https://drive.google.com/uc?export=download&id=${m.groupValues[1]}"
        }
        return text
    }

    fun start(raw: String) {
        if (_state.value is LinkState.Working) return
        job = scope.launch {
            var file: File? = null
            try {
                val url = normalize(raw)
                _state.value = LinkState.Working("Connecting", null)
                val (f, name) = withContext(Dispatchers.IO) {
                    download(url, { isActive }) { p -> _state.value = LinkState.Working("Downloading", p) }
                }
                file = f
                _state.value = LinkState.Working("Checking the video", null)
                val project = withContext(Dispatchers.IO) {
                    VideoImporter.importVideo(app, Uri.fromFile(f)) { }
                }.copy(ownsCopy = true, name = name)
                onProject(project)
                _state.value = LinkState.Done(name)
            } catch (e: CancellationException) {
                file?.delete()
                _state.value = LinkState.Idle
                throw e
            } catch (e: IllegalArgumentException) {
                _state.value = LinkState.Failed(e.message ?: "Invalid link")
            } catch (e: VideoImporter.ImportException) {
                file?.delete()
                _state.value = LinkState.Failed(
                    (e.message ?: "The file is not a usable video") +
                        ". Make sure the link points straight to a video file."
                )
            } catch (e: IOException) {
                file?.delete()
                _state.value = LinkState.Failed(e.message ?: "Download failed")
            } catch (e: Exception) {
                file?.delete()
                _state.value = LinkState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun download(urlStr: String, isActive: () -> Boolean, onProgress: (Float?) -> Unit): Pair<File, String> {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) HarisClipAI")
        try {
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("The server answered HTTP $code. The link may be private or expired.")
            }
            val type = (conn.contentType ?: "").lowercase()
            if (type.startsWith("text/html") || type.startsWith("text/plain") || type.startsWith("application/json")) {
                throw IOException(
                    "This link opens a web page, not a video file. Use a direct link to the video file " +
                        "(for example ending in .mp4)."
                )
            }
            val total = conn.contentLengthLong
            val dir = File(app.filesDir, "imports").apply { mkdirs() }
            if (total > 0 && dir.usableSpace < total + 50L * 1024 * 1024) {
                throw IOException("Not enough free storage for this video.")
            }
            val name = fileName(conn, urlStr)
            val ext = name.substringAfterLast('.', "mp4").take(5)
            val dest = File(dir, "${UUID.randomUUID()}.$ext")
            try {
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(128 * 1024)
                        var done = 0L
                        var last = 0L
                        while (true) {
                            if (!isActive()) throw CancellationException("cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - last > 250) {
                                last = now
                                onProgress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                dest.delete()
                throw e
            }
            return dest to name
        } finally {
            conn.disconnect()
        }
    }

    private fun fileName(conn: HttpURLConnection, url: String): String {
        val cd = conn.getHeaderField("Content-Disposition")
        if (cd != null) {
            val m = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?").find(cd)
            if (m != null) {
                val n = try {
                    URLDecoder.decode(m.groupValues[1], "UTF-8")
                } catch (e: Exception) {
                    m.groupValues[1]
                }
                if (n.isNotBlank()) return n
            }
        }
        val last = Uri.parse(url).lastPathSegment ?: ""
        return if (last.contains('.')) last else "video.mp4"
    }

    fun cancel() {
        job?.cancel()
        _state.value = LinkState.Idle
    }

    fun dismiss() {
        if (_state.value !is LinkState.Working) _state.value = LinkState.Idle
    }
}
