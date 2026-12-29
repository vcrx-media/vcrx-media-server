package io.github.pete_builds.vcrx.tv.ui.details

import android.view.KeyEvent
import android.os.Looper
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ItemsResponse
import io.github.pete_builds.vcrx.net.WatchState
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.hasFocus
import io.github.pete_builds.vcrx.tv.ui.text
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A season's page, back from the player, which is an activity over it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class SeasonPageTest {
    private val season = Item(id = 90, kind = "season", title = "Season 1", parentId = 80, showId = 80, showTitle = "Harbor Street")

    @Volatile private var episodes = List(12) {
        Item(id = it + 1L, kind = "episode", title = "Episode ${it + 1}", parentId = 90, showId = 80, seasonNumber = 1, episodeNumber = it + 1, runtimeMs = 1_800_000)
    }
    private val page = PageInWindow({ path ->
        when (path) {
            "/api/v1/items/90" -> ApiJson.encodeToString(season)
            "/api/v1/items/80/children" -> ApiJson.encodeToString(ItemsResponse(listOf(season)))
            EPISODES -> ApiJson.encodeToString(ItemsResponse(episodes))
            else -> episodes.firstOrNull { path == "/api/v1/items/${it.id}" }?.let { ApiJson.encodeToString(it) }
        }
    }) { DetailsScreen(90) }

    @After
    fun close() {
        CompositionCounter.stop()
        page.close()
    }

    /** What each still on screen says and how far from the left it stands, the focused one first. */
    private fun stills(): List<Pair<String, Float>> = page.nodes()
        .filter { Regex("Episode \\d+ E.*").matches(it.text()) }
        .sortedByDescending { it.hasFocus() }
        .map { it.text() to it.boundsInRoot.left }

    /** Leaves for the player, watches, comes back; how many stills were drawn again. */
    private fun play(change: (Item) -> Item): Int {
        page.activity.pause()
        episodes = episodes.map(change)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        val asked = page.asked(EPISODES)
        val drawn = HashMap<String, Int>()
        CompositionCounter.count(drawn)
        page.activity.resume()
        page.settle()
        CompositionCounter.stop()
        assertEquals("the page asks for the episodes again", asked + 1, page.asked(EPISODES))
        return drawn["FrameCard"] ?: 0
    }

    @Test
    fun afterPlaybackOnlyTheStillThatChangedIsDrawnAgain() {
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT, 5)
        page.settle()
        val before = stills()
        assertEquals("Episode 6 E6", before.first().first)
        assertEquals("stills on screen", 5, before.size)

        assertEquals("a new place", 1, play { if (it.id == 6L) it.copy(watch = WatchState(positionMs = 600_000, durationMs = 1_800_000)) else it })
        assertEquals("focus and place in the strip", before, stills())
        assertEquals("watched", 1, play { if (it.id == 6L) it.copy(watch = WatchState(played = true)) else it })
        assertEquals("watched is shown", "Episode 6 E6 ✓", stills().first().first)
        assertEquals("focus and place in the strip", before.map { it.second }, stills().map { it.second })
        assertEquals("nothing changed", 0, play { it })
    }

    private companion object {
        const val EPISODES = "/api/v1/items/90/children"
    }
}
