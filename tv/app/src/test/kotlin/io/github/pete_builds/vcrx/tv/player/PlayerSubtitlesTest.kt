package io.github.pete_builds.vcrx.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.player.BurnSwitch
import io.github.pete_builds.vcrx.tv.settings.SubtitlePrefs
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which subtitle shows, what the menu marks and what one press of the toggle does. */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class PlayerSubtitlesTest {
    /** The two things [DirectTracks] uses of a player: its tracks, and which are chosen. */
    private var tracks = Tracks.EMPTY
    private var chosen = TrackSelectionParameters.DEFAULT
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "getCurrentTracks" -> tracks
            "getTrackSelectionParameters" -> chosen
            "setTrackSelectionParameters" -> { chosen = args[0] as TrackSelectionParameters; null }
            else -> error(method.name)
        }
    } as Player

    private var remembered: StickyChoice? = null
    private val memory = object : PlayerSubtitles.Memory {
        override fun recall() = remembered
        override fun remember(choice: StickyChoice) { remembered = choice }
    }

    private lateinit var notice: NoticeLine

    private fun TestScope.subtitles(prefs: SubtitlePrefs = SubtitlePrefs()): PlayerSubtitles {
        notice = NoticeLine(backgroundScope)
        return PlayerSubtitles(backgroundScope, DirectTracks(player), prefs, "en", memory, notice, null) { null }
    }

    private fun track(mime: String, language: String) =
        Tracks.Group(TrackGroup(Format.Builder().setSampleMimeType(mime).setLanguage(language).build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false))

    private fun file(audio: String, vararg text: String) =
        Tracks(listOf(track(MimeTypes.AUDIO_AAC, audio)) + text.map { track(MimeTypes.APPLICATION_SUBRIP, it) })

    /** The language of the text track the player was told to show; null when text is off. */
    private fun showing(): String? =
        if (C.TRACK_TYPE_TEXT in chosen.disabledTrackTypes) null else chosen.overrides.values.single().mediaTrackGroup.getFormat(0).language

    @Test
    fun theOpeningChoiceIsMadeOncePerFile() = runTest {
        val s = subtitles()
        s.reset()
        tracks = file("fr", "fr", "en")
        s.onTracks(tracks)
        assertEquals("en", showing())
        // The viewer turns it off; the player reading its tracks again must not turn it back on.
        // That holds for a friend's title too, whose choices are not kept.
        s.options().first().apply()
        assertEquals(StickyChoice(on = false), remembered)
        remembered = null
        s.onTracks(tracks)
        assertNull(showing())
    }

    /** The server's list of a file's tracks: two English ones nothing tells apart but their ids. */
    private fun listed(vararg languages: String) = languages.mapIndexed { i, l -> Track(id = 10L + i, index = 2 + i, language = l) }

    private fun inGroup(id: String, mime: String, language: String) = Tracks.Group(
        TrackGroup(id, Format.Builder().setSampleMimeType(mime).setLanguage(language).build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false),
    )

    @Test
    fun theTrackPickedOnThePageIsTheOneThatShows() = runTest {
        val s = subtitles()
        s.reset()
        s.offer(listed("eng", "eng"), pickedId = 11)
        // The player lists them by what draws them, not in the file's order.
        tracks = Tracks(listOf(inGroup("2", MimeTypes.APPLICATION_PGS, "en"), inGroup("1", MimeTypes.APPLICATION_SUBRIP, "en")))
        s.onTracks(tracks, "en")
        assertEquals("2", chosen.overrides.values.single().mediaTrackGroup.id)

        // Picked here since: opening the title again does not bring the page's pick back.
        s.options().first().apply()
        s.reset()
        s.offer(listed("eng", "eng"), pickedId = 11)
        s.onTracks(tracks, "en")
        assertNull(showing())
    }

    @Test
    fun theSoundPickedOnThePageIsFoundByItsPlaceAndLanguage() {
        val direct = DirectTracks(player)
        val all = listed("eng", "fre")
        tracks = Tracks(listOf(inGroup("2", MimeTypes.AUDIO_AC3, "fr"), inGroup("1", MimeTypes.AUDIO_AAC, "en")))
        assertEquals("fre", direct.chooseAudio(all[1], all))
        assertEquals("2", chosen.overrides.values.single().mediaTrackGroup.id)
        // What the player read does not fit the server's list: nothing is guessed.
        chosen = TrackSelectionParameters.DEFAULT
        tracks = Tracks(listOf(inGroup("1", MimeTypes.AUDIO_AC3, "fr"), inGroup("2", MimeTypes.AUDIO_AAC, "en")))
        assertNull(direct.chooseAudio(all[1], all))
        assertTrue(chosen.overrides.isEmpty())
    }

    @Test
    fun subtitlesGoByTheSoundJustPicked() = runTest {
        val s = subtitles()
        s.reset()
        tracks = file("en", "en")
        s.onTracks(tracks, "fre")
        assertEquals("en", showing())
    }

    @Test
    fun theToggleTurnsTheViewersLanguageOnThenOff() = runTest {
        val s = subtitles()
        s.reset()
        tracks = file("en", "fr", "en")
        s.onTracks(tracks)
        assertNull("the audio is the viewer's own", showing())
        s.toggle()
        assertEquals("en", showing())
        assertTrue(s.on)
        assertEquals("Subtitles on: English  SRT", notice.text)
        s.toggle()
        assertFalse(s.on)
        assertEquals("Subtitles off", notice.text)
    }

    @Test
    fun aFileWithoutSubtitlesSaysSo() = runTest {
        val s = subtitles()
        s.reset()
        tracks = file("en")
        s.toggle()
        assertEquals("This title has no subtitles", notice.text)
        assertEquals(listOf("Off"), s.options().map { it.label })
        assertNull(remembered)
    }

    private val pictures = """[{"id":5,"codec":"hdmv_pgs_subtitle","language":"fr","is_image_based":true},{"id":6,"codec":"hdmv_pgs_subtitle","language":"en","is_image_based":true}]"""

    private fun PlayerSubtitles.start(session: PlaybackSession, replaces: Boolean = false) {
        reset()
        startConverted(session, ConvertedSubtitles(ServerApi(OkHttpClient(), { null }, ApiJson, { null }) {}, session.webVttSubtitles), "en", replaces)
    }

    private fun PlayerSubtitles.menu() = options().map { it.label to it.selected }

    @Test
    fun pictureSubtitlesAreOfferedOnlyWhenTheServerDrawsThem() = runTest {
        val s = subtitles()
        s.start(convertedSession(pictures))
        assertTrue(s.pictureUnavailable)
        assertEquals(listOf("Off" to true), s.menu())
        s.toggle()
        assertTrue(notice.text!!.startsWith("Picture subtitles"))
        s.start(convertedSession(pictures, ""","subtitle_burn":true"""))
        assertFalse(s.pictureUnavailable)
        assertEquals(listOf("Off", "French, picture", "English, picture"), s.options().map { it.label })
    }

    @Test
    fun aDrawnInTrackIsMarkedFromThePressAndNotRemembered() = runTest {
        val s = subtitles()
        val asked = mutableListOf<Long?>()
        fun session(drawn: Long?) = convertedSession(pictures, ""","subtitle_burn":true,"burned_subtitle_id":$drawn""")
        s.burn = BurnSwitch(
            backgroundScope, {}, { asked += it; session(it) }, { it.burnedSubtitleId }, { true }, {}, { s.start(it, replaces = true) }, { _, _ -> },
        )
        s.start(session(null))
        s.toggle()
        assertEquals(listOf("Off" to false, "French, picture" to false, "English, picture" to true), s.menu())
        runCurrent()
        assertTrue(s.on)
        assertNull(remembered)
        s.toggle()
        assertEquals("Off is marked while the drawn-in one leaves", listOf("Off" to true, "French, picture" to false, "English, picture" to false), s.menu())
        runCurrent()
        assertFalse(s.on)
        assertEquals(listOf(6L, null), asked)
    }

    /** A picture track beside a file that plays directly: the player never gets it, so the server draws it. */
    @Test
    fun aPictureTrackPickedOnThePageIsDrawnInOnce() = runTest {
        val s = subtitles()
        val asked = mutableListOf<Long?>()
        s.burn = BurnSwitch(backgroundScope, {}, { asked += it; convertedSession(pictures) }, { it.burnedSubtitleId }, { true }, {}, {}, { _, _ -> })
        val beside = listOf(Track(id = 5, language = "fre", isExternal = true, isImageBased = true))
        tracks = file("en", "en")
        s.reset()
        s.offer(beside, pickedId = 5, draws = true)
        repeat(2) { s.onTracks(tracks) }
        runCurrent()
        assertEquals(listOf<Long?>(5L), asked)
        // A server that cannot: what Settings say.
        s.reset()
        s.offer(beside, pickedId = 5, draws = false)
        s.onTracks(tracks)
        runCurrent()
        assertEquals(1, asked.size)
    }
}
