package com.haris.clipai.export

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Crop
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.haris.clipai.captions.CaptionOverlay
import com.haris.clipai.captions.CaptionRenderer
import com.haris.clipai.data.VideoProject
import com.haris.clipai.overlay.ItemOverlay
import com.haris.clipai.overlay.OverlayItem
import com.haris.clipai.overlay.OverlayRenderer
import com.haris.clipai.vision.FramingPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class CaptionExport(val renderer: CaptionRenderer, val positionY: Float)

data class ClipParams(
    val startMs: Long,
    val endMs: Long,
    val ratio: OutputRatio,
    val focusX: Float,
    val focusY: Float,
    val speed: Float,
    val mute: Boolean,
    val captions: CaptionExport? = null,
    val framing: FramingPath? = null,
    val overlays: List<OverlayItem> = emptyList()
)

sealed interface ExportState {
    object Idle : ExportState
    data class Running(val progress: Float) : ExportState
    data class Done(val uri: Uri, val name: String) : ExportState
    data class Failed(val message: String) : ExportState
}

/**
 * Real export through Media3 Transformer (hardware-accelerated H.264 + AAC, MP4 output).
 * Must be used from the main thread.
 */
class ExportManager(private val app: Application) {

    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null
    private var tmpFile: File? = null
    private var pollTask: Runnable? = null
    private var saving = false

    fun start(project: VideoProject, p: ClipParams) {
        if (_state.value is ExportState.Running) return
        _state.value = ExportState.Running(0f)

        val outFile = File(app.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        tmpFile = outFile

        try {
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(p.startMs)
                .setEndPositionMs(p.endMs)
                .build()
            val item = MediaItem.Builder()
                .setUri(project.uri)
                .setClippingConfiguration(clipping)
                .build()

            val videoEffects = mutableListOf<Effect>()
            val audioProcessors = mutableListOf<AudioProcessor>()

            val framing = p.framing
            val plan = CropMath.plan(project.width, project.height, p.ratio, p.focusX, p.focusY)
            if (framing != null) {
                videoEffects += MatrixTransformation { tUs -> framing.matrixAt(p.startMs + tUs / 1000) }
                videoEffects += Presentation.createForWidthAndHeight(
                    framing.outW, framing.outH, Presentation.LAYOUT_STRETCH_TO_FIT
                )
            } else if (plan != null) {
                val l = -1f + 2f * plan.left
                val r = -1f + 2f * (plan.left + plan.w)
                val t = 1f - 2f * plan.top
                val b = 1f - 2f * (plan.top + plan.h)
                videoEffects += Crop(l, r, b, t)
                videoEffects += Presentation.createForWidthAndHeight(
                    plan.outW, plan.outH, Presentation.LAYOUT_SCALE_TO_FIT
                )
            }
            if (p.speed != 1f) {
                videoEffects += SpeedChangeEffect(p.speed)
                audioProcessors += SonicAudioProcessor().apply { setSpeed(p.speed) }
            }
            p.captions?.let { c ->
                val overlay = CaptionOverlay(c.renderer, p.startMs, p.speed, c.positionY)
                videoEffects += OverlayEffect(ImmutableList.of<TextureOverlay>(overlay))
            }
            if (p.overlays.isNotEmpty()) {
                val outW = framing?.outW ?: plan?.outW ?: project.width
                val outH = framing?.outH ?: plan?.outH ?: project.height
                val list: List<TextureOverlay> = p.overlays.map {
                    ItemOverlay(it, OverlayRenderer.render(it, outW, outH), p.speed)
                }
                videoEffects += OverlayEffect(ImmutableList.copyOf(list))
            }

            val edited = EditedMediaItem.Builder(item)
                .setRemoveAudio(p.mute)
                .setEffects(Effects(audioProcessors, videoEffects))
                .build()

            val name = project.name.substringBeforeLast('.').take(40).replace(Regex("[^A-Za-z0-9_-]"), "_") +
                "_clip_${System.currentTimeMillis() / 1000}.mp4"

            run(outFile, name) { t -> t.start(edited, outFile.absolutePath) }
        } catch (e: Exception) {
            outFile.delete()
            _state.value = ExportState.Failed("Could not start export: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Joins whole videos, in the given order, into one MP4 at a fixed output size. */
    fun startMerge(projects: List<VideoProject>, ratio: OutputRatio, mute: Boolean) {
        if (_state.value is ExportState.Running) return
        if (projects.size < 2) {
            _state.value = ExportState.Failed("Pick at least two videos to merge.")
            return
        }
        _state.value = ExportState.Running(0f)

        val outFile = File(app.cacheDir, "merge_${System.currentTimeMillis()}.mp4")
        tmpFile = outFile
        try {
            val (w, h) = when (ratio) {
                OutputRatio.VERTICAL -> 1080 to 1920
                OutputRatio.SQUARE -> 1080 to 1080
                else -> 1920 to 1080
            }
            val items = projects.map { pr ->
                EditedMediaItem.Builder(MediaItem.fromUri(pr.uri))
                    .setRemoveAudio(mute)
                    .setEffects(
                        Effects(
                            emptyList<AudioProcessor>(),
                            listOf<Effect>(
                                Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                            )
                        )
                    )
                    .build()
            }
            val sequence = EditedMediaItemSequence(ImmutableList.copyOf(items))
            val composition = Composition.Builder(ImmutableList.of(sequence)).build()
            val name = "merged_${System.currentTimeMillis() / 1000}.mp4"
            run(outFile, name) { t -> t.start(composition, outFile.absolutePath) }
        } catch (e: Exception) {
            outFile.delete()
            _state.value = ExportState.Failed("Could not start merge: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun run(outFile: File, name: String, begin: (Transformer) -> Unit) {
        stopPolling()
        saving = false
        val t = Transformer.Builder(app)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    stopPolling()
                    transformer = null
                    saveResult(outFile, name)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    stopPolling()
                    transformer = null
                    outFile.delete()
                    _state.value = ExportState.Failed(
                        "Export failed (${exportException.errorCodeName}). " +
                            "Try a different ratio or a shorter clip."
                    )
                }
            })
            .build()
        transformer = t
        begin(t)
        pollProgress(t)
    }

    private fun stopPolling() {
        pollTask?.let { handler.removeCallbacks(it) }
        pollTask = null
    }

    private fun pollProgress(t: Transformer) {
        val holder = ProgressHolder()
        val task = object : Runnable {
            override fun run() {
                // Stop if this export ended, was cancelled, or another export replaced it.
                if (transformer !== t || _state.value !is ExportState.Running) return
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    _state.value = ExportState.Running((holder.progress / 100f).coerceIn(0f, 1f))
                }
                handler.postDelayed(this, 300)
            }
        }
        pollTask = task
        handler.postDelayed(task, 300)
    }

    private fun saveResult(file: File, name: String) {
        saving = true
        _state.value = ExportState.Running(1f)
        Thread {
            val uri = try {
                MediaSaver.saveToGallery(app, file, name)
            } catch (e: Exception) {
                null
            }
            file.delete()
            handler.post {
                saving = false
                _state.value = if (uri != null) ExportState.Done(uri, name)
                else ExportState.Failed("Export finished but saving to the gallery failed (storage full?)")
            }
        }.start()
    }

    fun cancel() {
        stopPolling()
        transformer?.cancel()
        transformer = null
        // Do not delete the temp file while the save thread is still copying it.
        if (!saving) tmpFile?.delete()
        _state.value = ExportState.Idle
    }

    fun reset() {
        if (_state.value !is ExportState.Running) _state.value = ExportState.Idle
    }
}
