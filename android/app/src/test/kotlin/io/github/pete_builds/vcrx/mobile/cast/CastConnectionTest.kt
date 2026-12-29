package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.dlna.LanHosts
import io.github.pete_builds.vcrx.mobile.cast.CastState.Phase
import io.github.pete_builds.vcrx.mobile.cast.FakeCastDevice.Companion.text
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.player.PlaybackReporter
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CastConnectionTest {
    private val device = FakeCastDevice()
    private var now = 1_000L

    /** Long waits: on a busy machine nothing here may run out by itself. A test of a limit shortens that one. */
    private val quick = CastConnection.Times(answerMs = 20_000, openMs = 20_000, pingMs = 50, silenceMs = 20_000)
    private val open = mutableListOf<CastConnection>()

    @After
    fun tidy() {
        open.forEach { it.close() }
        device.close()
    }

    private suspend fun connect(left: CastLeft? = null, times: CastConnection.Times = quick) =
        CastConnection.over({ now }, left, times) { device.connect() }.also { open += it }

    private fun media(at: Long = 0) = CastMedia("http://192.168.1.20:3750/api/v1/cast/tk/file", "video/mp4", false, 0, at, 60_000, "Glass Harbour", null, "http://192.168.1.20:3750/p", emptyList())

    private suspend fun CastConnection.await(phase: Phase) = withTimeout(20_000) { state.first { it.phase == phase } }

    private suspend fun refused(what: String, call: suspend () -> Unit): String {
        try {
            call()
        } catch (e: CastException) {
            return e.message!!
        }
        fail("$what went through")
        error("")
    }

    @Test
    fun itOpensThePlayerAndPlays() = runBlocking {
        val c = connect()
        assertEquals(CastLeft("s-1", null), c.left)
        assertEquals("receiver-0", device.next("CONNECT").first.destination)
        assertEquals("CC1AD845", device.next("LAUNCH").second.text("appId"))
        assertEquals("the player's own address", "t-s-1", device.next("CONNECT").first.destination)

        c.load(media(at = 12_500))
        val (m, load) = device.next("LOAD")
        assertEquals("t-s-1", m.destination)
        assertEquals("12.5", load.text("currentTime"))
        assertEquals("http://192.168.1.20:3750/api/v1/cast/tk/file", (load["media"] as JsonObject).text("contentId"))
        val playing = c.await(Phase.Playing)
        assertEquals(12_500, playing.positionMs)
        assertEquals("it moves on by the clock", 15_500, playing.positionAt(now + 3_000))
        assertEquals("but not past the end", 60_000, playing.positionAt(now + 90_000))

        c.pause()
        assertEquals("7", device.next("PAUSE").second.text("mediaSessionId"))
        assertEquals("a pause holds still", c.state.value.positionMs, c.await(Phase.Paused).positionAt(now + 3_000))
        c.play()
        device.next("PLAY")
        c.seek(30_000)
        assertEquals("30.0", device.next("SEEK").second.text("currentTime"))
        c.showSubtitle(2)
        assertEquals("[2]", device.next("EDIT_TRACKS_INFO").second["activeTrackIds"].toString())
        c.showSubtitle(null)
        assertEquals(JsonArray(emptyList()), device.next("EDIT_TRACKS_INFO").second["activeTrackIds"])
        c.setVolume(3.0)
        assertEquals("""{"level":1.0}""", device.next("SET_VOLUME").second["volume"].toString())
        assertEquals(1.0, c.state.value.volume!!, 0.0)
        c.stop()
        assertEquals("s-1", device.next("STOP").second.text("sessionId"))
        assertEquals(Phase.Stopped, c.state.value.phase)
    }

    @Test
    fun aPlayerThatOpensLateIsWaitedFor() = runBlocking {
        device.instead = { it.text("type") == "LAUNCH" && true.also { _ -> device.status(it.text("requestId")!!); device.running = true; device.status() } }
        assertEquals("s-1", connect().left!!.session)
    }

    @Test
    fun whatGoesWrongSaysSo() = runBlocking {
        fun insteadOf(type: String, answer: String, namespace: String = "media", from: String = "t-s-1") {
            device.instead = { b -> (b.text("type") == type).also { if (it) device.say(answer.replace("#", b.text("requestId")!!), namespace, from) } }
        }
        insteadOf("LAUNCH", """{"responseType":"LAUNCH_ERROR","requestId":#,"reason":"NOT_FOUND"}""", "receiver", "receiver-0")
        assertTrue(refused("a player that cannot open") { connect() }.contains("needs the internet"))
        device.instead = { it.text("type") == "LAUNCH" }
        assertEquals("The Cast device did not answer.", refused("no answer") { connect(times = quick.copy(openMs = 300)) })
        device.instead = { false }

        val c = connect()
        assertEquals("The Cast device is not playing anything.", refused("a pause with nothing on") { c.pause() })
        insteadOf("LOAD", """{"type":"LOAD_FAILED","requestId":#}""")
        assertEquals("The Cast device could not play this.", refused("a film it cannot play") { c.load(media()) })
        assertEquals(Phase.Failed, c.await(Phase.Failed).phase)
        device.instead = { false }
        c.load(media())
        insteadOf("PAUSE", """{"type":"INVALID_REQUEST","requestId":#}""")
        assertEquals("The Cast device refused that.", refused("a refusal") { c.pause() })
        // A future device that answers in words of its own.
        device.instead = { false }
        c.close() // the fake device talks to one phone at a time
        val short = connect(times = quick.copy(answerMs = 3_000))
        short.load(media())
        insteadOf("PAUSE", """{"type":"SOMETHING_NEW","requestId":#}""")
        assertEquals("The Cast device did not answer.", refused("an unknown answer") { short.pause() })
    }

    @Test
    fun howPlaybackEnds() = runBlocking {
        val ends = mapOf<Phase, () -> Unit>(
            Phase.Finished to { device.playing("IDLE", reason = "FINISHED") },
            Phase.Failed to { device.playing("IDLE", reason = "ERROR") },
            Phase.Ready to { device.playing("IDLE", reason = "CANCELLED") },
            Phase.Stopped to { device.session = "s-2"; device.status() },
            Phase.Lost to { device.hangUp() },
        )
        for ((phase, end) in ends) {
            device.session = "s-1"
            val c = connect()
            c.load(media())
            c.await(Phase.Playing)
            // The end of an earlier film is not this one's.
            device.playing("IDLE", media = 6, reason = "FINISHED")
            device.allRead()
            assertEquals(Phase.Playing, c.state.value.phase)
            device.playing("BUFFERING")
            c.await(Phase.Buffering)
            end()
            c.await(phase)
            if (phase.over) refused("a command after $phase") { c.pause() }
            c.close()
        }
    }

    @Test
    fun aDeviceThatClosesTheDoorIsGivenUpAtOnce() = runBlocking {
        val told = mutableListOf<Pair<CastStep, String>>()
        device.instead = { (it.text("type") == "GET_STATUS").also { hit -> if (hit) device.say("""{"type":"CLOSE"}""", "tp.connection") } }
        val slow = quick.copy(answerMs = 60_000)
        withTimeout(5_000) {
            assertEquals("The connection to the Cast device was lost.", refused("a refusal") { open += CastConnection.over({ now }, null, slow, { s, w -> told += s to w }) { device.connect() } })
        }
        assertTrue("$told", CastStep.Ask to "got CLOSE on connection" in told && told.all { it.first == CastStep.Ask })
    }

    /** The trace is for a person to read and send on, so it must hold no ticket. */
    @Test
    fun theTraceNamesKindsOnly() = runBlocking {
        val told = mutableListOf<String>()
        val c = CastConnection.over({ now }, null, quick, { s, w -> synchronized(told) { told += "$s $w" } }) { device.connect() }.also { open += it }
        c.load(media())
        device.say("""{"type":"X http://192.168.1.20/SECRET","reason":"<b>${"y".repeat(99)}"}""", "media", "t-s-1")
        device.allRead()
        val all = synchronized(told) { told.toList() }
        assertTrue("$all", "Open sent LAUNCH on receiver" in all && "Play sent LOAD on media" in all)
        assertTrue("$all", all.all { l -> l.length < 120 && l.all { it.isLetterOrDigit() || it in " _" } && "Glass" !in l && "castt" !in l })
    }

    /** Closing takes a moment; a command in between must not wait for an answer that cannot come. */
    @Test
    fun aCommandAfterTheEndIsRefusedAtOnce() = runBlocking {
        val slow = object : Socket(InetAddress.getLoopbackAddress(), device.port) {
            override fun close() = Unit

            fun closeNow() = super.close()
        }
        try {
            val c = CastConnection.over({ now }, null, quick) { slow }
            c.load(media())
            c.stop()
            assertEquals("The connection to the Cast device was lost.", refused("a pause") { c.pause() })
            device.playing("PLAYING")
            delay(500)
            assertEquals("a word that came too late", Phase.Stopped, c.state.value.phase)
        } finally {
            slow.closeNow()
        }
    }

    @Test
    fun aRequestWaitingWhenTheConnectionGoesIsToldAtOnce() = runBlocking {
        val c = connect(times = quick.copy(answerMs = 60_000))
        c.load(media())
        device.instead = { (it.text("type") == "PAUSE").also { hit -> if (hit) device.hangUp() } }
        withTimeout(20_000) { assertEquals("The connection to the Cast device was lost.", refused("a pause") { c.pause() }) }
    }

    @Test
    fun aDeviceThatFallsSilentIsGivenUp() = runBlocking {
        val times = quick.copy(silenceMs = 2_000)
        val c = connect(times = times)
        // Control: its answers to the pings keep the connection.
        Thread.sleep(3_000)
        assertEquals(Phase.Ready, c.state.value.phase)
        device.answersPings = false
        assertEquals("The connection to the Cast device was lost.", c.await(Phase.Lost).message)
    }

    @Test
    fun thePhoneAnswersPings() = runBlocking {
        connect()
        device.say("""{"type":"PING"}""", "tp.heartbeat")
        assertEquals("receiver-0", device.next("PONG").first.destination)
    }

    @Test
    fun aPlayerLeftRunningIsTakenUpAgain() = runBlocking {
        val first = connect()
        first.load(media())
        val left = first.left
        first.close()
        val again = connect(left)
        assertEquals(Phase.Playing, again.await(Phase.Playing).phase)
        assertEquals(12_500, again.state.value.positionMs)
        again.pause()
        assertNotNull(device.next("PAUSE"))
        again.close()
        device.session = "s-2"
        assertEquals("The Cast device has stopped playing.", refused("another player") { connect(left) })
        assertNull("nothing was opened over it", device.got.filter { it.text!!.contains("LAUNCH") }.drop(1).firstOrNull())
    }

    /** The phone was away and the film ended meanwhile: the player is open, with nothing in it. */
    @Test
    fun aPlayerWithNothingOnIsNotTakenUp() = runBlocking {
        val first = connect()
        first.load(media())
        val left = first.left
        first.close()
        device.nothingOn = true
        assertEquals("The Cast device has stopped playing.", refused("nothing") { connect(left) })
    }

    @Test
    fun atAnEndThePlaceIsWhereItLastWas() = runBlocking {
        for ((reason, phase) in mapOf("CANCELLED" to Phase.Ready, "FINISHED" to Phase.Finished, "ERROR" to Phase.Failed)) {
            val c = connect()
            c.load(media(at = 20_000))
            c.await(Phase.Playing)
            now += 5_000
            device.playing("IDLE", at = "0", reason = reason)
            assertEquals(reason, 25_000L, c.await(phase).positionMs)
            c.close()
        }
    }

    /** The volume answers a change of the volume, so a player that is only open says Ready twice. */
    @Test
    fun aVolumeChangeBeforeAnythingPlaysReportsNoStop() = runBlocking {
        val events = LinkedBlockingQueue<String>()
        val reports = CastReports(PlaybackReporter { events += it.type }, startMs = 0, fileMs = 60_000)
        val c = connect()
        val following = async { reports.follow(c.state, 60_000) { now } }
        yield()
        c.setVolume(0.9)
        device.allRead()
        repeat(20) { yield() }
        assertEquals(emptyList<String>(), events.toList())
        c.load(media())
        c.await(Phase.Playing)
        repeat(20) { yield() }
        c.stop()
        following.await()
        assertEquals("the same session still reports", listOf("start", "stop"), events.toList())
    }

    /** What the film before still says while the next one loads, also in answer to a request of its own. */
    @Test
    fun whatIsSaidOfTheFilmBeforeIsNotOfThisOne() = runBlocking {
        val c = connect()
        c.load(media())
        val pause = CompletableDeferred<String>()
        val load = CompletableDeferred<String>()
        device.instead = { b ->
            when (b.text("type")) {
                "PAUSE" -> pause.complete(b.text("requestId")!!)
                "LOAD" -> load.complete(b.text("requestId")!!)
                else -> false
            }
        }
        val pausing = async { c.pause() }
        val pauseId = pause.await()
        val loading = async { c.load(media(at = 3_000)) }
        // Lets the load go first, on this one thread.
        val id = load.await()
        device.playing("PLAYING", at = "55")
        device.playing("PAUSED", pauseId, at = "56")
        device.playing("IDLE", reason = "FINISHED")
        device.allRead()
        assertEquals(Phase.Buffering, c.state.value.phase)
        assertEquals(3_000L, c.state.value.positionMs)
        pausing.await()
        device.playing("PLAYING", id, at = "3", media = 8)
        loading.await()
        assertEquals(3_000L, c.await(Phase.Playing).positionMs)
    }

    /** Holds the answer to a request of [type]; the test gives it. */
    private fun held(type: String): CompletableDeferred<String> {
        val id = CompletableDeferred<String>()
        device.instead = { b -> (b.text("type") == type).also { if (it) id.complete(b.text("requestId")!!) } }
        return id
    }

    /** The device's next word may be read before the one who asked for the film goes on. */
    @Test
    fun whatFollowsTheAnswerToALoadIsHeard() = runBlocking {
        val c = connect()
        val load = held("LOAD")
        val loading = async(start = CoroutineStart.UNDISPATCHED) { c.load(media(at = 3_000)) }
        val id = load.await()
        // From here this one thread is kept busy, so load() cannot go on before all is read.
        device.playing("BUFFERING", id, at = "3", media = 8)
        device.playing("PLAYING", at = "3", media = 8)
        device.allRead()
        assertTrue("load() went on, so this proves nothing", loading.isActive)
        assertEquals(Phase.Playing, c.state.value.phase)
        loading.await()
        device.media = 8
        c.pause()
        assertEquals("8", device.next("PAUSE").second.text("mediaSessionId"))
    }

    /** Another phone may join the same player and put its own film there. */
    @Test
    fun anotherPhonesFilmEndsThisOne() = runBlocking {
        val c = connect()
        device.playing("PLAYING", media = 5)
        device.allRead()
        assertEquals("nothing of ours is on", Phase.Ready, c.state.value.phase)
        c.load(media(at = 3_000))
        c.await(Phase.Playing)
        now += 4_000
        device.playing("PLAYING", at = "55", media = 9)
        val end = c.await(Phase.Stopped)
        assertEquals("the place is our film's", 7_000L, end.positionMs)
        refused("a pause of their film") { c.pause() }
        assertNull(device.got.firstOrNull { it.text!!.contains("PAUSE") })
    }

    /** A late word of the film before is no other phone's film. */
    @Test
    fun theFilmBeforeDoesNotEndThisOne() = runBlocking {
        val c = connect()
        c.load(media())
        val load = held("LOAD")
        val loading = async { c.load(media(at = 3_000)) }
        val id = load.await()
        device.playing("PLAYING", id, at = "3", media = 8)
        loading.await()
        device.playing("PAUSED", at = "50", media = 7)
        device.allRead()
        assertEquals(Phase.Playing, c.state.value.phase)
        assertEquals(3_000L, c.state.value.positionMs)
    }

    @Test
    fun anotherPhonesFilmIsNotTakenUp() = runBlocking {
        val first = connect()
        first.load(media())
        val left = first.left!!
        first.close()
        device.media = 9
        assertEquals("The Cast device has stopped playing.", refused("their film") { connect(left) })
        device.media = 7
        assertEquals("control: our own", Phase.Playing, connect(left).await(Phase.Playing).phase)
    }

    /** The connection went before the device took the film: its player is taken up, to load it again. */
    @Test
    fun aPlayerThatNeverGotTheFilmIsTakenUpEmpty() = runBlocking {
        val first = connect()
        val left = first.left!!
        first.close()
        device.nothingOn = true
        assertEquals(Phase.Ready, connect(left).state.value.phase)
    }

    @Test
    fun aLoadAfterTheEndIsRefusedAndChangesNothing() = runBlocking {
        val c = connect()
        c.load(media())
        c.stop()
        assertEquals(Phase.Stopped, c.state.value.phase)
        refused("a load") { c.load(media()) }
        assertEquals(Phase.Stopped, c.state.value.phase)
    }

    /** Numbers are easy to guess, so an answer counts only from where the question went. */
    @Test
    fun anAnswerCountsOnlyFromTheOneWhoWasAsked() = runBlocking {
        val c = connect()
        c.load(media())
        val pause = held("PAUSE")
        val pausing = async { c.pause() }
        val id = pause.await()
        val status = """{"type":"MEDIA_STATUS","requestId":$id,"status":[]}"""
        for ((text, namespace, from) in listOf(
            Triple(status, "media", "t-other"),
            Triple(status, "receiver", "receiver-0"),
            Triple("""{"type":"RECEIVER_STATUS","requestId":$id}""", "receiver", "receiver-0"),
            Triple("""{"type":"INVALID_REQUEST","requestId":$id}""", "receiver", "t-s-1"),
            Triple("""{"type":"RECEIVER_STATUS","requestId":$id}""", "media", "t-s-1"),
        )) {
            device.say(text, namespace, from)
            device.allRead()
            repeat(20) { yield() }
            assertTrue("taken for the answer: $text on $namespace from $from", pausing.isActive)
        }
        device.playing("PAUSED", id)
        pausing.await()
    }

    /** With the phone's messages unread the network takes no more, and a write waits without end. */
    @Test
    fun aDeviceThatStopsReadingIsGivenUpInTime() = runBlocking {
        val deaf = StuckSocket(device.port)
        val c = CastConnection.over({ now }, null, quick.copy(answerMs = 2_000, pingMs = 60_000)) { deaf }.also { open += it }
        c.load(media())
        deaf.stuck = true
        val pausing = async(Dispatchers.Default) { refused("a pause") { c.pause() } }
        try {
            withTimeout(15_000) { pausing.await() }
            assertEquals("The connection to the Cast device was lost.", c.await(Phase.Lost).message)
        } finally {
            deaf.close()
        }
    }

    /** Its writes wait until it is closed, as a real one's do when the other end reads nothing. */
    private class StuckSocket(port: Int) : Socket(InetAddress.getLoopbackAddress(), port) {
        @Volatile var stuck = false
        private val closed = CountDownLatch(1)

        override fun getOutputStream(): OutputStream = object : FilterOutputStream(super.getOutputStream()) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (stuck) {
                    closed.await()
                    throw IOException("closed")
                }
                out.write(b, off, len)
            }
        }

        override fun close() {
            closed.countDown()
            super.close()
        }
    }

    @Test
    fun aCancelWhileItConnectsLeavesNoSocketOpen() = runBlocking {
        val reaching = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        var made: Socket? = null
        val connecting = launch {
            CastConnection.over({ now }, null, quick) {
                reaching.complete(Unit)
                runBlocking { reached.await() }
                device.connect().also { made = it }
            }
        }
        reaching.await()
        connecting.cancel()
        reached.complete(Unit)
        connecting.join()
        assertTrue(made!!.isClosed)
    }

    @Test
    fun whatADeviceSendsCannotHarm() = runBlocking {
        val c = connect()
        c.load(media())
        c.await(Phase.Playing)
        for (junk in listOf("not json", "[]", "{}", """{"type":5}""", "[".repeat(200), """{"type":"RECEIVER_STATUS"}""",
            """{"type":"RECEIVER_STATUS","status":[1]}""")) device.say(junk, "receiver")
        for (junk in listOf("""{"type":"MEDIA_STATUS","status":{}}""", """{"type":"MEDIA_STATUS","status":[5]}""",
            """{"type":"MEDIA_STATUS","status":[{"mediaSessionId":"x"}]}""", """{"type":"MEDIA_STATUS","status":[{"mediaSessionId":7,"playerState":"DANCING"}]}""")) device.say(junk, "media", "t-s-1")
        // Not from the player, not to this phone.
        device.say("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":7,"playerState":"PAUSED"}]}""", "media", "t-other")
        device.say("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":7,"playerState":"PAUSED"}]}""", "media", "t-s-1", "sender-0")
        device.say("""{"type":"CLOSE"}""", "tp.connection", "t-other")
        device.allRead()
        assertEquals(Phase.Playing, c.state.value.phase)
        device.playing("BUFFERING", at = "1e300")
        val s = c.await(Phase.Buffering)
        assertEquals("a wild position is held to the film", 60_000, s.positionAt(now))
        c.play()
        c.await(Phase.Playing)
        device.raw(byteArrayOf(0x7f, 0, 0, 0))
        assertEquals("a message over the limit ends it", Phase.Lost, c.await(Phase.Lost).phase)
    }

    @Test
    fun deeplyNestedJsonEndsNothingButItself() = runBlocking {
        val c = connect()
        c.load(media())
        c.pause()
        device.say("""{"type":"X","a":""" + "[".repeat(60_000), "receiver")
        device.playing("PLAYING")
        assertEquals(Phase.Playing, c.await(Phase.Playing).phase)
    }

    @Test
    fun onlyAHomeNetworkAddressIsConnectedTo() = runBlocking {
        val before = LanHosts.ownAddresses
        try {
            LanHosts.ownAddresses = { setOf("192.168.1.30") }
            for (host in listOf("127.0.0.1", "203.0.113.7", "cast.example", "192.168.1.30")) {
                val found = FoundCastDevice("i", "TV", "", host, device.port, "s")
                assertEquals("That Cast device is not on your home network.", refused(host) { open += CastConnection.open(found) { now } })
            }
        } finally {
            LanHosts.ownAddresses = before
        }
    }

    /** The worst a false device can do to the server: say untrue things about the one session it was given. */
    @Test
    fun whatADeviceSaysReachesOnlyItsOwnSession() = runBlocking {
        val asked = LinkedBlockingQueue<Pair<String, JsonObject>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            asked += "${r.method} ${r.url.encodedPath}" to ApiJson.parseToJsonElement(Buffer().also { r.body!!.writeTo(it) }.readUtf8()) as JsonObject
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("x").body("""{"accepted":true}""".toResponseBody()).build()
        }.build()
        val api = ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
        val reports = CastReports(PlaybackReporter { e -> runBlocking { api.postEvent("p1", e) } }, startMs = 18_000, fileMs = 60_000)
        val c = connect()
        c.load(CastMedia("http://192.168.1.20:3750/x", "video/mp4", true, 18_000, 0, null, "Glass Harbour", null, "http://192.168.1.20:3750/p", emptyList()))
        val following = async(Dispatchers.IO) { reports.follow(c.state, 40) { now } }
        fun count(type: String) = asked.count { it.second.text("type") == type }
        // A state may pass before the reports see it, so each step waits for what it must cause.
        suspend fun until(what: () -> Boolean) = withTimeout(20_000) { while (!what()) delay(5) }
        until { count("start") == 1 }
        // Every kind of message, with the names of other things in it, and places far outside the film.
        val others = """"session_id":"p2","sessionId":"p2","item_id":99,"url":"/api/v1/admin/users","position_ms":999999999,"duration_ms":999999999"""
        for (type in listOf("LAUNCH", "LOAD", "STOP", "QUEUE_UPDATE", "PLAY", "SEEK", "RECEIVER_STATUS", "ERROR", "start", "stop")) {
            for (ns in listOf("media", "receiver", "tp.connection")) device.say("""{"type":"$type",$others}""", ns, "t-s-1")
        }
        for (at in listOf("1e300", "-5e9", "99999999", "-1")) for (state in listOf("PLAYING", "PAUSED", "BUFFERING")) {
            device.raw(CastWire.frame(CastMessage("t-s-1", "*", "urn:x-cast:com.google.cast.media",
                """{"type":"MEDIA_STATUS",$others,"status":[{"mediaSessionId":7,"playerState":"$state","currentTime":$at,"media":{"contentId":"/api/v1/x","duration":1e9}}]}""")))
            device.allRead()
            assertTrue("a place no film has", c.state.value.positionMs in 0..1_000_000_000)
            val before = count("progress")
            if (state == "PLAYING") until { count("progress") > before }
        }
        device.playing("IDLE", at = "1e300", reason = "FINISHED")
        c.await(Phase.Finished)
        until { count("stop") == 1 }
        // Nor does it start again once it has ended.
        device.playing("PLAYING", at = "3")
        c.await(Phase.Playing)
        delay(200)
        device.hangUp()
        withTimeout(20_000) { following.await() }
        assertTrue("progress was reported, or this proves nothing", count("progress") > 1)
        for ((what, body) in asked) {
            assertEquals("POST /api/v1/playback/sessions/p1/events", what)
            assertTrue("$body", body.text("position_ms")!!.toLong() in 0..60_000 && body.text("duration_ms") == "60000")
        }
        assertEquals("stop", asked.last().second.text("type"))
        assertEquals(1, count("stop"))
        assertEquals(1, count("start"))
    }

    /** The one way to it that is private: TLS with a certificate nobody else signed. */
    @Test
    fun aDevicesOwnCertificateIsAccepted() = runBlocking {
        val store = File.createTempFile("cast", ".p12").apply { delete() }
        val made = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "tv", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=tv", "-validity", "2", "-storetype", "PKCS12", "-keystore", store.path, "-storepass", "test-only",
        ).redirectErrorStream(true).start()
        assertTrue(made.waitFor(60, TimeUnit.SECONDS) && made.exitValue() == 0)
        val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "test-only".toCharArray()) } }
        store.delete()
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "test-only".toCharArray()) }
        val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        val socket: ServerSocket = tls.serverSocketFactory.createServerSocket(0, 5, InetAddress.getLoopbackAddress())
        FakeCastDevice(socket).use { tv ->
            val c = async { CastConnection.over({ now }, wrap = { CastConnection.secure(it, "127.0.0.1", tv.port) }) { CastConnection.reach("127.0.0.1", tv.port) } }.await().also { open += it }
            assertEquals(Phase.Ready, c.state.value.phase)
        }
        // Control: the same call to a device without TLS fails with words, not a crash.
        assertEquals("The Cast device could not be reached.", refused("no TLS") {
            open += CastConnection.over({ now }, wrap = { CastConnection.secure(it, "127.0.0.1", device.port) }) { CastConnection.reach("127.0.0.1", device.port) }
        })
    }
}
