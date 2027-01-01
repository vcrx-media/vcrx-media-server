package io.github.pete_builds.vcrx.tv.ui.details

import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.activity.ComponentActivity
import androidx.navigation.NavController
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ItemsResponse
import io.github.pete_builds.vcrx.net.WatchState
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.player.PlayerChoices
import io.github.pete_builds.vcrx.tv.settings.ResumeMode
import io.github.pete_builds.vcrx.tv.ui.AppActions
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.text
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pete, 2027-01-01: a show, a season and an episode have the options Plex's have on
 * Google TV. The pages are opened as the app does, and pressed with the remote's keys.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ShowPageTest {
    private val plot = "Two neighbors keep a harbor cafe open through the winter, and nobody thanks them. ".repeat(6)
    private val seasons = listOf(1, 2).map {
        Item(id = 90L + it, kind = "season", title = "Season $it", parentId = 80, showId = 80, showTitle = "Harbor Street", seasonNumber = it, childCount = 4)
    }
    private val episodes = seasons.associate { season ->
        season.id to List(4) {
            Item(
                id = season.seasonNumber!! * 100L + it + 1, kind = "episode", title = "Part ${it + 1}", parentId = season.id, showId = 80, showTitle = "Harbor Street",
                seasonNumber = season.seasonNumber, episodeNumber = it + 1, runtimeMs = 1_800_000, premiereDate = "2014-08-03", contentRating = "TV-14",
                overview = plot, directors = listOf("A Director"), ratings = mapOf("imdb" to 8.1),
                watch = WatchState(played = season.id == 91L && it == 0),
            )
        }
    }
    private val show = Item(
        id = 80, kind = "show", title = "Harbor Street", year = 2014, childCount = 2, overview = plot, genres = listOf("Drama"), contentRating = "TV-14",
        nextEpisode = episodes.getValue(91)[1],
    )

    /** Season 1's next as the server says it, and what it does not answer, or not yet. */
    @Volatile private var seasonNext: Item? = null
    @Volatile private var unknown = emptySet<String>()
    private val seasonTwo = CountDownLatch(1)

    private fun open(id: Long, test: PageInWindow.() -> Unit) = PageInWindow({ path ->
        val item = path.removePrefix("/api/v1/items/")
        if (path == "/api/v1/items/92/children") seasonTwo.await(30, TimeUnit.SECONDS)
        when {
            item in unknown -> null
            path == "/api/v1/items/80/children" -> ApiJson.encodeToString(ItemsResponse(seasons))
            item.endsWith("/children") -> episodes[item.removeSuffix("/children").toLong()]?.let { ApiJson.encodeToString(ItemsResponse(it)) }
            path == "/api/v1/lists" -> """{"lists": []}"""
            path.startsWith("/api/v1/watchlist/") || path.endsWith("/rating") || path.endsWith("/watched") -> "{}"
            item == "91" -> ApiJson.encodeToString(seasons[0].copy(nextEpisode = seasonNext))
            else -> (episodes.values.flatten() + seasons + show).firstOrNull { it.id.toString() == item }?.let { ApiJson.encodeToString(it) }
        }
    }) { DetailsScreen(id) }.use(test)

    private fun PageInWindow.toTheRight(presses: Int) = listOf(focused()) + (1..presses).map { press(KEYCODE_DPAD_RIGHT); focused() }

    private fun PageInWindow.says(text: String) = nodes().any { text in it.text() }

    private fun PageInWindow.go(key: Int, times: Int = 1) {
        press(key, times)
        settle()
    }

    private fun PageInWindow.choose(row: String) {
        repeat(15) { if (focused()?.startsWith(row) != true) press(KEYCODE_DPAD_DOWN) }
        assertTrue("$row was not reached; on ${focused()}", focused().orEmpty().startsWith(row))
        go(KEYCODE_DPAD_CENTER)
    }

    private fun PageInWindow.openMore() {
        repeat(6) { if (focused() != "More") press(KEYCODE_DPAD_RIGHT) }
        go(KEYCODE_DPAD_CENTER)
    }

    private fun PageInWindow.bottomOf(name: String) = nodes().first { it.text() == name }.let { it.positionInWindow.y + it.size.height }

    @Test
    fun aShowHasPlexsButtonsAndMenu() = open(80) {
        assertEquals(listOf("Watch S1 E2", "Add to Watchlist", "Rate", "Mark as Watched", "More"), toTheRight(4))
        assertTrue(says("2 Seasons"))
        openMore()
        for (row in listOf("Add to List", "Play All", "Shuffle Show", "Quality", "Mark as Watched")) assertTrue(row, says(row))
        assertEquals("it is the show, and has no file", false, says("Go to Show") || says("File Info"))
        go(KEYCODE_BACK)
        assertEquals("More", focused())
    }

    @Test
    fun aSeasonsPosterOpensItsEpisodesAndBackReturns() = open(80) {
        go(KEYCODE_DPAD_DOWN)
        assertTrue("a season's poster: ${focused()}", focused().orEmpty().startsWith("Season "))
        go(KEYCODE_DPAD_CENTER)
        assertTrue("an episode: ${focused()}", focused().orEmpty().startsWith("Part "))
        go(KEYCODE_BACK)
        assertEquals("Watch S1 E2", focused())
    }

    /** As the remote goes along them: a tab pressed keeps focus, and its page is under it. */
    @Test
    fun theTabsMoveBetweenTheShowAndItsSeasons() = open(80) {
        seasonTwo.countDown()
        go(KEYCODE_DPAD_UP)
        assertEquals("Show", focused())
        go(KEYCODE_DPAD_RIGHT, 2)
        go(KEYCODE_DPAD_CENTER)
        assertEquals("Season 2", focused())
        assertEquals(1, asked("/api/v1/items/92/children"))
        go(KEYCODE_DPAD_LEFT, 2)
        go(KEYCODE_DPAD_CENTER)
        assertEquals("Show", focused())
        assertTrue(says("2 Seasons"))
    }

    /** Everything to press is on the first screen, as on Plex, under the longest plot the page shows. */
    @Test
    fun anEpisodesButtonsAreUnderTheStripOnTheFirstScreen() = open(91) {
        assertEquals("the first not watched", "Part 2 E2", focused())
        assertTrue(says("S1 · E2"))
        go(KEYCODE_DPAD_DOWN)
        assertEquals(listOf("Play", "Add Show to Watchlist", "Rate", "Mark as Watched", "More"), toTheRight(4))
        assertTrue("the buttons end at ${bottomOf("More")} of 1080", bottomOf("More") <= 1080 - 48)
        assertTrue("the tabs are still on screen", says("Season 2"))
        openMore()
        for (row in listOf("Add Show to List", "Go to Show", "Go to Season 1", "Mark as Watched")) assertTrue(row, says(row))
        choose("Go to Season 1")
        assertEquals("Harbor Street Season 1", focused())
    }

    @Test
    fun theSeasonIsTheStripsFirstCardWithButtonsOfItsOwn() = open(91) {
        go(KEYCODE_DPAD_LEFT, 2)
        assertEquals("Harbor Street Season 1", focused())
        go(KEYCODE_DPAD_DOWN)
        assertEquals("Watch S1 E2", focused())
        openMore()
        for (row in listOf("Go to Show", "Play All", "Shuffle Season")) assertTrue(row, says(row))
        choose("Go to Show")
        assertEquals("Watch S1 E2", focused())
        assertTrue(says("2 Seasons"))
    }

    @Test
    fun anEpisodeIsRatedAndItsShowWatchlisted() = open(91) {
        go(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_RIGHT)
        go(KEYCODE_DPAD_CENTER)
        assertEquals(1, asked("/api/v1/watchlist/80"))
        assertEquals("Remove Show from Watchlist", focused())
        press(KEYCODE_DPAD_RIGHT)
        go(KEYCODE_DPAD_CENTER)
        go(KEYCODE_DPAD_CENTER)
        assertEquals(1, asked("/api/v1/items/102/rating"))
        assertEquals("Your rating: 1 star", focused())
    }

    /** It is many episodes, and the place in each: one press on the page must not do it. */
    @Test
    fun aWholeShowIsMarkedOnlyAfterAsking() = open(80) {
        press(KEYCODE_DPAD_RIGHT, 3)
        go(KEYCODE_DPAD_CENTER)
        assertEquals(0, asked("/api/v1/items/80/watched"))
        assertTrue(focused().orEmpty().startsWith("Mark Every Episode Watched"))
        go(KEYCODE_DPAD_CENTER)
        assertEquals(1, asked("/api/v1/items/80/watched"))
    }

    @Test
    fun playAllStartsTheFirstAndHandsOnTheRest() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).get()
        AppActions(NavController(activity), activity).playInOrder(episodes.getValue(91), quality = null)
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(listOf(102L, 103L, 104L), PlayerChoices.from(started).queue)
        AppActions(NavController(activity), activity).alone().playInOrder(episodes.getValue(91), quality = null)
        assertNull("picked by stricter rules: nothing follows", PlayerChoices.from(shadowOf(activity).nextStartedActivity).queue)
    }

    @Test
    fun aSeasonsWatchIsTheServersChoice() {
        seasonNext = episodes.getValue(91)[3].copy(watch = WatchState(positionMs = 600_000, durationMs = 1_800_000))
        open(91) {
            go(KEYCODE_DPAD_LEFT, 4)
            go(KEYCODE_DPAD_DOWN)
            assertEquals("Resume S1 E4", focused())
        }
        assertEquals("start over is what Settings say", false, resumes(seasonNext, ResumeMode.StartOver))
        assertEquals("Watch S1 E4", watchLabel(seasonNext, resume = false))
    }

    /** What is next may have changed while another season was on. */
    @Test
    fun aSeasonComeBackToAsksWhatIsNext() = open(91) {
        seasonTwo.countDown()
        go(KEYCODE_DPAD_UP)
        press(KEYCODE_DPAD_RIGHT)
        go(KEYCODE_DPAD_CENTER)
        val asked = asked("/api/v1/items/91")
        press(KEYCODE_DPAD_LEFT)
        go(KEYCODE_DPAD_CENTER)
        assertEquals("Season 1", focused())
        assertEquals(asked + 1, asked("/api/v1/items/91"))
    }

    @Test
    fun whatIsSavedShowsAlsoWithoutTheFullDetails() {
        unknown = setOf("102", "80")
        open(91) {
            go(KEYCODE_DPAD_DOWN)
            press(KEYCODE_DPAD_RIGHT)
            go(KEYCODE_DPAD_CENTER)
            assertEquals("Remove Show from Watchlist", focused())
            press(KEYCODE_DPAD_RIGHT)
            go(KEYCODE_DPAD_CENTER)
            go(KEYCODE_DPAD_CENTER)
            assertEquals("Your rating: 1 star", focused())
        }
    }

    /** Else a panel opened on the season would be the first episode's once they are in. */
    @Test
    fun thereAreNoButtonsWhileASeasonLoads() = open(91) {
        go(KEYCODE_DPAD_UP)
        press(KEYCODE_DPAD_RIGHT)
        // No longer than that: the app gives up on an answer that is late.
        press(KEYCODE_DPAD_CENTER)
        assertEquals("Season 2", focused())
        assertEquals(false, says("More"))
        seasonTwo.countDown()
        settle()
        assertTrue(says("More"))
    }

    @Test
    fun theThemeIsTheShowsOwnPagesToo() {
        val drawn = HashMap<String, Int>()
        CompositionCounter.count(drawn)
        try {
            open(80) { assertTrue("$drawn", (drawn["ThemeMusic"] ?: 0) > 0) }
        } finally {
            CompositionCounter.stop()
        }
    }
}
