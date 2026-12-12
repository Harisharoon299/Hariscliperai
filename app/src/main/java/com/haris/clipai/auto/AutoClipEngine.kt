package com.haris.clipai.auto

import android.app.Application
import android.net.Uri
import com.haris.clipai.ai.AudioEnergy
import com.haris.clipai.chat.ChatActivity
import com.haris.clipai.ai.HighlightDetector
import com.haris.clipai.ai.NoAudioException
import com.haris.clipai.ai.SubtitleEngine
import com.haris.clipai.ai.WhisperModel
import com.haris.clipai.captions.CaptionDoc
import com.haris.clipai.captions.CaptionRenderer
import com.haris.clipai.captions.CaptionStyle
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.data.VideoProject
import com.haris.clipai.export.CaptionExport
import com.haris.clipai.export.ClipParams
import com.haris.clipai.export.CropMath
import com.haris.clipai.export.ExportManager
import com.haris.clipai.export.ExportState
import com.haris.clipai.export.OutputRatio
import com.haris.clipai.vision.FaceAnalyzer
import com.haris.clipai.vision.FaceTrack
import com.haris.clipai.vision.SmartCrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AutoOptions(
    val clipCount: Int,
    val clipSeconds: Int,
    val ratio: OutputRatio,
    val faceFraming: Boolean,
    val subtitles: Boolean,
    val language: SubtitleLanguage,
    val model: WhisperModel,
    val chatSeconds: List<Double>? = null,
    /** Smart mode: pick every strong moment with its own length; clipCount is the maximum. */
    val smart: Boolean = false
)

data class AutoClip(
    val rank: Int,
    val startMs: Long,
    val endMs: Long,
    val excessDb: Float,
    val status: String,
    val uri: Uri? = null,
    val transcript: String = ""
)

sealed interface AutoState {
    object Idle : AutoState
    data class Running(
        val projectId: String,
        val stage: String,
        val progress: Float?,
        val current: Int,
        val total: Int,
        val clips: List<AutoClip>
    ) : AutoState

    data class Done(val projectId: String, val clips: List<AutoClip>) : AutoState
    data class Failed(val projectId: String, val message: String, val clips: List<AutoClip>) : AutoState
}

/**
 * One-tap pipeline: find loud/exciting moments, then for each one frame the face,
 * transcribe, burn subtitles and export an MP4. Every step is the real engine, in sequence.
 */
class AutoClipEngine(
    private val app: Application,
    private val scope: CoroutineScope,
    private val faces: FaceAnalyzer,
    private val subtitles: SubtitleEngine,
    private val exporter: ExportManager,
    private val styleProvider: () -> CaptionStyle
) {
    private val _state = MutableStateFlow<AutoState>(AutoState.Idle)
    val state: StateFlow<AutoState> = _state.asStateFlow()
    private var job: Job? = null

    fun start(project: VideoProject, o: AutoOptions) {
        if (_state.value is AutoState.Running) return
        val pid = project.id
        job = scope.launch {
            var clips: List<AutoClip> = emptyList()
            fun report(stage: String, p: Float?, cur: Int, total: Int) {
                _state.value = AutoState.Running(pid, stage, p, cur, total, clips)
            }
            try {
                report("Listening for exciting moments", 0f, 0, 0)
                val db = withContext(Dispatchers.Default) {
                    AudioEnergy.analyze(app, project.uri, { isActive }) { p ->
                        report("Listening for exciting moments", p, 0, 0)
                    }
                }
                val chatCounts = o.chatSeconds?.let { ChatActivity.windows(it, AudioEnergy.WINDOW_MS, db.size) }
                val moments = if (o.smart) {
                    HighlightDetector.detectAuto(
                        db, AudioEnergy.WINDOW_MS, project.durationMs, 15_000L, 60_000L, o.clipCount, chatCounts
                    )
                } else {
                    HighlightDetector.detect(
                        db, AudioEnergy.WINDOW_MS, project.durationMs, o.clipSeconds * 1000L, o.clipCount, chatCounts
                    )
                }
                if (moments.isEmpty()) {
                    _state.value = AutoState.Failed(
                        pid,
                        if (o.smart) {
                            "No strong viral-style moment was found in this video: there are no clear spikes " +
                                "in sound or chat. Nothing was exported."
                        } else {
                            "No clearly exciting moment was found in the audio. " +
                                "Try a different video or a shorter clip length."
                        },
                        emptyList()
                    )
                    return@launch
                }
                clips = moments.mapIndexed { i, m -> AutoClip(i + 1, m.startMs, m.endMs, m.excessDb, "Waiting") }
                val total = clips.size

                for ((i, m) in moments.withIndex()) {
                    fun setStatus(text: String, uri: Uri? = null, transcript: String = "") {
                        clips = clips.toMutableList().also {
                            it[i] = it[i].copy(status = text, uri = uri, transcript = transcript)
                        }
                    }
                    val label = "Clip ${i + 1} of $total"
                    val notes = mutableListOf<String>()

                    var track: FaceTrack? = null
                    if (o.faceFraming && o.ratio != OutputRatio.ORIGINAL) {
                        setStatus("Finding the face")
                        report("$label · finding the face", 0f, i + 1, total)
                        track = try {
                            faces.analyzeSuspend(project, m.startMs, m.endMs) { p ->
                                report("$label · finding the face", p, i + 1, total)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: LinkageError) {
                            null
                        } catch (e: Exception) {
                            null
                        }
                        if (track == null) notes.add("no face found")
                    }

                    var doc: CaptionDoc? = null
                    if (o.subtitles) {
                        setStatus("Making subtitles")
                        report("$label · subtitles", null, i + 1, total)
                        doc = try {
                            subtitles.transcribe(project, m.startMs, m.endMs, o.language, o.model) { stage, p ->
                                report("$label · $stage", p, i + 1, total)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: LinkageError) {
                            notes.add("no subtitles")
                            null
                        } catch (e: Exception) {
                            notes.add("no subtitles (${e.message ?: "error"})")
                            null
                        }
                    }

                    val path = track?.let {
                        SmartCrop.build(it, project.width, project.height, o.ratio, m.startMs, m.endMs)
                    }
                    val plan = CropMath.plan(project.width, project.height, o.ratio, 0.5f, 0.5f)
                    val outW = plan?.outW ?: project.width
                    val outH = plan?.outH ?: project.height
                    val style = styleProvider()
                    val captions = doc?.let { CaptionExport(CaptionRenderer(it, style, outW, outH), style.positionY) }

                    if (exporter.state.value is ExportState.Running) {
                        throw IllegalStateException("Another export is running. Wait for it to finish, then try again.")
                    }
                    setStatus("Exporting")
                    report("$label · exporting", 0f, i + 1, total)
                    exporter.start(
                        project,
                        ClipParams(m.startMs, m.endMs, o.ratio, 0.5f, 0.5f, 1f, false, captions, path)
                    )
                    val result = exporter.state.first { s ->
                        if (s is ExportState.Running) report("$label · exporting", s.progress, i + 1, total)
                        s is ExportState.Done || s is ExportState.Failed
                    }
                    val suffix = if (notes.isEmpty()) "" else " · " + notes.joinToString(", ")
                    when (result) {
                        is ExportState.Done -> setStatus(
                            "Saved$suffix", result.uri, doc?.words?.joinToString(" ") { it.text } ?: ""
                        )
                        is ExportState.Failed -> setStatus("Failed: ${result.message}")
                        else -> {}
                    }
                    exporter.reset()
                }
                _state.value = AutoState.Done(pid, clips)
            } catch (e: CancellationException) {
                _state.value = AutoState.Idle
                throw e
            } catch (e: NoAudioException) {
                _state.value = AutoState.Failed(
                    pid, "This video has no audio, so exciting moments cannot be found from sound.", clips
                )
            } catch (e: LinkageError) {
                _state.value = AutoState.Failed(pid, "A processing engine could not load on this phone.", clips)
            } catch (e: Exception) {
                _state.value = AutoState.Failed(pid, e.message ?: e.javaClass.simpleName, clips)
            }
        }
    }

    fun cancel() {
        job?.cancel()
        exporter.cancel()
        subtitles.cancel()
        _state.value = AutoState.Idle
    }

    fun dismiss() {
        if (_state.value !is AutoState.Running) _state.value = AutoState.Idle
    }
}
