package com.haris.clipai.studio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.Locale

/** The phone's own text-to-speech engine, recording each line to a WAV file. Free and offline. */
class TtsSynth(private val context: Context) {
    private var tts: TextToSpeech? = null

    /** Returns an error message, or null when the voice is ready. */
    suspend fun init(locale: Locale): String? {
        val status = CompletableDeferred<Int>()
        val t = withContext(Dispatchers.Main) { TextToSpeech(context) { s -> status.complete(s) } }
        val s = withTimeoutOrNull(15_000L) { status.await() }
        if (s != TextToSpeech.SUCCESS) {
            t.shutdown()
            return "Text-to-speech is not available on this phone."
        }
        val r = t.setLanguage(locale)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            t.shutdown()
            return "No ${locale.displayLanguage} voice is installed. Open the phone's Settings → " +
                "Text-to-speech and install the ${locale.displayLanguage} voice, or pick another language."
        }
        t.setSpeechRate(1.05f)
        tts = t
        return null
    }

    suspend fun synthesize(text: String, out: File) {
        val t = tts ?: throw IOException("The voice is not ready.")
        val id = "u" + System.nanoTime()
        val done = CompletableDeferred<Boolean>()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) done.complete(true)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == id) done.complete(false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id) done.complete(false)
            }
        })
        if (t.synthesizeToFile(text, Bundle(), out, id) != TextToSpeech.SUCCESS) {
            throw IOException("The voice could not start.")
        }
        val ok = withTimeoutOrNull(60_000L) { done.await() } ?: false
        if (!ok || !out.exists() || out.length() < 1000L) throw IOException("The voice failed to record a line.")
    }

    fun durationMs(file: File): Long {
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

    fun shutdown() {
        tts?.shutdown()
        tts = null
    }
}
