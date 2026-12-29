package io.github.pete_builds.vcrx.tv.player

import android.os.Looper
import io.github.pete_builds.vcrx.dlna.Answer
import io.github.pete_builds.vcrx.dlna.FakeHttp
import io.github.pete_builds.vcrx.tv.TvApplication
import java.time.Duration
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A phone may pause a film the TV is still opening: it then opens paused. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35])
class PauseWhileOpeningTest {
    private fun open(decision: String, protocol: String, whileOpening: (PlaybackRemote) -> Unit): PlaybackController {
        val pressed = CountDownLatch(1)
        val session = """{"session_id":"s1","decision":"$decision","item_id":7,"version":{"id":3,"duration_ms":600000},
            "stream":{"protocol":"$protocol","url":"/film","seek_url":"/seek"}}"""
        val server = FakeHttp { request ->
            when {
                request.path.endsWith("/playback/sessions") -> {
                    pressed.await()
                    Answer(201, session)
                }
                request.path.startsWith("/seek") -> Answer(200, """{"start_ms":0,"url":"/film"}""")
                else -> Answer(404, "{}")
            }
        }
        val app = RuntimeEnvironment.getApplication() as TvApplication
        app.graph.settings.serverUrl = server.url("")
        val activity = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, 7, null, StartRequest.Beginning, "The Long Road")).create()
        try {
            val film = app.graph.playback.value as PlaybackController
            whileOpening(film)
            pressed.countDown()
            repeat(200) {
                if (film.phase != Phase.Starting) return film
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                Thread.sleep(10)
            }
            return film
        } finally {
            val film = app.graph.playback.value as PlaybackController
            wants = film.player.playWhenReady
            // As when a paused film changes to picture subtitles.
            film.player.stop()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("an empty player is not ready", film.ready)
            activity.destroy()
            server.close()
        }
    }

    private var wants = false

    @Test
    fun itOpensPausedAndOtherwisePlays() {
        for ((decision, protocol) in listOf("direct_play" to "progressive", "transcode" to "fmp4")) {
            val film = open(decision, protocol) {
                it.pause()
                assertTrue(it.paused)
            }
            assertEquals(Phase.Playing, film.phase)
            assertFalse("$decision: the pause was lost", wants)
            open(decision, protocol) { }
            assertTrue("control: $decision", wants)
        }
    }
}
