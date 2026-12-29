package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/**
 * Which top level destinations a phone's bottom bar shows, and which go under
 * More. Up to [MAX_BAR] fit as they are (the layout before audiobooks and
 * podcasts, unchanged); past that the bar keeps the first ones, More, and the
 * last (Downloads, which must stay one tap away for a phone with no signal).
 * A tablet's rail has room for every one. Pure, so it is unit tested.
 */
object NavTabs {
    const val MAX_BAR = 6

    /** The routes in the bar, with [MORE] where the overflow opens, and the routes under More. */
    fun split(routes: List<String>, max: Int = MAX_BAR): Pair<List<String>, List<String>> {
        if (routes.size <= max) return routes to emptyList()
        val keep = max - 2
        return (routes.take(keep) + MORE + routes.last()) to routes.subList(keep, routes.size - 1)
    }

    /** The bar's routes, those under More, and the style that keeps every label whole on one line. */
    data class Fitted(val bar: List<String>, val more: List<String>, val label: TextStyle)

    /**
     * Fits the labels of [routes] to the bar: all in one size, the letters closer
     * together first and then smaller. When that would leave them hard to read (a
     * very narrow phone, a large system font), another destination goes under More.
     * [room] is the width of a label with so many in the bar, [widest] the width of
     * the widest one; it measures text, so no size too small to pick is asked for.
     */
    fun fit(routes: List<String>, style: TextStyle, room: (Int) -> Int, widest: (List<String>, TextStyle) -> Int): Fitted {
        var max = minOf(MAX_BAR, routes.size)
        while (true) {
            val (bar, more) = split(routes, max)
            val smallest = if (max <= MIN_BAR) 1f else READABLE_SP
            val space = room(bar.size)
            var label = style
            var fits = widest(bar, label) <= space
            while (!fits && (label.letterSpacing != 0.sp || label.fontSize.value - 0.5f >= smallest)) {
                label = if (label.letterSpacing != 0.sp) label.copy(letterSpacing = 0.sp) else label.copy(fontSize = (label.fontSize.value - 0.5f).sp)
                fits = widest(bar, label) <= space
            }
            if (fits || max <= MIN_BAR) return Fitted(bar, more, label)
            max--
        }
    }

    const val MORE = "more"
    private const val MIN_BAR = 4
    private const val READABLE_SP = 9f
}

/** The Home network screens' routes: the server list and every folder below it. */
object HomeNetworkNav {
    const val ROOT = "dlna"

    fun isHomeNetworkRoute(route: String?): Boolean = route == ROOT || route?.startsWith("$ROOT/") == true
}
