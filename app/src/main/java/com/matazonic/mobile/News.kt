package com.matazonic.mobile

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What changed in one version: a few words, then a sentence about it. */
data class Change(val name: String, val about: String)
data class Version(val code: Int, val name: String, val changes: List<Change>)

/** The change log, kept in the app so it shows without a connection. Newest first; every new version needs adding here. */
object News {
    val all = listOf(
        Version(36, "0.19.0", listOf(
            Change("Picked for you", "A new row under your mixes, with artists, mixes and albums that go with what you've been playing."),
            Change("Latest releases", "Takes the place of Recently added. Your newest albums, EPs and singles, by the date they came out. You can add Recently added back in Settings, Layout."),
            Change("A to Z in your library", "Slide down the letters beside Albums and Artists to get to a name quickly."),
            Change("What's new", "This list, shown once after each update. Find it again in Settings, About."),
        )),
        Version(35, "0.18.1", listOf(
            Change("Chromecast", "Play music and audiobooks on Chromecasts, Google TVs and Google speakers."),
            Change("Music, audiobooks or both", "Choose what you use the app for in Settings, Accounts."),
            Change("Your mixes take the main stage", "A bigger, brighter row on the music home screen."),
        )),
    )

    /** The last version that came without this list. */
    private const val BEFORE = 35

    /** The versions since the one seen last. [updated] says whether the app was already here before this version. */
    fun since(seen: Int, updated: Boolean, now: Int = BuildConfig.VERSION_CODE, log: List<Version> = all): List<Version> {
        val from = if (seen > 0) seen else if (updated) BEFORE else return emptyList()
        return log.filter { it.code in (from + 1)..now }
    }

    fun unseen(ctx: Context): List<Version> {
        val p = Session.prefs
        val updated = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime } }.getOrDefault(false)
        // Someone who has only just installed it has no old version to compare with.
        return since(p.seenVersion, updated).also { if (it.isEmpty()) p.seenVersion = BuildConfig.VERSION_CODE }
    }
}

/** Pops up the first time the app is opened after an update. */
@Composable
fun NewsOnce(ctx: Context) {
    var list by remember { mutableStateOf(News.unseen(ctx)) }
    if (list.isNotEmpty()) NewsSheet(list) { Session.prefs.seenVersion = BuildConfig.VERSION_CODE; list = emptyList() }
}

@Composable
fun NewsSheet(list: List<Version>, close: () -> Unit) = Sheet(close) {
    Txt("What's new", 24.sp, 800, modifier = Modifier.padding(horizontal = 22.dp).semantics { heading() })
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
        list.forEach { v ->
            Txt("Version ${v.name}", 14.sp, 700, Hl, Modifier.padding(top = 10.dp))
            v.changes.forEach { c -> Txt(c.name, 16.sp, 700, lines = 2, modifier = Modifier.padding(top = 14.dp)); Txt(c.about, 14.sp, color = Muted, lines = 8, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
    BigButton("Got it", Modifier.padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 8.dp).fillMaxWidth(), onClick = close)
}
