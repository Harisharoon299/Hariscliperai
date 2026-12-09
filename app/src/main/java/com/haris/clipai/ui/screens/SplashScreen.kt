package com.haris.clipai.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import com.haris.clipai.ui.theme.Neon
import com.haris.clipai.ui.theme.TextSecondary
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(onDone: () -> Unit) {
    val scale = remember { Animatable(0.6f) }
    val alpha = remember { Animatable(0f) }
    val finish = rememberUpdatedState(onDone)
    LaunchedEffect(Unit) {
        alpha.animateTo(1f, tween(400))
        scale.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
        delay(450)
        finish.value.invoke()
    }
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Filled.Bolt, null, tint = Neon,
            modifier = Modifier.size(96.dp).scale(scale.value)
        )
        Spacer(Modifier.height(16.dp))
        Text("HARIS CLIP AI", style = MaterialTheme.typography.headlineMedium, color = Neon)
        Spacer(Modifier.height(6.dp))
        Text("Gaming clips · on-device · free", color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium)
    }
}
