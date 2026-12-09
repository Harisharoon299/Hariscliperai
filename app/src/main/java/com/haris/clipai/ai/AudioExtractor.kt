package com.haris.clipai.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException

class NoAudioException : Exception("This video has no audio track")

/** Decodes the audio of a time range to 16 kHz mono float PCM (what Whisper expects). */
object AudioExtractor {
    private const val TARGET_RATE = 16000

    fun extract(
        context: Context,
        uri: String,
        startMs: Long,
        endMs: Long,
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
            extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(format, null, null, 0)
            dec.start()

            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false
            var step = srcRate.toDouble() / TARGET_RATE

            val startUs = startMs * 1000
            val endUs = endMs * 1000
            val spanUs = (endUs - startUs).coerceAtLeast(1)

            var out = FloatArray(((endMs - startMs) / 1000.0 * TARGET_RATE).toInt() + TARGET_RATE)
            var outN = 0
            var nextOut = 0.0
            var srcIdx = 0L
            var prev = 0f

            fun push(sample: Float) {
                while (nextOut <= srcIdx) {
                    val frac = (nextOut - (srcIdx - 1)).toFloat()
                    val v = prev + (sample - prev) * frac
                    if (outN == out.size) out = out.copyOf(out.size * 2)
                    out[outN++] = v
                    nextOut += step
                }
                prev = sample
                srcIdx++
            }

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
                        val t = extractor.sampleTime
                        if (size < 0 || t > endUs) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, t, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val buf = dec.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0 && info.presentationTimeUs <= endUs) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        val total: Int
                        val shorts = if (!pcmFloat) buf.asShortBuffer() else null
                        val floats = if (pcmFloat) buf.asFloatBuffer() else null
                        total = if (pcmFloat) floats!!.remaining() else shorts!!.remaining()
                        val frames = total / channels
                        var firstFrame = 0
                        if (info.presentationTimeUs < startUs) {
                            firstFrame = ((startUs - info.presentationTimeUs) / 1_000_000.0 * srcRate)
                                .toInt().coerceIn(0, frames)
                        }
                        for (f in firstFrame until frames) {
                            var sum = 0f
                            for (c in 0 until channels) {
                                val idx = f * channels + c
                                sum += if (pcmFloat) floats!!.get(idx) else shorts!!.get(idx) / 32768f
                            }
                            push(sum / channels)
                        }
                        onProgress(((info.presentationTimeUs - startUs).toFloat() / spanUs).coerceIn(0f, 1f))
                    }
                    dec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = dec.outputFormat
                    srcRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    pcmFloat = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    step = srcRate.toDouble() / TARGET_RATE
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
