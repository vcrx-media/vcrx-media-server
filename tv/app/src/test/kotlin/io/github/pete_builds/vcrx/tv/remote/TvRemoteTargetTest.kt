package io.github.pete_builds.vcrx.tv.remote

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.player.SkipAction
import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteType
import io.github.pete_builds.vcrx.remote.RemoteVolume
import io.github.pete_builds.vcrx.tv.player.FakeRemote
import io.github.pete_builds.vcrx.tv.player.Phase
import io.github.pete_builds.vcrx.tv.player.PlaybackRemote
import io.github.pete_builds.vcrx.tv.player.TrackKind
import io.github.pete_builds.vcrx.tv.player.TrackOption
import java.lang.ref.WeakReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TvRemoteTargetTest {
    private val playing = MutableStateFlow<PlaybackRemote?>(null)
    private val done = mutableListOf<String>()

    private val screen = object : TvScreen {
        override var inside = true
        override var volume: RemoteVolume? = null
        var ticket = 0L
        override suspend fun titleOf(itemId: Long) = if (itemId == HIDDEN) null else "Title $itemId"
        override fun play(itemId: Long, title: String, positionMs: Long?, ticket: Long, justThis: Boolean) {
            this.ticket = ticket
            done += "play $title at $positionMs" + if (justThis) ", alone" else ""
        }
        override fun key(key: String) { done += "key $key" }
        override fun home() { done += "home" }
        override fun search(text: String) { done += "search $text" }
        override fun setVolume(level: Int?, muted: Boolean?) { done += "volume $level $muted" }
    }
    private val target = TvRemoteTarget(playing, screen)

    private fun send(type: String, change: RemoteCommand.() -> RemoteCommand = { this }) = target.obey(RemoteCommand(type).change())

    private val intro = SkipAction("intro", "Skip Intro", 90_000, playsNext = false, auto = false)

    @Test
    fun withNothingPlayingItOffersTitlesSearchAndKeys() {
        assertEquals(listOf("key", "open", "text"), target.status().can)
        assertNull(target.status().playback)
        screen.volume = RemoteVolume(40)
        assertTrue("volume" in target.status().can)
    }

    /** "Who's watching?" and sign-in: a phone may press keys there, and never go past them. */
    @Test
    fun outsideBrowseOnlyKeysWork() = runTest {
        screen.inside = false
        screen.volume = RemoteVolume(40)
        assertEquals(listOf("key"), target.status().can)
        assertNull(target.status().volume)
        send(RemoteType.VOLUME) { copy(level = 90, muted = true) }
        send(RemoteType.TEXT) { copy(text = "harbor") }
        send(RemoteType.KEY) { copy(key = "home") }
        assertFalse(target.open(7, null, false))
        assertEquals(emptyList<String>(), done)
        send(RemoteType.KEY) { copy(key = "down") }
        assertEquals(listOf("key down"), done)
    }

    @Test
    fun aFilmIsReportedWithWhatItTakesNow() {
        val film = FakeRemote().apply { positionMs = 5_000 }
        playing.value = film
        val status = target.status()
        assertEquals(listOf("key", "open", "stop", "play", "pause", "seek", "seek_by"), status.can)
        assertEquals("s1", status.playback?.sessionId)
        assertEquals("playing", status.playback?.state)
        assertEquals(5_000L, status.playback?.positionMs)
        film.isPlaying = false
        assertEquals("paused", target.status().playback?.state)
        film.buffering = true
        assertEquals("buffering", target.status().playback?.state)
        film.nextEpisode = Item(id = 8, kind = "episode", title = "Two")
        film.skipAction = intro
        assertTrue(target.status().can.containsAll(listOf("next", "skip")))
        assertEquals("intro", target.status().playback?.skip)
        film.phase = Phase.Failed("No", unreachable = false)
        assertFalse(target.status().can.any { it in listOf("play", "pause", "seek", "seek_by") })
    }

    @Test
    fun eachPlaybackHasAnIdOfItsOwn() {
        playing.value = FakeRemote()
        val first = target.playbackId
        assertEquals(first, target.status().playback?.id)
        playing.value = FakeRemote()
        assertNotEquals(first, target.playbackId)
        playing.value = null
        assertNull(target.playbackId)
    }

    @Test
    fun commandsReachTheFilm() {
        val film = FakeRemote()
        playing.value = film
        send(RemoteType.PAUSE)
        send(RemoteType.PLAY)
        send(RemoteType.SEEK) { copy(positionMs = 9_000) }
        send(RemoteType.SEEK_BY) { copy(offsetMs = -10_000) }
        send(RemoteType.NEXT)
        send(RemoteType.STOP)
        assertEquals(listOf("pause", "play", "seek 9000", "skip -10000", "next", "stop"), film.calls)
    }

    @Test
    fun aFilmIsNotLeftForASearchButIsForHome() {
        val film = FakeRemote()
        playing.value = film
        send(RemoteType.TEXT) { copy(text = "harbor") }
        assertEquals(emptyList<String>(), done + film.calls)
        send(RemoteType.KEY) { copy(key = "home") }
        assertEquals(listOf("home", "stop"), done + film.calls)
    }

    /** The phone pressed what it was last shown, so that is what the player is asked for; it compares the rest. */
    @Test
    fun skipSendsTheButtonThePhoneSaw() {
        val film = FakeRemote().apply { skipAction = intro }
        playing.value = film
        target.status()
        film.skipAction = SkipAction("credits", "Skip Credits", 500_000, playsNext = false, auto = false)
        target.read()
        send(RemoteType.SKIP)
        assertEquals(listOf("marker Skip Intro"), film.calls)
    }

    @Test
    fun creditsThatLeadToTheNextEpisodeAreNotASkip() {
        playing.value = FakeRemote().apply { skipAction = SkipAction("credits", "Next Episode", 600_000, playsNext = true, auto = false) }
        assertEquals("", target.status().playback?.skip)
        assertFalse("skip" in target.status().can)
    }

    @Test
    fun tracksAreChosenByWhatThePhoneWasShown() {
        val chosen = mutableListOf<String>()
        fun option(label: String, supported: Boolean = true) = TrackOption(label, selected = false, supported) { chosen += label }
        val film = FakeRemote()
        film.options[TrackKind.Audio] = listOf(option("English"), option("Commentary"), option("Odd", supported = false))
        film.options[TrackKind.Subtitles] = listOf(option("Off"), option("English subtitles"))
        playing.value = film
        val shown = target.status().playback!!
        assertEquals(listOf("English", "Commentary"), shown.audio.map { it.label })
        assertEquals(listOf("English subtitles"), shown.subtitles.map { it.label })
        send(RemoteType.AUDIO) { copy(trackId = shown.audio[1].id) }
        send(RemoteType.SUBTITLE) { copy(trackId = shown.subtitles[0].id) }
        send(RemoteType.SUBTITLE) { copy(trackId = "") }
        assertEquals(listOf("Commentary", "English subtitles", "Off"), chosen)
        // Another list by the time the press arrives: nothing, rather than another track.
        film.options[TrackKind.Audio] = listOf(option("English"), option("French"))
        send(RemoteType.AUDIO) { copy(trackId = shown.audio[1].id) }
        assertEquals(3, chosen.size)
    }

    private fun TestScope.opening(justThis: Boolean = false) = async { target.open(7, 60_000, justThis) }.also { runCurrent() }

    /** As PlayerActivity does for the title that was sent. */
    private fun opens(film: PlaybackRemote) {
        playing.value = film
        target.opened(screen.ticket, film)
    }

    /** A film picked in the room, or one that follows its trailers, opens while the phone's is on its way. */
    @Test
    fun anotherFilmThatOpensMeanwhileIsNotTheOneSent() = runTest {
        val opening = opening()
        val local = FakeRemote()
        playing.value = local
        advanceTimeBy(500)
        assertFalse("not the title sent", opening.isCompleted)
        target.opened(screen.ticket + 1, local)
        advanceTimeBy(500)
        assertFalse(opening.isCompleted)
        opening.cancel()
        runCurrent()
        assertEquals("not the phone's to stop", emptyList<String>(), local.calls)
        val again = opening()
        assertEquals("sending does stop what plays", listOf("stop"), local.calls)
        val sent = FakeRemote()
        opens(sent)
        advanceTimeBy(500)
        assertTrue(again.await())
    }

    @Test
    fun aSentTitleThatThePhonePausesOnTheWayIsThere() = runTest {
        val opening = opening()
        val film = FakeRemote(Phase.Starting).apply { isPlaying = false; paused = true; ready = false }
        opens(film)
        advanceTimeBy(500)
        assertEquals("paused", target.status().playback?.state)
        film.phase = Phase.Playing
        film.buffering = true
        advanceTimeBy(500)
        assertFalse(opening.isCompleted)
        film.buffering = false
        advanceTimeBy(500)
        assertFalse("the player is empty while another stream is asked for", opening.isCompleted)
        film.ready = true
        advanceTimeBy(500)
        assertTrue(opening.await())
        assertEquals(emptyList<String>(), film.calls)
    }

    private fun playedAndClosed(): WeakReference<PlaybackRemote> {
        val film = FakeRemote()
        playing.value = film
        assertEquals(film.playbackId, target.status().playback?.id)
        playing.value = null
        return WeakReference(film)
    }

    /** A player holds its activity, and in the background nobody asks for a status that would let it go. */
    @Test
    fun aClosedPlayerIsNotHeld() {
        val film = playedAndClosed()
        repeat(50) {
            if (film.get() == null) return
            System.gc()
            Thread.sleep(20)
        }
        assertNull(film.get())
    }

    @Test
    fun aSentTitleCountsOnceItsPictureMoves() = runTest {
        val before = FakeRemote()
        playing.value = before
        val opening = opening()
        assertEquals(listOf("stop"), before.calls)
        assertEquals(listOf("play Title 7 at 60000"), done)
        assertTrue(target.awaits(screen.ticket))
        val film = FakeRemote(Phase.Starting).apply { isPlaying = false }
        opens(film)
        advanceTimeBy(500)
        film.phase = Phase.Playing
        advanceTimeBy(500)
        assertFalse(opening.isCompleted)
        film.isPlaying = true
        advanceTimeBy(500)
        assertTrue(opening.await())
        assertEquals(emptyList<String>(), film.calls)
    }

    /** What plays after it, and what it moves to, goes by its own word again. */
    @Test
    fun aTitleSentToPlayAloneIsReportedSoWhileItIsOn() = runTest {
        opening(justThis = true)
        assertEquals(listOf("play Title 7 at 60000, alone"), done)
        opens(FakeRemote())
        advanceTimeBy(500)
        assertEquals(true, target.status().playback?.justThis)
        playing.value = FakeRemote()
        assertNull(target.status().playback?.justThis)
        opening()
        opens(FakeRemote())
        advanceTimeBy(500)
        assertNull(target.status().playback?.justThis)
    }

    @Test
    fun aTitleThatCannotPlayAnswersNo() = runTest {
        assertFalse(target.open(HIDDEN, null, false))
        assertEquals(emptyList<String>(), done)
        val refused = opening()
        val film = FakeRemote(Phase.Refused("Not on this TV"))
        opens(film)
        advanceTimeBy(500)
        assertFalse(refused.await())
        assertEquals("the reason stays on the TV", emptyList<String>(), film.calls)
        val closed = opening()
        opens(FakeRemote(Phase.Starting))
        advanceTimeBy(500)
        playing.value = null
        advanceTimeBy(500)
        assertFalse(closed.await())
    }

    @Test
    fun aTitleWhoseTimeIsUpDoesNotStart() = runTest {
        val slow = opening()
        slow.cancel()
        runCurrent()
        assertFalse("a player still on its way must not open", target.awaits(screen.ticket))
        val opening = opening()
        val film = FakeRemote(Phase.Starting)
        opens(film)
        advanceTimeBy(500)
        opening.cancel()
        runCurrent()
        assertEquals(listOf("stop"), film.calls)
        assertFalse(target.awaits(0))
    }

    @Test
    fun onlyAChangeIsWorthTelling() {
        val film = FakeRemote().apply { positionMs = 10_000 }
        playing.value = film
        val last = target.read()
        film.positionMs = 10_500
        assertFalse("playing on", TvRemoteTarget.changed(last, target.read(), 500))
        film.positionMs = 90_000
        assertTrue("moved", TvRemoteTarget.changed(last, target.read(), 500))
        film.positionMs = 10_500
        film.isPlaying = false
        assertTrue("paused", TvRemoteTarget.changed(last, target.read(), 500))
        playing.value = null
        assertTrue("closed", TvRemoteTarget.changed(last, target.read(), 500))
    }

    /** Phones reckon on at normal speed, so a film at double speed is told of again before it is far off. */
    @Test
    fun aFilmAtAnotherSpeedIsToldOfAsItDriftsAway() {
        fun news(speed: Int, reportEveryMs: Long = Long.MAX_VALUE): List<Long> {
            var now = 0L
            val target = TvRemoteTarget(playing, screen, clock = { now })
            val film = FakeRemote().apply { positionMs = 0 }
            playing.value = film
            target.status()
            return (500L..10_000L step 500).filter {
                now = it
                film.positionMs = now * speed
                if (now % reportEveryMs == 0L) target.status()
                target.news()
            }
        }
        assertEquals("control: normal speed", emptyList<Long>(), news(1))
        assertEquals(listOf(2_500L, 5_000L, 7_500L, 10_000L), news(2))
        assertEquals("counted from the last report, whoever asked for it", emptyList<Long>(), news(2, reportEveryMs = 2_000))
    }

    private companion object {
        const val HIDDEN = 99L
    }
}
