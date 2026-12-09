package com.haris.clipai.captions

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlaySettings

/**
 * Draws one caption frame as a bitmap. The same renderer is used for the on-screen preview
 * and for the exported video, so what you see is what you get.
 */
class CaptionRenderer(
    doc: CaptionDoc,
    private val cs: CaptionStyle,
    private val outW: Int,
    private val outH: Int
) {
    private val groups: List<CaptionGroup> = CaptionGrouper.group(
        doc.words.map { it.copy(startMs = it.startMs + doc.offsetMs, endMs = it.endMs + doc.offsetMs) },
        cs.wordsPerLine
    )

    val blank: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    private var lastKey = -1
    private var lastBitmap: Bitmap? = null

    private fun findGroup(t: Long): Int {
        var lo = 0
        var hi = groups.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (groups[mid].startMs <= t) {
                found = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        if (found < 0) return -1
        return if (t <= groups[found].endMs + 150) found else -1
    }

    /** Caption bitmap for a source-video time, or null when no caption is visible. */
    fun bitmapAt(timeMs: Long): Bitmap? {
        val gi = findGroup(timeMs)
        if (gi < 0) {
            lastKey = -1
            return null
        }
        val g = groups[gi]
        var active = -1
        if (cs.animated) {
            for (i in g.words.indices) if (g.words[i].startMs <= timeMs) active = i
        }
        val key = gi * 16 + (active + 1)
        val cached = lastBitmap
        if (key == lastKey && cached != null) return cached
        val bmp = render(g, active)
        lastKey = key
        lastBitmap = bmp
        return bmp
    }

    private fun typeface(): Typeface = when (cs.font) {
        1 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        2 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        else -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private fun spans(text: String, g: CaptionGroup, active: Int, withColor: Boolean): SpannableString {
        val sp = SpannableString(text)
        if (active in g.words.indices) {
            var start = 0
            for (i in 0 until active) start += g.words[i].text.length + 1
            val end = start + g.words[active].text.length
            sp.setSpan(RelativeSizeSpan(1.12f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (withColor) {
                sp.setSpan(ForegroundColorSpan(cs.highlightColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sp
    }

    private fun render(g: CaptionGroup, active: Int): Bitmap {
        val sizePx = (outH * cs.sizePct).coerceAtLeast(12f)
        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sizePx
            typeface = typeface()
            color = cs.textColor
        }
        val stroke = TextPaint(fill).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = sizePx * 0.16f
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
        }
        val text = g.text
        val maxW = (outW * 0.9f).toInt().coerceAtLeast(50)
        val fillText = spans(text, g, active, true)
        val strokeText = spans(text, g, active, false)
        val fillLayout = StaticLayout.Builder.obtain(fillText, 0, fillText.length, fill, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        val strokeLayout = StaticLayout.Builder.obtain(strokeText, 0, strokeText.length, stroke, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()

        val pad = (sizePx * 0.16f).toInt() + 2
        val bmp = Bitmap.createBitmap(maxW + 2 * pad, fillLayout.height + 2 * pad, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(pad.toFloat(), pad.toFloat())
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        return bmp
    }
}

/** Media3 overlay that puts the captions on every exported frame. */
class CaptionOverlay(
    private val renderer: CaptionRenderer,
    private val clipStartMs: Long,
    private val speed: Float,
    positionY: Float
) : BitmapOverlay() {

    private val settings: OverlaySettings = OverlaySettings.Builder()
        .setBackgroundFrameAnchor(0f, positionY.coerceIn(-0.95f, 0.95f))
        .build()

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val t = clipStartMs + (presentationTimeUs / 1000.0 * speed).toLong()
        return renderer.bitmapAt(t) ?: renderer.blank
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings
}
