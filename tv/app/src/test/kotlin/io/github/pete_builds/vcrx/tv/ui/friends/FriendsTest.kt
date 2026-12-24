package io.github.pete_builds.vcrx.tv.ui.friends

import io.github.pete_builds.vcrx.net.Peer
import io.github.pete_builds.vcrx.net.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FriendsTest {
    @Test
    fun aTitleNamesItsServer() {
        assertEquals("on Robin's server, 4K", Friends.source("Robin's server", "4K"))
        assertEquals("on Robin's server", Friends.source("Robin's server", null))
        assertEquals("on Robin's server", Friends.source("Robin's server", ""))
    }

    @Test
    fun onlyServersThatAreNotAnsweringAreNamed() {
        val peers = listOf(
            Peer(1, "Robin's server", "online"),
            Peer(2, "Alex's server", "offline"),
            Peer(3, "Sam's server", "checking"),
        )
        assertEquals(listOf("Alex's server is offline", "Sam's server is not answering yet"), Friends.problems(peers))
        assertEquals(emptyList<String>(), Friends.problems(peers.take(1)))
    }

    @Test
    fun aFriendsIdsNeverCollide() {
        val ids = listOf(Friends.focusId(1, 1), Friends.focusId(2, 1), Friends.focusId(1, 2))
        assertEquals(3, ids.toSet().size)
        // Never a local title's id, which is positive, nor -1, which means no title.
        assertTrue(ids.all { it < -1 })
    }

    @Test
    fun playStartsTheHighestResolution() {
        val versions = listOf(Version(1, resolution = "1080p"), Version(2, resolution = "4K"), Version(3))
        assertEquals(2L, Friends.best(versions)?.id)
        assertEquals(3L, Friends.best(versions.takeLast(1))?.id)
        assertNull(Friends.best(emptyList()))
    }

    @Test
    fun theRowFollowsContinueWatching() {
        assertEquals(2, Friends.rowPosition(listOf("next_up", "continue_watching", "recent")))
        assertEquals(1, Friends.rowPosition(listOf("recent", "genres")))
        assertEquals(0, Friends.rowPosition(emptyList()))
    }
}
