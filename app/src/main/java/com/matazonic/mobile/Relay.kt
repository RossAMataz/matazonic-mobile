package com.matazonic.mobile

import android.net.Uri
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Passes songs, books and covers on to a Wi-Fi speaker or Chromecast. They can't sign in, often can't open https addresses, and can't
 * see what's downloaded, so the phone fetches for them. Only runs while casting, behind an address nobody could guess.
 */
class Relay(private val host: String) {
    private class Item(val source: Uri, val mime: String)
    private val items = ConcurrentHashMap<String, Item>()
    private val order = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val secret = UUID.randomUUID().toString().replace("-", "")
    private val server = ServerSocket(0)

    init {
        thread(isDaemon = true, name = "cast-relay") {
            while (!server.isClosed) { val s = runCatching { server.accept() }.getOrNull() ?: break; thread(isDaemon = true) { s.use { runCatching { serve(it) } } } }
        }
    }
    fun close() { runCatching { server.close() }; items.clear() }

    private fun add(source: Uri, mime: String, ext: String): String {
        val id = UUID.randomUUID().toString().take(8)
        items[id] = Item(source, mime); order += id
        while (order.size > 12) order.poll()?.let(items::remove)
        return "http://$host:${server.localPort}/$secret/$id.$ext"
    }

    /** An address the speaker can use for this sound, and what kind it is. */
    fun offer(source: Uri, suffix: String?): Pair<String, String> {
        val mime = mimes[suffix?.lowercase()] ?: mimes[source.lastPathSegment?.substringAfterLast('.', "")?.lowercase()] ?: ask(source)
        return add(source, mime, exts[mime] ?: "mp3") to mime
    }
    fun picture(source: Uri) = add(source, "image/jpeg", "jpg")

    /** The server knows what kind of file a book is, even when its address doesn't say. */
    private fun ask(source: Uri): String = runCatching {
        fetch(source, "bytes=0-0").use { it.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()?.replace("audio/x-m4b", "audio/mp4")?.replace("audio/x-m4a", "audio/mp4") }
    }.getOrNull()?.takeIf { it.startsWith("audio/") } ?: "audio/mpeg"

    private fun fetch(u: Uri, range: String?): Response =
        Subsonic.http.newCall(Request.Builder().url(u.toString()).header("Accept-Encoding", "identity").apply { range?.let { header("Range", it) } }.build()).execute()

    private fun serve(s: Socket) {
        s.soTimeout = 20_000
        val head = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).let { r -> generateSequence { r.readLine()?.ifBlank { null } }.take(60).toList() }
        val (method, path) = head.firstOrNull()?.split(' ')?.takeIf { it.size >= 2 } ?: return
        val range = head.firstOrNull { it.startsWith("Range:", true) }?.substringAfter(':')?.trim()
        val out = s.getOutputStream()
        val parts = path.trim('/').split('/')
        val item = if (parts.size == 2 && parts[0] == secret) items[parts[1].substringBefore('.')] else null
        if (item == null || (method != "GET" && method != "HEAD")) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
        if (item.source.scheme == "file") file(out, item, File(item.source.path!!), range, method == "HEAD") else pass(out, item, range, method == "HEAD")
        out.flush()
    }

    private fun top(out: OutputStream, item: Item, partial: String?, length: Long?) {
        val h = StringBuilder(if (partial != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n").append("Content-Type: ${item.mime}\r\nConnection: close\r\nAccess-Control-Allow-Origin: *\r\n")
        partial?.let { h.append("Content-Range: $it\r\n") }
        if (length != null) h.append("Content-Length: $length\r\nAccept-Ranges: bytes\r\n")
        h.append("transferMode.dlna.org: ${if (item.mime.startsWith("image")) "Interactive" else "Streaming"}\r\ncontentFeatures.dlna.org: $DLNA\r\n\r\n")
        out.write(h.toString().toByteArray())
    }

    private fun file(out: OutputStream, item: Item, f: File, range: String?, headOnly: Boolean) {
        val all = f.length()
        val r = part(range, all)
        val from = r?.first ?: 0; val to = r?.last ?: (all - 1)
        top(out, item, r?.let { "bytes $from-$to/$all" }, to - from + 1)
        if (headOnly) return
        RandomAccessFile(f, "r").use { x ->
            x.seek(from); var left = to - from + 1; val buf = ByteArray(64 * 1024)
            while (left > 0) { val n = x.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (n < 0) break; out.write(buf, 0, n); left -= n }
        }
    }

    private fun pass(out: OutputStream, item: Item, range: String?, headOnly: Boolean) {
        var r = fetch(item.source, range)
        try {
            if (!r.isSuccessful) { out.write("HTTP/1.1 ${r.code} Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            val length = r.body?.contentLength()?.takeIf { it >= 0 }
            top(out, item, r.header("Content-Range").takeIf { r.code == 206 }, length)
            if (headOnly) return
            val first = r.header("Content-Range")?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull() ?: 0L
            var sent = 0L; var tries = 0; val buf = ByteArray(64 * 1024)
            while (true) {
                val n = try { r.body!!.byteStream().read(buf) } catch (e: IOException) { -2 }
                if (n > 0) { out.write(buf, 0, n); sent += n; tries = 0; continue }
                if (length == null || sent >= length) break
                // A speaker reads a book slowly, over hours. If the server hangs up meanwhile, carry on from the same spot.
                if (++tries > 4) break
                r.close(); Thread.sleep(500L * tries)
                r = try { fetch(item.source, "bytes=${first + sent}-${first + length - 1}") } catch (e: IOException) { continue }
                if (r.code != 206) break
            }
        } finally { r.close() }
    }

    companion object {
        const val DLNA = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        private val mimes = mapOf("mp3" to "audio/mpeg", "flac" to "audio/flac", "m4a" to "audio/mp4", "m4b" to "audio/mp4", "mp4" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/wav", "wma" to "audio/x-ms-wma", "aif" to "audio/aiff", "aiff" to "audio/aiff")
        private val exts = mapOf("audio/mpeg" to "mp3", "audio/flac" to "flac", "audio/mp4" to "m4a", "audio/aac" to "aac", "audio/ogg" to "ogg", "audio/wav" to "wav", "audio/x-ms-wma" to "wma", "audio/aiff" to "aiff")
        /** "bytes=100-" of 500 -> 100..499. Null when the whole thing is wanted. */
        fun part(range: String?, size: Long): LongRange? {
            val m = Regex("bytes=(\\d*)-(\\d*)").find(range ?: return null) ?: return null
            val (a, b) = m.destructured
            val r = when { a.isNotEmpty() -> a.toLong()..(b.toLongOrNull() ?: (size - 1)).coerceAtMost(size - 1); b.isNotEmpty() -> (size - b.toLong()).coerceAtLeast(0)..size - 1; else -> return null }
            return r.takeIf { it.first in 0 until size && !it.isEmpty() }
        }
    }
}
