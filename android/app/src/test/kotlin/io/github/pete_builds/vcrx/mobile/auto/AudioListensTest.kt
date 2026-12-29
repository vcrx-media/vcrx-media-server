package io.github.pete_builds.vcrx.mobile.auto

import androidx.media3.common.Player
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** One listen in Activity for each track or book file played. */
class AudioListensTest {
    private val server = FakeServer(
        "/api/v1/music/tracks/3/sessions" to """{"session_id":"t3"}""",
        "/api/v1/music/tracks/4/sessions" to """{"session_id":"t4"}""",
        "/api/v1/audiobooks/files/7/sessions" to """{"session_id":"f7","heartbeat_interval_ms":10000}""",
    )
    private val sent = Collections.synchronizedList(mutableListOf<String>())
    private var now = 0L
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val listens = AudioListens(scope, server.api, { NOTHING_SPECIAL }, { id, e -> sent += "$id ${e.type} ${e.positionMs}" }, { now })

    private fun start(kind: AudioKind, id: Long) {
        listens.start(kind, id)
        settle()
    }

    private fun settle() = runBlocking { scope.coroutineContext.job.children.forEach { it.join() } }

    private fun at(item: String, positionMs: Long) = Player.PositionInfo(item, 0, null, null, 0, positionMs, positionMs, -1, -1)

    /** Starts track 3, whose answer is held back until [meanwhile] is done. */
    private fun startSlowly(meanwhile: () -> Unit) {
        val answer = CountDownLatch(1)
        server.held["/api/v1/music/tracks/3/sessions"] = answer
        listens.start(AudioKind.Music, 3)
        meanwhile()
        answer.countDown()
        settle()
    }

    @Test
    fun aTrackIsStartedAndStoppedOnce() {
        start(AudioKind.Music, 3)
        listens.end(41_000, 0)
        listens.end(41_000, 0)
        assertEquals(listOf("t3 start 0", "t3 stop 41000"), sent)
    }

    @Test
    fun onlyABookFileReportsProgressAndOnlyAtItsHeartbeat() {
        start(AudioKind.Music, 3)
        now = 60_000
        listens.playing(60_000, 0)
        listens.end(60_000, 0)
        start(AudioKind.Book, 7)
        sent.clear()
        now = 69_999
        listens.playing(9_999, 0)
        now = 70_000
        listens.playing(10_000, 0)
        listens.playing(10_001, 0)
        assertEquals(listOf("f7 progress 10000"), sent)
    }

    @Test
    fun anArchiveTrackAnEpisodeAndARefusalOpenNothing() {
        start(AudioKind.Music, 0)
        start(AudioKind.Episode, 5)
        assertEquals(emptyList<String>(), server.asked)
        start(AudioKind.Music, 99)
        server.down = true
        start(AudioKind.Music, 3)
        listens.end(1_000, 0)
        assertEquals(emptyList<String>(), sent)
    }

    /** On an invited device the listen opened to load a track is the one it plays in, and one never played is closed. */
    @Test
    fun anInvitedDeviceUsesOneListenPerTrack() {
        listens.streamOnly(true)
        fun load(path: String) = listens.resolve("http://192.168.1.20:3750$path")
        assertEquals("http://192.168.1.20:3750/api/v1/music/tracks/3/file?session=t3", load("/api/v1/music/tracks/3/file"))
        start(AudioKind.Music, 3)
        // Loaded ahead while 3 plays, then played.
        load("/api/v1/music/tracks/4/file")
        assertEquals(listOf("t3 start 0"), sent)
        listens.end(5_000, 0)
        start(AudioKind.Music, 4)
        // Loaded ahead, and the queue ends before it plays.
        assertEquals("http://192.168.1.20:3750/api/v1/audiobooks/files/7/file?session=f7", load("/api/v1/audiobooks/files/7/file"))
        listens.end(6_000, 0)
        listens.closeUnplayed()
        assertEquals(listOf("t3 start 0", "t3 stop 5000", "t4 start 0", "t4 stop 6000", "f7 stop 0"), sent)
        assertEquals(
            listOf("/api/v1/music/tracks/3/sessions", "/api/v1/music/tracks/4/sessions", "/api/v1/audiobooks/files/7/sessions"),
            server.asked,
        )
    }

    /** Not at 0, where the next track already is when Media3 names it. */
    @Test
    fun aTrackEndsWhereItWasLeft() {
        start(AudioKind.Music, 3)
        listens.moved(at("a", 180_000), at("b", 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION, 0)
        listens.end(0, 0)
        start(AudioKind.Music, 4)
        listens.moved(at("b", 20_000), at("c", 0), Player.DISCONTINUITY_REASON_SEEK, 0)
        listens.end(0, 0)
        assertEquals(listOf("t3 start 0", "t3 stop 180000", "t4 start 0", "t4 stop 20000"), sent)
    }

    @Test
    fun aRepeatEndsTheListenAndASeekInTheTrackDoesNot() {
        start(AudioKind.Music, 3)
        listens.moved(at("a", 90_000), at("a", 10_000), Player.DISCONTINUITY_REASON_SEEK, 0)
        assertEquals(listOf("t3 start 0"), sent)
        listens.moved(at("a", 180_000), at("a", 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION, 0)
        assertEquals(listOf("t3 start 0", "t3 stop 180000"), sent)
    }

    @Test
    fun aConvertedBookFileEndsAtItsPlaceInTheFile() {
        start(AudioKind.Book, 7)
        listens.moved(at("a", 5_000), at("b", 0), Player.DISCONTINUITY_REASON_SEEK, 600_000)
        assertEquals("f7 stop 605000", sent.last())
    }

    /** Two quick skips: the first track's answer comes last, and must not take the place of the one that plays. */
    @Test(timeout = 10_000)
    fun aTrackSkippedBeforeTheServerAnsweredIsClosed() {
        startSlowly {
            listens.end(200, 0)
            listens.start(AudioKind.Music, 4)
            while (sent.isEmpty()) Thread.sleep(5)
        }
        listens.end(30_000, 0)
        assertEquals(listOf("t4 start 0", "t3 stop 0", "t4 stop 30000"), sent)
    }

    @Test(timeout = 10_000)
    fun aListenAnsweredAfterThePlayerStoppedIsClosed() {
        startSlowly { listens.end(200, 0) }
        assertEquals(listOf("t3 stop 0"), sent)
    }

    /** Media3 may still be loading the track inside that listen, so it closes with the queue. */
    @Test(timeout = 10_000)
    fun anInvitedDevicesSkippedListenClosesWithTheQueue() {
        listens.streamOnly(true)
        startSlowly { listens.end(200, 0) }
        assertEquals(emptyList<String>(), sent)
        listens.closeUnplayed()
        assertEquals(listOf("t3 stop 0"), sent)
    }

    /** The next queue may hold the same track, and by then the server may have ended the old listen. */
    @Test(timeout = 10_000)
    fun anInvitedDevicesLateAnswerIsClosedWhenItsQueueIsGone() {
        listens.streamOnly(true)
        startSlowly {
            listens.end(200, 0)
            listens.closeUnplayed()
        }
        assertEquals(listOf("t3 stop 0"), sent)
        listens.closeUnplayed()
        assertEquals("closed once", listOf("t3 stop 0"), sent)
        start(AudioKind.Music, 3)
        assertEquals("the new queue asks again", 2, server.asked.size)
    }

    @Test(timeout = 10_000)
    fun anInvitedDevicesLateAnswerServesTheWayBackInTheSameQueue() {
        listens.streamOnly(true)
        startSlowly { listens.end(200, 0) }
        start(AudioKind.Music, 3)
        assertEquals(listOf("t3 start 0"), sent)
        assertEquals(1, server.asked.size)
    }

    /** The stream began ten minutes into the file, and the player counts from there. */
    @Test
    fun aConvertedBookFileReportsProgressFromTheStartOfTheFile() {
        start(AudioKind.Book, 7)
        now = 10_000
        listens.playing(5_000, 600_000)
        listens.end(6_000, 600_000)
        assertEquals(listOf("f7 start 0", "f7 progress 605000", "f7 stop 606000"), sent)
    }
}
