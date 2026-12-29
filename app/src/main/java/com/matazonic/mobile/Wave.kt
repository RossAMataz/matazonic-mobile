package com.matazonic.mobile

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * How loud each part of a song is, for the player's seek bar. Worked out from the downloaded copy when there is one, otherwise
 * from a very small copy (about 1 MB) made by the server. Kept afterwards, so each song is only ever done once.
 */
object Waves {
    const val PARTS = 160
    private const val TOO_BIG = 40_000_000L
    private val dir get() = File(Session.app.filesDir, "waves")
    private val one = Mutex()

    private fun file(id: String) = File(dir, id.replace(Regex("[^A-Za-z0-9_-]"), "_"))
    fun saved(id: String): FloatArray? = runCatching { file(id).readBytes() }.getOrNull()?.takeIf { it.size == PARTS }?.let { b -> FloatArray(PARTS) { (b[it].toInt() and 255) / 255f } }
    fun save(id: String, w: FloatArray) { dir.mkdirs(); runCatching { file(id).writeBytes(ByteArray(PARTS) { (w[it].coerceIn(0f, 1f) * 255).toInt().toByte() }) } }

    /** Null when there isn't one, or when it's switched off or would use mobile data. */
    suspend fun of(s: Song): FloatArray? {
        val p = Session.prefs
        if (p.waveform == "off" || s.duration <= 0) return null
        withContext(Dispatchers.IO) { saved(s.id) }?.let { return it }
        // Someone skipping through songs doesn't need every one of them read.
        delay(1500)
        return one.withLock {
            withContext(Dispatchers.IO) {
                val here = Downloads.file(s.id)
                val f = here ?: if (Session.offline || (p.waveform != "always" && Session.metered())) return@withContext null else small(s) ?: return@withContext null
                try { read(f, s.duration)?.let(::shape)?.also { save(s.id, it) } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("Matazonic", "Waveform", e); null }
                finally { if (here == null) f.delete() }
            }
        }
    }

    private suspend fun small(s: Song): File? {
        val api = Session.api ?: return null
        val f = File(Session.app.cacheDir, "wave.tmp")
        try {
            Subsonic.http.newCall(Request.Builder().url(api.streamUrl(s.id, 32)).build()).execute().use { r ->
                if (!r.isSuccessful || r.header("Content-Type").orEmpty().let { "json" in it || "xml" in it }) return null
                val b = r.body ?: return null
                f.outputStream().use { o -> val i = b.byteStream(); val buf = ByteArray(32_768); var n = 0L
                    while (true) { coroutineContext.ensureActive(); val k = i.read(buf); if (k < 0) break; n += k; if (n > TOO_BIG) { f.delete(); return null }; o.write(buf, 0, k) } }
            }
            return f
        } catch (e: java.io.IOException) { f.delete(); return null } catch (e: kotlinx.coroutines.CancellationException) { f.delete(); throw e }
    }

    /** Plays the file silently, as fast as the phone can, and measures it. */
    private suspend fun read(f: File, seconds: Int): FloatArray? {
        val ex = MediaExtractor(); var codec: MediaCodec? = null
        try {
            ex.setDataSource(f.path)
            val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val format = ex.getTrackFormat(t); ex.selectTrack(t)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!); codec = c
            c.configure(format, null, null, 0); c.start()
            val total = seconds * 1_000_000L; val sum = DoubleArray(PARTS); val count = LongArray(PARTS)
            val info = MediaCodec.BufferInfo(); var fed = false; var float = false; var idle = 0
            while (true) {
                coroutineContext.ensureActive()
                if (!fed) { val i = c.dequeueInputBuffer(5_000); if (i >= 0) {
                    val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                    if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                } }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val e = c.outputFormat.let { if (it.containsKey(MediaFormat.KEY_PCM_ENCODING)) it.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT }
                    if (e != AudioFormat.ENCODING_PCM_16BIT && e != AudioFormat.ENCODING_PCM_FLOAT) return null
                    float = e == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    idle = 0
                    val part = (info.presentationTimeUs * PARTS / total).toInt().coerceIn(0, PARTS - 1)
                    val b = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()); b.position(info.offset); b.limit(info.offset + info.size)
                    // One sample in eight is plenty to see the shape.
                    if (float) { val x = b.asFloatBuffer(); var k = 0; while (k < x.limit()) { val v = x.get(k).toDouble(); sum[part] += v * v; count[part]++; k += 8 } }
                    else { val x = b.asShortBuffer(); var k = 0; while (k < x.limit()) { val v = x.get(k) / 32768.0; sum[part] += v * v; count[part]++; k += 8 } }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (++idle > 2_000) return null
            }
            return FloatArray(PARTS) { if (count[it] > 0) sqrt(sum[it] / count[it]).toFloat() else 0f }
        } finally { runCatching { codec?.stop() }; runCatching { codec?.release() }; ex.release() }
    }

    /** Spreads quiet and loud out so both can be seen, whatever level the song was made at. Null for silence. */
    fun shape(loud: FloatArray): FloatArray? {
        val sorted = loud.sorted(); val top = sorted[(sorted.size * 0.98f).toInt().coerceAtMost(sorted.lastIndex)]
        if (top < 0.0005f) return null
        return FloatArray(loud.size) { (loud[it] / top).coerceIn(0f, 1f).pow(1.35f).coerceAtLeast(0.05f) }
    }

    /** The same shape in fewer bars, for narrow screens. */
    fun fit(w: FloatArray, bars: Int): FloatArray = if (bars >= w.size) w else FloatArray(bars) { i ->
        val a = i * w.size / bars; val b = ((i + 1) * w.size / bars).coerceAtLeast(a + 1); var s = 0f; for (k in a until b) s += w[k]; s / (b - a)
    }
}

/** The bars themselves. Everything already played is in the theme's colours. */
@Composable
internal fun WaveTrack(w: FloatArray, at: Float) {
    val grow = remember(w) { Animatable(0f) }
    LaunchedEffect(w) { grow.animateTo(1f, tween(500)) }
    val played = Brush.horizontalGradient(listOf(Accent, Accent2)); val rest = SolidColor(Ink.copy(alpha = 0.28f))
    Canvas(Modifier.fillMaxSize()) {
        val step = 5.dp.toPx(); val wide = 3.dp.toPx(); val bars = Waves.fit(w, (size.width / step).toInt().coerceIn(1, Waves.PARTS)); val gap = size.width / bars.size
        fun draw(b: Brush) = bars.forEachIndexed { i, v -> val h = (size.height * v * grow.value).coerceAtLeast(wide); drawRoundRect(b, Offset(i * gap + (gap - wide) / 2, (size.height - h) / 2), Size(wide, h), CornerRadius(wide / 2)) }
        clipRect(left = size.width * at) { draw(rest) }
        clipRect(right = size.width * at) { draw(played) }
    }
}
