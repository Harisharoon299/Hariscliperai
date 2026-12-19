package com.haris.clipai.shorts

import android.app.Application
import android.media.MediaMetadataRetriever
import android.util.Base64
import com.haris.clipai.data.Integrations
import com.haris.clipai.net.Http
import com.haris.clipai.net.HttpException
import com.haris.clipai.studio.StudioLang
import com.haris.clipai.studio.TtsSynth
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

/** True when the request failed because the internet/DNS was not reachable (not an API error). */
internal fun isNetworkError(e: Throwable): Boolean {
    var c: Throwable? = e
    var depth = 0
    while (c != null && depth < 6) {
        if (c is java.net.UnknownHostException || c is java.net.ConnectException ||
            c is java.net.NoRouteToHostException || c is java.net.SocketTimeoutException
        ) return true
        val m = (c.message ?: "").lowercase()
        if (m.contains("unable to resolve host") || m.contains("no address associated with hostname") ||
            m.contains("failed to connect") || m.contains("network is unreachable") ||
            m.contains("timed out") || m.contains("could not reach")
        ) return true
        c = c.cause
        depth++
    }
    return false
}

fun audioDurationMs(file: File): Long {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(file.absolutePath)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (e: Exception) {
        0L
    } finally {
        r.release()
    }
}

/** Natural voices from Google Gemini (free key). One request for the whole narration. */
object GeminiTts {
    @Volatile private var model: String? = null

    fun synth(key: String, voice: String, prompt: String): Pair<ByteArray, Int> {
        var last: Exception? = null
        for (attempt in 0 until 3) {
            try {
                return synthOnce(key, voice, prompt)
            } catch (e: HttpException) {
                last = e
                val m = (e.message ?: "").lowercase()
                if (e.code == 429) {
                    // The free Gemini voice allows only about 10 requests a day. A daily limit
                    // cannot be fixed by waiting a few seconds, so tell the user at once.
                    if (m.contains("per day") || m.contains("perday") || m.contains("daily")) {
                        throw IOException(
                            "The free Gemini voice limit for today is used up (about 10 videos a day). " +
                                "It resets at 1:00 PM Pakistan time. For unlimited natural human voice, " +
                                "add a free ElevenLabs key in Settings, or pick Phone voice now."
                        )
                    }
                    // A per-minute limit: wait the time Google asks for, then try once more.
                    if (attempt >= 1) break
                    val asked = Regex("retry in ([0-9.]+)s").find(m)?.groupValues?.get(1)?.toDoubleOrNull()
                    val waitMs = (((asked ?: 12.0).coerceIn(3.0, 40.0)) * 1000).toLong() + 1000L
                    Thread.sleep(waitMs)
                    continue
                }
                if (e.code == 503 || m.contains("high demand") || m.contains("overloaded") || m.contains("try again")) {
                    Thread.sleep(3000L * (attempt + 1))
                    continue
                }
                throw e
            } catch (e: IOException) {
                last = e
                // DNS or connection can fail for a second when the network changes. Try again.
                if (!isNetworkError(e)) throw e
                Thread.sleep(2000L * (attempt + 1))
            }
        }
        if ((last as? HttpException)?.code == 429) {
            throw IOException(
                "Gemini voice is busy right now (free limit). Wait a minute and try again, " +
                    "or use ElevenLabs / Phone voice."
            )
        }
        if (last != null && last !is HttpException && isNetworkError(last!!)) {
            throw IOException("Could not reach Google Gemini. Check your internet and try again, or pick Phone voice.")
        }
        throw last ?: IOException("Gemini voice is busy. Try again in a minute.")
    }

    private fun synthOnce(key: String, voice: String, prompt: String): Pair<ByteArray, Int> {
        val m = model ?: pickModel(key) ?: "gemini-2.5-flash-preview-tts"
        try {
            return call(key, m, voice, prompt)
        } catch (e: HttpException) {
            val msg = e.message ?: ""
            val retired = e.code == 404 || msg.contains("no longer", true) ||
                msg.contains("not found", true) || msg.contains("not supported", true)
            if (!retired) throw e
            val next = pickModel(key) ?: throw e
            if (next == m) throw e
            return call(key, next, voice, prompt)
        }
    }

    private fun call(key: String, m: String, voice: String, prompt: String): Pair<ByteArray, Int> {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))
                        )
                    )
            ).toString()
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${enc(m)}:generateContent?key=${enc(key)}"
        val resp = JSONObject(Http.post(url, body, "application/json", timeoutMs = 180_000))
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        val part = parts?.optJSONObject(0) ?: throw IOException("Gemini returned no audio. Try again.")
        val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            ?: throw IOException("Gemini returned no audio. Try again.")
        val pcm = Base64.decode(inline.getString("data"), Base64.DEFAULT)
        val mime = inline.optString("mimeType", inline.optString("mime_type", ""))
        val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
        model = m
        return pcm to rate
    }

    private fun pickModel(key: String): String? {
        val json = Http.getJson("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200&key=${enc(key)}")
        val arr = json.optJSONArray("models") ?: return null
        val names = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val mo = arr.getJSONObject(i)
            val name = mo.optString("name").removePrefix("models/")
            val methods = mo.optJSONArray("supportedGenerationMethods") ?: continue
            val can = (0 until methods.length()).any { methods.getString(it) == "generateContent" }
            if (can && name.contains("tts")) names.add(name)
        }
        return names.filter { it.contains("flash") }.maxOrNull() ?: names.maxOrNull()
    }
}

/** Optional ElevenLabs voices (your own key; the free plan has a monthly character quota). */
object ElevenLabs {
    fun voices(key: String): List<Pair<String, String>> {
        val json = Http.getJson("https://api.elevenlabs.io/v1/voices", mapOf("xi-api-key" to key))
        val arr = json.optJSONArray("voices") ?: return emptyList()
        return (0 until arr.length()).map {
            val v = arr.getJSONObject(it)
            v.getString("voice_id") to v.optString("name", "Voice")
        }
    }

    fun synth(key: String, voiceId: String, text: String, speed: Float): ByteArray {
        val body = JSONObject()
            .put("text", text)
            .put("model_id", "eleven_multilingual_v2")
            .put(
                "voice_settings",
                JSONObject().put("stability", 0.5).put("similarity_boost", 0.8).put("style", 0.35)
                    .put("use_speaker_boost", true).put("speed", speed.coerceIn(0.7f, 1.2f).toDouble())
            ).toString()
        return Http.postBytes(
            "https://api.elevenlabs.io/v1/text-to-speech/${enc(voiceId)}?output_format=mp3_44100_128",
            body, mapOf("xi-api-key" to key, "Accept" to "audio/mpeg")
        )
    }
}

object Wav {
    /**
     * Changes the speed of mono 16-bit audio without changing its pitch (WSOLA).
     * The Gemini voice is generated at normal speed and then stretched to the chosen speed.
     */
    fun stretch(pcm: ByteArray, rate: Int, speed: Float): ByteArray {
        if (abs(speed - 1f) < 0.01f) return pcm
        val n = pcm.size / 2
        if (n < rate / 4) return pcm
        val s = ShortArray(n) { i ->
            ((pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)).toShort()
        }
        val w = ((rate * 0.03f).toInt() and 0x7FFFFFFE).coerceAtLeast(64)
        val hs = w / 2
        val ha = (hs * speed).toInt().coerceAtLeast(1)
        val tol = (rate * 0.006f).toInt().coerceAtLeast(8)
        val win = FloatArray(w) { i -> (0.5 - 0.5 * kotlin.math.cos(2.0 * Math.PI * i / w)).toFloat() }
        val outLen = (n / speed).toInt() + w + hs
        val acc = FloatArray(outLen)
        var outPos = 0
        var inPos = 0
        var prev = -1
        while (outPos + w <= outLen && inPos + w <= n) {
            var start = inPos
            if (prev >= 0) {
                // Line the new frame up with the tail of the previous frame (a smooth join).
                val ref = prev + hs
                val from = (inPos - tol).coerceAtLeast(prev + hs)
                val to = (inPos + tol).coerceAtMost(n - w)
                if (from <= to && ref + hs <= n) {
                    var best = from
                    var bestScore = Float.NEGATIVE_INFINITY
                    var c = from
                    while (c <= to) {
                        var score = 0f
                        for (k in 0 until hs) score += s[c + k] * s[ref + k]
                        if (score > bestScore) {
                            bestScore = score
                            best = c
                        }
                        c += 1
                    }
                    start = best
                }
            }
            for (k in 0 until w) acc[outPos + k] += s[start + k] * win[k]
            prev = start
            outPos += hs
            inPos = start + ha
        }
        val outN = (outPos - hs + w).coerceIn(0, outLen)
        val res = ByteArray(outN * 2)
        for (i in 0 until outN) {
            val v = acc[i].toInt().coerceIn(-32768, 32767)
            res[i * 2] = (v and 0xFF).toByte()
            res[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return res
    }

    fun write(file: File, pcm: ByteArray, rate: Int) {
        val out = ByteArrayOutputStream()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
            .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(pcm.size)
        out.write(h.array())
        out.write(pcm)
        file.writeBytes(out.toByteArray())
    }

    /**
     * Cuts one long narration into scenes. Each cut is placed at the quietest moment (a pause)
     * near where the script text says the scene should end.
     */
    fun splitAtPauses(pcm: ByteArray, rate: Int, weights: List<Int>): List<ByteArray> {
        val total = pcm.size / 2
        val frame = (rate * 0.02).toInt().coerceAtLeast(1)
        val frames = total / frame
        val energy = FloatArray(frames)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            var sum = 0L
            for (i in 0 until frame) sum += abs(bb.getShort((f * frame + i) * 2).toInt())
            energy[f] = sum.toFloat() / frame
        }
        if (frames < weights.size * 2 + 2) throw IOException("The narration audio was too short.")
        val weightSum = weights.sum().coerceAtLeast(1)
        val cuts = ArrayList<Int>()
        var acc = 0
        for (i in 0 until weights.size - 1) {
            acc += weights[i]
            val target = (frames.toLong() * acc / weightSum).toInt()
            val reach = (1000 / 20)
            var best = target.coerceIn(1, frames - 1)
            var bestE = Float.MAX_VALUE
            for (f in (target - reach).coerceAtLeast(cuts.lastOrNull()?.plus(5) ?: 1)..(target + reach).coerceAtMost(frames - 1)) {
                if (energy[f] < bestE) {
                    bestE = energy[f]
                    best = f
                }
            }
            cuts.add(best)
        }
        val bounds = listOf(0) + cuts.map { it * frame } + listOf(total)
        return (0 until weights.size).map { i ->
            val a = bounds[i].coerceIn(0, total)
            val b = bounds[i + 1].coerceIn(a, total)
            pcm.copyOfRange(a * 2, b * 2)
        }
    }
}

/** One interface for all voice engines. Returns one audio file per scene. */
class VoiceSynth(private val app: Application) {
    private var phone: TtsSynth? = null

    suspend fun prepare(p: ShortProject): String? {
        if (p.engine == VoiceEngine.PHONE) {
            val t = TtsSynth(app)
            val err = t.init(p.language.locale())
            if (err != null) return err
            phone = t
        }
        return null
    }

    private suspend fun geminiScenes(
        p: ShortProject,
        cfg: Integrations,
        texts: List<String>,
        dir: File,
        report: (String, Float?) -> Unit
    ): List<File> {
        val files = ArrayList<File>()
        // One request for the whole narration saves the small free daily quota (about 10 a day).
        // Only a very long narration is split into two or more requests.
        val groups = ArrayList<List<Int>>()
        var curGroup = ArrayList<Int>()
        var curChars = 0
        for (i in texts.indices) {
            val len = texts[i].length + 2
            if (curGroup.isNotEmpty() && curChars + len > 3500) {
                groups.add(curGroup)
                curGroup = ArrayList()
                curChars = 0
            }
            curGroup.add(i)
            curChars += len
        }
        if (curGroup.isNotEmpty()) groups.add(curGroup)
        for ((gi, group) in groups.withIndex()) {
            report("Recording the narration (${gi + 1} of ${groups.size})", gi.toFloat() / groups.size)
            // Send only the narration. Gemini sometimes reads instruction words (like
            // "deep male voice" or "Pakistani accent") aloud when they are in the prompt.
            // The voice character comes from the chosen voice name, and the speed is
            // applied to the audio afterwards.
            val prompt = group.joinToString("\n\n") { texts[it] }
            val (rawPcm, rate) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                GeminiTts.synth(cfg.geminiKey, p.voiceType.geminiVoice, prompt)
            }
            val pcm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Wav.stretch(rawPcm, rate, p.voiceSpeed)
            }
            val parts = Wav.splitAtPauses(pcm, rate, group.map { texts[it].length.coerceAtLeast(1) })
            group.forEachIndexed { k, sceneIdx ->
                val f = File(dir, "voice_$sceneIdx.wav")
                Wav.write(f, parts[k], rate)
                files.add(f)
            }
        }
        return files
    }

    suspend fun synthScenes(
        p: ShortProject,
        cfg: Integrations,
        dir: File,
        report: (String, Float?) -> Unit
    ): List<File> {
        val texts = p.scenes.map { it.text }
        when (p.engine) {
            VoiceEngine.GEMINI -> {
                if (cfg.geminiKey.isBlank()) throw IOException("Add your free Gemini key in Settings to use Gemini voices.")
                try {
                    return geminiScenes(p, cfg, texts, dir, report)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isNetworkError(e)) throw e
                    // Google could not be reached (no internet, DNS problem or blocked network).
                    // The phone voice works offline, so the voiceover still finishes.
                    report("Google Gemini is not reachable. Using the phone voice instead.", 0f)
                    val t = TtsSynth(app)
                    val err = t.init(p.language.locale())
                    if (err != null) {
                        throw IOException(
                            "Could not reach Google Gemini. Check your internet connection and try again, " +
                                "or pick Phone voice. ($err)"
                        )
                    }
                    phone = t
                    return texts.mapIndexed { i, text ->
                        report("Recording voice ${i + 1} of ${texts.size} (phone voice)", i.toFloat() / texts.size)
                        val f = File(dir, "voice_$i.wav")
                        t.synthesize(text, f)
                        f
                    }
                }
            }
            VoiceEngine.ELEVEN -> {
                if (cfg.elevenKey.isBlank()) throw IOException("Add your ElevenLabs key in Settings to use ElevenLabs voices.")
                val voiceId = cfg.elevenVoice.ifBlank {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ElevenLabs.voices(cfg.elevenKey) }
                        .firstOrNull()?.first ?: throw IOException("No ElevenLabs voice is available on this account.")
                }
                return texts.mapIndexed { i, t ->
                    report("Recording voice ${i + 1} of ${texts.size}", i.toFloat() / texts.size)
                    val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        ElevenLabs.synth(cfg.elevenKey, voiceId, t, p.voiceSpeed)
                    }
                    val f = File(dir, "voice_$i.mp3")
                    f.writeBytes(bytes)
                    f
                }
            }
            VoiceEngine.PHONE -> {
                val t = phone ?: throw IOException("The phone voice is not ready.")
                return texts.mapIndexed { i, text ->
                    report("Recording voice ${i + 1} of ${texts.size}", i.toFloat() / texts.size)
                    val f = File(dir, "voice_$i.wav")
                    t.synthesize(text, f)
                    f
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("Unknown voice engine")
    }

    fun close() {
        phone?.shutdown()
        phone = null
    }
}
