package com.haris.clipai.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlin.math.max

/** Small in-memory thumbnail cache (16 MB cap) to stay friendly on low-RAM phones. */
object Thumbnails {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /** A frame near [timeMs], for the timeline strip. */
    fun frameAt(context: Context, uri: String, timeMs: Long, maxDim: Int = 160): Bitmap? {
        val key = "$uri@$timeMs"
        cache.get(key)?.let { return it }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uri))
            val frame = retriever.getFrameAtTime(
                timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return null
            val scale = maxDim.toFloat() / max(frame.width, frame.height)
            val result = if (scale < 1f) {
                val scaled = Bitmap.createScaledBitmap(
                    frame, (frame.width * scale).toInt().coerceAtLeast(1),
                    (frame.height * scale).toInt().coerceAtLeast(1), true
                )
                if (scaled !== frame) frame.recycle()
                scaled
            } else frame
            cache.put(key, result)
            result
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    fun get(context: Context, uri: String, maxDim: Int = 480): Bitmap? {
        cache.get(uri)?.let { return it }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uri))
            val frame = retriever.getFrameAtTime(
                1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: retriever.getFrameAtTime(0L) ?: return null
            val scale = maxDim.toFloat() / max(frame.width, frame.height)
            val result = if (scale < 1f) {
                val scaled = Bitmap.createScaledBitmap(
                    frame, (frame.width * scale).toInt().coerceAtLeast(1),
                    (frame.height * scale).toInt().coerceAtLeast(1), true
                )
                if (scaled !== frame) frame.recycle()
                scaled
            } else frame
            cache.put(uri, result)
            result
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }
}
