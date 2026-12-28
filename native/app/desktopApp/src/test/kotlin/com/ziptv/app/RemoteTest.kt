package com.ziptv.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phone and TV over loopback: pairing by code, reconnecting without one, commands and answers. */
class RemoteTest {
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 8_000
        while (!ok()) { assertTrue(System.currentTimeMillis() < end, "timed out: $what"); Thread.sleep(20) }
    }

    private val item = Playable("Dune", "2021", "http://host/movie/u/p/7.mkv", PlayKind.Movie, "7", "http://img/7.jpg", "mkv",
        source = SourceQuery("Dune", "2021", false), durationSecs = 9300, providerCopies = listOf("http://host/movie/u/p/7.mkv" to "Dune 4K"))

    @Test fun titlesSurviveTheTrip() {
        assertEquals(item, JSONObject(item.toJson().toString()).toPlayable())
        val ep = Playable("Show · S1E2", "Two", "ext:tt1:1:2", PlayKind.Episode, "ext:tt1:1:2", seriesId = "ext:tt1", source = SourceQuery("Show", null, true, 1, 2, "tt1"))
        assertEquals(ep.takeIf { Extras.isExt(ep.url) }, JSONObject(ep.toJson().toString()).toPlayable())
        assertNull(item.copy(url = "file:///etc/passwd").toJson().toPlayable())
        assertNull(item.copy(kind = PlayKind.Recording).toJson().toPlayable())
    }

    @Test fun pairReconnectAndControl() {
        val pool = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(pool.asCoroutineDispatcher() + SupervisorJob())
        val got = CopyOnWriteArrayList<String>(); val said = CopyOnWriteArrayList<String>()
        val host = RemoteHost(createTempDirectory().toFile(), "Living room", scope,
            { JSONObject().put("state", "playing").put("title", "Dune").put("pos", 5000).put("dur", 9000).put("item", item.toJson()) },
            { j -> got += j.optString("c"); if (j.optString("c") == "play") "No playlist" else null })
        val phoneDir = createTempDirectory().toFile()
        val phone = RemoteControl(phoneDir, "Pixel", scope) { said += it }
        try {
            host.start(); until("listening") { host.port > 0 }
            val tv = FoundTv("tv1", "Living room", "127.0.0.1", host.port)
            phone.connect(tv)
            until("code shown") { host.pairing != null && phone.state == RemoteControl.State.Code }
            assertEquals("Pixel", host.pairing!!.phone)
            val code = host.pairing!!.code
            phone.enterCode(if (code == "0000") "1111" else "0000")
            until("wrong code") { phone.wrongCode }
            phone.enterCode(code)
            until("connected") { phone.on && phone.now?.title == "Dune" }
            assertNull(host.pairing); assertEquals(1, host.paired)
            assertEquals("7", assertNotNull(phone.now?.item).streamId)
            phone.send("toggle"); phone.send("play")
            until("commands") { got == listOf("toggle", "play") && "No playlist" in said }

            phone.disconnect()
            phone.connect(tv)
            until("back without a code") { phone.on }
            assertNull(host.pairing)

            host.forgetPhones(); phone.disconnect(); phone.connect(tv)
            until("a code again") { host.pairing != null }
            host.cancelPairing()
            until("cancelled") { host.pairing == null }
        } finally { host.stop(); phone.disconnect(); scope.cancel(); pool.shutdown() }
    }

    /** Hanging up after each wrong guess must not get round the limit. */
    @Test fun guessingLocksPairing() {
        val scope = CoroutineScope(SupervisorJob())
        val host = RemoteHost(createTempDirectory().toFile(), "TV", scope, { JSONObject() }, { null })
        try {
            host.start(); until("listening") { host.port > 0 }
            fun guess(id: Int): String = java.net.Socket("127.0.0.1", host.port).use { s ->
                s.soTimeout = 5_000
                val r = s.getInputStream().bufferedReader(); val o = s.getOutputStream()
                o.write("{\"id\":\"p$id\",\"name\":\"x\"}\n".toByteArray())
                val first = r.readLine()
                if ("need" in first) { o.write("{\"code\":\"nope\"}\n".toByteArray()); r.readLine() }
                first
            }
            repeat(5) { assertTrue("need" in guess(it)); until("freed") { host.pairing == null } }
            assertTrue("end" in guess(9))
        } finally { host.stop(); scope.cancel() }
    }
}
