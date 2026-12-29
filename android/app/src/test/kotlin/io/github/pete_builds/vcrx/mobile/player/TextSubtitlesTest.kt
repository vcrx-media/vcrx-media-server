package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.SubtitleAnswer
import io.github.pete_builds.vcrx.net.SubtitleSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TextSubtitlesTest {
    private val scope = TestScope()
    private var messages = 0
    private val broken = track(1)
    private val good = track(2)
    private val slow = track(3)
    private val subtitles = TextSubtitles(scope, ::answer) { messages++ }

    private fun track(id: Long) = SubtitleSource(trackId = id, url = "/$id.vtt", mimeType = "text/vtt")

    private fun answer(url: String): SubtitleAnswer = when (url) {
        broken.url -> throw ApiException.BadResponse("The file is gone.")
        slow.url -> SubtitleAnswer.Preparing(retryAfterSeconds = 10)
        else -> SubtitleAnswer.Ready("WEBVTT\n\n00:01.000 --> 00:02.000\nHello\n".toByteArray())
    }

    @Test
    fun aFileThatLoadsIsShown() {
        subtitles.choose(good)
        scope.advanceUntilIdle()
        assertEquals(listOf(null, "Hello"), listOf(0L, 1_500L).map(subtitles::at))
        assertEquals(good to 0, subtitles.choice to messages)
    }

    @Test
    fun aFileThatDoesNotLoadIsOffAgainAndSaysSoOnce() {
        subtitles.choose(broken)
        scope.advanceUntilIdle()
        assertEquals(null to 1, subtitles.choice to messages)
    }

    @Test
    fun aServerThatNeverFinishesIsGivenUpAfterTwentyMinutes() {
        subtitles.choose(slow)
        scope.advanceTimeBy(20 * 60_000L)
        assertEquals("still waiting", slow to 0, subtitles.choice to messages)
        scope.advanceUntilIdle()
        assertEquals(null to 1, subtitles.choice to messages)
        assertEquals(20 * 60_000L, scope.currentTime)
    }

    /** Each answer takes 7 seconds and the pause after it 10: both count, also in a request still open at the end. */
    @Test
    fun theTimeTheRequestsTakeCountsToo() {
        val busy = TextSubtitles(scope, { url -> delay(7_000).let { answer(url) } }) { messages++ }
        busy.choose(slow)
        scope.advanceTimeBy(20 * 60_000L)
        assertEquals("still waiting", slow to 0, busy.choice to messages)
        scope.advanceUntilIdle()
        assertEquals(null to 1, busy.choice to messages)
        assertEquals(20 * 60_000L, scope.currentTime)
    }

    /** The forced subtitle is asked for first, and its answer can come after that of the viewer's pick. */
    @Test
    fun aLateAnswerChangesNothing() {
        val answers = List(4) { CompletableDeferred<SubtitleAnswer>() }
        val late = TextSubtitles(scope, { url -> answers[url.substringAfter('/').substringBefore('.').toInt()].await() }) { messages++ }
        late.choose(track(0))
        scope.runCurrent()
        late.choose(good)
        scope.runCurrent()
        answers[2].complete(answer(good.url))
        scope.runCurrent()
        answers[0].complete(SubtitleAnswer.Ready("WEBVTT\n\n00:01.000 --> 00:02.000\nForced\n".toByteArray()))
        scope.runCurrent()
        assertEquals(good to "Hello", late.choice to late.at(1_500))

        late.choose(track(1))
        scope.runCurrent()
        late.choose(null)
        answers[1].completeExceptionally(ApiException.BadResponse("The file is gone."))
        scope.runCurrent()
        assertEquals("Off, and the old one fails", null to 0, late.choice to messages)
        assertNull(late.at(1_500))
    }

    /** The read of a body goes on after the cancel, so its end still arrives, as a file or as an error. */
    @Test
    fun aRequestThatEndsAfterItsCancelChangesNothing() {
        for (left in listOf(broken, good)) {
            val end = CompletableDeferred<Unit>()
            val reading = TextSubtitles(
                scope,
                { url ->
                    if (url == left.url) withContext(NonCancellable) { end.await() }
                    if (url == left.url) answer(url) else SubtitleAnswer.Preparing(retryAfterSeconds = 10)
                },
            ) { messages++ }
            reading.choose(left)
            scope.runCurrent()
            reading.choose(slow)
            end.complete(Unit)
            scope.runCurrent()
            assertEquals("${left.url} was left", slow to 0, reading.choice to messages)
            assertNull("${left.url} was left", reading.at(1_500))
            reading.choose(null)
        }
    }

    @Test
    fun aChoiceLeftBehindSaysNothing() {
        subtitles.choose(broken)
        subtitles.choose(good)
        scope.advanceUntilIdle()
        assertEquals(good to 0, subtitles.choice to messages)
        subtitles.choose(slow)
        subtitles.choose(null)
        scope.advanceUntilIdle()
        assertEquals(null to 0, subtitles.choice to messages)
        assertNull(subtitles.at(1_500))
    }
}
