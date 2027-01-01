package io.github.pete_builds.vcrx.tv.player

import android.os.Looper
import android.os.SystemClock
import io.github.pete_builds.vcrx.dlna.Answer
import io.github.pete_builds.vcrx.dlna.FakeHttp
import io.github.pete_builds.vcrx.tv.TvApplication
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the player's Settings menu does to the film on screen, with the real player and a server. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35])
class SettingsInThePlayerTest {
    private val app = RuntimeEnvironment.getApplication() as TvApplication
    private var refuses = false
    private val server = FakeHttp { request ->
        when {
            !request.path.endsWith("/playback/sessions") -> Answer(404, "{}")
            refuses -> Answer(422, """{"error":{"code":"transcode_unavailable","message":"This server cannot convert."}}""")
            else -> Answer(
                201,
                """{"session_id":"s1","decision":"direct_play","item_id":7,"version":{"id":3,"duration_ms":600000},
                "stream":{"protocol":"progressive","url":"/film"}}""",
            )
        }
    }

    @Before
    fun connect() {
        app.graph.settings.serverUrl = server.url("")
    }

    @After
    fun close() {
        // Compose's dispatcher outlives a test. Work left waiting in it here would never
        // run, and no screen in a later test would be drawn again.
        shadowOf(Looper.getMainLooper()).idle()
        server.close()
    }

    private fun settle(until: () -> Boolean) {
        repeat(200) {
            if (until()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(10)
        }
    }

    private fun asked() = server.seen.count { it.path.endsWith("/playback/sessions") }

    private fun open(choices: PlayerChoices = PlayerChoices()) =
        Robolectric.buildActivity(PlayerActivity::class.java, choices.putIn(PlayerActivity.intent(app, 7, null, StartRequest.Beginning, "The Long Road"))).create()

    /** The same playback goes on, so a pause, and what a phone said of it, still hold. */
    @Test
    fun aNewQualityKeepsThePauseAndThePlayback() {
        val activity = open()
        val film = app.graph.playback.value as PlaybackController
        settle { film.phase == Phase.Playing }
        film.pause()
        film.controls.openMenu(MenuPage.Quality)
        film.settings.rows(MenuPage.Quality).last().choose()
        assertEquals(Phase.Starting, film.phase)
        assertNull("the menu is for the film on screen", film.controls.menu)
        settle { film.phase == Phase.Playing }
        assertEquals(Phase.Playing, film.phase)
        assertEquals(2, asked())
        assertTrue(film.paused)
        assertTrue(app.graph.playback.value === film)
        activity.destroy()
    }

    @Test
    fun aRefusedQualityGoesBackToOriginal() {
        val activity = open()
        val film = app.graph.playback.value as PlaybackController
        settle { film.phase == Phase.Playing }
        refuses = true
        film.settings.rows(MenuPage.Quality).last().choose()
        settle { film.phase != Phase.Starting }
        assertTrue("its screen offers the original: ${film.phase}", film.phase is Phase.Refused)
        refuses = false
        film.settings.originalQuality?.invoke()
        settle { film.phase == Phase.Playing }
        assertEquals(Phase.Playing, film.phase)
        activity.destroy()
    }

    /** It closes as the timer says, rather than crash while the player is being made. */
    @Test
    fun anEpisodeThatOpensAfterTheSleepTimerRanOutCloses() {
        val activity = open(PlayerChoices(sleep = SleepTimer.Minutes15, sleepAtMs = SystemClock.elapsedRealtime() - 1))
        assertTrue(activity.get().isFinishing)
        assertNull(app.graph.playback.value)
        assertEquals(0, asked())
        activity.destroy()
    }
}
