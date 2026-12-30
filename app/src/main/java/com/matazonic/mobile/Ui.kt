@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalTextApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.matazonic.mobile

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// ---------------------------------------------------------------- theme

/** The look right now: the chosen theme plus the person's own tweaks. */
object Look {
    var palette by mutableStateOf(Themes.retro)
        private set
    var picture by mutableStateOf<ImageBitmap?>(null)
        private set
    var glow by mutableStateOf(true)
        private set
    var black by mutableStateOf(false)
        private set
    /** Main colour picked out of the current artwork, when that's switched on. */
    var art by mutableStateOf<Color?>(null)

    val accent: Color get() = art ?: palette.accent
    val onAccent: Color get() = if (art != null) (if (accent.luminance() > 0.4f) Color(0xFF0B0420) else Color.White) else palette.onAccent
    val solid: Color get() = if (black) Color.Black else palette.bg.copy(alpha = 1f)

    fun load() {
        val p = Session.prefs
        var t = Themes.byName(p.theme)
        if (p.accent != 0) {
            val c = Color(p.accent)
            t = t.copy(accent = c, onAccent = if (c.luminance() > 0.4f) Color(0xFF0B0420) else Color.White)
        }
        palette = t; glow = p.glow; black = p.pureBlack
        if (!p.artColours) art = null
        picture = p.picture.takeIf { it.isNotBlank() && File(it).exists() }?.let { runCatching { BitmapFactory.decodeFile(it)?.asImageBitmap() }.getOrNull() }
    }
}

val Ink get() = Look.palette.ink
val Muted get() = Look.palette.muted
val PanelC get() = Look.palette.panel
val PanelHi get() = Look.palette.panelHi
val Accent get() = Look.accent
val Accent2 get() = Look.palette.accent2
val Hl get() = Look.palette.highlight
/** 50% see-through, so the background shows behind it. */
fun Color.half() = copy(alpha = alpha * 0.5f)
/** For things that sit over moving content and must stay readable. */
val SolidPanel: Color get() = if (PanelHi.alpha > 0.85f) PanelHi.copy(alpha = 1f) else Color(0xFF3A3354)

private fun inter(w: Int) = Font(R.font.inter, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
val Inter = FontFamily(inter(400), inter(500), inter(600), inter(700), inter(800))
val Audiowide = FontFamily(Font(R.font.audiowide))

@Composable
fun MatazonicTheme(content: @Composable () -> Unit) {
    val base = if (Look.palette.dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colorScheme = base.copy(primary = Accent, onPrimary = Look.onAccent, background = Look.solid, surface = Look.solid, onSurface = Ink, onBackground = Ink, secondary = Accent2),
        typography = Typography().let { t -> t.copy(bodyLarge = t.bodyLarge.copy(fontFamily = Inter)) },
    ) {
        CompositionLocalProvider(LocalTextStyle provides TextStyle(fontFamily = Inter, color = Ink, fontSize = 15.sp), LocalContentColor provides Ink, content = content)
    }
}

/** The theme's picture with its tint over it. */
@Composable
fun Backdrop(modifier: Modifier = Modifier, palette: Palette = Look.palette, picture: ImageBitmap? = Look.picture, black: Boolean = Look.black) {
    Box(modifier.background(if (black) Color.Black else palette.bg.copy(alpha = 1f))) {
        if (black) return@Box
        if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else palette.backdropImage?.let { Image(painterResource(it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(palette.bg, palette.bg.copy(alpha = (palette.bg.alpha + 0.2f).coerceAtMost(0.88f))))))
    }
}

// ---------------------------------------------------------------- icons

private fun icon(d: String, fill: Boolean = false, w: Float = 2f): ImageVector =
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).addPath(
        addPathNodes(d), fill = if (fill) SolidColor(Color.Black) else null, stroke = if (fill) null else SolidColor(Color.Black),
        strokeLineWidth = w, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

object Ic {
    val home = icon("M4 11l8-7 8 7v9h-5v-6H9v6H4z")
    val search = icon("M11 4a7 7 0 1 0 0 14a7 7 0 0 0 0-14zM16 16l5 5")
    val library = icon("M5 4v16M10 4v16M15 4l4 16")
    val download = icon("M12 4v11M7 11l5 5l5-5M5 20h14")
    val palette = icon("M12 3a9 9 0 1 0 0 18c1.5 0 2-1 2-2c0-1.5 1-2 2-2h2a3 3 0 0 0 3-3c0-6-4-11-9-11zM7.5 11h.01M11 7.5h.01M16 9h.01")
    val settings = icon("M4 7h9.5M18.5 7h1.5M4 17h1.5M10.5 17h9.5M16 4.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 0 0 0-5zM8 14.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 0 0 0-5z")
    val play = icon("M7 4v16l13-8z", true)
    val pause = icon("M6 4h4v16H6zM14 4h4v16h-4z", true)
    val next = icon("M17 5h2.5v14H17zM4.5 5v14l11-7z", true)
    val prev = icon("M4.5 5H7v14H4.5zM19.5 5v14l-11-7z", true)
    val shuffle = icon("M16 3h5v5M4 20L21 3M21 16v5h-5M15 15l6 6M4 4l5 5")
    val repeat = icon("M17 2l4 4l-4 4M3 11V9a3 3 0 0 1 3-3h15M7 22l-4-4l4-4M21 13v2a3 3 0 0 1-3 3H3")
    private const val HEART = "M12 20.5s-8.5-5-8.5-11A4.7 4.7 0 0 1 12 6.7A4.7 4.7 0 0 1 20.5 9.5c0 6-8.5 11-8.5 11z"
    val heart = icon(HEART)
    val heartOn = icon(HEART, true)
    val more = icon("M12 5h.01M12 12h.01M12 19h.01", w = 3.5f)
    val back = icon("M15 5l-7 7l7 7")
    val chevron = icon("M9 5l7 7l-7 7")
    val up = icon("M5 15l7-7l7 7")
    val grip = icon("M5 8h14M5 12h14M5 16h14")
    val edit = icon("M4 20h4L19 9l-4-4L4 16zM13 7l4 4")
    val note = icon("M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z")
    val book = icon("M4 19.5V5a2 2 0 0 1 2-2h14v14H6.5a2.5 2.5 0 0 0 0 5H20v-5")
    val sound = icon("M4 9h4l5-4v14l-5-4H4zM16.5 9a4 4 0 0 1 0 6M19 6.5a8 8 0 0 1 0 11")
    val person = icon("M12 4a4 4 0 1 0 0 8a4 4 0 0 0 0-8zM4.5 20c.5-4 3.5-6 7.5-6s7 2 7.5 6")
    val info = icon("M12 3a9 9 0 1 0 0 18a9 9 0 0 0 0-18zM12 11v5M12 8h.01")
    val update = icon("M20 5v5h-5M4 19v-5h5M19.5 10a8 8 0 0 0-14-2.5M4.5 14a8 8 0 0 0 14 2.5")
    val save = icon("M5 4h11l3 3v13H5zM8 4v5h7V4M8 20v-6h8v6")
    val rows = icon("M4 5h16v5H4zM4 14h16v5H4z")
    val down = icon("M5 9l7 7l7-7")
    val moon = icon("M20 14.5A8.5 8.5 0 1 1 9.5 4a7 7 0 0 0 10.5 10.5z")
    val cast = icon("M4 9V6h16v13h-6M4 19h.01M4 15.5a3.5 3.5 0 0 1 3.5 3.5M4 12a7 7 0 0 1 7 7")
    val tv = icon("M3.5 5h17v11h-17zM8 20h8")
    val phone = icon("M7.5 3h9v18h-9zM11 18h2")
    val queue = icon("M4 6h16M4 12h10M4 18h7M17 13v7l5-3.5z")
    val lyrics = icon("M4 5h16v11H11l-4 4v-4H4zM8 9h8M8 12h5")
    val bookmark = icon("M7 4h10v16l-5-4l-5 4z")
    val chapters = icon("M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01")
    val podcast = icon("M12 11v.01M12 15v6M8 15a5 5 0 1 1 8 0M5.5 18a9 9 0 1 1 13 0")
    val back30 = icon("M4 5v5h5M4.5 10a8 8 0 1 1-.5 4")
    val fwd30 = icon("M20 5v5h-5M19.5 10a8 8 0 1 0 .5 4")
    val check = icon("M5 12.5l5 5l9.5-11", w = 2.5f)
    val close = icon("M6 6l12 12M18 6L6 18")
    val star = icon("M12 2.8l2.85 5.9l6.45.9l-4.7 4.5l1.15 6.4L12 17.4l-5.75 3.1l1.15-6.4l-4.7-4.5l6.45-.9z", true)
    val minus = icon("M5 12h14")
    val plus = icon("M12 5v14M5 12h14")
    val path = icon("M5 17a2 2 0 1 0 0 4a2 2 0 0 0 0-4zM19 3a2 2 0 1 0 0 4a2 2 0 0 0 0-4zM7 19h8a3.5 3.5 0 0 0 0-7H9a3.5 3.5 0 0 1 0-7h8")
}

@Composable
fun Ico(i: ImageVector, size: Dp = 22.dp, tint: Color = Ink) = Icon(i, null, Modifier.size(size), tint)

@Composable
fun IcoBtn(i: ImageVector, label: String, size: Dp = 22.dp, tint: Color = Ink, box: Dp = 48.dp, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(box).clip(CircleShape).clickable(enabled, onClickLabel = label, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(i, label, Modifier.size(size), if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

// ---------------------------------------------------------------- small pieces

@Composable
fun Txt(t: String, size: TextUnit = 15.sp, weight: Int = 500, color: Color = Ink, modifier: Modifier = Modifier, lines: Int = 1, align: TextAlign? = null) =
    Text(t, modifier, color, size, fontWeight = FontWeight(weight), fontFamily = Inter, maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.3f, textAlign = align)

@Composable
fun Wordmark(size: TextUnit) = Text(
    "MATAZONIC", maxLines = 1, softWrap = false,
    style = TextStyle(brush = Look.palette.wordmark, fontFamily = Audiowide, fontSize = size, letterSpacing = size * 0.06f),
)

@Composable
fun Heading(t: String, modifier: Modifier = Modifier) = Txt(t, 20.sp, 800, modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp).semantics { heading() })

@Composable
fun Cover(url: Any?, size: Dp, radius: Dp = 10.dp, modifier: Modifier = Modifier) = AsyncImage(
    url, null, modifier.size(size).clip(RoundedCornerShape(radius)).background(PanelHi), contentScale = ContentScale.Crop,
)

@Composable
fun Pill(t: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(vertical = 4.dp).height(38.dp).clip(RoundedCornerShape(19.dp)).background(if (on) Ink else PanelC.copy(alpha = PanelC.alpha.coerceAtMost(0.75f)))
            .clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 15.dp), contentAlignment = Alignment.Center,
    ) { Txt(t, 13.sp, 600, if (on) (if (Look.palette.dark) Color(0xFF14101F) else Color.White) else Ink) }
}

@Composable
fun BigButton(t: String, modifier: Modifier = Modifier, icon: ImageVector? = null, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier.height(50.dp).glow(primary && enabled, RoundedCornerShape(25.dp)).clip(RoundedCornerShape(25.dp)).background(if (primary) Accent.copy(alpha = if (enabled) 1f else 0.5f) else PanelHi)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = if (primary) Look.onAccent else Ink
        icon?.let { Ico(it, 18.dp, c) }
        Txt(t, 16.sp, 800, c)
    }
}

/** A soft neon glow in the main colour, when it's switched on in Themes. */
fun Modifier.glow(on: Boolean, shape: Shape): Modifier = if (on && Look.glow) shadow(18.dp, shape, clip = false, ambientColor = Look.accent, spotColor = Look.accent) else this

@Composable
fun Bar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp, track: Color = PanelC, color: Color = Accent2) {
    Box(modifier.height(height).clip(RoundedCornerShape(height)).background(track)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color))
    }
}

@Composable
fun Toggle(name: String, on: Boolean, note: String? = null, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { change(!on) }.heightIn(min = 60.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Txt(name, 15.sp, 600, lines = 2)
            note?.let { Txt(it, 13.sp, color = Muted, lines = 3) }
        }
        Switch(on, null, colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = Look.onAccent, uncheckedTrackColor = Look.solid, uncheckedThumbColor = Muted, uncheckedBorderColor = Muted))
    }
}

/** A rounded, see-through settings card. */
@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(PanelC.copy(alpha = PanelC.alpha.coerceAtMost(0.7f))).padding(horizontal = 18.dp, vertical = 8.dp), content = content)

@Composable
fun Field(label: String, value: String, hint: String = "", secret: Boolean = false, type: KeyboardType = KeyboardType.Text, change: (String) -> Unit) {
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), label = { Text(label, fontFamily = Inter) }, placeholder = { Text(hint, fontFamily = Inter, color = Muted) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else type, autoCorrectEnabled = false),
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Accent, unfocusedBorderColor = Muted, focusedTextColor = Ink, unfocusedTextColor = Ink, cursorColor = Accent,
            focusedLabelColor = Hl, unfocusedLabelColor = Muted, focusedContainerColor = Look.solid, unfocusedContainerColor = Look.solid,
        ),
    )
}

/** A list row: artwork, two lines and something on the right. */
@Composable
fun ItemRow(art: Any?, title: String, sub: String, modifier: Modifier = Modifier, round: Boolean = false, active: Boolean = false, onLong: (() -> Unit)? = null, end: @Composable () -> Unit = {}, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().combinedClickable(onLongClick = onLong, onClick = onClick).padding(start = 16.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (art != null) { Cover(art, 50.dp, if (round) 25.dp else 12.dp); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Txt(title, 15.sp, 700, if (active) Accent2 else Ink)
            if (sub.isNotBlank()) Txt(sub, 13.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
        }
        end()
    }
}

/** A square cover with its name under it, for the sideways rows and grids. */
@Composable
fun CoverCard(art: Any?, title: String, sub: String, width: Dp, modifier: Modifier = Modifier, progress: Float? = null, round: Boolean = false, onLong: (() -> Unit)? = null, badge: Quality? = null, count: Int = 0, onClick: () -> Unit) {
    Column(modifier.width(width).clip(RoundedCornerShape(if (width < 80.dp) 3.dp else 12.dp)).combinedClickable(onLongClick = onLong, onClick = onClick)) {
        Box { Cover(art, width, if (round) width / 2 else if (width < 80.dp) 9.dp else 14.dp); badge?.let { QualityBadge(it, (width * 0.24f).coerceIn(22.dp, 40.dp), Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 6.dp)) }
            // How many books are behind this cover.
            if (count > 0) { val h = if (width < 80.dp) 19.dp else 25.dp; Box(Modifier.align(Alignment.TopEnd).padding(if (width < 80.dp) 3.dp else 6.dp).height(h).widthIn(min = h).clip(RoundedCornerShape(h / 2)).background(Accent).padding(horizontal = 5.dp).clearAndSetSemantics { contentDescription = "$count books" }, contentAlignment = Alignment.Center) { Txt("$count", if (width < 80.dp) 11.sp else 13.sp, 800, Look.onAccent) } }
        }
        if (progress != null) Bar(progress, Modifier.padding(top = 8.dp).fillMaxWidth(), track = PanelHi)
        // Tiny covers only have room for the name.
        if (width < 80.dp) Txt(title, if (width < 66.dp) 11.sp else 12.sp, 600, modifier = Modifier.padding(top = 4.dp, start = 1.dp), lines = 2)
        else {
            Txt(title, 14.sp, 700, modifier = Modifier.padding(top = 8.dp, start = 2.dp))
            Txt(sub, 12.sp, color = Muted, modifier = Modifier.padding(top = 2.dp, start = 2.dp, bottom = 4.dp))
        }
    }
}

@Composable
fun SwitchBar(books: Boolean, modifier: Modifier = Modifier, pick: (Boolean) -> Unit) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PanelC.half()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(false to "Music", true to "Audiobooks").forEach { (b, t) ->
            val on = books == b
            Box(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(if (on) Accent else Color.Transparent).clickable(role = Role.Tab) { pick(b) },
                contentAlignment = Alignment.Center,
            ) { Txt(t, 15.sp, 700, if (on) Look.onAccent else Ink) }
        }
    }
}

// ---------------------------------------------------------------- loading

class Load<T>(start: T?) {
    var value by mutableStateOf(start)
    var error by mutableStateOf<String?>(null)
    var tries by mutableStateOf(0)
}

/** What each screen last showed, so going back is instant. Cleared on sign-out. */
val pageCache = HashMap<String, Any?>()

@Suppress("UNCHECKED_CAST")
@Composable
fun <T> load(key: String, block: suspend () -> T): Load<T> {
    val l = remember(key) { Load(pageCache[key] as T?) }
    LaunchedEffect(l, l.tries) {
        l.error = null
        suspend fun go() { val v = block(); withContext(Dispatchers.Main.immediate) { pageCache[key] = v; l.value = v } }
        try {
            // One quiet second go, so a brief connection hiccup doesn't leave a row missing.
            try { go() } catch (e: java.io.IOException) { kotlinx.coroutines.delay(1000); go() }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("Matazonic", "Loading ${key.substringBefore(':')} failed", e); withContext(Dispatchers.Main.immediate) { l.error = friendly(e) } }
    }
    return l
}

/** Shows the content once loaded; before that a spinner, or the problem with a Try again button. */
@Composable
fun <T> Loaded(l: Load<T>, modifier: Modifier = Modifier, empty: String? = null, content: @Composable (T) -> Unit) {
    val v = l.value
    when {
        v != null && !(empty != null && v is Collection<*> && v.isEmpty()) -> content(v)
        v != null -> Note(empty ?: "", modifier)
        l.error != null -> Column(modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(l.error ?: "", color = Muted, lines = 4, align = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            BigButton("Try again", primary = false) { l.tries++ }
        }
        else -> Box(modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
    }
}

@Composable
fun Note(t: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) { Txt(t, color = Muted, lines = 5, align = TextAlign.Center) }

@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onDismissRequest = onClose, containerColor = if (Look.black) Color(0xFF141414) else SolidPanel, contentColor = Ink,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
) { Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp), content = content) }

@Composable
fun SheetRow(i: ImageVector?, t: String, on: Boolean = false, sub: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 22.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        i?.let { Ico(it, 21.dp, if (on) Accent2 else Ink) }
        Txt(t, 16.sp, 600, if (on) Accent2 else Ink, Modifier.weight(1f), lines = 2)
        sub?.let { Txt(it, 13.sp, color = Muted) }
        if (on && i == null) Ico(Ic.check, 20.dp, Accent2)
    }
}
