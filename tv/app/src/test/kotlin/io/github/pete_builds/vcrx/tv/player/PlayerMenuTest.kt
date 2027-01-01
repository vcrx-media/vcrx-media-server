package io.github.pete_builds.vcrx.tv.player

import android.content.Intent
import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.ui.PlayerView
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.settings.QualityCap
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The player's Settings menu under the remote's keys, and what it needs from Android and Media3. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PlayerMenuTest {
    private val bars = ControlsOverlay(TestScope(), 10_000, 30_000, { true }, { 0 }, { 600_000 }, {})
    private val settings = FilmSettings(TestScope(), PlayerChoices(), QualityCap.Original, { 0 }, {}, {}, {})

    @Test
    fun aListOpensOnWhatIsChosenAndTheMenuOnTheListLeft() {
        bars.openMenu(MenuPage.Main)
        PageInWindow({ null }) { Column { bars.menu?.let { MenuRows(settings, bars, it) } } }.use { page ->
            assertEquals("Quality Original (no limit)", page.focused())
            page.press(KeyEvent.KEYCODE_DPAD_DOWN)
            page.press(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(MenuPage.Speed, bars.menu)
            assertEquals("Normal", page.focused())
            // Back, which the dialog around the rows turns into this.
            bars.openMenu(MenuPage.Main)
            page.settle()
            assertEquals("Speed Normal", page.focused())
            page.press(KeyEvent.KEYCODE_DPAD_CENTER)
            page.press(KeyEvent.KEYCODE_DPAD_DOWN)
            page.press(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(1.25f, settings.choices.speed)
            assertNull("a choice closes the menu", bars.menu)
        }
    }

    @Test
    fun theChoicesGoThroughAnIntent() {
        val all = PlayerChoices(1.5f, PictureMode.Stretch, QualityCap.Hd4, SleepTimer.Hour1, 5_000, repeat = true, info = true)
        assertEquals(all, PlayerChoices.from(all.putIn(Intent())))
        assertEquals(PlayerChoices(), PlayerChoices.from(PlayerChoices().putIn(Intent())))
        assertEquals("a title opened from its page", PlayerChoices(), PlayerChoices.from(Intent()))
    }

    private fun sink(passes: String) = DecodingSink(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            check(method.name == "getFormatSupport") { method.name }
            val mime = (args[0] as Format).sampleMimeType
            if (mime == MimeTypes.AUDIO_RAW || mime == passes) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        } as AudioSink,
    )

    private fun sound(mime: String) = Format.Builder().setSampleMimeType(mime).build()

    /** At another speed a receiver gets decoded sound, or Media3 would play on at normal speed. */
    @Test
    fun atAnotherSpeedNothingIsPassedOnUndecoded() {
        val sink = sink(passes = MimeTypes.AUDIO_AC3)
        assertTrue(sink.supportsFormat(sound(MimeTypes.AUDIO_AC3)))
        assertTrue("what plays now has to be opened again", sink.decodeOnly(true))
        assertFalse(sink.supportsFormat(sound(MimeTypes.AUDIO_AC3)))
        assertTrue(sink.supportsFormat(sound(MimeTypes.AUDIO_RAW)))
        assertFalse("1.5x to 2x", sink.decodeOnly(true))
        assertTrue(sink.decodeOnly(false))
        assertTrue(sink.supportsFormat(sound(MimeTypes.AUDIO_AC3)))
    }

    @Test
    fun withNoReceiverTheSpeedChangesWithoutABreak() {
        val sink = sink(passes = "none")
        assertFalse(sink.supportsFormat(sound(MimeTypes.AUDIO_AC3)))
        assertTrue(sink.supportsFormat(sound(MimeTypes.AUDIO_RAW)))
        assertFalse(sink.decodeOnly(true))
    }

    @Test
    fun zoomedSubtitlesAreDrawnOnTheScreenAndNotInTheLargerFrame() {
        val view = PlayerView(RuntimeEnvironment.getApplication())
        val frame = view.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)
        assertEquals("control", frame, view.subtitleView?.parent)
        keepSubtitlesOnScreen(view, zoomed = true)
        assertEquals(view, view.subtitleView?.parent)
        keepSubtitlesOnScreen(view, zoomed = false)
        assertEquals(frame, view.subtitleView?.parent)
    }

    @Test
    fun theInfoNamesThePicture() {
        val hdr = ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()
        val film = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(3840).setHeight(1600)
        assertEquals("HEVC  3840 x 1600", PlaybackInfo.video(film.build()))
        assertEquals(
            "HEVC  3840 x 1600  23.98 fps  24.5 Mbps  HDR10",
            PlaybackInfo.video(film.setFrameRate(23.976f).setAverageBitrate(24_500_000).setColorInfo(hdr).build()),
        )
    }
}
