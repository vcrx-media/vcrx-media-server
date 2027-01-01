package io.github.pete_builds.vcrx.tv.ui.details

import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pete, 2027-01-01: a movie's page has the options Plex's has on Google TV, and its
 * look. The page is opened as the app does, and pressed with the remote's keys.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class MoviePageTest {
    private val lists = """{"lists": [{"id": 3, "name": "Rainy days", "item_count": 2, "has_item": false}]}"""

    private fun film(watch: String = "") = """
        {"id": 5, "kind": "movie", "title": "Twelve Jurors", "year": 1957, "runtime_ms": 5820000, "content_rating": "NR",
         "genres": ["Drama", "Crime"], "directors": ["A Director"], "ratings": {"imdb": 9.0, "tmdb": 8.5},
         "overview": "${"Twelve people in a hot room decide what happens to one who is not there. ".repeat(6)}", $watch
         "cast": [{"name": "Lead Actor", "role": "Juror 8"}, {"name": "Bit Part", "role": "Juror 2"}],
         "versions": [{"id": 1, "file_name": "x.mkv", "container": "mkv", "video_codec": "h264", "resolution": "1080p",
           "audio_tracks": [{"id": 2, "index": 1, "kind": "audio", "codec": "ac3", "language": "eng", "channels": 6, "is_default": true},
             {"id": 3, "index": 2, "kind": "audio", "codec": "aac", "language": "fre", "channels": 2}],
           "subtitle_tracks": [{"id": 6, "index": 3, "kind": "subtitle", "codec": "subrip", "language": "eng"},
             {"id": 7, "index": 4, "kind": "subtitle", "codec": "hdmv_pgs_subtitle", "language": "fre"}]}]}
    """.trimIndent()

    private val started = """"watch": {"position_ms": 1000000, "duration_ms": 5820000, "played": false},"""

    private fun open(json: String = film(), test: PageInWindow.() -> Unit) = PageInWindow({ path ->
        when {
            path == "/api/v1/items/5" -> json
            path == "/api/v1/lists" -> lists
            path.startsWith("/api/v1/watchlist/") || path.startsWith("/api/v1/lists/") || path.endsWith("/rating") -> "{}"
            else -> null
        }
    }) { DetailsScreen(5) }.use(test)

    /** What the remote passes on its way right, from where it is. */
    private fun PageInWindow.toTheRight(presses: Int) = listOf(focused()) + (1..presses).map { press(KEYCODE_DPAD_RIGHT); focused() }

    private fun PageInWindow.says(text: String) = nodes().any { text in it.text() }

    private fun PageInWindow.openMore() {
        press(KEYCODE_DPAD_RIGHT, times = 4)
        press(KEYCODE_DPAD_CENTER)
    }

    /** Goes down to [row] and presses it. */
    private fun PageInWindow.choose(row: String) {
        repeat(15) { if (focused()?.startsWith(row) != true) press(KEYCODE_DPAD_DOWN) }
        assertTrue("$row was not reached; on ${focused()}", focused().orEmpty().startsWith(row))
        press(KEYCODE_DPAD_CENTER)
        settle()
    }

    @Test
    fun aFilmNotStartedHasPlexsButtonsInOneLine() = open {
        assertEquals(listOf("Play", "Add to Watchlist", "Rate", "Mark as Watched", "More"), toTheRight(4))
        val tops = listOf("Play", "Rate", "More").map { name -> nodes().first { it.text() == name }.positionInWindow.y }
        assertEquals("one line", 1, tops.toSet().size)
    }

    @Test
    fun aFilmPartWayThroughResumesFirst() = open(film(started)) {
        assertEquals(listOf("Resume • 1h 20m left", "Play from the start", "Add to Watchlist", "Rate", "Mark as Watched", "More"), toTheRight(5))
    }

    /** The server keeps a place for a film whose length nothing says. */
    @Test
    fun aPlaceInAFilmOfUnknownLengthIsStillResumed() = open(film(""""watch": {"position_ms": 1000000, "played": false},""")) {
        assertEquals("Resume from 16:40", focused())
    }

    /** As on Plex, with the longest plot the page shows: the names and parts under the photos are not below the edge. */
    @Test
    fun theCastIsOnTheFirstScreen() = open {
        val name = nodes().first { "Juror 8" in it.text() }
        val bottom = name.positionInWindow.y + name.size.height
        assertTrue("the cast ends at $bottom of 1080", bottom <= 1080)
    }

    @Test
    fun watchlistIsSavedAndTheButtonSaysSo() = open {
        press(KEYCODE_DPAD_RIGHT)
        press(KEYCODE_DPAD_CENTER)
        settle()
        assertEquals(1, asked("/api/v1/watchlist/5"))
        assertEquals("Remove from Watchlist", focused())
    }

    @Test
    fun aRatingIsSavedFromTheStars() = open {
        press(KEYCODE_DPAD_RIGHT, times = 2)
        press(KEYCODE_DPAD_CENTER)
        settle()
        assertEquals("1 star", focused())
        press(KEYCODE_DPAD_RIGHT, times = 3)
        press(KEYCODE_DPAD_CENTER)
        settle()
        assertEquals(1, asked("/api/v1/items/5/rating"))
        assertEquals("the panel closed, back on its button", "Your rating: 4 stars", focused())
    }

    @Test
    fun moreHasTheRestAndBackClosesIt() = open {
        openMore()
        settle()
        for (row in listOf("Audio", "Subtitles", "Quality", "Add to List", "Mark as Watched", "File Info")) assertTrue(row, says(row))
        assertEquals("no trailer, no second file, no place to forget", false, says("Trailer") || says("Version") || says("Remove from"))
        val row = nodes().first { "File Info" in it.text() }
        assertTrue("at the right edge", row.positionInWindow.x > 1200)
        press(KEYCODE_BACK)
        settle()
        assertEquals("More", focused())
    }

    @Test
    fun aSubtitlePickedHereIsTheOneThatWillShow() = open {
        openMore()
        choose("Subtitles")
        choose("French (PGS)")
        assertTrue("back on the row, with the choice: ${focused()}", focused().orEmpty().let { it.startsWith("Subtitles") && "French (PGS)" in it })
        press(KEYCODE_BACK)
        settle()
        assertTrue("on the page too", says("French (PGS)"))
    }

    @Test
    fun aSoundTrackPickedHereIsTheOneThatWillPlay() = open {
        openMore()
        choose("Audio")
        choose("French (AAC Stereo)")
        press(KEYCODE_BACK)
        settle()
        assertTrue(says("French (AAC Stereo)"))
    }

    @Test
    fun aListTakesTheFilm() = open {
        openMore()
        choose("Add to List")
        assertTrue(says("Watchlist"))
        choose("Rainy days")
        assertEquals(1, asked("/api/v1/lists/3/items/5"))
    }

    /** With no search set up the server says so, and the page shows it. */
    @Test
    fun whatTheServerRefusesIsShown() = open {
        openMore()
        choose("Subtitles")
        choose("Find Subtitles")
        assertEquals(1, asked("/api/v1/versions/1/subtitles/search"))
        assertEquals(false, says("Searching"))
    }
}
