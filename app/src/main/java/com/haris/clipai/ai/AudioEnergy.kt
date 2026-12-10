package com.haris.clipai.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.log10
import kotlinx.coroutines.CancellationException

/**
 * Streams through the whole audio track and measures loudness per half-second window.
 * Nothing is kept in memory except one number per window, so long videos are fine.
 */
object AudioEnergy {
    const val WINDOW_MS = 500

    /** Returns loudness in dB (relative to full scale) for every window. */
    fun analyze(
        context: Context,
        uri: String,
        isActive: () -> Boolean,
        onProgress: (Float) -> Unit
    ): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, Uri.parse(uri), null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) throw NoAudioException()
            extractor.selectTrack(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(format, null, null, 0)
            dec.start()

            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false
            var framesPerWindow = srcRate * WINDOW_MS / 1000

            var out = FloatArray(2048)
            var outN = 0
            var sumSq = 0.0
            var cnt = 0

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!isActive()) throw CancellationException("cancelled")
                if (!inputDone) {
                    val inIdx = dec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = dec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val buf = dec.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        val shorts = if (!pcmFloat) buf.asShortBuffer() else null
                        val floats = if (pcmFloat) buf.asFloatBuffer() else null
                        val total = if (pcmFloat) floats!!.remaining() else shorts!!.remaining()
                        val frames = total / channels
                        for (f in 0 until frames) {
                            var sum = 0f
                            for (c in 0 until channels) {
                                val idx = f * channels + c
                                sum += if (pcmFloat) floats!!.get(idx) else shorts!!.get(idx) / 32768f
                            }
                            val mono = sum / channels
                            sumSq += (mono * mono).toDouble()
                            cnt++
                            if (cnt >= framesPerWindow) {
                                if (outN == out.size) out = out.copyOf(out.size * 2)
                                out[outN++] = (10.0 * log10(sumSq / cnt + 1e-10)).toFloat()
                                sumSq = 0.0
                                cnt = 0
                            }
                        }
                        if (durationUs > 0) {
                            onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                    }
                    dec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = dec.outputFormat
                    srcRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    pcmFloat = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    framesPerWindow = srcRate * WINDOW_MS / 1000
                }
            }
            return out.copyOf(outN)
        } finally {
            try {
                codec?.stop()
            } catch (e: Exception) {
            }
            try {
                codec?.release()
            } catch (e: Exception) {
            }
            extractor.release()
        }
    }
}
