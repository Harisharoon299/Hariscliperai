package com.haris.clipai.ai

data class Moment(
    val startMs: Long,
    val endMs: Long,
    val peakMs: Long,
    /** How many dB louder than the surrounding minute this moment is. */
    val excessDb: Float
)

/**
 * Finds the moments that are clearly louder than their surroundings (shouting, explosions,
 * crowd or game-sound spikes). It scores loudness only; it does not "see" kills or wins.
 */
object HighlightDetector {
    private const val BASELINE_HALF = 60      // +-30 s of context at 0.5 s windows
    private const val SMOOTH_HALF = 2         // ~2 s smoothing
    private const val MIN_EXCESS_DB = 3f
    private const val SILENCE_DB = -45f
    private const val STRONG_DB = 6f

    fun detect(
        db: FloatArray,
        windowMs: Int,
        durationMs: Long,
        clipMs: Long,
        count: Int,
        chat: FloatArray? = null
    ): List<Moment> {
        val n = db.size
        if (n < 8 || count <= 0) return emptyList()

        val score = scores(db, chat)

        val clipLen = minOf(clipMs, durationMs)
        val suppressRadius = ((clipLen * 0.8) / windowMs).toInt().coerceAtLeast(1)
        val suppressed = BooleanArray(n)
        val moments = ArrayList<Moment>()

        for (round in 0 until count) {
            var best = -1
            var bestScore = MIN_EXCESS_DB
            for (i in 0 until n) {
                if (!suppressed[i] && score[i] > bestScore) {
                    best = i
                    bestScore = score[i]
                }
            }
            if (best < 0) break

            val peakMs = best.toLong() * windowMs + windowMs / 2
            val latestStart = maxOf(0L, durationMs - clipLen)
            val start = (peakMs - (clipLen * 0.65).toLong()).coerceIn(0L, latestStart)
            moments.add(Moment(start, start + clipLen, peakMs, bestScore))

            for (i in maxOf(0, best - suppressRadius)..minOf(n - 1, best + suppressRadius)) {
                suppressed[i] = true
            }
        }
        return moments
    }

    /** Per-window excitement: loudness above the local level, plus busy-chat bonus. */
    private fun scores(db: FloatArray, chat: FloatArray?): FloatArray {
        val n = db.size
        val baseline = FloatArray(n)
        val buf = FloatArray(2 * BASELINE_HALF + 1)
        for (i in 0 until n) {
            val lo = maxOf(0, i - BASELINE_HALF)
            val hi = minOf(n - 1, i + BASELINE_HALF)
            val len = hi - lo + 1
            System.arraycopy(db, lo, buf, 0, len)
            java.util.Arrays.sort(buf, 0, len)
            baseline[i] = buf[len / 2]
        }

        val score = FloatArray(n)
        for (i in 0 until n) {
            val lo = maxOf(0, i - SMOOTH_HALF)
            val hi = minOf(n - 1, i + SMOOTH_HALF)
            var excess = 0f
            var level = 0f
            for (j in lo..hi) {
                excess += db[j] - baseline[j]
                level += db[j]
            }
            val k = (hi - lo + 1).toFloat()
            score[i] = if (level / k < SILENCE_DB) 0f else excess / k
        }

        // Optional: bursts of chat messages (per ~10 s) raise the score of that moment.
        if (chat != null && chat.size >= 8) {
            val m = minOf(n, chat.size)
            val sm = FloatArray(m)
            for (i in 0 until m) {
                var s = 0f
                for (j in maxOf(0, i - 10)..minOf(m - 1, i + 10)) s += chat[j]
                sm[i] = s
            }
            val tmp = FloatArray(2 * 120 + 1)
            for (i in 0 until m) {
                val lo = maxOf(0, i - 120)
                val hi = minOf(m - 1, i + 120)
                val len = hi - lo + 1
                System.arraycopy(sm, lo, tmp, 0, len)
                java.util.Arrays.sort(tmp, 0, len)
                val med = tmp[len / 2]
                score[i] += ((sm[i] - med) / (med + 3f)).coerceIn(0f, 3f) * 3f
            }
        }
        return score
    }

    /**
     * "Smart" mode: every clearly strong moment (6+ dB above its surroundings), each with its own
     * length between [minMs] and [maxMs], up to [maxCount]. Weak parts of the video are skipped.
     * Returns an empty list when nothing in the video stands out.
     */
    fun detectAuto(
        db: FloatArray,
        windowMs: Int,
        durationMs: Long,
        minMs: Long,
        maxMs: Long,
        maxCount: Int,
        chat: FloatArray? = null
    ): List<Moment> {
        val n = db.size
        if (n < 8 || maxCount <= 0) return emptyList()
        val score = scores(db, chat)
        val pre = (4000 / windowMs).coerceAtLeast(1)
        val taken = BooleanArray(n)
        val out = ArrayList<Moment>()
        var attempts = 0

        while (out.size < maxCount && attempts < n) {
            attempts++
            var best = -1
            var bestScore = STRONG_DB
            for (i in 0 until n) {
                if (!taken[i] && score[i] > bestScore) {
                    best = i
                    bestScore = score[i]
                }
            }
            if (best < 0) break

            val keep = maxOf(2.5f, bestScore * 0.35f)
            var a = best
            while (a > 0 && !taken[a - 1] && score[a - 1] > keep) a--
            var b = best
            while (b < n - 1 && !taken[b + 1] && score[b + 1] > keep) b++

            val peakMs = best.toLong() * windowMs + windowMs / 2
            var startMs = maxOf(0L, (a - pre).toLong() * windowMs)
            var endMs = minOf(durationMs, (b + pre + 1).toLong() * windowMs)
            val len = endMs - startMs
            if (len < minMs) {
                startMs = peakMs - (minMs * 0.65).toLong()
                endMs = startMs + minMs
            } else if (len > maxMs) {
                startMs = peakMs - (maxMs * 0.65).toLong()
                endMs = startMs + maxMs
            }
            if (startMs < 0) {
                endMs -= startMs
                startMs = 0
            }
            if (endMs > durationMs) {
                startMs = maxOf(0L, startMs - (endMs - durationMs))
                endMs = durationMs
            }

            val overlaps = out.any { m ->
                val inter = minOf(m.endMs, endMs) - maxOf(m.startMs, startMs)
                inter > (endMs - startMs) * 0.2
            }
            val si = maxOf(0, (startMs / windowMs).toInt() - pre)
            val ei = minOf(n - 1, (endMs / windowMs).toInt() + pre)
            if (overlaps || endMs - startMs < 3000) {
                for (i in maxOf(0, best - pre)..minOf(n - 1, best + pre)) taken[i] = true
                continue
            }
            out.add(Moment(startMs, endMs, peakMs, bestScore))
            for (i in si..ei) taken[i] = true
        }
        return out
    }
}
