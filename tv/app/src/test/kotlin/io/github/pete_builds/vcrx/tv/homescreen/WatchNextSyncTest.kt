package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import io.github.pete_builds.vcrx.net.WatchState
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchNextSyncTest {
    private var session: String? = "session-a"
    private val source = FakeSource()
    private val screen = FakeScreen()
    private val sync = WatchNextSync({ session }, { "srv" }, source, screen, { 5_000 })

    @Test
    fun `an open profile's titles are published with their pictures`() = runTest {
        sync.sync()
        assertEquals(listOf("srv:7:1"), screen.held.map { it.key })
        assertEquals(listOf("srv:7:1"), screen.pictured)
        assertEquals("session-a", screen.publishedFor)
    }

    @Test
    fun `signed out, everything comes off`() = runTest {
        sync.sync()
        session = null
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
        assertNull(screen.publishedFor)
    }

    @Test
    fun `a kid's or PIN profile shows nothing and takes down what was there`() = runTest {
        sync.sync()
        source.profile = Profile(7, "Sam", hasPin = true)
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
        source.profile = Profile(7, "Sam", kid = true)
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
    }

    @Test
    fun `another session's rows come down even when the server is out of reach`() = runTest {
        sync.sync()
        session = "session-b"
        source.down = true
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
    }

    @Test
    fun `out of reach, the same session's rows stay`() = runTest {
        sync.sync()
        source.down = true
        sync.sync()
        assertEquals(1, screen.held.size)
    }

    @Test
    fun `a clear during a sync wins`() = runTest {
        source.duringPicture = { sync.clear() }
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
        assertNull(screen.publishedFor)
    }

    @Test
    fun `a session that changed during a sync is not published to`() = runTest {
        source.duringPicture = { session = "session-b" }
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
    }

    @Test
    fun `clearing remembers the cards the person removed`() = runTest {
        sync.sync()
        screen.held[0] = screen.held[0].copy(shown = false)
        sync.clear()
        sync.sync()
        assertEquals(emptyList<Published>(), screen.held)
    }

    @Test
    fun `rows that cannot be read are not written over`() = runTest {
        sync.sync()
        screen.unreadable = true
        sync.sync()
        assertEquals(1, screen.held.size)
    }

    @Test
    fun `clearing unreadable rows still deletes and keeps what was remembered`() = runTest {
        sync.sync()
        screen.dismissed = mapOf("srv:7:9" to 5L)
        screen.unreadable = true
        sync.clear()
        assertEquals(emptyList<Published>(), screen.held)
        assertEquals(mapOf("srv:7:9" to 5L), screen.dismissed)
    }

    @Test
    fun `a title that gains a wide picture is fetched again`() = runTest {
        source.wide = false
        sync.sync()
        assertEquals("poster", screen.held.single().art)
        source.wide = true
        sync.sync()
        assertEquals("backdrop", screen.held.single().art)
        assertEquals("new", screen.held.single().picture)
    }

    @Test
    fun `many asks at once are answered by one run after the one under way`() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.wait = gate
        val all = List(6) { launch { sync.sync() } }
        runCurrent()
        gate.complete(Unit)
        all.joinAll()
        assertEquals(2, source.asked)
    }

    @Test
    fun `the last ask giving up leaves the work to one still waiting`() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.wait = gate
        val first = launch { sync.sync() }
        runCurrent()
        val second = launch { sync.sync() }
        val last = launch { sync.sync() }
        runCurrent()
        last.cancel()
        gate.complete(Unit)
        listOf(first, second).joinAll()
        assertEquals(2, source.asked)
    }

    @Test
    fun `a run stopped half way is taken up by the next in line`() = runTest {
        source.wait = CompletableDeferred()
        val first = launch { sync.sync() }
        runCurrent()
        val second = launch { sync.sync() }
        runCurrent()
        source.wait = null
        first.cancel()
        second.join()
        assertEquals(1, screen.held.size)
    }

    @Test
    fun `a stopped run that stood for later asks hands the work to one of them`() = runTest {
        val first = CompletableDeferred<Unit>()
        source.wait = first
        val running = launch { sync.sync() }
        runCurrent()
        val standsFor = launch { sync.sync() }
        val later = launch { sync.sync() }
        runCurrent()
        source.wait = CompletableDeferred()
        first.complete(Unit)
        runCurrent()
        source.wait = null
        standsFor.cancel()
        listOf(running, later).joinAll()
        assertEquals(3, source.asked)
    }

    private class FakeSource : WatchNextSource {
        var wide = true
        var wait: CompletableDeferred<Unit>? = null
        var asked = 0
        var profile = Profile(7, "Sam")
        var down = false
        var duringPicture: () -> Unit = {}

        override suspend fun me(): User {
            asked++
            wait?.await()
            if (down) throw ApiException.Unreachable(IOException("off"))
            return User(id = 7, username = "sam", kind = "profile")
        }

        override suspend fun profiles() = listOf(profile)

        override suspend fun continueWatching() = listOf(
            Item(id = 1, kind = "movie", title = "Invented Film", hasPoster = true, hasBackdrop = wide,
                watch = WatchState(positionMs = 10, lastPlayedAt = 900)),
        )

        override suspend fun picture(itemId: Long, kind: String): ByteArray {
            duringPicture()
            return byteArrayOf(1)
        }
    }

    private class FakeScreen : WatchNextScreen {
        val held = ArrayList<Published>()
        val pictured = ArrayList<String>()
        private var nextId = 1L
        var unreadable = false

        override fun rows() = if (unreadable) null else held.toList()

        override fun insert(card: Card, picture: ByteArray?) {
            if (picture != null) pictured += card.key
            held += Published(nextId++, card.key, true, card.print, card.engagedAt, picture?.let { "p" },
                WatchNextRules.heldArt(null, card, picture != null))
        }

        override fun update(row: Published, card: Card, picture: ByteArray?) {
            if (picture != null) pictured += card.key
            held[held.indexOfFirst { it.rowId == row.rowId }] = row.copy(print = card.print, engagedAt = card.engagedAt,
                picture = picture?.let { "new" } ?: row.picture, art = WatchNextRules.heldArt(row, card, picture != null))
        }

        override fun delete(row: Published) {
            held.removeAll { it.rowId == row.rowId }
        }

        override fun deleteAll() = held.clear()

        override var dismissed: Map<String, Long> = emptyMap()
        override var publishedFor: String? = null
    }
}
