package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import io.github.pete_builds.vcrx.net.WatchState
import java.io.IOException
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

    private class FakeSource : WatchNextSource {
        var profile = Profile(7, "Sam")
        var down = false
        var duringPicture: () -> Unit = {}

        override suspend fun me(): User {
            if (down) throw ApiException.Unreachable(IOException("off"))
            return User(id = 7, username = "sam", kind = "profile")
        }

        override suspend fun profiles() = listOf(profile)

        override suspend fun continueWatching() = listOf(
            Item(id = 1, kind = "movie", title = "Invented Film", hasBackdrop = true, watch = WatchState(positionMs = 10, lastPlayedAt = 900)),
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

        override fun rows() = held.toList()

        override fun insert(card: Card, picture: ByteArray?) {
            if (picture != null) pictured += card.key
            held += Published(nextId++, card.key, true, card.print, card.engagedAt, picture?.let { "p" })
        }

        override fun update(row: Published, card: Card, picture: ByteArray?) {
            held[held.indexOfFirst { it.rowId == row.rowId }] = row.copy(print = card.print, engagedAt = card.engagedAt)
        }

        override fun delete(row: Published) {
            held.removeAll { it.rowId == row.rowId }
        }

        override fun deleteAll() = held.clear()

        override var dismissed: Map<String, Long> = emptyMap()
        override var publishedFor: String? = null
    }
}
