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
import androidx.media3.effect.TextureOverlay
import com.google.common.collect.ImmutableList
import com.haris.clipai.captions.CaptionOverlay
import com.haris.clipai.captions.CaptionRenderer
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.haris.clipai.data.VideoProject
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
    val framing: FramingPath? = null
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
            if (framing != null) {
                videoEffects += MatrixTransformation { tUs -> framing.matrixAt(p.startMs + tUs / 1000) }
                videoEffects += Presentation.createForWidthAndHeight(
                    framing.outW, framing.outH, Presentation.LAYOUT_STRETCH_TO_FIT
                )
            } else CropMath.plan(project.width, project.height, p.ratio, p.focusX, p.focusY)?.let { plan ->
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

            val edited = EditedMediaItem.Builder(item)
                .setRemoveAudio(p.mute)
                .setEffects(Effects(audioProcessors, videoEffects))
                .build()

            val name = project.name.substringBeforeLast('.').take(40).replace(Regex("[^A-Za-z0-9_-]"), "_") +
                "_clip_${System.currentTimeMillis() / 1000}.mp4"

            val t = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        saveResult(outFile, name)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        outFile.delete()
                        _state.value = ExportState.Failed(
                            "Export failed (${exportException.errorCodeName}). " +
                                "Try a different ratio or a shorter clip."
                        )
                    }
                })
                .build()
            transformer = t
            t.start(edited, outFile.absolutePath)
            pollProgress()
        } catch (e: Exception) {
            outFile.delete()
            _state.value = ExportState.Failed("Could not start export: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun pollProgress() {
        val holder = ProgressHolder()
        handler.postDelayed(object : Runnable {
            override fun run() {
                val t = transformer ?: return
                if (_state.value !is ExportState.Running) return
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    _state.value = ExportState.Running((holder.progress / 100f).coerceIn(0f, 1f))
                }
                handler.postDelayed(this, 300)
            }
        }, 300)
    }

    private fun saveResult(file: File, name: String) {
        _state.value = ExportState.Running(1f)
        Thread {
            val uri = try {
                MediaSaver.saveToGallery(app, file, name)
            } catch (e: Exception) {
                null
            }
            file.delete()
            handler.post {
                _state.value = if (uri != null) ExportState.Done(uri, name)
                else ExportState.Failed("Export finished but saving to the gallery failed (storage full?)")
            }
        }.start()
    }

    fun cancel() {
        transformer?.cancel()
        transformer = null
        tmpFile?.delete()
        _state.value = ExportState.Idle
    }

    fun reset() {
        if (_state.value !is ExportState.Running) _state.value = ExportState.Idle
    }
}
