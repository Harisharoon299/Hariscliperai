package com.haris.clipai.vision

import android.graphics.Matrix
import com.haris.clipai.export.CropMath
import com.haris.clipai.export.CropPlan
import com.haris.clipai.export.OutputRatio
import kotlin.math.abs

/** Time-varying crop window: centre of the visible region (fractions of the source frame). */
class FramingPath(
    private val times: LongArray,
    private val cxs: FloatArray,
    private val cys: FloatArray,
    val aw: Float,
    val ah: Float,
    val outW: Int,
    val outH: Int
) {
    private fun lerpAt(arr: FloatArray, tMs: Long): Float {
        if (times.isEmpty()) return 0.5f
        if (tMs <= times.first()) return arr.first()
        if (tMs >= times.last()) return arr.last()
        val pos = (tMs - times.first()) / 100f
        val i = pos.toInt().coerceIn(0, times.size - 2)
        val f = (pos - i).coerceIn(0f, 1f)
        return arr[i] + (arr[i + 1] - arr[i]) * f
    }

    fun planAt(tMs: Long): CropPlan {
        val cx = lerpAt(cxs, tMs)
        val cy = lerpAt(cys, tMs)
        return CropPlan(cx - aw / 2f, cy - ah / 2f, aw, ah, outW, outH)
    }

    /** Matrix for Media3's MatrixTransformation (normalised device coordinates). */
    fun matrixAt(tMs: Long): Matrix {
        val cx = lerpAt(cxs, tMs)
        val cy = lerpAt(cys, tMs)
        val m = Matrix()
        m.setTranslate(-(2f * cx - 1f), -(1f - 2f * cy))
        m.postScale(1f / aw, 1f / ah)
        return m
    }
}

object SmartCrop {
    private const val GRID_MS = 100L

    /**
     * Builds a smooth framing path that keeps the tracked face inside the crop window.
     * The window only moves when the face drifts away from its centre, then eases toward it.
     */
    fun build(
        track: FaceTrack,
        srcW: Int,
        srcH: Int,
        ratio: OutputRatio,
        startMs: Long,
        endMs: Long
    ): FramingPath? {
        val base = CropMath.plan(srcW, srcH, ratio, 0.5f, 0.5f) ?: return null
        val aw = base.w
        val ah = base.h
        val xFree = aw < 0.999f
        val yFree = ah < 0.999f
        if (!xFree && !yFree) return null

        val n = ((endMs - startMs) / GRID_MS).toInt() + 1
        val times = LongArray(n) { startMs + it * GRID_MS }
        val cxs = FloatArray(n)
        val cys = FloatArray(n)
        var cx = 0.5f
        var cy = 0.5f

        for (i in 0 until n) {
            val (fx, fy) = faceAt(track, times[i])
            val targetX = if (xFree) fx else 0.5f
            // Keep the face in the upper part of a tall crop window.
            val targetY = if (yFree) fy + 0.15f * ah else 0.5f
            if (i == 0) {
                cx = targetX
                cy = targetY
            } else {
                if (abs(targetX - cx) > aw * 0.12f) cx += (targetX - cx) * 0.15f
                if (abs(targetY - cy) > ah * 0.12f) cy += (targetY - cy) * 0.15f
            }
            cx = cx.coerceIn(aw / 2f, 1f - aw / 2f)
            cy = cy.coerceIn(ah / 2f, 1f - ah / 2f)
            cxs[i] = cx
            cys[i] = cy
        }
        return FramingPath(times, cxs, cys, aw, ah, base.outW, base.outH)
    }

    private fun faceAt(track: FaceTrack, tMs: Long): Pair<Float, Float> {
        val hits = track.hits
        var lo = 0
        var hi = hits.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (hits[mid].tMs < tMs) lo = mid + 1 else hi = mid
        }
        var best = hits[lo]
        if (lo > 0 && abs(hits[lo - 1].tMs - tMs) < abs(best.tMs - tMs)) best = hits[lo - 1]
        return if (abs(best.tMs - tMs) <= 2000) Pair(best.cx, best.cy) else Pair(track.centerX, track.centerY)
    }
}
