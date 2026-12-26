package com.matazonic.mobile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Signs in to a pretend Audiobookshelf that behaves like version 3: hour-long passes and renewal keys that change each time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BookAuthTest {
    private val server = MockWebServer()
    private val renewals = AtomicInteger()
    @Volatile private var pass = ""
    @Volatile private var key = ""
    @Volatile private var refreshAnswer = 200
    private var modern = true

    private fun jwt(minutes: Int, n: Int) = "h." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"n":$n,"exp":${System.currentTimeMillis() / 1000 + minutes * 60}}""".toByteArray()) + ".s"

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse = synchronized(this) {
                val p = r.path!!
                when {
                    p == "/login" && modern -> { assertEquals("true", r.getHeader("x-return-tokens")); pass = jwt(60, 0); key = "key0"; MockResponse().setBody("""{"user":{"accessToken":"$pass","refreshToken":"$key"}}""") }
                    p == "/login" -> { pass = "forever"; MockResponse().setBody("""{"user":{"token":"forever"}}""") }
                    p == "/auth/refresh" -> when {
                        refreshAnswer != 200 -> MockResponse().setResponseCode(refreshAnswer)
                        r.getHeader("x-refresh-token") != key -> MockResponse().setResponseCode(401)
                        else -> { val n = renewals.incrementAndGet(); pass = jwt(60, n); key = "key$n"; MockResponse().setBody("""{"user":{"accessToken":"$pass","refreshToken":"$key"}}""") }
                    }
                    p.startsWith("/api/") -> if (r.getHeader("Authorization") != "Bearer $pass") MockResponse().setResponseCode(401) else MockResponse().setBody("""{"libraries":[{"id":"l1","name":"Books","mediaType":"book"}]}""")
                    else -> { assertEquals("Only audiobook pages get the pass", null, r.getHeader("Authorization")); MockResponse().setBody("{}") }
                }
            }
        }
        server.start()
        Session.init(ApplicationProvider.getApplicationContext())
        Session.prefs.saveBookPass("", "")
    }
    @After fun stop() = server.shutdown()

    private fun url() = "http://127.0.0.1:${server.port}"
    private fun signIn() = runBlocking { Books.login(url(), "ross", "pw") }

    @Test fun renewsQuietlyWhenThePassRunsOut() = runBlocking {
        signIn(); assertEquals(1, Books.libraries().size)
        pass = "the server has moved on"
        assertEquals(1, Books.libraries().size); assertEquals(1, renewals.get()); assertEquals("key1", Session.prefs.absRefresh)
        pass = "and again"; assertEquals(1, Books.libraries().size); assertEquals("key2", Session.prefs.absRefresh)
        assertTrue(Session.prefs.booksOn)
    }
    @Test fun renewsBeforeItRunsOut() = runBlocking {
        signIn(); Session.prefs.saveBookPass(jwt(0, 9), key)
        assertEquals(1, Books.libraries().size); assertEquals(1, renewals.get())
    }
    @Test fun manyAtOnceRenewOnlyOnce() = runBlocking {
        signIn(); pass = "gone"
        val all = (1..12).map { async(Dispatchers.IO) { Books.libraries().size } }.awaitAll()
        assertEquals(List(12) { 1 }, all); assertEquals(1, renewals.get())
    }
    @Test fun coversAndSoundUseThePassToo() {
        signIn(); pass = "gone"
        assertFalse("token" in Books.cover("b1"))
        Subsonic.http.newCall(Request.Builder().url(Books.cover("b1")).build()).execute().use { assertEquals(200, it.code) }
        Subsonic.http.newCall(Request.Builder().url(url() + "/api/items/b1/file/2").header("Range", "bytes=9-").build()).execute().use { assertEquals(200, it.code) }
        Subsonic.http.newCall(Request.Builder().url(url() + "/rest/ping").build()).execute().close()
    }
    @Test fun aBusyServerDoesNotSignYouOut() = runBlocking {
        signIn(); pass = "gone"; refreshAnswer = 502
        assertTrue(runCatching { Books.libraries() }.isFailure); assertTrue(Session.prefs.booksOn)
        refreshAnswer = 200; assertEquals(1, Books.libraries().size)
    }
    @Test fun reallySignedOutKeepsTheUsername() = runBlocking {
        signIn(); pass = "gone"; key = "revoked"
        assertTrue(runCatching { Books.libraries() }.isFailure)
        assertFalse(Session.prefs.booksOn); assertEquals("ross", Session.prefs.absUser)
    }
    @Test fun olderServersStillWork() = runBlocking {
        modern = false; signIn(); assertEquals(1, Books.libraries().size); assertEquals("", Session.prefs.absRefresh); assertEquals(0, renewals.get())
    }
    @Test fun backupHasNoKeys() { signIn(); assertFalse("key0" in backupText()); assertFalse(pass in backupText()) }
}
