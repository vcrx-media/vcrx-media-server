package io.github.pete_builds.vcrx.tv.ui.friends

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Peer
import io.github.pete_builds.vcrx.net.PeerTitle
import io.github.pete_builds.vcrx.net.PeersHome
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
    fun aServerThatRepeatsItselfGivesNoRowAKeyTwice() {
        val t = PeerTitle(7, "movie", "The Paper Kite", peerId = 1, peerName = "Robin's server")
        val home = Friends.tidy(
            PeersHome(listOf(Peer(1, "Robin's server"), Peer(1, "Robin's server")), listOf(t, t, t.copy(peerId = 2), t.copy(id = 8))),
        )
        assertEquals(1, home.peers.size)
        assertEquals(listOf("1:7", "2:7", "1:8"), home.items.map(Friends::key))
        val child = Item(id = 3, kind = "season", title = "Season 1")
        assertEquals(listOf(3L, 4L), Friends.tidy(listOf(child, child, child.copy(id = 4))).map { it.id })
        // Ids no database would give still make keys of their own.
        val huge = listOf(t.copy(id = 1L shl 40), t.copy(id = Long.MAX_VALUE), t.copy(id = -1))
        assertEquals(3, huge.map(Friends::key).toSet().size)
    }

    @Test
    fun playNamesAVersionOnlyWhenThePersonPickedOne() {
        val versions = listOf(Version(1, resolution = "1080p"), Version(2, resolution = "4K"))
        assertNull(Friends.asked(versions, null))
        assertEquals(1L, Friends.asked(versions, 1))
        // A version that has gone since it was picked.
        assertNull(Friends.asked(versions, 9))
    }

    @Test
    fun theHeroDropsATitleTheFriendNoLongerShares() {
        val t = PeerTitle(7, "movie", "The Paper Kite", peerId = 1, peerName = "Robin's server")
        val renamed = t.copy(title = "The Paper Kite (restored)")
        assertEquals(renamed, Friends.stillThere(t, PeersHome(items = listOf(renamed))))
        assertNull(Friends.stillThere(t, PeersHome(items = listOf(t.copy(peerId = 2)))))
        assertNull(Friends.stillThere(t, null))
        assertNull(Friends.stillThere(null, PeersHome(items = listOf(t))))
    }

    @Test
    fun twoVersionsOfOneResolutionReadDifferently() {
        val h264 = Version(1, resolution = "1080p", videoCodec = "h264")
        assertEquals("1080p H264", Friends.versionName(h264, 0))
        assertEquals("1080p HEVC", Friends.versionName(h264.copy(videoCodec = "hevc"), 1))
        assertEquals("Version 2", Friends.versionName(Version(2), 1))
    }

    @Test
    fun aFriendStillBeingAskedIsAskedOnceMore() {
        assertTrue(Friends.askAgain(PeersHome(listOf(Peer(1, "Robin's server", "checking")))))
        assertTrue(!Friends.askAgain(PeersHome(listOf(Peer(1, "Robin's server", "offline"), Peer(2, "Alex's server")))))
    }

    @Test
    fun theRowFollowsContinueWatching() {
        assertEquals(2, Friends.rowPosition(listOf("next_up", "continue_watching", "recent")))
        assertEquals(1, Friends.rowPosition(listOf("recent", "genres")))
        assertEquals(0, Friends.rowPosition(emptyList()))
    }

    @Test
    fun theOneLineSaysHowManyServersHaveAProblem() {
        fun away(n: Int) = List(n) { Peer(it + 1L, "Harbor $it", "offline") }
        assertEquals(null, Friends.problemLine(listOf(Peer(1, "Harbor", "online"))))
        assertEquals("Harbor 0 is offline", Friends.problemLine(away(1)))
        assertEquals("3 friends' servers have a problem: Harbor 0 is offline, and 2 more", Friends.problemLine(away(3)))
    }
}
