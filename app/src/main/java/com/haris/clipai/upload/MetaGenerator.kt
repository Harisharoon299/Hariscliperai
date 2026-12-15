package com.haris.clipai.upload

import android.net.Uri

/** A finished clip the user wants to upload. */
data class UploadDraft(
    val uri: Uri,
    val name: String,
    val vertical: Boolean,
    val durationSec: Long,
    val transcript: String,
    val presetTitle: String? = null,
    val presetDescription: String? = null,
    val presetTags: List<String>? = null,
    val presetScheduleAt: Long? = null
)

data class MetaSuggestion(val title: String, val description: String, val tags: List<String>)

/**
 * Rule-based suggestions from the clip's own subtitles (no AI model, no network).
 * They are a starting point: the user reviews and edits everything before approving.
 */
object MetaGenerator {
    private val stop = setOf(
        "the", "and", "for", "that", "this", "with", "you", "are", "was", "have", "not", "but", "what",
        "all", "can", "will", "just", "get", "got", "its", "from", "they", "your", "out", "about", "there",
        "like", "know", "one", "would", "them", "then", "than", "into", "only", "when", "here", "how",
        "who", "why", "him", "her", "his", "our", "has", "had", "did", "does", "been", "were", "very",
        "also", "yeah", "okay", "gonna", "dont", "cant", "thats", "im", "ive"
    )

    fun generate(transcript: String, fallbackName: String, durationSec: Long, vertical: Boolean): MetaSuggestion {
        val clean = transcript.replace(Regex("\\s+"), " ").trim()
        val words = Regex("\\p{L}{3,}").findAll(clean.lowercase()).map { it.value }
            .filter { it !in stop }.toList()
        val top = words.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }.map { it.key }.take(6)
        val sentences = clean.split(Regex("(?<=[.!?\u06D4\u061F])\\s+")).filter { it.length >= 8 }

        var title = when {
            sentences.isNotEmpty() -> sentences.first().trim().trimEnd('.', '!', '?', ',', '\u06D4', '\u061F')
            top.size >= 2 -> "${cap(top[0])} ${cap(top[1])} moment"
            else -> nameToTitle(fallbackName)
        }
        if (title.length > 70) title = title.take(67).trimEnd() + "..."
        title = cap(title)
        if (vertical && durationSec <= 180 && !title.contains("#shorts", ignoreCase = true)) {
            title += " #Shorts"
        }

        val hashtags = (top.take(3) + listOf("gaming", "highlights")).distinct().joinToString(" ") { "#$it" }
        val body = if (clean.isNotEmpty()) clean.take(300) else nameToTitle(fallbackName)
        val description = "$body\n\n$hashtags"

        val tags = ArrayList<String>()
        var total = 0
        for (t in (top + listOf("gaming", "gameplay", "highlights", "clips", "funny moments")).distinct()) {
            if (total + t.length + 1 > 450) break
            tags.add(t)
            total += t.length + 1
        }
        return MetaSuggestion(title, description, tags)
    }

    private fun cap(s: String) = if (s.isEmpty()) s else s.substring(0, 1).uppercase() + s.substring(1)

    private fun nameToTitle(name: String): String {
        val base = name.substringBeforeLast('.').replace(Regex("[_\\-]+"), " ")
            .replace(Regex("\\b(clip|video|vid|img)\\b|\\d+", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ").trim()
        return if (base.length >= 4) cap(base) else "Gaming highlight"
    }
}
