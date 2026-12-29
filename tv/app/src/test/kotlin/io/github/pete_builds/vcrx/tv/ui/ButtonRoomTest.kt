package io.github.pete_builds.vcrx.tv.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.pete_builds.vcrx.music.Repeat
import io.github.pete_builds.vcrx.net.AudiobookChapter
import io.github.pete_builds.vcrx.net.AudiobookDetail
import io.github.pete_builds.vcrx.net.AudiobookProgress
import io.github.pete_builds.vcrx.net.AudiobookQueue
import io.github.pete_builds.vcrx.net.MusicAlbumDetail
import io.github.pete_builds.vcrx.net.MusicStream
import io.github.pete_builds.vcrx.net.MusicTrack
import io.github.pete_builds.vcrx.net.PodcastEpisode
import io.github.pete_builds.vcrx.tv.music.AudiobookState
import io.github.pete_builds.vcrx.tv.music.MusicState
import io.github.pete_builds.vcrx.tv.ui.audiobooks.AudiobookPlayingContent
import io.github.pete_builds.vcrx.tv.ui.audiobooks.BookHeader
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.music.AlbumHeader
import io.github.pete_builds.vcrx.tv.ui.music.NowPlayingContent
import io.github.pete_builds.vcrx.tv.ui.podcasts.PodcastPlayingContent
import io.github.pete_builds.vcrx.tv.ui.theme.BrandTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The music, podcast and book pages laid out on a 1080p TV (960x540 dp), with the
 * app's own theme and fonts. A Column gives its last children what is left, so a
 * cover that is too tall squashes the buttons under it, or pushes them off the
 * screen: each button must have the height it has alone, its whole label, and a
 * place on the screen, also with long titles and Android's larger text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ButtonRoomTest {
    private val short = "Low Water"
    private val long = "Lanterns Along the Harbor Wall, Part Two (Alternate Late Night Version)"
    private val message = "2 of the tracks cannot be played on this TV, because it has no decoder for them, and were left out of the queue."

    private fun track(title: String, seekable: Boolean) =
        MusicTrack(1, title, artistName = "The Paper Kites Club", albumTitle = long, durationMs = 215_000, stream = MusicStream("/1", byteRanges = seekable))

    private fun nowPlaying(title: String, seekable: Boolean, message: String?): @Composable () -> Unit = {
        val track = track(title, seekable)
        // Without a queue, whose rows can be pressed as well.
        NowPlayingContent(MusicState(playing = true, positionMs = 60_000, durationMs = 215_000, shuffle = true, repeat = Repeat.One, message = message), track, null) {}
    }

    @Test
    fun nowPlaying() {
        for (title in listOf(short, long)) for (seekable in listOf(false, true)) for (message in listOf(null, message)) {
            check("${title.length} letters, seek $seekable, message ${message != null}", nowPlaying(title, seekable, message)) { if (seekable) 8 else 6 }
        }
    }

    @Test
    fun aPodcastEpisode() = check("episode", {
        val e = PodcastEpisode(1, podcastTitle = short, title = "$long, $long", description = "$message $message $message $message $message")
        PodcastPlayingContent(MusicState(episode = e, playing = true, durationMs = 3_600_000, message = message), e, null) {}
    }) { 5 }

    @Test
    fun aBook() = check("book", {
        val book = AudiobookQueue(1, long, "Ines Calloway", durationS = 36_000.0, chapters = List(20) { AudiobookChapter(it, long, it * 1800.0, it * 1800.0 + 1800) })
        AudiobookPlayingContent(AudiobookState(book, playing = true, positionS = 5000.0, chapter = 2, speed = 1.25f, message = message), book, null) {}
    }) { 7 }

    @Test
    fun anAlbum() {
        val album = MusicAlbumDetail(1, short, artistName = "The Paper Kites Club", year = 2004, genre = "Folk", tracks = List(12) { track(short, true) }, durationMs = 2_600_000)
        val live = album.copy(title = long, live = true, date = "2004-06-14", venue = "The Lantern Room at the Old Harbor Hall", location = "Millbrook", sourceDetail = message, taper = "I. Calloway")
        for ((name, shown) in mapOf("album" to album, "live" to live)) check(name, header { AlbumHeader(shown, null, null, it, {}, {}) }) { 2 }
    }

    @Test
    fun aBookHeader() {
        val book = AudiobookDetail(1, long, author = "Ines Calloway", narrator = "Tomas Reed", series = "Harbor Stories", seriesIndex = 2.0, year = 2011, durationS = 36_000.0, progress = AudiobookProgress(positionS = 5000.0))
        check("book header", header { BookHeader(book, null, null, it, {}, {}, {}) }) { 3 }
    }

    /** A header where its page puts it. */
    private fun header(content: @Composable (FocusRequester) -> Unit): @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().padding(start = 48.dp, top = 40.dp, end = 32.dp)) { content(remember { FocusRequester() }) }
    }

    /** [content] at the normal and at larger text sizes, with [buttons] of the remote's buttons on it. */
    private fun check(name: String, content: @Composable () -> Unit, buttons: () -> Int) {
        val problems = mutableListOf<String>()
        for (scale in listOf(1f, 1.15f, 1.3f)) {
            RuntimeEnvironment.setFontScale(scale)
            val alone = screen { Column { BrandButton("Pause", {}) } }.single().size.height
            val shown = screen(content)
            assertEquals("$name, text $scale: ${shown.map(::name)}", buttons(), shown.size)
            for (b in shown) {
                val end = b.positionInRoot.run { x + b.size.width to y + b.size.height }
                // A round button is one size, 44 dp, whatever the text.
                val full = if (texts(b).isEmpty()) 88 else alone
                if (b.size.height < full) problems += "$name, text $scale: ${name(b)} is ${b.size.height} px high, not $full"
                if (end.first > 1920 || end.second > 1080) problems += "$name, text $scale: ${name(b)} ends at $end, off the screen"
                if (texts(b).any { it.isLineEllipsized(0) || it.didOverflowHeight || it.didOverflowWidth }) problems += "$name, text $scale: ${name(b)} is cut short"
            }
        }
        assertTrue(problems.joinToString("\n", "\n"), problems.isEmpty())
    }

    /** What can be pressed on [content]. */
    private fun screen(content: @Composable () -> Unit): List<SemanticsNode> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java)
        activity.get().setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        activity.setup().get().setContent { BrandTheme(content) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val root = views(activity.get().window.decorView).filterIsInstance<RootForTest>().single()
        assertEquals("the screen", 1920 to 1080, (root as View).run { width to height })
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter { SemanticsActions.OnClick in it.config }
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun name(b: SemanticsNode) =
        b.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: b.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: "?"

    private fun texts(b: SemanticsNode): List<TextLayoutResult> =
        mutableListOf<TextLayoutResult>().also { b.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }
}
