package com.haris.clipai.data

data class VideoProject(
    val id: String,
    val uri: String,
    val name: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val importedAt: Long,
    /** True when the app had to copy the video into its own storage. */
    val ownsCopy: Boolean
) {
    val orientationLabel: String
        get() = when {
            width > height -> "Landscape"
            height > width -> "Portrait"
            else -> "Square"
        }
    val resolutionLabel: String get() = "${width}×${height}"
}

enum class AspectRatio(val label: String) {
    VERTICAL("9:16"),
    LANDSCAPE("16:9"),
    SQUARE("1:1")
}

enum class SubtitleLanguage(val label: String) {
    AUTO("Auto-detect"),
    ENGLISH("English"),
    URDU("Urdu"),
    HINDI("Hindi")
}

data class AppSettings(
    val onboardingDone: Boolean = false,
    val ratio: AspectRatio = AspectRatio.VERTICAL,
    val maxClipSeconds: Int = 60,
    val language: SubtitleLanguage = SubtitleLanguage.AUTO
)

data class ImportUiState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val stage: String = "",
    val messages: List<String> = emptyList()
)
