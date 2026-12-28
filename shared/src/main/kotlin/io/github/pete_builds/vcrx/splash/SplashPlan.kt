package io.github.pete_builds.vcrx.splash

import kotlin.math.exp
import kotlin.random.Random

/**
 * The opening animation's decisions and timing, apart from the drawing
 * (ColdStartSplash). The overlay sits on top of a Home that is already loading,
 * so none of this ever delays anything.
 */
object SplashPlan {
    /** Code fills the letters for 1.5 s, turns solid by 2 s, fades to black by 2.8 s, and then Home comes up. */
    const val MOVING_MS = 3000L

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

    /** The grid of characters laid over the name: this many across, and each row [ROW] of the name's height. */
    const val COLS = 80
    const val ROWS = 11
    const val ROW = 12f / 130f

    // One stream of code to a column: how fast it falls (rows a millisecond), where
    // its head starts above the name, and how many rows on the next head follows.
    // Seeded, so every start looks the same.
    private val random = Random(5)
    private val speed = FloatArray(COLS) { 0.0115f + 0.0085f * random.nextFloat() }
    private val start = FloatArray(COLS) { -9f * random.nextFloat() }
    private val every = FloatArray(COLS) { 9f + 6f * random.nextFloat() }

    /** Rows from this cell up to the last head that passed it; null before the first one arrives. */
    private fun behind(col: Int, row: Int, ms: Long): Float? =
        (start[col] + speed[col] * ms - row).takeIf { it >= 0f }?.rem(every[col])

    /** How strongly a cell's character shows: brightest just behind a head, and never gone once written. */
    fun codeAlpha(col: Int, row: Int, ms: Long): Float {
        val behind = behind(col, row, ms) ?: return 0f
        val written = ease((ms - (row - start[col]) / speed[col]) / 250f)
        return ((written + 2f * exp(-behind / 5f)) / 3f).coerceIn(0f, 1f)
    }

    /** The pale glow of the head itself. */
    fun headAlpha(col: Int, row: Int, ms: Long): Float {
        val behind = (behind(col, row, ms) ?: return 0f) / 0.7f
        return 0.8f * exp(-behind * behind)
    }

    /** Which character a cell shows: any number, to be taken modulo the set. It changes about every 1.3 seconds. */
    fun character(col: Int, row: Int, ms: Long): Int {
        val cell = row * COLS + col
        val turn = (ms / 80 + cell * 7 % 16).toInt() / 16
        val mixed = (cell * 73856093) xor ((turn + 1) * 19349663)
        return (mixed xor (mixed ushr 13)) and Int.MAX_VALUE
    }

    /** How far the letters have turned from code to solid green. */
    fun solid(ms: Long): Float = ease((ms - CODE_MS) / 500f)

    /** The name fades up at the start, and away to black at the end. */
    fun nameAlpha(ms: Long): Float = if (ms < NAME_OUT_MS) ease(ms / 300f) else 1f - ease((ms - NAME_OUT_MS) / 500f)

    /** The black cover fades away over its last moments, once the name has gone, onto Home. */
    fun coverAlpha(ms: Long): Float = ((MOVING_MS - ms) / FADE_MS.toFloat()).coerceIn(0f, 1f)

    /** When the code starts to turn solid. */
    const val CODE_MS = 1500L

    /** When the name starts to fade to black. */
    const val NAME_OUT_MS = 2300L

    private const val FADE_MS = 200L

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
