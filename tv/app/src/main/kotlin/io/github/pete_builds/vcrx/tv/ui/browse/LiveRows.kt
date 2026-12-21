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
     * with no numbered channel follow in the order of their lowest channel id
     * (#197): ids are given as the server first reads the playlist, so this is
     * the provider's own category order rather than the guide's alphabetical
     * one. Channels with no group close the page.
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
            compareBy(
                { lowest(it.value.value) ?: Double.MAX_VALUE },
                { if (lowest(it.value.value) == null) it.value.value.minOf { c -> c.id } else it.index.toLong() },
            ),
        )
        for ((_, group) in ordered) add(GROUP_PREFIX + group.key, group.key, group.value)
        add(GROUP_PREFIX, NO_GROUP, ungrouped)
        return out
    }

    private const val GROUP_PREFIX = "group:"

    /** The id of the group row [c] sits in. */
    fun groupRowId(c: LiveChannel): String = GROUP_PREFIX + c.group?.trim().orEmpty()

    /**
     * Where focus goes when [channelId]'s card leaves the Favourites row (held
     * OK there to unfavourite it), as (row id, channel id): the next card in
     * the row, else the one before, else the same channel in its group row.
     * Null when the card is not in the Favourites row. The screen puts these
     * in BrowseFocus.restoreItemId and restoreRowId, which are Compose state:
     * a target card already composed recomposes, its itemFocus key turns
     * true and it takes focus; one not composed yet takes it when it is (#197).
     */
    fun focusAfterUnfavourite(rows: List<LiveRow>, channelId: Long): Pair<String, Long>? {
        val favourites = rows.firstOrNull { it.id == FAVOURITES }?.channels ?: return null
        val i = favourites.indexOfFirst { it.id == channelId }
        if (i < 0) return null
        val beside = favourites.getOrNull(i + 1) ?: favourites.getOrNull(i - 1)
        return if (beside != null) FAVOURITES to beside.id else groupRowId(favourites[i]) to channelId
    }

    /** How long after a programme ends the guide is asked again, so the server has moved on too. */
    const val BOUNDARY_SLACK_MS = 2_000L

    /** The least time between two reloads of the guide. */
    const val MIN_RELOAD_MS = 60_000L

    /**
     * How long after a failed reload the next is tried, but never sooner than
     * [MIN_RELOAD_MS] after the failed one began: a reload that fails fast is
     * tried again about a minute after it started (#197).
     */
    const val RETRY_MS = 30_000L

    /**
     * How long the screen waits when the server's answer still shows a
     * programme that has ended by this TV's clock (the server's clock or guide
     * is behind), instead of asking once a minute until it catches up (#197).
     */
    const val STALE_RETRY_MS = 5 * 60_000L

    /**
     * How long until the screen asks the server again, or null for not until
     * something else changes. It follows the channel with focus, the one the
     * hero shows: when its programme on now ends (or its next one starts,
     * where nothing is on), plus [BOUNDARY_SLACK_MS]; at once if that has
     * passed already (focus moved to a channel whose programme ended), unless
     * the last load began after that point and still showed it, when it waits
     * [STALE_RETRY_MS] from that load; and [RETRY_MS] after a reload that
     * failed. Never sooner than [MIN_RELOAD_MS] after the last load began
     * ([lastLoadMs]). A channel without a guide sets no timer.
     */
    fun reloadDelay(focused: LiveChannel?, nowMs: Long, lastLoadMs: Long, lastFailed: Boolean): Long? {
        val wait = if (lastFailed) {
            RETRY_MS
        } else {
            val boundary = focused?.let { it.now?.stop ?: it.next?.start } ?: return null
            val due = boundary + BOUNDARY_SLACK_MS
            if (lastLoadMs >= due) lastLoadMs + STALE_RETRY_MS - nowMs else (due - nowMs).coerceAtLeast(0)
        }
        return maxOf(wait, lastLoadMs + MIN_RELOAD_MS - nowMs)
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
