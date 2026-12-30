package com.matazonic.mobile

import android.Manifest
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ---------------------------------------------------------------- signing in

@Composable
fun SignInScreen() {
    val p = Session.prefs
    val fixedMusic = BuildConfig.MUSIC_URL.isNotBlank()
    val fixedBooks = BuildConfig.BOOKS_URL.isNotBlank()
    var server by remember { mutableStateOf(p.server) }
    var books by remember { mutableStateOf(p.absServer) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var music by remember { mutableStateOf(p.musicSide) }
    var wantBooks by remember { mutableStateOf(p.booksSide) }
    var same by remember { mutableStateOf(true) }
    var bUser by remember { mutableStateOf("") }
    var bPass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Wordmark(38.sp)
        Txt(BuildConfig.WELCOME, 15.sp, color = Muted, lines = 2, align = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 26.dp))
        SidePicker(music, wantBooks) { m, b -> music = m; wantBooks = b; error = null }
        Txt("Use one or both. You can change this later in Settings.", 13.sp, color = Muted, lines = 2, align = TextAlign.Center, modifier = Modifier.padding(top = 10.dp, bottom = 18.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PanelC.half()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (music && !fixedMusic) Field("Navidrome address", server, "https://music.example.com", type = KeyboardType.Uri) { server = it }
            if (wantBooks && !fixedBooks) Field("Audiobookshelf address", books, "https://books.example.com", type = KeyboardType.Uri) { books = it }
            Field("Username", user) { user = it }
            Field("Password", pass, secret = true) { pass = it }
            if (music && wantBooks) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Checkbox) { same = !same }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(same, null, colors = CheckboxDefaults.colors(checkedColor = Accent, checkmarkColor = Look.onAccent, uncheckedColor = Muted))
                    Txt("Use the same login for audiobooks", 14.sp, 600, lines = 2)
                }
                if (!same) { Field("Audiobook username (or leave empty)", bUser) { bUser = it }; Field("Audiobook password", bPass, secret = true) { bPass = it } }
            }
        }
        error?.let { Txt(it, 14.sp, 600, Accent2, Modifier.padding(top = 14.dp), 4, TextAlign.Center) }
        BigButton(if (busy) "Signing in…" else "Sign in", Modifier.padding(top = 18.dp).fillMaxWidth(), enabled = !busy) {
            val missing = when {
                music && server.isBlank() -> "Enter your Navidrome address"
                wantBooks && books.isBlank() -> if (music) "Enter your Audiobookshelf address, or switch Audiobooks off" else "Enter your Audiobookshelf address"
                user.isBlank() || pass.isBlank() -> "Enter your username and password"
                else -> null
            }
            if (missing != null) { error = missing; return@BigButton }
            busy = true; error = null
            scope.launch {
                try {
                    if (music) Subsonic(server, user.trim(), pass).ping()
                    val absUser = if (same || !music) user.trim() else bUser.trim()
                    val absPass = if (same || !music) pass else bPass
                    if (wantBooks && !music) Books.login(books, absUser, absPass)
                    else if (wantBooks && absUser.isNotBlank()) {
                        // Music still works if only the audiobook login is wrong.
                        try { Books.login(books, absUser, absPass) } catch (e: Exception) { Player.toast = "Music is signed in, but audiobooks aren't. ${friendly(e)}" }
                    }
                    if (music) { p.server = normalizeServer(server); p.user = user.trim(); p.password = pass }
                    p.sides = if (music && wantBooks) "both" else if (music) "music" else "books"
                    pageCache.clear()
                    Session.refresh()
                } catch (e: Exception) { error = if (e is SubsonicException && e.message?.contains("Wrong username", true) == true) "Wrong username or password" else friendly(e) }
                busy = false
            }
        }
    }
}

/** Music, audiobooks or both. The last one can't be switched off. */
@Composable
fun SidePicker(music: Boolean, books: Boolean, modifier: Modifier = Modifier, change: (Boolean, Boolean) -> Unit) = Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    @Composable fun side(name: String, icon: androidx.compose.ui.graphics.vector.ImageVector, on: Boolean, flip: () -> Unit) = Row(
        Modifier.weight(1f).height(60.dp).clip(RoundedCornerShape(20.dp)).background(if (on) Accent else PanelC.half())
            .toggleable(on, role = Role.Switch) { if (on && !(music && books)) Player.toast = "Keep at least one switched on" else flip() }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        val c = if (on) Look.onAccent else Muted
        Ico(if (on) Ic.check else icon, 20.dp, c); Txt(name, 14.sp, 700, c)
    }
    side("Music", Ic.note, music) { change(!music, books) }
    side("Audiobooks", Ic.book, books) { change(music, !books) }
}

@Composable
fun BooksSignInScreen(nav: Nav) {
    var server by remember { mutableStateOf(Session.prefs.absServer) }
    var user by remember { mutableStateOf(Session.prefs.absUser) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        TopBar("Audiobook sign-in", nav)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (BuildConfig.BOOKS_URL.isBlank()) Field("Audiobookshelf address", server, "https://books.example.com", type = KeyboardType.Uri) { server = it }
            Field("Username", user) { user = it }
            Field("Password", pass, secret = true) { pass = it }
            error?.let { Txt(it, 14.sp, 600, Accent2, lines = 4) }
            BigButton(if (busy) "Signing in…" else "Sign in", Modifier.fillMaxWidth(), enabled = !busy && server.isNotBlank() && user.isNotBlank()) {
                busy = true; error = null
                scope.launch {
                    try { Books.login(server, user.trim(), pass); Session.refresh(); nav.back() } catch (e: Exception) { error = friendly(e) }
                    busy = false
                }
            }
        }
    }
}

// ---------------------------------------------------------------- updates

@Composable
fun UpdatesScreen(nav: Nav) {
    val ctx = LocalContext.current
    val p = Session.prefs
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf(p.autoUpdate) }
    var wifi by remember { mutableStateOf(p.updateWifi) }
    var tell by remember { mutableStateOf(p.updateNotify) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var allowed by remember { mutableStateOf(Updater.canInstall(ctx)) }
    LaunchedEffect(Unit) { Updater.check(quiet = false) }
    // Look again when you come back from Android's settings.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { allowed = Updater.canInstall(ctx); onPauseOrDispose { } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        TopBar("Updates", nav)
        Column(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PanelC.copy(alpha = PanelC.alpha.coerceAtMost(0.7f))).padding(20.dp)) {
            val u = Updater.available
            Txt(if (u != null) "Version ${u.version} is ready" else "Matazonic ${BuildConfig.VERSION_NAME}", 20.sp, 800, lines = 2)
            if (u != null) {
                Txt("You have ${BuildConfig.VERSION_NAME}", 14.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                if (u.notes.isNotBlank()) { Txt("What’s new", 14.sp, 700, modifier = Modifier.padding(top = 16.dp)); Txt(u.notes, 14.sp, color = Muted, lines = 40, modifier = Modifier.padding(top = 4.dp)) }
                if (Updater.busy) Bar(Updater.progress, Modifier.padding(top = 16.dp).fillMaxWidth(), 6.dp)
                BigButton(if (Updater.busy) "Downloading…" else "Install update", Modifier.padding(top = 18.dp).fillMaxWidth(), enabled = !Updater.busy) {
                    if (!Updater.canInstall(ctx)) { Updater.message = "Allow Matazonic to install updates on the next screen, then come back and tap Install."; Updater.askToInstall(ctx) }
                    else scope.launch { Updater.install(ctx.applicationContext) }
                }
            } else BigButton("Check now", Modifier.padding(top = 16.dp).fillMaxWidth(), primary = false) { scope.launch { Updater.check(quiet = false) } }
            Updater.message?.let { Txt(it, 14.sp, 600, Hl, Modifier.padding(top = 12.dp), 4) }
        }
        Card(Modifier.padding(horizontal = 16.dp)) {
            // Android only lets an app update itself once you've allowed it.
            if (auto && !allowed) LinkRow("Tap to let Matazonic install its own updates") { Updater.askToInstall(ctx) }
            Toggle("Update automatically", auto, if (Build.VERSION.SDK_INT >= 31) "Installs when you aren't using the app" else "This version of Android asks you each time") {
                auto = it; p.autoUpdate = it; Updater.schedule(ctx)
                if (it && !Updater.canInstall(ctx)) Updater.askToInstall(ctx)
            }
            Toggle("Download on Wi-Fi only", wifi) { wifi = it; p.updateWifi = it; Updater.schedule(ctx) }
            Toggle("Tell me about new versions", tell) { tell = it; p.updateNotify = it; Updater.schedule(ctx); if (it && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
}

// ---------------------------------------------------------------- themes

@Composable
fun ThemesScreen(nav: Nav) {
    val p = Session.prefs
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    fun changed() { Look.load(); v++ }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { savePicture(ctx, uri) }.getOrNull() }
            if (file == null) Player.toast = "Couldn't open that picture" else { p.picture.takeIf { it.isNotBlank() }?.let { File(it).delete() }; p.picture = file.path; changed() }
        }
    }
    key(v) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            TopBar("Themes", nav)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                (Themes.all + null).chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { t -> if (t != null) ThemeTile(t, Modifier.weight(1f), p.theme == t.name && p.picture.isBlank()) { p.theme = t.name; p.accent = 0; p.picture = ""; changed() }
                            else PictureTile(Modifier.weight(1f), p.picture.isNotBlank()) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }
                    }
                }
            }
            Heading("Edit ${p.theme}")
            Card(Modifier.padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt("Main colour", 15.sp, 600, modifier = Modifier.weight(1f))
                    val own = Themes.byName(p.theme).accent
                    listOf(own, Color(0xFF7EE8FF), Color(0xFFB94CFF), Color(0xFFFFC857), Color(0xFF39F2A0)).forEachIndexed { i, c ->
                        val on = if (i == 0) p.accent == 0 else p.accent == c.toArgb()
                        Box(Modifier.size(40.dp, 48.dp).clickable(onClickLabel = if (i == 0) "Theme colour" else "Colour ${i + 1}") { p.accent = if (i == 0) 0 else c.toArgb(); changed() }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(34.dp).border(2.dp, if (on) Ink else Color.Transparent, CircleShape).padding(4.dp).clip(CircleShape).background(c))
                        }
                    }
                }
                Toggle("Neon glow", p.glow) { p.glow = it; changed() }
                Toggle("Colours from album art", p.artColours) { p.artColours = it; changed() }
                Toggle("Pure black background", p.pureBlack) { p.pureBlack = it; changed() }
            }
        }
    }
}

/** Keeps a phone-sized copy, so a huge photo can't slow the app down. */
private fun savePicture(ctx: android.content.Context, uri: Uri): File {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) }
    var n = 1
    while (minOf(o.outWidth, o.outHeight) / (n * 2) >= 1200) n *= 2
    val bmp = ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = n }) } ?: error("not a picture")
    // Phone photos are often stored sideways with a note saying which way is up.
    val turn = ctx.contentResolver.openInputStream(uri).use { s ->
        when (s?.let { android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
    }
    val up = if (turn == 0f) bmp else android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(turn) }, true)
    val f = File(ctx.filesDir, "bg_${System.currentTimeMillis()}.jpg")
    f.outputStream().use { up.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
    return f
}

@Composable
private fun ThemeTile(t: Palette, modifier: Modifier, on: Boolean, onClick: () -> Unit) = Column(modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.fillMaxWidth().height(80.dp).border(3.dp, if (on) Accent2 else Color.Transparent, RoundedCornerShape(18.dp)).padding(4.dp).clip(RoundedCornerShape(14.dp))) {
        Backdrop(Modifier.fillMaxSize(), t, null, false)
        Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.Bottom)) {
            androidx.compose.material3.Text("MATAZONIC", style = TextStyle(brush = t.wordmark, fontFamily = Audiowide, fontSize = 10.sp), maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(2) { Box(Modifier.weight(1f).height(18.dp).clip(RoundedCornerShape(7.dp)).background(t.panelHi)) }
                Box(Modifier.size(18.dp).clip(CircleShape).background(t.accent))
            }
        }
    }
    Txt(t.name, 13.sp, 700, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
private fun PictureTile(modifier: Modifier, on: Boolean, onClick: () -> Unit) = Column(modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.fillMaxWidth().height(80.dp).border(2.dp, if (on) Accent2 else Muted, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) { Ico(Ic.plus, 26.dp) }
    Txt("Your picture", 13.sp, 700, modifier = Modifier.padding(vertical = 6.dp))
}
