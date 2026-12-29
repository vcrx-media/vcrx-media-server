package io.github.pete_builds.vcrx.mobile.player

import androidx.media3.common.Player
import io.github.pete_builds.vcrx.player.BurnSwitch
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FilmStreamsTest {
    private val asked = mutableListOf<String>()

    /** A player that only writes down what it is asked. */
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        asked += method.name
        null
    } as Player

    private val scope = TestScope()

    /** What the server is asked to draw in; "" is a session with nothing drawn in. */
    private val sessions = mutableListOf<String>()
    private val burn = BurnSwitch<String>(
        scope,
        alive = {},
        request = { id -> id?.toString().orEmpty().also { sessions += it } },
        burnedIn = { it.toLongOrNull() },
        playable = { true },
        discard = {},
        adopt = {},
        refused = { _, _ -> },
    )

    @Test
    fun aNewStreamLeavesPlayAndPauseAlone() {
        player.show("http://192.168.1.10/stream", 0)
        assertEquals(listOf("setMediaItem", "prepare"), asked)
    }

    @Test
    fun theOldStreamStopsBehindAnError() {
        assertFalse(player.streamGone(null, stopped = false))
        assertEquals(listOf("stop"), asked)
    }

    @Test
    fun aDrawnInSubtitleThatNeverPlayedGivesWay() {
        burn.pick(4)
        scope.runCurrent()
        assertTrue(player.streamGone(burn, stopped = false))
        scope.runCurrent()
        assertEquals(listOf("4", ""), sessions)
        assertEquals(listOf("stop"), asked)
    }

    @Test
    fun nothingComesBackAfterTheServerEndedIt() {
        burn.pick(4)
        scope.runCurrent()
        assertFalse(player.streamGone(burn, stopped = true))
        burn.pick(5)
        scope.runCurrent()
        assertEquals(listOf("4"), sessions)
    }
}
