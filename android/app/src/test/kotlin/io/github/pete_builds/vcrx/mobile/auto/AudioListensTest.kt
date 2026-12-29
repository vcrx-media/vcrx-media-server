package io.github.pete_builds.vcrx.mobile.auto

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
        "/api/v1/audiobooks/files/7/sessions" to """{"session_id":"f7","heartbeat_interval_ms":10000}""",
    )
    private val sent = mutableListOf<String>()
    private var now = 0L
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val listens = AudioListens(scope, server.api, { NOTHING_SPECIAL }, { id, e -> sent += "$id ${e.type} ${e.positionMs}" }, { now })

    private fun start(kind: AudioKind, id: Long) {
        listens.start(kind, id)
        runBlocking { scope.coroutineContext.job.children.forEach { it.join() } }
    }

    @Test
    fun aTrackIsStartedAndStoppedOnce() {
        start(AudioKind.Music, 3)
        listens.end(41_000)
        listens.end(41_000)
        assertEquals(listOf("t3 start 0", "t3 stop 41000"), sent)
    }

    @Test
    fun onlyABookFileReportsProgressAndOnlyAtItsHeartbeat() {
        start(AudioKind.Music, 3)
        now = 60_000
        listens.playing(60_000)
        listens.end(60_000)
        start(AudioKind.Book, 7)
        sent.clear()
        now = 69_999
        listens.playing(9_999)
        now = 70_000
        listens.playing(10_000)
        listens.playing(10_001)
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
        listens.end(1_000)
        assertEquals(emptyList<String>(), sent)
    }

    /** On an invited device the listen opened to load a track is the one it plays in, and one never played is closed. */
    @Test
    fun anInvitedDeviceUsesOneListenPerTrack() {
        listens.streamOnly(true)
        start(AudioKind.Music, 3)
        listens.end(5_000)
        start(AudioKind.Book, 7)
        listens.closeUnplayed()
        assertEquals(listOf("t3 start 0", "t3 stop 5000", "f7 start 0", "f7 stop 0"), sent)
        assertEquals(2, server.asked.size)
    }
}
