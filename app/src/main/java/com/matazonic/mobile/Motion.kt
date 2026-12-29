package com.matazonic.mobile

import android.provider.Settings
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Seconds of movement so far. It stands still while paused, and for anyone who has animations turned off in Android. */
@Composable
internal fun drift(on: Boolean): FloatState {
    val t = remember { mutableFloatStateOf(0f) }
    val ctx = LocalContext.current
    val still = remember { runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) == 0f }
    LaunchedEffect(on, still) {
        if (!on || still) return@LaunchedEffect
        var last = 0L
        while (true) withInfiniteAnimationFrameMillis { if (last > 0) t.floatValue += (it - last).coerceAtMost(100) / 1000f; last = it }
    }
    return t
}

private fun wave(t: Float, seconds: Float) = sin(t * 2 * PI.toFloat() / seconds)

/** How long a sweep of light takes to come round again. */
private const val SHINE = 9f

/** The cover, slowly drifting and catching the light. "lively" moves more and tips from side to side. */
@Composable
internal fun MovingCover(url: Any?, size: Dp, radius: Dp, t: FloatState, style: String, modifier: Modifier = Modifier) {
    val lively = style == "lively"
    Box(
        modifier.size(size).graphicsLayer {
            if (lively) { cameraDistance = 14f * density; rotationY = 7f * wave(t.floatValue, 11f); rotationX = 4f * wave(t.floatValue, 8f) }
        }.clip(RoundedCornerShape(radius)).background(PanelHi).drawWithContent {
            drawContent()
            val at = (t.floatValue % SHINE) / SHINE * 2.4f - 0.7f
            if (at in -0.45f..1.45f) {
                val x = this.size.width * at; val w = this.size.width * 0.34f
                drawRect(Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = if (lively) 0.2f else 0.12f), Color.Transparent), Offset(x - w, 0f), Offset(x + w, w)))
            }
        },
    ) {
        AsyncImage(url, null, Modifier.fillMaxSize().graphicsLayer {
            val s = t.floatValue; val far = if (lively) 0.1f else 0.05f
            // Starts exactly still, so opening the player or pressing play never makes it jump.
            val k = 1f + far * (1 - cos(s * 2 * PI.toFloat() / 24f)) ; scaleX = k; scaleY = k
            val room = (k - 1f) / 2 * this.size.width
            translationX = room * 0.8f * wave(s, 17f); translationY = room * 0.8f * wave(s, 13f)
        }, contentScale = ContentScale.Crop)
    }
}
