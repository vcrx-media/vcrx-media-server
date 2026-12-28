package io.github.pete_builds.vcrx.splash

/**
 * The opening animation's decisions and timing, apart from the drawing
 * (ColdStartSplash). The overlay sits on top of a Home that is already loading,
 * so none of this ever delays anything.
 */
object SplashPlan {
    /** The name settles by 1 s, holds, fades to black by 2.2 s, and then Home comes up. */
    const val MOVING_MS = 2500L

    /** With the device's animations off: a still frame, and shorter. */
    const val STILL_MS = 500L

    fun durationMs(still: Boolean): Long = if (still) STILL_MS else MOVING_MS

    /**
     * Only for a cold start from the launcher: the first screen of this process
     * ([firstInProcess]), not one Android is restoring ([restored]: a rotation,
     * or a return after the process was reclaimed), and opened from the app's
     * icon rather than a notification, a voice search or a link ([request]:
     * that the intent carries something to open).
     */
    fun shows(firstInProcess: Boolean, restored: Boolean, action: String?, categories: Set<String>, request: Boolean): Boolean =
        firstInProcess && !restored && !request && action == "android.intent.action.MAIN" &&
            categories.any { it == "android.intent.category.LAUNCHER" || it == "android.intent.category.LEANBACK_LAUNCHER" }

    /** The bands the name is cut into while the tracking line settles it. */
    const val BANDS = 12

    /** Where the tracking line is, 0 at the top of the name's area to 1 at the bottom; null once it has passed. */
    fun line(ms: Long): Float? = if (ms < LINE_MS) ease(ms / LINE_MS.toFloat()) else null

    /**
     * How far band [band] sits to the side, as a fraction of the name's width.
     * Each band starts apart and slides home once, never back and forth, so
     * nothing flickers.
     */
    fun shift(band: Int, ms: Long): Float {
        val start = 140 + 480 * band / BANDS
        val left = 1f - ease((ms - start) / 410f)
        // Alternating sides and uneven sizes, the look of a tape off its tracking.
        return SHIFTS[band % SHIFTS.size] * left
    }

    /** The name fades up at the start, and away to black at the end. */
    fun nameAlpha(ms: Long): Float =
        if (ms < NAME_OUT_MS) (ms / 340f).coerceIn(0f, 1f) else 1f - ease((ms - NAME_OUT_MS) / 500f)

    /** The black cover fades away over its last moments, once the name has gone, onto Home. */
    fun coverAlpha(ms: Long): Float = ((MOVING_MS - ms) / FADE_MS.toFloat()).coerceIn(0f, 1f)

    /** When the name starts to fade to black. */
    const val NAME_OUT_MS = 1700L

    private const val LINE_MS = 820L
    private const val FADE_MS = 200L
    private val SHIFTS = floatArrayOf(0.09f, -0.06f, 0.04f, -0.11f, 0.07f, -0.03f)

    private fun ease(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * Whether the splash is up, and which key presses it has taken. A key that ends
 * the splash must not also act on what is behind it, so its repeats and its
 * release are taken too, even after the splash has gone.
 */
class SplashKeys {
    private val held = mutableSetOf<Int>()

    /**
     * True when the splash takes this event. [skip] runs on a fresh press while
     * [showing]; a release or a repeat with no press seen (the OK that opened
     * the app from the launcher) is taken but ends nothing.
     */
    fun takes(code: Int, down: Boolean, repeat: Int, showing: Boolean, skip: () -> Unit): Boolean {
        if (code in PASSED) return false
        if (!down) return held.remove(code) || showing
        if (showing) {
            held += code
            if (repeat == 0) skip()
            return true
        }
        // A new press of a key whose release never arrived is an ordinary press.
        if (repeat == 0) held.remove(code)
        return code in held
    }

    private companion object {
        /** Volume up, down and mute (KeyEvent's codes) work as ever. */
        val PASSED = setOf(24, 25, 164)
    }
}
