package com.haris.clipai.captions

import java.util.Locale

data class CaptionWord(val text: String, val startMs: Long, val endMs: Long)

data class CaptionDoc(
    val projectId: String,
    val language: String,
    val model: String,
    val rangeStartMs: Long,
    val rangeEndMs: Long,
    val offsetMs: Long,
    val words: List<CaptionWord>
)

data class CaptionGroup(val words: List<CaptionWord>, val firstIndex: Int) {
    val startMs: Long get() = words.first().startMs
    val endMs: Long get() = words.last().endMs
    val text: String get() = words.joinToString(" ") { it.text }
}

data class CaptionStyle(
    val sizePct: Float = 0.06f,
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val highlightColor: Int = 0xFF39FF14.toInt(),
    val positionY: Float = -0.6f,
    val wordsPerLine: Int = 3,
    val font: Int = 0,
    val animated: Boolean = true
)

object CaptionGrouper {
    private const val STOPS = ".!?\u060C\u06D4\u061F"

    fun group(words: List<CaptionWord>, perGroup: Int): List<CaptionGroup> {
        val out = mutableListOf<CaptionGroup>()
        var cur = mutableListOf<CaptionWord>()
        var firstIdx = 0
        words.forEachIndexed { i, w ->
            if (cur.isNotEmpty()) {
                val prev = cur.last()
                val gap = w.startMs - prev.endMs
                if (cur.size >= perGroup || gap > 700 || (prev.text.isNotEmpty() && prev.text.last() in STOPS)) {
                    out += CaptionGroup(cur, firstIdx)
                    cur = mutableListOf()
                    firstIdx = i
                }
            }
            cur.add(w)
        }
        if (cur.isNotEmpty()) out += CaptionGroup(cur, firstIdx)
        return out
    }
}

object CaptionOps {
    /** Replaces the words of a group with edited text; timing is kept (or spread evenly). */
    fun editGroup(words: List<CaptionWord>, group: CaptionGroup, newText: String): List<CaptionWord> {
        val tokens = newText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val before = words.subList(0, group.firstIndex)
        val after = words.subList(group.firstIndex + group.words.size, words.size)
        val replaced: List<CaptionWord> = when {
            tokens.isEmpty() -> emptyList()
            tokens.size == group.words.size ->
                tokens.mapIndexed { i, t -> group.words[i].copy(text = t) }
            else -> {
                val s = group.startMs
                val step = (group.endMs - s).toDouble() / tokens.size
                tokens.mapIndexed { i, t ->
                    CaptionWord(t, s + (step * i).toLong(), s + (step * (i + 1)).toLong())
                }
            }
        }
        return before + replaced + after
    }

    fun removeGroup(words: List<CaptionWord>, group: CaptionGroup): List<CaptionWord> =
        words.subList(0, group.firstIndex) + words.subList(group.firstIndex + group.words.size, words.size)
}

object SrtWriter {
    fun build(doc: CaptionDoc, clipStartMs: Long, clipEndMs: Long): String {
        val shifted = doc.words.map { it.copy(startMs = it.startMs + doc.offsetMs, endMs = it.endMs + doc.offsetMs) }
        val sb = StringBuilder()
        var n = 1
        for (g in CaptionGrouper.group(shifted, 6)) {
            if (g.endMs <= clipStartMs || g.startMs >= clipEndMs) continue
            val s = maxOf(0L, g.startMs - clipStartMs)
            val e = maxOf(s + 300, g.endMs - clipStartMs)
            sb.append(n++).append('\n')
                .append(fmt(s)).append(" --> ").append(fmt(e)).append('\n')
                .append(g.text).append("\n\n")
        }
        return sb.toString()
    }

    private fun fmt(ms: Long): String {
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val r = ms % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, r)
    }
}
