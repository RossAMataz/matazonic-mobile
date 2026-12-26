package com.matazonic.mobile

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** True when version a (like "v0.2.0") is newer than b. */
fun isNewer(a: String, b: String): Boolean {
    fun parts(v: String) = v.trim().trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
    val x = parts(a); val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
        if (p != q) return p > q
    }
    return false
}

/** Updates the GitHub version from its releases page. The friends version has this switched off. */
object Updater {
    private const val REPO = "RossAMataz/matazonic-mobile"
    private const val APK = "Matazonic-Mobile.apk"
    private const val CHANNEL = "updates"

    data class Release(val version: String, val notes: String, val url: String)

    var latest by mutableStateOf<Release?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var message by mutableStateOf<String?>(null)
    val available get() = latest?.takeIf { isNewer(it.version, BuildConfig.VERSION_NAME) }

    /** Looks once a day in the background. */
    fun schedule(ctx: Context) {
        if (!BuildConfig.UPDATES) return
        val wm = WorkManager.getInstance(ctx)
        val p = Session.prefs
        if (!p.autoUpdate && !p.updateNotify) { wm.cancelUniqueWork(CHANNEL); return }
        val net = if (p.updateWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
        wm.enqueueUniquePeriodicWork(
            CHANNEL, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<UpdateWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(net).setRequiresBatteryNotLow(true).build()).build(),
        )
    }

    suspend fun check(quiet: Boolean) {
        if (!BuildConfig.UPDATES) return
        if (!quiet) message = "Checking…"
        try {
            val o = withContext(Dispatchers.IO) {
                val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
                    .header("Accept", "application/vnd.github+json").header("User-Agent", "Matazonic").build()
                Subsonic.http.newCall(req).execute().use { r ->
                    if (r.code == 404) return@use null
                    if (!r.isSuccessful) throw SubsonicException("GitHub replied ${r.code}")
                    JSONObject(r.body?.string() ?: "{}")
                }
            }
            val asset = (o?.optJSONArray("assets") ?: JSONArray()).objects().firstOrNull { it.optString("name") == APK }
            latest = if (o != null && asset != null) Release(o.optString("tag_name").trimStart('v', 'V'), o.optString("body"), asset.optString("browser_download_url")) else null
            message = if (quiet || available != null) null else "You're up to date"
        } catch (e: Exception) {
            if (!quiet) message = friendly(e)
        }
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun askToInstall(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Downloads the new version and hands it to Android, which checks it's signed with the same key. */
    suspend fun install(ctx: Context) {
        val rel = available ?: return
        if (busy) return
        busy = true; progress = 0f; message = null
        try {
            withContext(Dispatchers.IO) {
                val file = File(ctx.cacheDir, "update.apk")
                Subsonic.http.newCall(Request.Builder().url(rel.url).header("User-Agent", "Matazonic").build()).execute().use { r ->
                    if (!r.isSuccessful) throw SubsonicException("Download failed (${r.code})")
                    val body = r.body ?: throw SubsonicException("Download failed")
                    val total = body.contentLength()
                    var done = 0L
                    body.byteStream().use { i ->
                        file.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = i.read(buf); if (n < 0) break
                                o.write(buf, 0, n); done += n
                                if (total > 0) progress = done.toFloat() / total
                            }
                        }
                    }
                    if (total > 0 && done != total) throw SubsonicException("The download was cut short. Try again.")
                }
                val pi = ctx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(ctx.packageName)
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("matazonic", 0, file.length()).use { o -> file.inputStream().use { it.copyTo(o) }; s.fsync(o) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java), flags).intentSender)
                }
                file.delete()
            }
        } catch (e: Exception) {
            message = if (e is SubsonicException) e.message else "Update failed. ${friendly(e)}"
        } finally { busy = false }
    }

    fun notify(ctx: Context, text: String, open: Intent) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val tap = PendingIntent.getActivity(ctx, 7, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (nm.areNotificationsEnabled()) nm.notify(
            7, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentTitle("Matazonic update").setContentText(text).setContentIntent(tap).setAutoCancel(true).build(),
        )
    }
}

class UpdateWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        Updater.check(quiet = true)
        val rel = Updater.available ?: return Result.success()
        val prefs = Session.prefs
        // Installing restarts the app, so never do it while something is playing or on screen.
        val idle = !withContext(Dispatchers.Main) { Player.isPlaying } && !MainActivity.visible
        if (prefs.autoUpdate && idle && Build.VERSION.SDK_INT >= 31 && Updater.canInstall(applicationContext)) Updater.install(applicationContext)
        else if (prefs.updateNotify) Updater.notify(
            applicationContext, "Version ${rel.version} is ready to install", Intent(applicationContext, MainActivity::class.java).putExtra("updates", true),
        )
        return Result.success()
    }
}

/** Android's answer to an update: usually "ask the person first", or that it failed. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (MainActivity.visible) ctx.startActivity(ask) else Updater.notify(ctx, "Tap to finish updating", ask)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.message = "Update cancelled"
            else -> Updater.message = "Android couldn't install the update"
        }
    }
}
