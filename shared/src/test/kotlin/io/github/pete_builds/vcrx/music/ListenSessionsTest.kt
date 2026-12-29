package io.github.pete_builds.vcrx.music

import androidx.media3.common.Player
import io.github.pete_builds.vcrx.net.User
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenSessionsTest {
    private val base = "http://192.168.1.20:3750"

    // What Media3 opens for a queue: a downloaded-style file URL, a direct file,
    // and a converted stream with its own query.
    private val queue = listOf(
        "$base/api/v1/music/tracks/11/file",
        "$base/api/v1/music/tracks/12/file",
        "$base/api/v1/music/tracks/13/stream?codec=aac&start_ms=0",
    )

    private val closed = mutableListOf<String>()

    private fun sessions(opened: MutableList<Long>) = ListenSessions(ListenSessions.TRACKS, closed::add) { id ->
        opened += id
        OpenListen("listen-$id", 10_000)
    }

    @Test
    fun anInvitedDeviceAsksForEveryTrackInsideItsOwnListen() {
        val opened = mutableListOf<Long>()
        val s = sessions(opened).apply { enabled = true }
        val resolved = queue.map { s.resolve(it) }
        assertEquals(
            listOf(
                "$base/api/v1/music/tracks/11/file?session=listen-11",
                "$base/api/v1/music/tracks/12/file?session=listen-12",
                "$base/api/v1/music/tracks/13/stream?codec=aac&start_ms=0&session=listen-13",
            ),
            resolved,
        )
        assertEquals(listOf(11L, 12L, 13L), opened)
        // Media3 opens a track again to seek or retry: the same listen, not a new one.
        assertEquals("$base/api/v1/music/tracks/12/file?session=listen-12", s.resolve(queue[1]))
        assertEquals(listOf(11L, 12L, 13L), opened)
        // Covers and anything else are not tracks.
        assertEquals("$base/api/v1/music/albums/4/cover?width=480", s.resolve("$base/api/v1/music/albums/4/cover?width=480"))
    }

    @Test
    fun theHouseholdIsUnchanged() {
        val opened = mutableListOf<Long>()
        val s = sessions(opened)
        assertEquals(queue, queue.map { s.resolve(it) })
        assertEquals(emptyList<Long>(), opened)
    }

    @Test
    fun streamOnlyIsTheInvitedDevice() {
        assertTrue(ListenSessions.streamOnly(User(id = 1, username = "a", kind = "token"), invitedDevice = false))
        // The server did not answer GET /me: what the token store knows still holds.
        assertTrue(ListenSessions.streamOnly(null, invitedDevice = true))
        assertFalse(ListenSessions.streamOnly(User(id = 1, username = "a", kind = "user"), invitedDevice = false))
        assertFalse(ListenSessions.streamOnly(User(id = 1, username = "a", kind = "profile"), invitedDevice = false))
        assertFalse(ListenSessions.streamOnly(null, invitedDevice = false))
    }

    @Test
    fun findsTheTrackInItsUrl() {
        val s = sessions(mutableListOf())
        assertEquals(42L, s.fileId("$base/api/v1/music/tracks/42/file"))
        assertEquals(7L, s.fileId("$base/api/v1/music/tracks/7/stream?codec=aac"))
        assertNull(s.fileId("$base/api/v1/music/tracks/42/sessions"))
        assertNull(s.fileId("$base/api/v1/versions/42/file"))
    }

    @Test
    fun addsTheSessionOnce() {
        assertEquals("/api/v1/music/tracks/1/file?session=abc", ListenSessions.withSession("/api/v1/music/tracks/1/file", "abc"))
        val named = "/api/v1/music/tracks/1/file?session=old"
        assertEquals(named, ListenSessions.withSession(named, "abc"))
        assertEquals("/x?session=a%2Fb", ListenSessions.withSession("/x", "a/b"))
    }

    // The data source opens a track's listen ahead of time; the player's own
    // listen for that track must be the same one, and a new queue closes the rest.
    @Test
    fun opensOneListenPerTrackUntilForgotten() = runBlocking {
        val opened = mutableListOf<Long>()
        val s = sessions(opened).apply { enabled = true }
        s.resolve(queue[0])
        assertEquals("listen-11", s.get(11)?.sessionId)
        assertEquals(listOf(11L), opened)
        s.get(12)
        s.forget(11)
        s.get(11)
        assertEquals(listOf(11L, 12L, 11L), opened)
        assertEquals(listOf("listen-11", "listen-12"), s.drain().sorted())
        assertEquals(emptyList<String>(), s.drain())
    }

    /** The queue is replaced while the server still answers for track 11, which both queues hold. */
    @Test
    fun anAnswerForAReplacedQueueIsClosedAndNotKept() = runBlocking {
        val answers = List(2) { CompletableDeferred<OpenListen>() }
        var asked = 0
        val s = ListenSessions(ListenSessions.TRACKS, closed::add) { answers[asked++].await() }
        // The player and Media3 both ask for it in the old queue; the second waits for the first.
        val old = List(2) { launch(start = CoroutineStart.UNDISPATCHED) { s.get(11) } }
        assertEquals(emptyList<String>(), s.drain())
        val new = async(start = CoroutineStart.UNDISPATCHED) { s.get(11) }
        answers.forEachIndexed { i, a -> a.complete(OpenListen("answer-$i", 10_000)) }
        old.joinAll()
        assertEquals("answer-1", new.await()?.sessionId)
        assertEquals("the second gives up without asking", 2, asked)
        assertEquals(listOf("answer-0"), closed)
        assertEquals("the new queue keeps its own", "answer-1", s.get(11)?.sessionId)
        assertEquals(listOf("answer-1"), s.drain())
    }

    /** The server would refuse a stream inside a listen that is closed already. */
    @Test
    fun aReplacedQueuesAddressIsNotOpened() {
        lateinit var s: ListenSessions
        s = ListenSessions(ListenSessions.TRACKS, closed::add) { id ->
            s.drain()
            OpenListen("listen-$id", 10_000)
        }.apply { enabled = true }
        assertThrows(IOException::class.java) { s.resolve(queue[0]) }
        assertEquals(listOf("listen-11"), closed)
    }

    // An invited device plays a book only inside its own listen to each file (#156).
    @Test
    fun bookFilesGetTheirListenToo() {
        val opened = mutableListOf<Long>()
        val s = ListenSessions(ListenSessions.BOOK_FILES, closed::add) { id ->
            opened += id
            OpenListen("book-$id", 10_000)
        }.apply { enabled = true }
        assertEquals("$base/api/v1/audiobooks/files/5/file?session=book-5", s.resolve("$base/api/v1/audiobooks/files/5/file"))
        assertEquals(
            "$base/api/v1/audiobooks/files/6/stream?codec=aac&start_ms=3000&session=book-6",
            s.resolve("$base/api/v1/audiobooks/files/6/stream?codec=aac&start_ms=3000"),
        )
        // Covers, the listen route itself and music tracks are not book files.
        assertEquals("$base/api/v1/audiobooks/books/2/cover?width=480", s.resolve("$base/api/v1/audiobooks/books/2/cover?width=480"))
        assertNull(s.fileId("$base/api/v1/audiobooks/files/5/sessions"))
        assertEquals(queue[0], s.resolve(queue[0]))
        assertEquals(listOf(5L, 6L), opened)
    }

    private fun at(item: String, positionMs: Long) = Player.PositionInfo(item, 0, null, null, 0, positionMs, positionMs, -1, -1)

    @Test
    fun aListenEndsWhenThePlayerLeavesTheTrackOrRepeatsIt() {
        assertTrue(ListenSessions.ends(at("a", 180_000), at("b", 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertTrue(ListenSessions.ends(at("a", 20_000), at("b", 0), Player.DISCONTINUITY_REASON_SEEK))
        assertTrue(ListenSessions.ends(at("a", 20_000), at("b", 0), Player.DISCONTINUITY_REASON_REMOVE))
        assertTrue(ListenSessions.ends(at("a", 180_000), at("a", 0), Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertFalse(ListenSessions.ends(at("a", 90_000), at("a", 0), Player.DISCONTINUITY_REASON_SEEK))
    }
}
