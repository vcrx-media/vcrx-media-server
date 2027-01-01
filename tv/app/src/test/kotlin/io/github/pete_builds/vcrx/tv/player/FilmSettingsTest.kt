package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.tv.settings.QualityCap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FilmSettingsTest {
    private val calls = mutableListOf<String>()

    private fun TestScope.settings(start: PlayerChoices = PlayerChoices(), saved: QualityCap? = QualityCap.Original) = FilmSettings(
        this, start, saved,
        now = { currentTime },
        setSpeed = { calls += "speed $it" },
        reopen = { calls += "reopen" },
        stop = { calls += "stop" },
    )

    private fun FilmSettings.pick(page: MenuPage, label: String) = rows(page).single { it.label == label }.choose()
    private fun FilmSettings.value(label: String) = rows(MenuPage.Main).single { it.label == label }.value
    private fun FilmSettings.selected(page: MenuPage) = rows(page).single { it.selected }.label

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun theMenuSaysWhatIsChosen() = runTest {
        val s = settings()
        assertEquals(
            listOf("Original (no limit)", "Normal", "Fit", "Off", "Off", "Off"),
            s.rows(MenuPage.Main).map { it.value },
        )
        s.pick(MenuPage.Speed, "1.5x")
        s.pick(MenuPage.Picture, "Zoom")
        s.pick(MenuPage.Main, "Repeat")
        s.pick(MenuPage.Main, "Playback info")
        assertEquals(listOf("1.5x", "Zoom", "On", "On"), listOf("Speed", "Picture", "Repeat", "Playback info").map { s.value(it) })
        assertEquals("1.5x" to "Zoom", s.selected(MenuPage.Speed) to s.selected(MenuPage.Picture))
        assertEquals(listOf("speed 1.5"), calls)
    }

    @Test
    fun theSpeedAlreadyPlayingIsNotSetAgain() = runTest {
        settings().pick(MenuPage.Speed, "Normal")
        assertEquals(emptyList<String>(), calls)
    }

    /** The choices of the episode before reach the player, which starts at normal speed. */
    @Test
    fun anEpisodeThatFollowsStartsAtTheChosenSpeed() = runTest {
        settings(PlayerChoices(speed = 1.25f))
        assertEquals(listOf("speed 1.25"), calls)
    }

    @Test
    fun theSleepTimerStopsTheFilmOnce() = runTest {
        val s = settings()
        s.pick(MenuPage.Sleep, "In 15 minutes")
        pass(15 * 60_000L - 1)
        assertEquals(emptyList<String>(), calls)
        pass(1)
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun aNewTimerOrOffEndsTheOneBefore() = runTest {
        val s = settings()
        s.pick(MenuPage.Sleep, "In 15 minutes")
        s.pick(MenuPage.Sleep, "In 30 minutes")
        pass(20 * 60_000L)
        assertEquals(emptyList<String>(), calls)
        s.pick(MenuPage.Sleep, "Off")
        pass(60 * 60_000L)
        assertEquals(emptyList<String>(), calls)
    }

    /** Three short episodes must not make a 30 minute timer start three times. */
    @Test
    fun theTimerRunsOnThroughTheNextEpisode() = runTest {
        val first = settings()
        first.pick(MenuPage.Sleep, "In 30 minutes")
        pass(20 * 60_000L)
        first.close()
        settings(first.choices.forNext()).startTimer()
        pass(10 * 60_000L - 1)
        assertEquals(emptyList<String>(), calls)
        pass(1)
        assertEquals(listOf("stop"), calls)
    }

    /** The player is not whole yet when it is given these choices. */
    @Test
    fun aTimerThatRanOutBetweenEpisodesWaitsToBeStarted() = runTest {
        pass(5_000)
        val s = settings(PlayerChoices(sleep = SleepTimer.Minutes15, sleepAtMs = 1_000))
        pass(1_000)
        assertEquals(emptyList<String>(), calls)
        s.startTimer()
        runCurrent()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun aClosedPlayerIsNotStoppedByItsTimer() = runTest {
        val s = settings()
        s.pick(MenuPage.Sleep, "In 15 minutes")
        s.close()
        pass(60 * 60_000L)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun afterThisTitleAndRepeatLetNothingFollowAndEndWithIt() = runTest {
        val s = settings()
        assertFalse(s.choices.endsHere)
        s.pick(MenuPage.Sleep, "After this title")
        assertTrue(s.choices.endsHere)
        assertEquals(SleepTimer.Off, s.choices.forNext().sleep)
        s.pick(MenuPage.Sleep, "Off")
        s.pick(MenuPage.Main, "Repeat")
        assertTrue(s.choices.endsHere)
        assertFalse(s.choices.forNext().repeat)
    }

    @Test
    fun aQualityPlaysTheTitleAgainWithEverythingElseKept() = runTest {
        val s = settings(PlayerChoices(picture = PictureMode.Zoom), saved = QualityCap.Fhd8)
        assertEquals("1080p, up to 8.0 Mbps", s.selected(MenuPage.Quality))
        s.pick(MenuPage.Quality, "1080p, up to 8.0 Mbps")
        assertEquals("the one playing now", emptyList<String>(), calls)
        s.pick(MenuPage.Quality, "720p, up to 4.0 Mbps")
        assertEquals(PlayerChoices(picture = PictureMode.Zoom, quality = QualityCap.Hd4), s.choices)
        assertEquals(listOf("reopen"), calls)
    }

    @Test
    fun aRefusedQualityCanGoBackToOriginal() = runTest {
        assertNull(settings().originalQuality)
        assertNull(settings(PlayerChoices(quality = QualityCap.Original)).originalQuality)
        val s = settings(PlayerChoices(quality = QualityCap.Hd4))
        assertNotNull(s.originalQuality?.invoke())
        assertEquals(QualityCap.Original, s.choices.quality)
        assertEquals(listOf("reopen"), calls)
    }

    /** A trailer and a file from the home network are played as they are. */
    @Test
    fun noQualityWhereItCannotBeChosen() = runTest {
        assertFalse(settings(saved = null).rows(MenuPage.Main).any { it.label == "Quality" })
    }

    @Test
    fun theEndMovesWithTheSpeedAndIsUnknownWithNoLength() {
        assertEquals(1_000_000L + 60_000, PlayerChoices.endsAt(1_000_000, 30_000, 90_000, 1f))
        assertEquals(1_000_000L + 30_000, PlayerChoices.endsAt(1_000_000, 30_000, 90_000, 2f))
        assertEquals(1_000_000L, PlayerChoices.endsAt(1_000_000, 95_000, 90_000, 1f))
        assertNull(PlayerChoices.endsAt(1_000_000, 0, 0, 1f))
    }
}
