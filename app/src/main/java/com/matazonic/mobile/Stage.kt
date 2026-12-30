package com.matazonic.mobile

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlin.math.abs

/** The mixes, as the headline act: one big picture in the lights, with the next ones waiting in the wings. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MainStage(title: String, names: List<String>, play: (String) -> Unit) {
    // Your biggest kind of music stands in the middle, with one either side.
    val acts = remember(names) { if (names.size < 3) names else listOf(names[1], names[0]) + names.drop(2) }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = if (acts.size < 3) 0 else 1)
    val dark = Look.palette.dark
    BoxWithConstraints(Modifier.padding(top = 14.dp, bottom = 4.dp).fillMaxWidth().drawBehind { lights(if (dark) 1f else 0.55f) }) {
        val w = (maxWidth * 0.66f).coerceAtMost(300.dp); val edge = (maxWidth - w) / 2
        Column(Modifier.padding(top = 20.dp, bottom = 22.dp)) {
            Txt(title, 27.sp, 800, modifier = Modifier.align(Alignment.CenterHorizontally).semantics { heading() })
            LazyRow(
                Modifier.padding(top = 16.dp), state, contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(14.dp),
                flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Center),
            ) {
                itemsIndexed(acts, key = { _, n -> n }) { i, n ->
                    Box(
                        Modifier.size(w).graphicsLayer {
                            // The further from the middle, the smaller and dimmer.
                            val l = state.layoutInfo; val me = l.visibleItemsInfo.firstOrNull { it.index == i }
                            val off = if (me == null) 1f else (abs(me.offset + me.size / 2f - (l.viewportStartOffset + l.viewportEndOffset) / 2f) / me.size).coerceIn(0f, 1f)
                            val k = 1f - 0.14f * off; scaleX = k; scaleY = k; alpha = 1f - 0.4f * off
                        }.clip(RoundedCornerShape(28.dp)).background(PanelHi).clickable(role = Role.Button, onClickLabel = "Play") { play(n) },
                    ) {
                        AsyncImage(MixArt.forGenre(n), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Row(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.8f)))).padding(start = 18.dp, end = 14.dp, top = 44.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 10.dp)) { Txt("$n mix", 21.sp, 800, Color.White, lines = 2); Txt("From your library", 13.sp, color = Color.White.copy(alpha = 0.85f), modifier = Modifier.padding(top = 2.dp)) }
                            Box(Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).background(Accent), contentAlignment = Alignment.Center) { Ico(Ic.play, 22.dp, Look.onAccent) }
                        }
                    }
                }
            }
        }
    }
}

/** Two beams from above, crossing on the middle of the stage, in the theme's own colours. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.lights(strength: Float) {
    val w = size.width; val h = size.height
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Accent.copy(alpha = 0.20f * strength), Accent2.copy(alpha = 0.16f * strength), Color.Transparent)))
    fun beam(from: Float, to: Float, c: Color) {
        val p = Path().apply { moveTo(w * from - w * 0.02f, 0f); lineTo(w * from + w * 0.02f, 0f); lineTo(w * to + w * 0.26f, h); lineTo(w * to - w * 0.26f, h); close() }
        drawPath(p, Brush.verticalGradient(0f to Color.Transparent, 0.10f to c.copy(alpha = 0.42f * strength), 0.55f to c.copy(alpha = 0.12f * strength), 1f to Color.Transparent))
    }
    beam(0.08f, 0.62f, Accent2); beam(0.92f, 0.38f, Hl)
    drawOval(Brush.radialGradient(listOf(Accent.copy(alpha = 0.35f * strength), Color.Transparent), Offset(w / 2, h * 0.93f), w * 0.5f), Offset(0f, h * 0.84f), Size(w, h * 0.16f))
}
