package com.haris.clipai.ai

import android.app.Application
import com.haris.clipai.captions.CaptionDoc
import com.haris.clipai.captions.CaptionWord
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.data.VideoProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.UnknownHostException

sealed interface SubState {
    object Idle : SubState
    data class Working(val projectId: String, val stage: String, val progress: Float?) : SubState
    data class Failed(val projectId: String, val message: String) : SubState
}

/** Download model -> decode audio -> run Whisper -> word list. All real work, real progress. */
class SubtitleEngine(
    private val app: Application,
    private val scope: CoroutineScope,
    private val models: ModelManager
) {
    private val _state = MutableStateFlow<SubState>(SubState.Idle)
    val state: StateFlow<SubState> = _state.asStateFlow()
    private var job: Job? = null

    fun start(
        project: VideoProject,
        startMs: Long,
        endMs: Long,
        language: SubtitleLanguage,
        model: WhisperModel,
        onDone: (CaptionDoc) -> Unit
    ) {
        if (_state.value is SubState.Working) return
        val pid = project.id
        job = scope.launch {
            try {
                if (!models.isReady(model)) {
                    _state.value = SubState.Working(pid, "Downloading ${model.label} model", 0f)
                    models.download(model) { frac, mb ->
                        _state.value = SubState.Working(pid, "Downloading ${model.label} model · $mb MB", frac)
                    }
                }

                _state.value = SubState.Working(pid, "Reading audio", 0f)
                val samples = withContext(Dispatchers.Default) {
                    AudioExtractor.extract(app, project.uri, startMs, endMs, { isActive }) { p ->
                        _state.value = SubState.Working(pid, "Reading audio", p)
                    }
                }
                if (samples.size < 8000) throw IllegalStateException("No usable audio in this range")

                _state.value = SubState.Working(pid, "Loading speech model", null)
                val ctx = withContext(Dispatchers.Default) { WhisperLib.initContext(models.file(model).absolutePath) }
                if (ctx == 0L) {
                    throw IllegalStateException(
                        "Could not load the model (file damaged or not enough memory). " +
                            "Delete models in Settings and try the Tiny model."
                    )
                }

                val words = ArrayList<CaptionWord>()
                try {
                    val poll = launch {
                        while (true) {
                            _state.value = SubState.Working(pid, "Transcribing", WhisperLib.progress() / 100f)
                            delay(500)
                        }
                    }
                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val code = withContext(Dispatchers.Default) {
                        WhisperLib.transcribe(ctx, threads, langCode(language), samples)
                    }
                    poll.cancel()
                    if (code != 0) throw IllegalStateException("Transcription stopped (code $code)")

                    val n = WhisperLib.segmentCount(ctx)
                    for (i in 0 until n) {
                        val raw = String(WhisperLib.segmentText(ctx, i), Charsets.UTF_8)
                            .replace("\uFFFD", "").trim()
                        if (raw.isEmpty()) continue
                        if (raw.startsWith("[_") || (raw.startsWith("[") && raw.endsWith("]")) ||
                            (raw.startsWith("(") && raw.endsWith(")"))
                        ) continue
                        val s = WhisperLib.segmentStart(ctx, i) * 10 + startMs
                        var e = WhisperLib.segmentEnd(ctx, i) * 10 + startMs
                        if (e < s + 80) e = s + 80
                        if (raw.all { !it.isLetterOrDigit() } && words.isNotEmpty()) {
                            val last = words.removeAt(words.size - 1)
                            words.add(last.copy(text = last.text + raw, endMs = maxOf(last.endMs, e)))
                        } else {
                            words.add(CaptionWord(raw, s, e))
                        }
                    }
                } finally {
                    WhisperLib.freeContext(ctx)
                }

                if (words.isEmpty()) throw IllegalStateException("No speech was detected in this range")

                val doc = CaptionDoc(
                    projectId = pid,
                    language = langCode(language),
                    model = model.label,
                    rangeStartMs = startMs,
                    rangeEndMs = endMs,
                    offsetMs = 0L,
                    words = words
                )
                _state.value = SubState.Idle
                onDone(doc)
            } catch (e: CancellationException) {
                _state.value = SubState.Idle
                throw e
            } catch (e: UnknownHostException) {
                _state.value = SubState.Failed(pid, "No internet connection. The model needs a one-time download.")
            } catch (e: IOException) {
                _state.value = SubState.Failed(pid, e.message ?: "Network or storage error")
            } catch (e: NoAudioException) {
                _state.value = SubState.Failed(pid, "This video has no audio track, so there is nothing to transcribe.")
            } catch (e: LinkageError) {
                _state.value = SubState.Failed(pid, "The speech engine could not load on this phone (64-bit ARM is required).")
            } catch (e: Exception) {
                _state.value = SubState.Failed(pid, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun cancel() {
        try {
            WhisperLib.requestAbort()
        } catch (e: LinkageError) {
        }
        job?.cancel()
        _state.value = SubState.Idle
    }

    fun dismissError() {
        if (_state.value is SubState.Failed) _state.value = SubState.Idle
    }

    private fun langCode(l: SubtitleLanguage) = when (l) {
        SubtitleLanguage.AUTO -> "auto"
        SubtitleLanguage.ENGLISH -> "en"
        SubtitleLanguage.URDU -> "ur"
        SubtitleLanguage.HINDI -> "hi"
    }
}
