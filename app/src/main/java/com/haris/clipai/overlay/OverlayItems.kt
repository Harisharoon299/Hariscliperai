package com.haris.clipai.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlaySettings

enum class OverlayKind { TEXT, STICKER, IMAGE }

/**
 * One text / emoji sticker / picture placed on the clip.
 * x and y are -1..1 (centre of the picture, -1 = left/bottom, 1 = right/top).
 * startMs and endMs are relative to the start of the clip.
 * sizePct is a fraction of the output height (text, stickers) or width (images).
 */
data class OverlayItem(
    val id: Long,
    val kind: OverlayKind,
    val text: String = "",
    val color: Int = 0xFFFFFFFF.toInt(),
    val sizePct: Float = 0.08f,
    val x: Float = 0f,
    val y: Float = 0.5f,
    val startMs: Long = 0L,
    val endMs: Long = 180_000L,
    val imagePath: String? = null
)

object OverlayRenderer {

    fun render(item: OverlayItem, outW: Int, outH: Int): Bitmap =
        if (item.kind == OverlayKind.IMAGE) renderImage(item, outW) else renderText(item, outW, outH)

    private fun renderText(item: OverlayItem, outW: Int, outH: Int): Bitmap {
        val sizePx = (outH * item.sizePct).coerceAtLeast(12f)
        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sizePx
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            color = item.color
        }
        val text = item.text.ifBlank { " " }
        val maxW = (outW * 0.9f).toInt().coerceAtLeast(50)
        val fillLayout = StaticLayout.Builder.obtain(text, 0, text.length, fill, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()

        val outline = item.kind == OverlayKind.TEXT
        val pad = if (outline) (sizePx * 0.16f).toInt() + 2 else 4
        val bmp = Bitmap.createBitmap(maxW + 2 * pad, fillLayout.height + 2 * pad, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(pad.toFloat(), pad.toFloat())
        if (outline) {
            val stroke = TextPaint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = sizePx * 0.16f
                strokeJoin = Paint.Join.ROUND
                color = android.graphics.Color.BLACK
            }
            StaticLayout.Builder.obtain(text, 0, text.length, stroke, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).build().draw(canvas)
        }
        fillLayout.draw(canvas)
        return bmp
    }

    private fun renderImage(item: OverlayItem, outW: Int): Bitmap {
        val src = item.imagePath?.let { BitmapFactory.decodeFile(it) }
            ?: return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val tw = (outW * item.sizePct).toInt().coerceAtLeast(16)
        val th = (tw.toFloat() * src.height / src.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, tw, th, true)
    }
}

/** Media3 overlay that shows one item during its time range. */
class ItemOverlay(
    item: OverlayItem,
    private val bitmap: Bitmap,
    private val speed: Float
) : BitmapOverlay() {

    private val blank: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private val from = item.startMs
    private val to = item.endMs
    private val settings: OverlaySettings = OverlaySettings.Builder()
        .setBackgroundFrameAnchor(item.x.coerceIn(-1f, 1f), item.y.coerceIn(-1f, 1f))
        .build()

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val t = (presentationTimeUs / 1000.0 * speed).toLong()
        return if (t in from..to) bitmap else blank
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings
}
