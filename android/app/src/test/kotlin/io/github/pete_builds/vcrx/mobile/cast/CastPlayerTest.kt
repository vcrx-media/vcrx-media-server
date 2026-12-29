package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.mobile.cast.CastState.Phase
import io.github.pete_builds.vcrx.mobile.cast.FakeCastDevice.Companion.text
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PlaybackSession
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The phone's side of casting, with the fake device at the other end of a real connection. */
class CastPlayerTest {
    private val device = FakeCastDevice()
    private val found = FoundCastDevice("1", "Den", "Chromecast", "192.168.1.40", 8009, "s")

    /** The phone's clocks: a test moves them. */
    @Volatile private var clock = 1_000_000L

    @Volatile private var slept = 0L
    private var countdown: Int? = 1
    private var converted = false
    private var refuse: ApiException? = null

    /** The server is asked for a session, and may answer. */
    private val asked = CompletableDeferred<Unit>()
    private var answer = CompletableDeferred(Unit)

    @Volatile private var unreachable = false
    private var connects = 0

    /** What a rejoin finds, in place of the fake device. */
    private var rejoined: (left: CastLeft?) -> CastDevice? = { null }

    /** The sessions opened, by item, and what was reported on each. */
    private val opened = CopyOnWriteArrayList<Long>()
    private val audios = CopyOnWriteArrayList<Int?>()
    private val sent = CopyOnWriteArrayList<Triple<String, String, Long>>()

    private fun episode(id: Long) = Item(id = id, kind = "episode", title = "Part $id", showTitle = "Harbour Lights")

    private fun media(id: Long, startMs: Long, positionMs: Long) =
        CastMedia("http://192.168.1.20:3750/api/v1/cast/k$id/file?at=$startMs", "video/mp4", converted, startMs, positionMs, LENGTH - startMs, "t", null, "http://192.168.1.20:3750/p",
            listOf(CastMedia.Subtitle(1, 31, "http://192.168.1.20:3750/s", "English", "en")))

    private suspend fun openSession(item: Item, fromMs: Long?): CastStart {
        refuse?.let { throw it }
        asked.complete(Unit)
        answer.await()
        opened += item.id
        val session = ApiJson.decodeFromString(
            PlaybackSession.serializer(),
            """{"session_id":"p${item.id}","item_id":${item.id},"version":{"id":9,"duration_ms":$LENGTH,"audio_tracks":[{"id":1,"index":1,"is_default":true},{"id":2,"index":2}]},"stream":{"url":"/x"},"heartbeat_interval_ms":50}""",
        )
        val at = fromMs ?: 0
        return if (converted) CastStart(session, media(item.id, at, 0)) { to, audio -> audios += audio; media(item.id, to - 1_000, 1_000) } else CastStart(session, media(item.id, 0, at), null)
    }

    private fun loads() = device.got.count { it.text!!.contains("\"LOAD\"") }

    /** Holds the next load: completes with its request, and answers when the test says so. */
    private fun holdLoad() = CompletableDeferred<String>().also { held ->
        device.instead = { b ->
            (b.text("type") == "LOAD").also {
                if (it) {
                    device.instead = { false }
                    held.complete(b.text("requestId")!!)
                }
            }
        }
    }

    private fun run(test: suspend CoroutineScope.(CastPlayer) -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val player = CastPlayer(
            scope,
            connect = { _, left -> connects++; if (unreachable) throw CastException("The Cast device could not be reached.") else rejoined(left) ?: CastConnection.over({ clock }, left, CastConnection.Times(answerMs = 20_000, openMs = 20_000, silenceMs = 20_000)) { device.connect() } },
            open = { item, _, from -> openSession(item, from) },
            nextOf = { id -> episode(id + 1).takeIf { id < 9 } },
            countdown = { countdown },
            send = { session, e -> sent += Triple(session, e.type, e.positionMs) },
            clock = { clock }, awake = { clock - slept }, retryMs = listOf(20, 50),
        )
        try {
            withTimeout(60_000) { test(player) }
        } finally {
            player.end()
            scope.coroutineContext[Job]!!.cancel()
        }
    }

    @After
    fun tidy() = device.close()

    private suspend fun CastPlayer.playing(item: Long) {
        now.first { it?.item?.id == item && it.state.phase == Phase.Playing }
        settle()
    }

    /**
     * Returns once everything the device said has had its effect. The connection has read it
     * all, and the phone's side runs on this one thread, so letting it go first is enough.
     */
    private suspend fun settle() {
        device.allRead()
        repeat(20) { yield() }
    }

    /** The device plays on for [ms], as both ends see it. */
    private fun playFor(ms: Long) {
        clock += ms
    }

    private suspend fun CastPlayer.upNext() = now.first { it?.upNext != null }!!.upNext!!

    /** Time goes on between two of them, so a second one is news to the phone. */
    private fun finish(media: Int = 7) {
        clock++
        device.playing("IDLE", media = media, reason = "FINISHED")
    }

    private fun stops(session: String) = sent.filter { it.first == session && it.second == "stop" }.map { it.third }

    @Test
    fun theNextEpisodeFollowsAnEpisodeThatWasPlayedToItsEnd() = run { p ->
        countdown = 2
        p.start(found, episode(4))
        p.playing(4)
        playFor(LENGTH - 5_000)
        finish()
        val seconds = mutableListOf<Int?>()
        val watch = launch { p.now.collect { n -> n?.upNext?.let { if (seconds.lastOrNull() != it.secondsLeft) seconds += it.secondsLeft } } }
        p.now.first { it?.upNext?.secondsLeft == 1 }
        // Said again near the end of the countdown: it does not start over.
        finish()
        p.playing(5)
        watch.cancel()
        assertEquals(listOf<Int?>(2, 1), seconds)
        finish(media = 6)
        settle()
        assertEquals(listOf(4L, 5L), opened)
        assertEquals("the end is saved as the end", listOf(LENGTH), stops("p4"))
        assertEquals("the same player on the TV goes on", 1, device.got.count { it.text!!.contains("LAUNCH") })
        assertNull(p.now.value!!.upNext)
        assertEquals("one that has only begun is not ended by a word from before", emptyList<Long>(), stops("p5"))
    }

    @Test
    fun finishedSaidEarlyAsks() = run { p ->
        p.start(found, episode(4))
        p.playing(4)
        playFor(60_000)
        finish()
        assertEquals("no countdown", CastPlayer.UpNext(episode(5), null), p.upNext())
        delay(1_300)
        finish()
        settle()
        assertEquals(listOf(4L), opened)
        // The person says yes.
        p.playNext()
        p.playing(5)
        assertEquals(listOf(4L, 5L), opened)
    }

    @Test
    fun onlyTimeKnownToBePlayingCounts() {
        fun asksAfter(what: String, play: suspend CoroutineScope.(CastPlayer) -> Unit) = run { p ->
            opened.clear()
            p.start(found, episode(4))
            p.playing(4)
            play(p)
            finish()
            assertNull(what, p.upNext().secondsLeft)
        }
        asksAfter("paused") { p ->
            p.pause()
            p.now.first { it!!.state.phase == Phase.Paused }
            clock += LENGTH
            p.play()
            p.now.first { it!!.state.phase == Phase.Playing }
        }
        asksAfter("buffering") { p ->
            device.playing("BUFFERING")
            p.now.first { it!!.state.phase == Phase.Buffering }
            clock += LENGTH
            device.playing("PLAYING")
            p.now.first { it!!.state.phase == Phase.Playing }
        }
        asksAfter("a jump made on the TV") { _ ->
            device.playing("PLAYING", at = "${LENGTH / 1000 - 2}")
            settle()
        }
        asksAfter("the phone slept") { _ ->
            slept += 5_000
            playFor(LENGTH)
        }
        slept = 0
        asksAfter("another length") { _ ->
            device.say("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":7,"playerState":"PLAYING","currentTime":1,"media":{"duration":${LENGTH / 1000 - 60}}}]}""", "media", "t-s-1")
            settle()
            playFor(LENGTH)
        }
        asksAfter("the connection was lost") { p ->
            device.hangUp()
            p.now.first { it!!.away }
            p.now.first { !it!!.away && it.state.phase == Phase.Playing }
            playFor(LENGTH)
        }
        converted = true
        asksAfter("the time a new stream takes to load") { p ->
            val load = CompletableDeferred<String>()
            device.instead = { b -> (b.text("type") == "LOAD").also { if (it) load.complete(b.text("requestId")!!) } }
            val choosing = launch { p.chooseAudio(2) }
            val id = load.await()
            clock += LENGTH
            device.instead = { false }
            device.playing("PLAYING", id, at = "1")
            choosing.join()
            p.playing(4)
        }
        converted = false
        countdown = null
        asksAfter("the setting is off") { _ -> playFor(LENGTH) }
    }

    @Test
    fun aJumpMadeOnThisPhoneCounts() {
        for (c in listOf(false, true)) {
            converted = c
            opened.clear()
            sent.clear()
            run { p ->
                p.start(found, episode(4))
                p.playing(4)
                p.seek(LENGTH - 10_000)
                p.playing(4)
                assertTrue("$sent", sent.any { it.second == "seek" })
                playFor(8_000)
                finish()
                assertEquals("converted $c", 1, p.upNext().secondsLeft)
            }
        }
    }

    @Test
    fun cancelLeavesTheNextOneAlone() = run { p ->
        countdown = 2
        p.start(found, episode(4))
        p.playing(4)
        playFor(LENGTH)
        finish()
        p.upNext()
        p.end()
        assertNull(p.now.value)
        device.next("STOP")
        // What was counted down for the one before must not come up on this one.
        p.start(found, episode(9))
        p.playing(9)
        delay(2_300)
        assertNull(p.now.value!!.upNext)
        assertEquals(listOf(4L, 9L), opened)
        // And the last episode has none to go on to.
        playFor(LENGTH)
        finish()
        p.now.first { it == null }
        assertEquals(listOf(4L, 9L), opened)
    }

    @Test
    fun aConvertedTitleMovesByANewStreamAndKeepsItsPlace() {
        converted = true
        run { p ->
            p.start(found, episode(4), fromMs = 20_000)
            p.playing(4)
            device.next("LOAD")
            p.showSubtitle(1)
            // A drag asks for many places: the first and the last are enough.
            val drag = (1..5).map { i -> launch { p.seek(i * 100_000L) } }
            drag.forEach { it.join() }
            p.playing(4)
            assertEquals("http://192.168.1.20:3750/api/v1/cast/k4/file?at=499000", (generateSequence { device.next("LOAD").second }.first { "499000" in it.toString() }["media"] as JsonObject).text("contentId"))
            assertEquals("the subtitle stays on", "[1]", device.next("EDIT_TRACKS_INFO").second["activeTrackIds"].toString())
            assertEquals(1, p.now.value!!.subtitle)
            // The fake says it starts where it was told, one second into the stream.
            assertEquals(500_000L, p.now.value!!.positionAt(clock))
            assertEquals(listOf(4L), opened)
            assertTrue("${sent.size} reports, few of them moves", sent.count { it.second == "seek" } <= 2)
            assertEquals(500_000L, p.end())
            assertEquals(listOf(500_000L), stops("p4"))
        }
    }

    @Test
    fun anotherAudioTrackPlaysOnFromTheSamePlace() {
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            assertEquals("the device plays the file itself", emptyList<Any>(), p.now.value!!.audioTracks)
            p.chooseAudio(2)
            assertEquals(1, device.got.count { it.text!!.contains("\"LOAD\"") })
        }
        converted = true
        sent.clear()
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            assertEquals(listOf(1, 2), p.now.value!!.audioTracks.map { it.index })
            // The device says it is almost at the end.
            device.playing("PLAYING", at = "${LENGTH / 1000 - 5}")
            settle()
            p.chooseAudio(2)
            p.playing(4)
            assertEquals(2, p.now.value!!.audio)
            assertEquals(LENGTH - 5_000, p.now.value!!.positionAt(clock))
            assertEquals("not a move by the person", 0, sent.count { it.second == "seek" })
            // A move keeps the track, and the place the device gave has not become the phone's own count.
            finish()
            assertNull(p.upNext().secondsLeft)
        }
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            p.chooseAudio(2)
            p.seek(60_000)
            assertEquals(listOf<Int?>(2, 2, 2), audios)
        }
    }

    @Test
    fun aLostConnectionIsTakenUpAgainAndNothingIsLost() = run { p ->
        p.start(found, episode(4))
        p.playing(4)
        playFor(30_000)
        device.hangUp()
        p.now.first { it!!.away }
        assertEquals("not a stop", emptyList<Long>(), stops("p4"))
        val back = p.now.first { !it!!.away && it.state.phase == Phase.Playing }!!
        assertEquals("the device's own place now", 12_500L, back.positionAt(clock))
        p.pause()
        p.now.first { it!!.state.phase == Phase.Paused }
        assertEquals(1, device.got.count { it.text!!.contains("LAUNCH") })
    }

    @Test
    fun anotherPlayerInItsPlaceEndsIt() = run { p ->
        p.start(found, episode(4))
        p.playing(4)
        playFor(20_000)
        device.session = "s-2"
        device.hangUp()
        p.now.first { it == null }
        assertEquals("The Cast device has stopped playing.", p.problem.value)
        assertEquals("saved where the phone last knew it", 1, stops("p4").size)
        assertEquals(emptyList<String>(), device.got.filter { it.text!!.contains("\"STOP\"") }.map { it.text })
    }

    /** The episode ended while the phone was away: the player is open, with nothing in it. */
    @Test
    fun nothingLeftToTakeUpEndsAtTheLastKnownPlace() = run { p ->
        p.start(found, episode(4), fromMs = 40_000)
        p.playing(4)
        playFor(20_000)
        device.nothingOn = true
        device.hangUp()
        p.now.first { it == null }
        assertEquals("The Cast device has stopped playing.", p.problem.value)
        assertEquals("not the place it started at", listOf(60_000L), stops("p4"))
    }

    @Test
    fun aConnectionThatKnowsNoPlaceYetReplacesNone() = run { p ->
        val blank = MutableStateFlow(CastState())
        rejoined = { session -> session?.let { object : CastDevice by NoDevice { override val state = blank } } }
        p.start(found, episode(4), fromMs = 40_000)
        p.playing(4)
        playFor(20_000)
        device.hangUp()
        p.now.first { it!!.away }
        p.now.first { !it!!.away }
        repeat(20) { yield() }
        assertEquals(60_000L, p.end())
        assertEquals(listOf(60_000L), stops("p4"))
    }

    @Test
    fun aMoveWhileTheConnectionIsLostIsRefusedAndEndsNothing() {
        for (c in listOf(false, true)) {
            converted = c
            sent.clear()
            run { p ->
                p.start(found, episode(4), fromMs = 40_000)
                p.playing(4)
                unreachable = true
                device.hangUp()
                p.now.first { it!!.away }
                try {
                    p.seek(300_000)
                    fail("it moved")
                } catch (e: CastException) {
                    assertTrue(e.message!!, "lost" in e.message!!)
                }
                assertTrue("still cast", p.now.value!!.away)
                assertEquals(emptyList<Long>(), stops("p4"))
                unreachable = false
                p.now.first { p.reconnect(); !it!!.away }
                p.playing(4)
                p.seek(300_000)
                p.playing(4)
                assertEquals("converted $c", 300_000L, p.now.value!!.positionAt(clock))
            }
        }
    }

    /** The connection goes while the new stream is on its way to the device. */
    @Test
    fun aMoveCutOffByALostConnectionIsMadeWhenItIsBack() {
        converted = true
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            val before = loads()
            device.instead = { b -> (b.text("type") == "LOAD").also { if (it) { device.instead = { false }; device.hangUp() } } }
            p.seek(300_000)
            p.now.first { loads() == before + 2 && !it!!.away && it.state.phase == Phase.Playing }
            settle()
            assertEquals(300_000L, p.now.value!!.positionAt(clock))
            assertEquals(emptyList<Long>(), stops("p4"))
        }
    }

    /** The server lets go of a converted stream that a paused device does not read. */
    @Test
    fun afterALongPauseTheStreamIsAskedForAgain() {
        fun plays() = device.got.count { it.text!!.contains("\"PLAY\"") }

        /** Loads and plays that follow a pause of [ms]. */
        fun after(ms: Long, resume: suspend (CastPlayer) -> Unit): Pair<Int, Int> {
            var asked = 0 to 0
            sent.clear()
            run { p ->
                p.start(found, episode(4), fromMs = 20_000)
                p.playing(4)
                if (converted) p.chooseAudio(2)
                p.playing(4)
                p.pause()
                p.now.first { it!!.state.phase == Phase.Paused }
                val place = p.now.value!!.positionAt(clock)
                val (loads, plays) = loads() to plays()
                clock += ms
                resume(p)
                p.now.first { it!!.state.phase == Phase.Playing }
                settle()
                p.playing(4)
                assertEquals("from the same place", place, p.now.value!!.positionAt(clock))
                asked = loads() - loads to plays() - plays
                assertEquals("one session, not ended", emptyList<Long>(), stops("p4"))
                assertEquals("not a move by the person", 0, sent.count { it.second == "seek" })
            }
            return asked
        }
        converted = true
        assertEquals("a short one plays on", 0 to 1, after(60_000) { it.play() })
        assertEquals("a long one loads it again", 1 to 0, after(91_000) { it.play() })
        assertEquals("with the same audio", 2, audios.last())
        assertEquals("also from the TV's own remote", 1 to 0, after(91_000) {
            val before = loads()
            device.playing("PLAYING", at = "1")
            while (loads() == before) delay(5)
        })
        assertEquals("a short one from there", 0 to 0, after(60_000) { device.playing("PLAYING", at = "1") })
        converted = false
        assertEquals("the file itself is always there", 0 to 1, after(91_000) { it.play() })
    }

    /** Somebody played it on from the TV while the phone was away: its stream is there, and it is not disturbed. */
    @Test
    fun aFilmThatPlaysWhenThePhoneIsBackIsNotLoadedAgain() {
        converted = true
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            p.pause()
            p.now.first { it!!.state.phase == Phase.Paused }
            val before = loads()
            device.hangUp()
            p.now.first { it!!.away }
            clock += 91_000
            p.now.first { !it!!.away && it.state.phase == Phase.Playing }
            settle()
            delay(100)
            assertEquals(before, loads())
        }
    }

    /** One that hangs up at every load is not tried for ever. */
    @Test
    fun aDeviceThatAlwaysHangsUpIsLeftAlone() {
        converted = true
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            val before = loads()
            device.instead = { b -> (b.text("type") == "LOAD").also { if (it) device.hangUp() } }
            p.seek(300_000)
            p.now.first { loads() == before + 3 && it!!.away }
            // Longer than both waits between the tries.
            delay(300)
            assertEquals("once, and the two tries", before + 3, loads())
            assertTrue("it waits for the person", p.now.value!!.away)
        }
    }

    /** The screen that asked for the move closes before the device has answered. */
    @Test
    fun aMoveGoesOnWithoutTheScreenThatAskedForIt() {
        converted = true
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            val held = holdLoad()
            val screen = launch { p.seek(300_000) }
            val id = held.await()
            screen.cancel()
            screen.join()
            device.playing("PLAYING", id, at = "1")
            p.playing(4)
            assertEquals(300_000L, p.now.value!!.positionAt(clock))
            // It is followed: what the person does on the TV arrives, and is reported.
            device.playing("PAUSED")
            p.now.first { it!!.state.phase == Phase.Paused }
            assertTrue("$sent", sent.any { it.second == "pause" })
        }
    }

    @Test
    fun subtitlesThatFailLeaveTheFilmOn() {
        converted = true
        run { p ->
            p.start(found, episode(4))
            p.playing(4)
            p.showSubtitle(1)
            assertEquals(1, p.now.value!!.subtitle)
            device.instead = { b ->
                (b.text("type") == "EDIT_TRACKS_INFO").also { if (it) device.say("""{"type":"INVALID_REQUEST","requestId":${b.text("requestId")}}""", "media", "t-s-1") }
            }
            p.seek(300_000)
            p.playing(4)
            assertEquals(300_000L, p.now.value!!.positionAt(clock))
            assertNull("and it says so", p.now.value!!.subtitle)
            assertEquals("The subtitles could not be turned on. The film plays on without them.", p.problem.value)
            assertEquals(emptyList<Long>(), stops("p4"))
        }
    }

    @Test
    fun whatCannotStartLeavesNothingBehind() = run { p ->
        refuse = ApiException.BadResponse("Not allowed")
        try {
            p.start(found, episode(4))
            fail("it started")
        } catch (e: ApiException) {
            assertEquals("Not allowed", e.message)
        }
        assertNull(p.now.value)
        device.next("STOP")
        refuse = null
        device.instead = { b -> (b.text("type") == "LOAD").also { if (it) device.say("""{"type":"LOAD_FAILED","requestId":${b.text("requestId")}}""", "media", "t-s-1") } }
        try {
            p.start(found, episode(4), fromMs = 40_000)
            fail("it played")
        } catch (e: CastException) {
            assertEquals("The Cast device could not play this.", e.message)
        }
        assertNull(p.now.value)
        device.next("STOP")
        assertEquals("its session is ended at the place it had", listOf(40_000L), stops("p4"))
        // Control: the same player works afterwards.
        device.instead = { false }
        p.start(found, episode(4))
        p.playing(4)
    }

    /** Both wait for the end of what plays; only the one asked for last goes on. */
    @Test
    fun ofTwoStartsTheLastOnePlays() = run { p ->
        p.start(found, episode(4))
        p.playing(4)
        val stopping = CompletableDeferred<String>()
        device.instead = { b -> (b.text("type") == "STOP").also { if (it) { device.instead = { false }; stopping.complete(b.text("requestId")!!) } } }
        val starts = listOf(launch { p.start(found, episode(6)) }, launch { p.start(found, episode(8)) })
        val id = stopping.await()
        settle()
        assertEquals("nothing is opened before the old player is closed", 1, connects)
        device.running = false
        device.status(id)
        starts.forEach { it.join() }
        p.playing(8)
        assertEquals(listOf(4L, 8L), opened)
        assertEquals(1, stops("p4").size)
        assertEquals(emptyList<Long>(), stops("p8"))
    }

    @Test
    fun stoppedWhileTheServerIsAskedLeavesNothingBehind() = run { p ->
        answer = CompletableDeferred()
        val start = launch { p.start(found, episode(4), fromMs = 40_000) }
        asked.await()
        p.end()
        answer.complete(Unit)
        start.join()
        assertNull(p.now.value)
        assertEquals("the session it made is ended, at the place it had", listOf(40_000L), stops("p4"))
        assertEquals("nothing played", 0, device.got.count { it.text!!.contains("LOAD") })
    }

    @Test
    fun anotherPersonOnThePhoneEndsIt() = run { p ->
        val session = MutableStateFlow(3L)
        p.endWith(session)
        p.start(found, episode(4))
        p.playing(4)
        assertNotNull("this session goes on", p.now.value)
        session.value++
        p.now.first { it == null }
        // Waiting for the message holds this one thread, so what sends it goes first.
        repeat(20) { yield() }
        device.next("STOP")
        assertEquals(1, stops("p4").size)
    }

    @Test
    fun stoppedOnTheDeviceIsStoppedHere() = run { p ->
        for (stop in listOf<() -> Unit>({ device.playing("IDLE", reason = "CANCELLED") }, { device.running = false; device.status() }, { device.playing("IDLE", reason = "ERROR") })) {
            sent.clear()
            p.start(found, episode(4))
            p.playing(4)
            stop()
            p.now.first { it == null }
            assertEquals(1, stops("p4").size)
        }
        assertNotNull(p.problem.value)
        assertEquals("no next episode after a stop", setOf(4L), opened.toSet())
    }

    /** Answers nothing and does nothing. */
    private object NoDevice : CastDevice {
        override val state = MutableStateFlow(CastState())
        override val left = CastLeft("s-1", 7)

        override suspend fun load(media: CastMedia) = Unit

        override suspend fun play() = Unit

        override suspend fun pause() = Unit

        override suspend fun seek(positionMs: Long) = Unit

        override suspend fun showSubtitle(id: Int?) = Unit

        override suspend fun setVolume(level: Double) = Unit

        override suspend fun stop() = Unit

        override fun close() = Unit
    }

    private companion object {
        const val LENGTH = 1_200_000L
    }
}
