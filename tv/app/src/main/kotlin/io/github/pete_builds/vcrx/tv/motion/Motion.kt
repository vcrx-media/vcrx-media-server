package io.github.pete_builds.vcrx.tv.motion

import kotlin.math.abs
import kotlin.random.Random

/**
 * How things move on screens left alone for long, so nothing stands still long
 * enough to mark the panel. Pure, so it is unit tested.
 */
object Motion {
    enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /** A slow zoom and pan across one picture. Offsets are fractions of the screen. */
    data class Drift(val fromScale: Float, val toScale: Float, val fromX: Float, val toX: Float, val fromY: Float, val toY: Float)

    private val corners = listOf(Corner.BOTTOM_LEFT, Corner.TOP_RIGHT, Corner.BOTTOM_RIGHT, Corner.TOP_LEFT)

    /** Where the title of the [n]th picture sits: never where the one before sat. */
    fun corner(n: Int): Corner = corners[Math.floorMod(n, corners.size)]

    /** The [n]th picture's movement. It alternates direction and never shows an edge. */
    fun drift(n: Int): Drift {
        val side = if (Math.floorMod(n, 2) == 0) 1f else -1f
        val height = if (Math.floorMod(n / 2, 2) == 0) 1f else -1f
        val pan = 0.02f
        return Drift(1.06f, 1.14f, -pan * side, pan * side, -pan * height, pan * height)
    }

    /**
     * Where a small box sits after [elapsedMs] of crossing a [span] wide room at
     * [perSecond], turning back at each end. [box] is its own size.
     */
    fun wander(elapsedMs: Long, span: Float, box: Float, perSecond: Float, start: Float): Float {
        val room = span - box
        if (room <= 0f) return 0f
        val along = (start + elapsedMs / 1000.0 * perSecond) % (2.0 * room)
        return (room - abs(along - room)).toFloat()
    }

    /**
     * Gives [items] in a random order, all of them before any comes round
     * again, and never the same one twice running.
     */
    class Deck<T>(items: List<T>, private val random: Random) {
        private var items = items
        private val left = ArrayDeque<T>()
        private var last: T? = null

        /** Takes a newer list: what left it is not given again, what joined it waits its turn with the rest. */
        fun replace(newer: List<T>) {
            if (left.isNotEmpty()) {
                left.retainAll(newer.toSet())
                val known = items.toSet()
                newer.filter { it !in known }.forEach { left.add(random.nextInt(left.size + 1), it) }
            }
            items = newer
        }

        fun next(): T? {
            if (items.isEmpty()) return null
            if (left.isEmpty()) {
                left.addAll(items.shuffled(random))
                if (left.size > 1 && left.first() == last) left.addLast(left.removeFirst())
            }
            return left.removeFirst().also { last = it }
        }
    }
}
