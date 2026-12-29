package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.net.ApiException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The first check of a real Cast device, in debug builds only: connect, play one title
 * for a moment, stop. The question it answers is whether the device accepts a phone that
 * skips Google's identity check, so its answer names the step that failed.
 */
class CastCheck(
    private val connect: suspend (CastTrace) -> CastDevice,
    /** Opens the title on the server. Asked only once the device has let the phone in. */
    private val media: suspend () -> CastMedia,
    private val say: (String) -> Unit,
    private val startMs: Long = 30_000,
    private val playMs: Long = 10_000,
) {
    enum class Verdict { ACCEPTED, REFUSED, UNCLEAR }

    data class Result(val verdict: Verdict, val text: String)

    @Volatile private var step = CastStep.Reach

    suspend fun run(): Result {
        val device = try {
            connect { at, what ->
                step = at
                say("${at.name}: $what")
            }
        } catch (e: CastException) {
            return notLetIn(e.message.orEmpty())
        }
        var stopped = false
        try {
            val title = media()
            device.load(title)
            val state = withTimeoutOrNull(startMs) { device.state.first { it.phase == CastState.Phase.Playing || it.phase == CastState.Phase.Failed || it.phase.over } }
            if (state?.phase != CastState.Phase.Playing) {
                return accepted("It opened its player, but the title did not start${state?.message?.let { ": $it" } ?: " within ${startMs / 1000} seconds."}", PLAY_HINT)
            }
            say("Play: the title plays")
            val left = withTimeoutOrNull(playMs) { device.state.first { it.phase.over || it.phase == CastState.Phase.Failed } }
            if (left != null) return accepted("The title started, and then ended by itself: ${left.message ?: left.phase}.", PLAY_HINT)
            device.stop()
            stopped = true
            return accepted("The title played for ${playMs / 1000} seconds and stopped.", "Every step worked.")
        } catch (e: CastException) {
            return accepted("It opened its player, and then this failed: ${e.message}", PLAY_HINT)
        } catch (e: ApiException) {
            return accepted("It opened its player. The VCRX server then refused: ${e.message}", "This is not about the Cast device.")
        } finally {
            if (!stopped) withContext(NonCancellable) { runCatching { device.stop() }.onFailure { say("Play: could not stop it. Stop it with the TV's remote.") } }
            device.close()
        }
    }

    private fun accepted(what: String, hint: String) = Result(Verdict.ACCEPTED, "The device ACCEPTED this phone. $what $hint")

    private fun notLetIn(why: String): Result = when (step) {
        CastStep.Reach -> Result(Verdict.UNCLEAR, "NOT REACHED. $why Nothing answered at its address, so this says nothing about the identity check. Check that the phone and the device use the same Wi-Fi.")
        CastStep.Secure -> Result(Verdict.REFUSED, "REFUSED at step 2, the private connection. $why The device answered but would not make a private connection.")
        CastStep.Ask -> Result(Verdict.REFUSED, "REFUSED at step 3, the first question. $why A device that insists on Google's identity check is expected to fail here.")
        CastStep.Open, CastStep.Play -> Result(Verdict.REFUSED, "REFUSED at step 4, opening the player. $why The device answered the first question but did not open its player. See the lines below for its reason, and check that it has internet.")
    }

    private companion object {
        const val PLAY_HINT = "The identity check is not the problem. The likely causes are plain http, the format, or the way to the server."
    }
}
