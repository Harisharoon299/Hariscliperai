package com.haris.clipai.vision

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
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
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.CascadeClassifier
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

sealed interface FaceState {
    object Idle : FaceState
    data class Working(val projectId: String, val progress: Float) : FaceState
    data class Failed(val projectId: String, val message: String) : FaceState
}

/** Samples frames of a clip range, detects faces with OpenCV and finds the main face / facecam. */
class FaceAnalyzer(private val app: Application, private val scope: CoroutineScope) {

    private val _state = MutableStateFlow<FaceState>(FaceState.Idle)
    val state: StateFlow<FaceState> = _state.asStateFlow()
    private var job: Job? = null

    fun start(project: VideoProject, startMs: Long, endMs: Long, onDone: (FaceTrack) -> Unit) {
        if (_state.value is FaceState.Working) return
        val pid = project.id
        job = scope.launch {
            try {
                _state.value = FaceState.Working(pid, 0f)
                val track = withContext(Dispatchers.Default) {
                    analyze(project, startMs, endMs, { isActive }) { p ->
                        _state.value = FaceState.Working(pid, p)
                    }
                }
                if (track == null) {
                    _state.value = FaceState.Failed(
                        pid,
                        "No face or facecam was found in this range. Use the manual crop sliders instead."
                    )
                } else {
                    _state.value = FaceState.Idle
                    onDone(track)
                }
            } catch (e: CancellationException) {
                _state.value = FaceState.Idle
                throw e
            } catch (e: LinkageError) {
                _state.value = FaceState.Failed(pid, "The face engine could not load on this phone (64-bit ARM is required).")
            } catch (e: Exception) {
                _state.value = FaceState.Failed(pid, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Suspending variant for the auto pipeline. Returns null when no face is found. */
    suspend fun analyzeSuspend(
        project: VideoProject,
        startMs: Long,
        endMs: Long,
        onProgress: (Float) -> Unit
    ): FaceTrack? = withContext(Dispatchers.Default) {
        analyze(project, startMs, endMs, { isActive }, onProgress)
    }

    fun cancel() {
        job?.cancel()
        _state.value = FaceState.Idle
    }

    private fun prepareCascade(): File {
        val f = File(app.filesDir, "vision/haar_face.xml")
        f.parentFile?.mkdirs()
        if (f.exists() && f.length() > 100_000L) return f

        val urls = listOf(
            "https://raw.githubusercontent.com/opencv/opencv/4.10.0/data/haarcascades/haarcascade_frontalface_default.xml",
            "https://raw.githubusercontent.com/opencv/opencv/4.x/data/haarcascades/haarcascade_frontalface_default.xml"
        )
        var lastError = "unknown error"
        for (u in urls) {
            val tmp = File(f.parentFile, "haar_face.xml.part")
            try {
                val conn = URL(u).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                try {
                    if (conn.responseCode != 200) {
                        lastError = "HTTP " + conn.responseCode
                        continue
                    }
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { out -> input.copyTo(out) }
                    }
                } finally {
                    conn.disconnect()
                }
                val headBytes = ByteArray(5)
                val got = tmp.inputStream().use { it.read(headBytes) }
                val head = if (got > 0) String(headBytes, 0, got, Charsets.UTF_8) else ""
                if (tmp.length() > 100_000L && head.startsWith("<?xml")) {
                    if (f.exists()) f.delete()
                    if (tmp.renameTo(f)) return f
                }
                lastError = "invalid file"
            } catch (e: IOException) {
                lastError = e.message ?: "network error"
            } finally {
                tmp.delete()
            }
        }
        throw IllegalStateException(
            "Could not download the face model ($lastError). Check your internet connection and try again."
        )
    }

    private fun frameAt(r: MediaMetadataRetriever, tMs: Long, w: Int, h: Int): Bitmap? {
        val us = tMs * 1000
        return if (Build.VERSION.SDK_INT >= 27) {
            r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
        } else {
            val full = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
            val scaled = Bitmap.createScaledBitmap(full, w, h, true)
            if (scaled !== full) full.recycle()
            scaled
        }
    }

    private fun analyze(
        project: VideoProject,
        startMs: Long,
        endMs: Long,
        isActive: () -> Boolean,
        onProgress: (Float) -> Unit
    ): FaceTrack? {
        if (!OpenCVLoader.initLocal()) throw IllegalStateException("OpenCV could not start on this phone")
        val cascade = CascadeClassifier(prepareCascade().absolutePath)
        if (cascade.empty()) throw IllegalStateException("The face model file could not be read")

        val retriever = MediaMetadataRetriever()
        val hits = ArrayList<FaceHit>()
        var samples = 0
        try {
            retriever.setDataSource(app, Uri.parse(project.uri))
            val scale = min(1f, 960f / max(project.width, project.height))
            val dw = (project.width * scale).toInt().coerceAtLeast(16)
            val dh = (project.height * scale).toInt().coerceAtLeast(16)
            val step = max(750L, (endMs - startMs) / 200)
            val total = ((endMs - startMs) / step).toInt() + 1

            var t = startMs
            while (t <= endMs) {
                if (!isActive()) throw CancellationException("cancelled")
                val bmp = frameAt(retriever, t, dw, dh)
                if (bmp != null) {
                    detect(cascade, bmp, t, hits)
                    bmp.recycle()
                }
                samples++
                onProgress((samples.toFloat() / total).coerceIn(0f, 1f))
                t += step
            }
        } finally {
            retriever.release()
        }
        return buildTrack(project.id, startMs, endMs, hits, samples)
    }

    private fun detect(cascade: CascadeClassifier, bmp: Bitmap, tMs: Long, out: MutableList<FaceHit>) {
        val rgba = Mat()
        val gray = Mat()
        val faces = MatOfRect()
        try {
            Utils.bitmapToMat(bmp, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.equalizeHist(gray, gray)
            val minSide = (min(gray.cols(), gray.rows()) * 0.06).toInt().coerceAtLeast(24).toDouble()
            cascade.detectMultiScale(gray, faces, 1.1, 5, 0, Size(minSide, minSide), Size())
            val gw = gray.cols().toFloat()
            val gh = gray.rows().toFloat()
            for (r in faces.toArray()) {
                out.add(
                    FaceHit(
                        tMs = tMs,
                        cx = (r.x + r.width / 2f) / gw,
                        cy = (r.y + r.height / 2f) / gh,
                        w = r.width / gw,
                        h = r.height / gh
                    )
                )
            }
        } finally {
            rgba.release()
            gray.release()
            faces.release()
        }
    }

    private fun buildTrack(
        pid: String,
        startMs: Long,
        endMs: Long,
        all: List<FaceHit>,
        samples: Int
    ): FaceTrack? {
        if (all.isEmpty()) return null
        val clusters = mutableListOf<MutableList<FaceHit>>()
        for (h in all) {
            var placed = false
            for (c in clusters) {
                val mx = c.map { it.cx }.average()
                val my = c.map { it.cy }.average()
                val thr = max(0.08f, h.w)
                if (abs(h.cx - mx) < thr && abs(h.cy - my) < thr) {
                    c.add(h)
                    placed = true
                    break
                }
            }
            if (!placed) clusters.add(mutableListOf(h))
        }
        val best = clusters.maxByOrNull { it.size } ?: return null
        if (best.size < max(3, (samples * 0.1f).toInt())) return null

        fun median(values: List<Float>): Float = values.sorted()[values.size / 2]
        val faceH = median(best.map { it.h })
        return FaceTrack(
            projectId = pid,
            startMs = startMs,
            endMs = endMs,
            hits = best.sortedBy { it.tMs },
            sampleCount = samples,
            centerX = median(best.map { it.cx }),
            centerY = median(best.map { it.cy }),
            faceW = median(best.map { it.w }),
            faceH = faceH,
            kind = if (faceH >= 0.22f) FaceKind.SUBJECT else FaceKind.OVERLAY
        )
    }
}
