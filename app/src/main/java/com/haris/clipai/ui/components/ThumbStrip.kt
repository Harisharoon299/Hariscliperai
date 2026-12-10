package com.haris.clipai.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.haris.clipai.data.Thumbnails
import com.haris.clipai.ui.theme.Ink
import com.haris.clipai.ui.theme.Neon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Timeline: a strip of frames across the whole video, with the selected range highlighted. */
@Composable
fun ThumbStrip(
    uri: String,
    durationMs: Long,
    startMs: Long,
    endMs: Long,
    modifier: Modifier = Modifier,
    count: Int = 8
) {
    val context = LocalContext.current
    Box(modifier.height(52.dp).clip(RoundedCornerShape(8.dp)).background(Ink)) {
        Row(Modifier.fillMaxSize()) {
            for (i in 0 until count) {
                val t = durationMs * i / count + durationMs / (2 * count)
                val bmp by produceState<Bitmap?>(initialValue = null, uri, i) {
                    value = withContext(Dispatchers.IO) { Thumbnails.frameAt(context, uri, t, 160) }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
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
        }
        Canvas(Modifier.fillMaxSize()) {
            if (durationMs > 0) {
                val s = size.width * (startMs.toFloat() / durationMs).coerceIn(0f, 1f)
                val e = size.width * (endMs.toFloat() / durationMs).coerceIn(0f, 1f)
                val dim = Color(0xAA000000)
                drawRect(dim, Offset(0f, 0f), Size(s, size.height))
                drawRect(dim, Offset(e, 0f), Size(size.width - e, size.height))
                drawRect(Neon, Offset(s, 0f), Size(4f, size.height))
                drawRect(Neon, Offset(e - 4f, 0f), Size(4f, size.height))
            }
        }
    }
}
