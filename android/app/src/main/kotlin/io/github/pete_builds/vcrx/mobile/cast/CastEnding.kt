package io.github.pete_builds.vcrx.mobile.cast

import kotlin.math.abs

/**
 * Whether a title really reached its end, by this phone's own count. A device that says
 * "finished" is only a hint: it could be cut off, or not be what it says. So this counts
 * the time the phone knows the title was playing, from where the phone started it, and
 * moves only when the person moves it here. When the phone cannot be sure, the answer is
 * no, and the person is asked. Pure, so it is unit tested.
 */
class CastEnding(
    startMs: Long,
    /** The server's length of the title. */
    private val lengthMs: Long?,
    /** Time that goes on while the phone sleeps, and time that does not. */
    private val clock: () -> Long,
    private val awake: () -> Long,
) {
    private var placeMs = startMs
    private var playingSince: Long? = null
    private var sure = true
    private val asleepBefore = clock() - awake()

    fun on(state: CastState) {
        count()
        playingSince = if (state.phase == CastState.Phase.Playing) clock() else null
        if (state.phase == CastState.Phase.Lost) sure = false
    }

    /** The person moved to [toMs] on this phone. */
    fun moved(toMs: Long) {
        count()
        placeMs = toMs
    }

    /** [streamStartMs] and [saidMs]: where the stream starts in the title, and the length the device gave it, if any. */
    fun reached(streamStartMs: Long, saidMs: Long?): Boolean {
        count()
        val length = lengthMs ?: return false
        return sure && placeMs >= length - NEAR_MS && (saidMs == null || abs(streamStartMs + saidMs - length) <= NEAR_MS)
    }

    private fun count() {
        val now = clock()
        playingSince?.let {
            placeMs += now - it
            playingSince = now
        }
        if (now - awake() - asleepBefore > SLEPT_MS) sure = false
    }

    private companion object {
        const val NEAR_MS = 15_000L
        const val SLEPT_MS = 2_000L
    }
}
