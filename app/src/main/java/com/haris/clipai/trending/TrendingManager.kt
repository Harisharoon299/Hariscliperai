package com.haris.clipai.trending

import com.haris.clipai.data.Integrations
import com.haris.clipai.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URLEncoder
import java.text.NumberFormat

data class TrendItem(val title: String, val subtitle: String, val thumbUrl: String?, val url: String)

data class TrendData(
    val youtube: List<TrendItem> = emptyList(),
    val twitchGames: List<TrendItem> = emptyList(),
    val twitchClips: List<TrendItem> = emptyList(),
    val clipsGame: String = "",
    val errors: List<String> = emptyList()
)

data class TrendUi(val loading: Boolean = false, val data: TrendData? = null)

/** Real data only: official YouTube Data API and Twitch Helix, using the user's own free keys. */
class TrendingManager(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(TrendUi())
    val state: StateFlow<TrendUi> = _state.asStateFlow()

    fun refresh(i: Integrations) {
        if (_state.value.loading) return
        _state.value = TrendUi(loading = true, data = _state.value.data)
        scope.launch {
            val errors = ArrayList<String>()
            var yt = emptyList<TrendItem>()
            var games = emptyList<TrendItem>()
            var clips = emptyList<TrendItem>()
            var clipsGame = ""
            try {
                withContext(Dispatchers.IO) {
                    if (i.youtubeReady) {
                        try {
                            yt = youtube(i)
                        } catch (e: IOException) {
                            errors.add("YouTube: ${e.message}")
                        }
                    }
                    if (i.twitchReady) {
                        try {
                            val token = twitchToken(i)
                            val (g, ids) = twitchGames(i, token)
                            games = g
                            if (ids.isNotEmpty()) {
                                clips = twitchClips(i, token, ids[0].first)
                                clipsGame = ids[0].second
                            }
                        } catch (e: IOException) {
                            errors.add("Twitch: ${e.message}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            }
            if (!i.youtubeReady && !i.twitchReady) {
                errors.add("No keys yet. Add a free YouTube API key and/or Twitch keys in Settings → Integrations.")
            }
            _state.value = TrendUi(false, TrendData(yt, games, clips, clipsGame, errors))
        }
    }

    private fun youtube(i: Integrations): List<TrendItem> {
        val region = i.region.trim().uppercase().ifBlank { "US" }
        val url = "https://www.googleapis.com/youtube/v3/videos?part=snippet,statistics&chart=mostPopular" +
            "&videoCategoryId=20&regionCode=${URLEncoder.encode(region, "UTF-8")}&maxResults=25" +
            "&key=${URLEncoder.encode(i.ytApiKey.trim(), "UTF-8")}"
        val items = Http.getJson(url).optJSONArray("items") ?: return emptyList()
        val nf = NumberFormat.getIntegerInstance()
        return (0 until items.length()).mapNotNull { k ->
            val o = items.optJSONObject(k) ?: return@mapNotNull null
            val id = o.optString("id")
            val sn = o.optJSONObject("snippet") ?: return@mapNotNull null
            val views = o.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull()
            TrendItem(
                title = sn.optString("title"),
                subtitle = sn.optString("channelTitle") + (if (views != null) " · ${nf.format(views)} views" else ""),
                thumbUrl = sn.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url"),
                url = "https://www.youtube.com/watch?v=$id"
            )
        }
    }

    private fun twitchToken(i: Integrations): String {
        val r = Http.call(
            "POST", "https://id.twitch.tv/oauth2/token", Http.FORM_HEADER,
            Http.form(
                mapOf(
                    "client_id" to i.twitchId.trim(),
                    "client_secret" to i.twitchSecret.trim(),
                    "grant_type" to "client_credentials"
                )
            )
        )
        if (r.code != 200) throw IOException(Http.errorMessage(r))
        return org.json.JSONObject(r.body).getString("access_token")
    }

    private fun twitchHeaders(i: Integrations, token: String) =
        mapOf("Client-Id" to i.twitchId.trim(), "Authorization" to "Bearer $token")

    private fun twitchGames(i: Integrations, token: String): Pair<List<TrendItem>, List<Pair<String, String>>> {
        val arr = Http.getJson("https://api.twitch.tv/helix/games/top?first=25", twitchHeaders(i, token))
            .optJSONArray("data") ?: return Pair(emptyList(), emptyList())
        val ids = ArrayList<Pair<String, String>>()
        val items = (0 until arr.length()).mapNotNull { k ->
            val o = arr.optJSONObject(k) ?: return@mapNotNull null
            val name = o.optString("name")
            ids.add(Pair(o.optString("id"), name))
            TrendItem(
                title = name,
                subtitle = "Top game on Twitch right now",
                thumbUrl = o.optString("box_art_url").replace("{width}", "285").replace("{height}", "380"),
                url = "https://www.twitch.tv/directory/category/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            )
        }
        return Pair(items, ids)
    }

    private fun twitchClips(i: Integrations, token: String, gameId: String): List<TrendItem> {
        val arr = Http.getJson(
            "https://api.twitch.tv/helix/clips?game_id=${URLEncoder.encode(gameId, "UTF-8")}&first=20",
            twitchHeaders(i, token)
        ).optJSONArray("data") ?: return emptyList()
        val nf = NumberFormat.getIntegerInstance()
        return (0 until arr.length()).mapNotNull { k ->
            val o = arr.optJSONObject(k) ?: return@mapNotNull null
            TrendItem(
                title = o.optString("title"),
                subtitle = o.optString("broadcaster_name") + " · ${nf.format(o.optLong("view_count"))} views",
                thumbUrl = o.optString("thumbnail_url"),
                url = o.optString("url")
            )
        }
    }
}
