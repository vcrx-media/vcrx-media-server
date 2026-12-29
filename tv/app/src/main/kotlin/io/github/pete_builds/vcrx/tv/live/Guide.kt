// The guide grid's time, layout, focus and loading rules: channels down the
// side, time across. Pure, so they are unit tested without a TV.
package io.github.pete_builds.vcrx.tv.live

import android.view.KeyEvent
import io.github.pete_builds.vcrx.net.LiveProgram
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One block in a channel's line, clipped to the span asked for. [program] is set for [Kind.Programme] only. */
data class GuideCell(val start: Long, val stop: Long, val kind: Kind, val program: LiveProgram? = null) {
    enum class Kind { Programme, Gap, Loading, Failed }
}

/**
 * Where the guide's focus is. Times are Unix milliseconds. [at] is the column
 * the remote holds as it moves between channels, [view] the left edge of what
 * is on screen, [top] the first row shown. [onGroups] is the focus sitting in
 * the group bar above the grid.
 */
data class GuideCursor(
    val row: Int,
    val at: Long,
    val view: Long,
    val top: Int = 0,
    val group: String = Guide.ALL,
    val onGroups: Boolean = false,
)

enum class GuideKey { Up, Down, Left, Right, PageUp, PageDown, DayBack, DayForward, Ok }

/** What OK does on a cell. */
enum class GuideAction { Tune, Details, Retry, None }

object Guide {
    /** The group bar's first entry: every channel, in the guide's order. */
    const val ALL = "all"

    const val SLOT_MS = 30 * 60_000L

    /** How much time is on screen. */
    const val SPAN_MS = 5 * SLOT_MS

    /** How far ahead the server keeps a guide. */
    const val AHEAD_MS = 14 * 24 * 60 * 60_000L

    /** How far either side of the focus the line is laid out, to find its neighbours. */
    private const val REACH_MS = 12 * 60 * 60_000L

    fun key(code: Int): GuideKey? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> GuideKey.Up
        KeyEvent.KEYCODE_DPAD_DOWN -> GuideKey.Down
        KeyEvent.KEYCODE_DPAD_LEFT -> GuideKey.Left
        KeyEvent.KEYCODE_DPAD_RIGHT -> GuideKey.Right
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> GuideKey.PageUp
        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> GuideKey.PageDown
        KeyEvent.KEYCODE_MEDIA_REWIND -> GuideKey.DayBack
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> GuideKey.DayForward
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> GuideKey.Ok
        else -> null
    }

    /** The start of the half hour [ms] is in, by the clock on the wall in [zone]. */
    fun slot(ms: Long, zone: ZoneId): Long {
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds * 1000L
        return Math.floorDiv(ms + offset, SLOT_MS) * SLOT_MS - offset
    }

    /** The half hour marks across a view. They are equal stretches of time, so a clock change only relabels them. */
    fun ticks(view: Long): List<Long> = (0 until (SPAN_MS / SLOT_MS).toInt()).map { view + it * SLOT_MS }

    /** "Today", "Tomorrow", or "Sat, Dec 27" for the day [ms] falls on in [zone]. */
    fun day(ms: Long, now: Long, zone: ZoneId, locale: Locale): String {
        val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (date) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(date)
        }
    }

    /** Whether the half hour at [tick] is the first of its day, so the day is named there. */
    fun startsDay(tick: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(tick).atZone(zone).toLocalDate() != Instant.ofEpochMilli(tick - SLOT_MS).atZone(zone).toLocalDate()

    /**
     * A channel's programmes in order, one at a time: one listed twice is kept
     * once, one that runs past the next one's start ends there, and one with no
     * length is dropped.
     */
    fun timeline(programs: List<LiveProgram>): List<LiveProgram> {
        // By start, and the longer first among those that start together.
        val sorted = programs.filter { it.stop > it.start }.sortedWith(compareBy<LiveProgram> { it.start }.thenByDescending { it.stop })
        val out = ArrayList<LiveProgram>(sorted.size)
        for (p in sorted) {
            val last = out.lastOrNull()
            if (last != null && p.start == last.start) continue
            if (last != null && last.stop > p.start) out[out.size - 1] = last.copy(stop = p.start)
            out += p
        }
        return out
    }

    /**
     * The line for a channel from [from] to [to], with no holes. [hole] says what
     * the time between two programmes is: a gap in the guide, or not loaded yet,
     * or not loadable; it is asked chunk by chunk ([GuideCache.CHUNK_MS]).
     */
    fun cells(programs: List<LiveProgram>, from: Long, to: Long, hole: (Long) -> GuideCell.Kind = { GuideCell.Kind.Gap }): List<GuideCell> {
        val out = ArrayList<GuideCell>()
        fun fill(a: Long, b: Long) {
            var start = a
            while (start < b) {
                val end = minOf(b, GuideCache.chunk(start) + GuideCache.CHUNK_MS)
                val kind = hole(GuideCache.chunk(start))
                val last = out.lastOrNull()
                if (last != null && last.kind == kind && last.stop == start) {
                    out[out.size - 1] = last.copy(stop = end)
                } else {
                    out += GuideCell(start, end, kind)
                }
                start = end
            }
        }
        var at = from
        for (p in timeline(programs)) {
            if (p.stop <= at || p.start >= to) continue
            if (p.start > at) fill(at, p.start)
            val end = minOf(p.stop, to)
            out += GuideCell(maxOf(p.start, at), end, GuideCell.Kind.Programme, p)
            at = end
        }
        if (at < to) fill(at, to)
        return out
    }

    /** Lays out a row's line between two times: [cells] with that channel's programmes. */
    fun interface Line {
        fun cells(row: Int, from: Long, to: Long): List<GuideCell>
    }

    /** The cell the cursor is on. */
    fun focused(cursor: GuideCursor, now: Long, zone: ZoneId, line: Line): GuideCell? {
        val from = maxOf(slot(now, zone), slot(cursor.at, zone) - REACH_MS)
        return line.cells(cursor.row, from, cursor.at + REACH_MS).firstOrNull { cursor.at >= it.start && cursor.at < it.stop }
    }

    /**
     * The stretch of [cell] that is lit while the cursor is at [at]: all of a
     * programme, and the half hour in focus of a stretch with none, so each
     * press across it shows.
     */
    fun lit(cell: GuideCell, at: Long, zone: ZoneId): Pair<Long, Long> =
        if (cell.program != null) {
            cell.start to cell.stop
        } else {
            val slot = slot(at, zone)
            maxOf(cell.start, slot) to minOf(cell.stop, slot + SLOT_MS)
        }

    fun action(cell: GuideCell?, now: Long): GuideAction = when {
        cell == null -> GuideAction.None
        cell.kind == GuideCell.Kind.Failed -> GuideAction.Retry
        // What is on now tunes in, guide or none.
        (cell.program?.start ?: cell.start) <= now -> GuideAction.Tune
        cell.program != null -> GuideAction.Details
        else -> GuideAction.None
    }

    /**
     * The cursor after [key]. Left and Right step from programme to programme,
     * half an hour at a time where there is none; Up and Down keep the time.
     * Nothing before [now] takes focus. Up from the first channel goes to the
     * group bar, where Left and Right change [groups].
     */
    fun move(
        cursor: GuideCursor,
        key: GuideKey,
        rowCount: Int,
        rows: Int,
        groups: List<String>,
        now: Long,
        zone: ZoneId,
        line: Line,
    ): GuideCursor {
        if (cursor.onGroups) {
            val i = groups.indexOf(cursor.group).coerceAtLeast(0)
            return when (key) {
                GuideKey.Left -> cursor.copy(group = groups.getOrElse(i - 1) { cursor.group }, row = 0, top = 0)
                GuideKey.Right -> cursor.copy(group = groups.getOrElse(i + 1) { cursor.group }, row = 0, top = 0)
                GuideKey.Down, GuideKey.Ok, GuideKey.PageDown -> cursor.copy(onGroups = false)
                else -> cursor
            }
        }
        val next = when (key) {
            GuideKey.Up -> if (cursor.row == 0) cursor.copy(onGroups = true) else cursor.copy(row = cursor.row - 1)
            GuideKey.Down -> cursor.copy(row = cursor.row + 1)
            GuideKey.PageUp -> cursor.copy(row = cursor.row - rows)
            GuideKey.PageDown -> cursor.copy(row = cursor.row + rows)
            GuideKey.Right -> focused(cursor, now, zone, line)?.let { cell ->
                val step = if (cell.program != null) cell.stop else minOf(cell.stop, slot(cursor.at, zone) + SLOT_MS)
                cursor.copy(at = step)
            } ?: cursor
            GuideKey.Left -> left(cursor, now, zone, line)
            GuideKey.DayForward -> cursor.copy(at = shiftDay(cursor.at, 1, zone))
            GuideKey.DayBack -> cursor.copy(at = shiftDay(cursor.at, -1, zone))
            GuideKey.Ok -> cursor
        }
        return settle(next, rowCount, rows, now, zone)
    }

    private fun left(cursor: GuideCursor, now: Long, zone: ZoneId, line: Line): GuideCursor {
        val here = focused(cursor, now, zone, line) ?: return cursor
        // Part way into an empty stretch: back to the half hour before, within it.
        val edge = if (here.program != null) here.start else maxOf(here.start, slot(cursor.at - 1, zone))
        if (edge < cursor.at && here.program == null) return cursor.copy(at = edge)
        if (here.start <= now) return cursor
        val before = focused(cursor.copy(at = here.start - 1), now, zone, line) ?: return cursor
        val to = if (before.program != null) before.start else maxOf(before.start, slot(here.start - 1, zone))
        return cursor.copy(at = to)
    }

    private fun shiftDay(at: Long, days: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(at).atZone(zone).plusDays(days).toInstant().toEpochMilli()

    /**
     * The cursor brought back inside what there is: after a key, as the clock
     * moves on, and after the channel list changes. The focused time is on
     * screen and not in the past, and so is the focused row.
     */
    fun settle(cursor: GuideCursor, rowCount: Int, rows: Int, now: Long, zone: ZoneId): GuideCursor {
        val at = cursor.at.coerceIn(now, now + AHEAD_MS)
        var view = cursor.view
        if (at < view) view = slot(at, zone)
        if (at >= view + SPAN_MS) view = slot(at, zone) - SPAN_MS + SLOT_MS
        view = maxOf(view, slot(now, zone))
        val row = cursor.row.coerceIn(0, maxOf(0, rowCount - 1))
        val top = cursor.top
            .coerceIn(maxOf(0, row - rows + 1), row)
            .coerceAtMost(maxOf(0, rowCount - rows))
        return cursor.copy(row = row, at = at, view = view, top = top)
    }
}

/**
 * The favourite and recently watched channels the group bar is built from. A
 * read that fails (null) keeps what was known, so its group stays.
 */
class GuideExtras {
    var favourites: Set<Long> = emptySet()
        private set
    var recent: List<Long> = emptyList()
        private set

    fun take(favourites: List<Long>?, recent: List<Long>?) {
        favourites?.let { this.favourites = it.toSet() }
        recent?.let { this.recent = it }
    }
}

/**
 * OK acts on release, and only of a press that began on the grid: the repeats of
 * a key held since the group bar do not start one.
 */
class OkPress {
    private var began = false

    /** Takes one key event; true when it releases a press that began here. */
    fun released(down: Boolean, repeat: Int): Boolean {
        if (down) {
            if (repeat == 0) began = true
            return false
        }
        return began.also { began = false }
    }
}

/** One read of the guide: these channels, from [from] for one chunk. */
data class GuideRequest(val channels: List<Long>, val from: Long) {
    val to: Long get() = from + GuideCache.CHUNK_MS
}

/**
 * The guide as far as it has been read: each channel's programmes in blocks of
 * [CHUNK_MS], so only the channels and hours near the screen are asked for.
 */
class GuideCache(private val capacity: Int = 3000) {
    private data class Key(val channel: Long, val chunk: Long)

    private class Entry {
        var programs: List<LiveProgram>? = null
        var loadedAt = 0L
        var failedAt: Long? = null
        var pending = false
    }

    /** What was used longest ago first. */
    private val entries = LinkedHashMap<Key, Entry>()

    /**
     * What to ask for so that rows [top] to [top] + [rows] of [channels], and a
     * screen above and below, are known from [view] to a screen past its end.
     * Channels are taken in blocks of [BLOCK], so moving down a row rarely asks
     * for anything. A block already loading, loaded less than [STALE_MS] ago or
     * failed less than [RETRY_MS] ago is left alone. What is near the screen
     * counts as used, so a full cache drops something else first.
     */
    fun wanted(channels: List<Long>, top: Int, rows: Int, view: Long, now: Long): List<GuideRequest> {
        if (channels.isEmpty()) return emptyList()
        val first = (top - rows).coerceAtLeast(0) / BLOCK * BLOCK
        val end = minOf(channels.size, ((top + 2 * rows - 1) / BLOCK + 1) * BLOCK)
        val near = channels.subList(minOf(first, end), end)
        val out = ArrayList<GuideRequest>()
        var from = chunk(view)
        while (from < view + 2 * Guide.SPAN_MS) {
            for (id in near) Key(id, from).let { key -> entries.remove(key)?.let { entries[key] = it } }
            val need = near.filter { needs(entries[Key(it, from)], now) }
            need.chunked(BLOCK).forEach { out += GuideRequest(it, from) }
            from += CHUNK_MS
        }
        return out
    }

    private fun needs(e: Entry?, now: Long): Boolean {
        if (e == null) return true
        if (e.pending) return false
        e.failedAt?.let { return now - it >= RETRY_MS }
        return e.programs == null || now - e.loadedAt >= STALE_MS
    }

    fun begin(request: GuideRequest) {
        for (id in request.channels) entry(Key(id, request.from)).pending = true
    }

    /**
     * Takes the server's answer. A channel asked for and not in it has nothing;
     * one in it that was not asked for (an older server sends them all) is kept
     * only while there is room, so it never pushes out what was asked for.
     */
    fun loaded(request: GuideRequest, answer: Map<Long, List<LiveProgram>>, now: Long) {
        fun take(id: Long, e: Entry) {
            e.programs = answer[id].orEmpty()
            e.loadedAt = now
            e.failedAt = null
            e.pending = false
        }
        for (id in answer.keys - request.channels.toSet()) {
            val key = Key(id, request.from)
            val e = entries[key] ?: if (entries.size < capacity) entry(key) else continue
            take(id, e)
        }
        // Last in, so the last to be dropped.
        for (id in request.channels) {
            val key = Key(id, request.from)
            val e = entries.remove(key) ?: Entry()
            entries[key] = e
            take(id, e)
        }
        val old = entries.entries.iterator()
        while (entries.size > capacity && old.hasNext()) if (!old.next().value.pending) old.remove()
    }

    /** A read that failed. What was there before stays on screen. */
    fun failed(request: GuideRequest, now: Long) {
        for (id in request.channels) {
            val e = entry(Key(id, request.from))
            e.failedAt = now
            e.pending = false
        }
    }

    /** Asks again for what failed, at once (OK on it). */
    fun retry() {
        for (e in entries.values) e.failedAt = null
    }

    fun loading(): Boolean = entries.values.any { it.pending }

    /** Whether a read of these channels between [from] and [to] has failed and not yet succeeded. */
    fun anyFailed(channels: List<Long>, from: Long, to: Long): Boolean =
        channels.any { id ->
            generateSequence(chunk(from)) { it + CHUNK_MS }.takeWhile { it < to }.any { entries[Key(id, it)]?.failedAt != null }
        }

    /** The channel's line from [from] to [to]. */
    fun line(channel: Long, from: Long, to: Long): List<GuideCell> {
        val programs = ArrayList<LiveProgram>()
        var at = chunk(from)
        while (at < to) {
            // A programme across two blocks is in both; timeline keeps it once.
            entries[Key(channel, at)]?.programs?.let(programs::addAll)
            at += CHUNK_MS
        }
        return Guide.cells(programs, from, to) { c ->
            val e = entries[Key(channel, c)]
            when {
                e?.programs != null -> GuideCell.Kind.Gap
                e?.failedAt != null -> GuideCell.Kind.Failed
                else -> GuideCell.Kind.Loading
            }
        }
    }

    private fun entry(key: Key): Entry = entries.getOrPut(key) { Entry() }

    companion object {
        /** The hours one block covers. */
        const val CHUNK_MS = 6 * 60 * 60_000L

        /** The channels one block covers; the server takes up to 100 in a read. */
        const val BLOCK = 20

        /** How old a block grows before it is read again; the server reads guides every few hours. */
        const val STALE_MS = 15 * 60_000L

        /** How long after a failed read the next is tried by itself. */
        const val RETRY_MS = 30_000L

        fun chunk(ms: Long): Long = Math.floorDiv(ms, CHUNK_MS) * CHUNK_MS
    }
}
