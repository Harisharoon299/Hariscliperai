package com.haris.clipai.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.haris.clipai.ui.theme.Ink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private object ImageCache {
    private val cache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(url: String): Bitmap? {
        cache.get(url)?.let { return it }
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            val bmp = c.inputStream.use { BitmapFactory.decodeStream(it) }
            c.disconnect()
            if (bmp != null) cache.put(url, bmp)
            bmp
        } catch (e: Exception) {
            null
        }
    }
}

/** Minimal thumbnail loader for trending lists. */
@Composable
fun RemoteImage(url: String?, modifier: Modifier = Modifier) {
    val bmp by produceState<Bitmap?>(initialValue = null, url) {
        value = if (url == null) null else withContext(Dispatchers.IO) { ImageCache.load(url) }
    }
    Box(modifier.background(Ink)) {
        val b = bmp
        if (b != null) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
