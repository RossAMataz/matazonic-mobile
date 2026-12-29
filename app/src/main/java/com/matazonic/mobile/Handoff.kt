package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Carrying on with music you started on another device. The server holds one queue for you, and every device that plays keeps it fresh. */
object Handoff {
    const val ME = "MatazonicMobile"
    /** Something left off somewhere else, waiting for a yes or no. */
    var found by mutableStateOf<SharedQueue?>(null)
    private val scope = MainScope()
    private var sending: Job? = null
    private var looked = 0L

    private val ok get() = Session.prefs.handoff && !Session.offline && Session.api?.allowed?.isEmpty() == true

    /** Something is really playing here (or just stopped), so this is the queue to carry on with. Quick skips are sent as one. */
    fun tell(wait: Long = 2500) {
        // A TV playing for this phone tells the server itself.
        if (!ok || Player.isBook || Cast.onTv) return
        found = null
        sending?.cancel()
        sending = scope.launch {
            delay(wait)
            val (songs, i, pos) = Player.queueNow() ?: return@launch
            runCatching { Session.api?.saveQueue(songs.map { it.id }, songs[i].id, pos) }
        }
    }

    /** Has anything been played somewhere else since? Asked when the app is opened. */
    fun look() {
        if (!ok || Player.isPlaying || Cast.active != null || System.currentTimeMillis() - looked < 15_000) return
        looked = System.currentTimeMillis()
        scope.launch {
            val q = runCatching { Session.api?.sharedQueue() }.getOrNull()
            found = q?.takeIf { !Player.isPlaying && worthIt(it, Player.current?.id, Player.position, Session.prefs.handoffNo, java.time.Instant.now()) }
        }
    }

    fun worthIt(q: SharedQueue, here: String?, at: Long, no: String, now: java.time.Instant): Boolean {
        if (q.by == ME || q.changed == no) return false
        val days = daysSince(q.changed, now) ?: return false
        return days < 14 && !(q.songs[q.index].id == here && kotlin.math.abs(q.position - at) < 10_000)
    }

    fun take() { val q = found ?: return; found = null; looked = 0; Player.play(q.songs, q.index, at = q.position) }
    fun no() { found?.let { Session.prefs.handoffNo = it.changed }; found = null }
    fun forget() { sending?.cancel(); found = null; looked = 0 }
    fun place(q: SharedQueue) = if (q.by == "Matazonic") "your TV" else "another device"
}

/** The offer at the top of the home screen. */
@Composable
fun HandoffCard() {
    val q = Handoff.found ?: return
    val s = q.songs[q.index]
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(PanelHi).padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(Session.api?.coverUrl(s.coverArt, 200), 54.dp, 14.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Txt("Carry on from ${Handoff.place(q)}", 12.sp, 700, Hl)
            Txt(s.title, 15.sp, 800); Txt("${s.artist} · ${clock(q.position / 1000.0)}", 13.sp, color = Muted)
        }
        PlayDot(42, label = "Carry on here") { Handoff.take() }
        IcoBtn(Ic.close, "No thanks", 18.dp, Muted, 40.dp) { Handoff.no() }
    }
}
