package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** # for numbers and anything else, then A to Z. */
val alphabet: List<Char> = listOf('#') + ('A'..'Z')

/** Without any quotes or brackets it starts with, so 'Salem's Lot is with the S's. */
private fun filed(name: String) = name.trim().let { n -> n.dropWhile { !it.isLetterOrDigit() }.ifEmpty { n } }

/** The letter a name is filed under. É counts as E. */
fun letterOf(name: String): Char =
    java.text.Normalizer.normalize(filed(name), java.text.Normalizer.Form.NFD).firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' } ?: '#'

private val digits = Regex("\\d+")

/** Same order as the letters down the side, whatever order the server sent. Book 2 comes before Book 10. */
fun <T> byLetter(list: List<T>, name: (T) -> String): List<T> = list
    .map { x -> val n = filed(name(x)); Triple(alphabet.indexOf(letterOf(n)), digits.replace(n) { it.value.trimStart('0').padStart(12, '0') }, x) }
    .sortedWith(compareBy<Triple<Int, String, T>> { it.first }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.second }).map { it.third }

/** Where to go for a letter: its first name, or the nearest one after it (or before, at the end) when nothing starts with it. */
fun placeOf(letter: Char, names: List<String>): Int {
    val want = alphabet.indexOf(letter)
    return names.indexOfFirst { alphabet.indexOf(letterOf(it)) >= want }.takeIf { it >= 0 } ?: names.lastIndex
}

/** [placeOf] for every letter, in one go. */
fun placesOf(names: List<String>): Map<Char, Int> {
    val at = names.map { alphabet.indexOf(letterOf(it)) }
    return alphabet.withIndex().associate { (want, c) -> c to (at.indexOfFirst { it >= want }.takeIf { it >= 0 } ?: names.lastIndex) }
}

/** Short lists are quicker without the letters. */
fun needsLetters(names: List<String>) = names.size > 12 && names.map(::letterOf).toSet().size > 3

@Composable
fun BoxScope.Letters(names: List<String>, list: LazyListState) = Letters(names, { list.firstVisibleItemIndex }) { list.scrollToItem(it) }

/** In a grid, the letter lit up is the one the top row ends on, so it's the one you just tapped. */
@Composable
fun BoxScope.Letters(names: List<String>, grid: LazyGridState) = Letters(names, {
    val top = grid.firstVisibleItemIndex; val seen = grid.layoutInfo.visibleItemsInfo
    val row = seen.firstOrNull { it.index == top }?.row
    seen.filter { it.row == row }.maxOfOrNull { it.index } ?: top
}) { grid.scrollToItem(it) }

/** A to Z down the side of a long list. Tap a letter, or slide along them. */
@Composable
private fun BoxScope.Letters(names: List<String>, first: () -> Int, jump: suspend (Int) -> Unit) {
    val have = remember(names) { names.map(::letterOf).toSet() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var held by remember { mutableStateOf<Char?>(null) }
    val here by remember(names) { derivedStateOf { names.getOrNull(first())?.let(::letterOf) } }
    // Worked out once, so sliding stays smooth in a library of thousands.
    val places = remember(names) { placesOf(names) }
    fun go(c: Char) { scope.launch { jump(places.getValue(c).coerceAtLeast(0)) } }
    BoxWithConstraints(Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp).width(30.dp), contentAlignment = Alignment.Center) {
        val each = (maxHeight / alphabet.size).coerceAtMost(24.dp)
        Column(
            Modifier.fillMaxWidth().pointerInput(names) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun at(y: Float) {
                        val c = alphabet[(y / size.height * alphabet.size).toInt().coerceIn(0, alphabet.lastIndex)]
                        if (c != held) { held = c; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); go(c) }
                    }
                    try {
                        down.consume(); at(down.position.y)
                        while (true) {
                            val p = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!p.pressed) break
                            if (p.positionChange().y != 0f) at(p.position.y)
                            p.consume()
                        }
                    } finally { held = null }
                }
            },
        ) {
            alphabet.forEach { c ->
                val on = c == (held ?: here)
                Box(
                    Modifier.fillMaxWidth().height(each).clearAndSetSemantics { contentDescription = "Jump to ${if (c == '#') "numbers" else "$c"}"; onClick { go(c); true } },
                    contentAlignment = Alignment.Center,
                ) { Txt("$c", (each.value * 0.58f).coerceIn(8f, 13f).sp, if (on) 800 else 600, if (on) Accent2 else if (c in have) Ink else Muted.copy(alpha = 0.4f)) }
            }
        }
    }
    held?.let { c ->
        Box(Modifier.align(Alignment.Center).size(96.dp).clip(RoundedCornerShape(28.dp)).background(Look.solid.copy(alpha = 0.94f)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { Txt("$c", 48.sp, 800, Accent2) }
    }
}
