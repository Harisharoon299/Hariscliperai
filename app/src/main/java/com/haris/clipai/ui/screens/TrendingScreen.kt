package com.haris.clipai.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haris.clipai.trending.TrendItem
import com.haris.clipai.ui.AppViewModel
import com.haris.clipai.ui.components.AppCard
import com.haris.clipai.ui.components.NeonButton
import com.haris.clipai.ui.components.RemoteImage
import com.haris.clipai.ui.theme.Danger
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.TextSecondary

@Composable
fun TrendingScreen(vm: AppViewModel, onSettings: () -> Unit) {
    val context = LocalContext.current
    val cfg by vm.integrations.collectAsStateWithLifecycle()
    val ui by vm.trending.state.collectAsStateWithLifecycle()

    LaunchedEffect(cfg) { vm.trending.refresh(cfg) }

    fun open(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Trending", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Live data from the official YouTube and Twitch APIs, using your own free keys. Nothing here is made up.",
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.trending.refresh(cfg) }, enabled = !ui.loading) {
                    Text("Refresh", color = Neon)
                }
                OutlinedButton(onClick = onSettings) { Text("Keys", color = Neon) }
            }
        }
        if (ui.loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Neon)
                }
            }
        }
        val d = ui.data
        if (d != null) {
            if (d.errors.isNotEmpty()) {
                item {
                    AppCard(Modifier.fillMaxWidth()) {
                        d.errors.forEach { Text(it, color = Danger, style = MaterialTheme.typography.bodyMedium) }
                        if (!cfg.youtubeReady && !cfg.twitchReady) {
                            Spacer(Modifier.height(10.dp))
                            NeonButton("Open Settings", onClick = onSettings)
                        }
                    }
                }
            }
            trendSection("YouTube gaming (${cfg.region})", d.youtube, ::open)
            trendSection("Trending games on Twitch", d.twitchGames, ::open)
            trendSection(
                if (d.clipsGame.isBlank()) "Popular Twitch clips" else "Popular Twitch clips: ${d.clipsGame}",
                d.twitchClips, ::open
            )
        }
    }
}

private fun LazyListScope.trendSection(title: String, list: List<TrendItem>, onOpen: (String) -> Unit) {
    if (list.isEmpty()) return
    item { Text(title, style = MaterialTheme.typography.titleMedium) }
    items(list.size) { idx ->
        val t = list[idx]
        AppCard(Modifier.fillMaxWidth(), onClick = { onOpen(t.url) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteImage(
                    t.thumbUrl,
                    Modifier.width(110.dp).height(66.dp).clip(RoundedCornerShape(10.dp))
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    Text(t.subtitle, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
