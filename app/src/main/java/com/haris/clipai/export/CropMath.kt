package com.haris.clipai.export

import kotlin.math.min
import kotlin.math.roundToInt

enum class OutputRatio(val label: String, val w: Int, val h: Int) {
    ORIGINAL("Original", 0, 0),
    VERTICAL("9:16", 9, 16),
    LANDSCAPE("16:9", 16, 9),
    SQUARE("1:1", 1, 1)
}

/** Crop rectangle as fractions (0..1) of the source frame, plus the encoded output size. */
data class CropPlan(
    val left: Float,
    val top: Float,
    val w: Float,
    val h: Float,
    val outW: Int,
    val outH: Int
)

object CropMath {
    /**
     * Largest region of the source with the target aspect ratio.
     * focusX / focusY (0..1) slide the region along the axis that is being cropped.
     * Phase 4 (facecam detection) will compute these focus values automatically.
     */
    fun plan(srcW: Int, srcH: Int, ratio: OutputRatio, focusX: Float, focusY: Float): CropPlan? {
        if (ratio == OutputRatio.ORIGINAL || srcW <= 0 || srcH <= 0) return null
        val target = ratio.w.toFloat() / ratio.h
        val srcAr = srcW.toFloat() / srcH
        var rw = srcW.toFloat()
        var rh = srcH.toFloat()
        if (srcAr > target) rw = srcH * target else rh = srcW / target
        val left = (srcW - rw) * focusX.coerceIn(0f, 1f)
        val top = (srcH - rh) * focusY.coerceIn(0f, 1f)
        val scale = min(1f, 1080f / min(rw, rh))
        return CropPlan(
            left = left / srcW, top = top / srcH, w = rw / srcW, h = rh / srcH,
            outW = even(rw * scale), outH = even(rh * scale)
        )
    }

    private fun even(v: Float): Int {
        val i = v.roundToInt()
        return (i - i % 2).coerceAtLeast(2)
    }
}
