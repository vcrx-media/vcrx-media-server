package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.tv.net.LiveChannel

/** One row of channel cards on the IPTV screen. */
data class LiveRow(val id: String, val title: String, val channels: List<LiveChannel>)

/**
 * The rows the IPTV screen shows under its hero (Pete, 2026-11-30 and
 * 2026-12-10: "a hero section, 16x9 cards or a logo layout for IPTV instead of
 * the plain list"): Favourites, Recently Watched, then a row per playlist
 * group in the lineup's own order. Pure, so the order is unit tested.
 */
object LiveRows {
    const val FAVOURITES = "favourites"
    const val RECENT = "recent"

    /** The row for channels whose playlist names no group. */
    const val NO_GROUP = "Other channels"

    /**
     * [channels] is every channel the user may watch, in the guide's order
     * (GET /live/channels). Favourites follow that order; Recently Watched keeps
     * [recent]'s, newest first. An id no longer in [channels] (a channel turned
     * off since) is dropped, and so is an empty row. Each group's row comes in
     * the order of its lowest channel number, so a number-driven lineup (locals,
     * then news, sports, movies) reads top to bottom as it is numbered; groups
     * with no numbered channel follow, as the guide lists them, and channels
     * with no group close the page.
     */
    fun build(channels: List<LiveChannel>, favourites: Set<Long>, recent: List<Long>): List<LiveRow> {
        val byId = channels.associateBy { it.id }
        val out = ArrayList<LiveRow>()
        fun add(id: String, title: String, list: List<LiveChannel>) {
            if (list.isNotEmpty()) out += LiveRow(id, title, list)
        }
        add(FAVOURITES, "Favourites", channels.filter { it.id in favourites })
        add(RECENT, "Recently Watched", recent.distinct().mapNotNull { byId[it] })
        val groups = LinkedHashMap<String, MutableList<LiveChannel>>()
        val ungrouped = ArrayList<LiveChannel>()
        for (c in channels) {
            val name = c.group?.trim().orEmpty()
            if (name.isEmpty()) ungrouped += c else groups.getOrPut(name) { ArrayList() } += c
        }
        val ordered = groups.entries.withIndex().sortedWith(
            compareBy({ lowest(it.value.value) ?: Double.MAX_VALUE }, { it.index }),
        )
        for ((_, group) in ordered) add("group:${group.key}", group.key, group.value)
        add("group:", NO_GROUP, ungrouped)
        return out
    }

    /** The group's lowest channel number, or null when none of them has one. */
    private fun lowest(channels: List<LiveChannel>): Double? = channels.mapNotNull { number(it) }.minOrNull()

    /** A channel's number as a number ("4.1" is 4.1); null for none or text. */
    fun number(c: LiveChannel): Double? = c.number?.trim()?.toDoubleOrNull()

    /** The hero's "time left": "1 h 5 min left", "12 min left", or "Ending" in its last minute. */
    fun timeLeft(stop: Long, nowMs: Long): String {
        val minutes = ((stop - nowMs) / 60_000L).coerceAtLeast(0)
        return when {
            minutes <= 0 -> "Ending"
            minutes < 60 -> "$minutes min left"
            minutes % 60 == 0L -> "${minutes / 60} h left"
            else -> "${minutes / 60} h ${minutes % 60} min left"
        }
    }
}
