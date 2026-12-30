package com.matazonic.mobile

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something to show when nothing has been played yet. */
private val sample = WidgetSong("Midnight Something", "The Test Band", true, false, "Dracula", false, 0.38f, "3:41", FloatArray(Waves.PARTS) { i -> (0.35 + 0.3 * kotlin.math.sin(i * 0.9) * kotlin.math.cos(i * 0.23) + 0.3 * kotlin.math.abs(kotlin.math.sin(i * 0.11))).toFloat().coerceIn(0.05f, 1f) }, 84_000)

/** A widget exactly as it will look, drawn by the same code. */
@Composable
private fun Face(look: WidgetLook, size: SizeFdp, wide: Dp, song: WidgetSong, art: Bitmap?, modifier: Modifier = Modifier, pixels: Int = 600_000) {
    val c = LocalContext.current
    val b by produceState<Bitmap?>(null, look, size, song, art) { value = withContext(Dispatchers.Default) { runCatching { WidgetArt.draw(c, look, song, art, size.w, size.h, pixels).picture }.getOrNull() } }
    Box(modifier.size(wide, wide * (size.h / size.w))) { b?.let { Image(it.asImageBitmap(), "${look.style.label} widget", Modifier.fillMaxSize()) } }
}

/** Choosing how one widget looks. */
@Composable
fun WidgetEditor(look: WidgetLook, size: SizeFdp, change: (WidgetLook) -> Unit) {
    val c = LocalContext.current
    val song = remember { Widget.words().takeIf { it.any } ?: sample }
    val art by produceState<Bitmap?>(null) { value = Widget.picture(c, Widget.state().art) }
    val shape = remember(size) { SizeFdp(size.w.coerceAtLeast(110f), size.h.coerceAtLeast(56f)) }
    BoxWithConstraints(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(minOf(shape.h, 340f).dp + 32.dp).clip(RoundedCornerShape(26.dp)), contentAlignment = Alignment.Center) {
        Backdrop(Modifier.fillMaxSize(), black = false)
        Face(look, shape, minOf(maxWidth - 24.dp, shape.w.dp, (340 * shape.w / shape.h).dp), song, art)
    }
    Heading("Style")
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(WidgetStyle.entries, key = { it.name }) { st ->
        val on = st == look.style
        Column(Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) PanelHi else PanelC.half()).then(if (on) Modifier.border(2.dp, Accent2, RoundedCornerShape(18.dp)) else Modifier).semantics { selected = on }.clickable(role = Role.RadioButton) { change(look.copy(style = st)) }.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(130.dp, 118.dp), contentAlignment = Alignment.Center) { Face(look.copy(style = st), shape, minOf(130.dp, (118 * shape.w / shape.h).dp), song, art, pixels = 160_000) }
            Txt(st.label, 13.sp, 700, if (on) Ink else Muted, Modifier.padding(top = 8.dp))
        }
    } }
    Section("Look") {
        Choice("Colours", look.colours, WidgetLook.colourChoices.filter { it.first != "wallpaper" || Build.VERSION.SDK_INT >= 31 }, "Album cover colours change with every song") { change(look.copy(colours = it)) }
        if (look.style in setOf(WidgetStyle.Classic, WidgetStyle.Record, WidgetStyle.Wave) && !(look.style == WidgetStyle.Record && shape.w < 230)) Level("See-through", look.see, 0..90, { "$it%" }) { change(look.copy(see = it)) }
        if (!(look.style == WidgetStyle.Record && shape.w < 230)) Level("Rounded corners", look.round, 0..44, { if (it == 0) "Square" else "$it" }, normal = 0) { change(look.copy(round = it)) }
        Toggle("Show progress", look.bar, "It moves along about every 15 seconds. The cassette's counter ticks every second") { change(look.copy(bar = it)) }
        if (shape.w >= 230) Toggle("Carry on with my book", look.book, "A button for the book you're part-way through, when there's room and music is on") { change(look.copy(book = it)) }
    }
}

/** Settings: adding widgets, and changing the ones already on the home screen. */
@Composable
fun WidgetsScreen(nav: Nav) {
    val c = LocalContext.current; val m = remember { AppWidgetManager.getInstance(c) }
    var tick by remember { mutableIntStateOf(0) }
    // Look again when you come back from the home screen.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val mine = remember(tick) { runCatching { Widget.ids(c) }.getOrDefault(emptyList()) }
    var look by remember { mutableStateOf(Session.prefs.widgetLook) }
    var size by remember { mutableStateOf(WidgetSize.Wide) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Widgets", nav)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
            if (mine.isNotEmpty()) Section("On your home screen") { mine.forEach { id ->
                val z = Widget.sizes(c, id).first(); LinkRow(Session.prefs.widget(id).style.label, WidgetSize.entries.minBy { kotlin.math.abs(it.dp.w - z.w) + kotlin.math.abs(it.dp.h - z.h) }.label, "Change") { c.startActivity(Intent(c, WidgetSetup::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)) }
            } }
            Heading("Add a new one")
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { WidgetSize.entries.forEach { z -> Pill(z.label, z == size) { size = z } } }
            Spacer(Modifier.height(12.dp))
            WidgetEditor(look, size.dp) { look = it; Session.prefs.widgetLook = it }
            BigButton("Add to home screen", Modifier.padding(16.dp).fillMaxWidth(), Ic.plus) {
                val ok = runCatching { m.isRequestPinAppWidgetSupported && m.requestPinAppWidget(ComponentName(c, size.provider), null, null) }.getOrDefault(false)
                if (!ok) Player.toast = "Hold your home screen, choose Widgets and look for Matazonic"
            }
            Txt("Or hold an empty part of your home screen, choose Widgets, then Matazonic. Every size is there, and you can drag a widget's edges to make it any other.", 13.sp, color = Muted, lines = 5, modifier = Modifier.padding(horizontal = 18.dp))
        }
    }
}

/** Opened by Android when a widget is added or its settings are chosen, and from the app's own Widgets page. */
class WidgetSetup : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        val id = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0) ?: 0
        val answer = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id); setResult(Activity.RESULT_CANCELED, answer)
        if (id == 0 || id !in Widget.ids(this)) { finish(); return }
        val size = Widget.sizes(this, id).first()
        setContent { MatazonicTheme {
            var look by remember { mutableStateOf(Session.prefs.widget(id)) }
            Box(Modifier.fillMaxSize()) {
                Backdrop(Modifier.fillMaxSize())
                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) { Txt("Widget look", 22.sp, 800, modifier = Modifier.weight(1f)); IcoBtn(Ic.close, "Cancel") { finish() } }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) { WidgetEditor(look, size) { look = it } }
                    BigButton("Done", Modifier.padding(16.dp).fillMaxWidth()) { Session.prefs.setWidget(id, look); Session.prefs.widgetLook = look; Widget.redraw(applicationContext); setResult(Activity.RESULT_OK, answer); finish() }
                }
            }
        } }
    }
}
