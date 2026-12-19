package com.haris.clipai.data

/** Optional free keys the user pastes in Settings. Nothing is hard-coded and nothing is shared. */
data class Integrations(
    val ytApiKey: String = "",
    val region: String = "US",
    val twitchId: String = "",
    val twitchSecret: String = "",
    val oauthId: String = "",
    val oauthSecret: String = "",
    val refreshToken: String = "",
    val geminiKey: String = "",
    val geminiModel: String = "gemini-2.0-flash",
    val pexelsKey: String = "",
    val pixabayKey: String = "",
    val elevenKey: String = "",
    val elevenVoice: String = "",
    val groqKey: String = "",
    val groqModel: String = "llama-3.3-70b-versatile",
    val openaiKey: String = "",
    val openaiModel: String = "gpt-4o-mini",
    val pollinationsKey: String = ""
) {
    val youtubeReady: Boolean get() = ytApiKey.isNotBlank()
    val twitchReady: Boolean get() = twitchId.isNotBlank() && twitchSecret.isNotBlank()
    val uploadReady: Boolean get() = oauthId.isNotBlank() && oauthSecret.isNotBlank()
    val connected: Boolean get() = refreshToken.isNotBlank()
}
