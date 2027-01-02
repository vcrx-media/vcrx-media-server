package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.net.Item
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What Home says about time and place on the tape. Kept apart from Compose so it has unit tests. */
object TapeTime {
    /** Where a half-watched film or episode stopped; null when it is not half-watched. */
    fun stoppedAt(item: Item): Long? {
        val watch = item.watch ?: return null
        return watch.positionMs.takeIf { playable(item) && !watch.played && it > 0 }
    }

    /** A VCR's counter: "0:42:10". */
    fun counter(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return "%d:%02d:%02d".format(Locale.US, s / 3600, s / 60 % 60, s % 60)
    }

    /** What is left to play, from where it stopped; null for a show, or with no length known. */
    fun leftMs(item: Item, fromStart: Boolean = false): Long? {
        if (!playable(item)) return null
        val length = (item.watch?.durationMs ?: item.runtimeMs)?.takeIf { it > 0 } ?: return null
        return (length - (if (fromStart) 0 else stoppedAt(item) ?: 0)).coerceAtLeast(0)
    }

    /** "42 min left" on a half-watched card, in the words the IPTV page uses. */
    fun left(item: Item): String? =
        if (stoppedAt(item) == null) null else leftMs(item)?.let { LiveRows.timeLeft(it, 0) }

    /** "Ends 9:42 PM", or "Ends 21:42" on a TV set to 24 hours, if play were pressed now. [startOver]: Settings say Play begins again. */
    fun ends(item: Item, nowMs: Long, hours24: Boolean, zone: ZoneId = ZoneId.systemDefault(), startOver: Boolean = false): String? {
        val left = leftMs(item, startOver) ?: return null
        val at = Instant.ofEpochMilli(nowMs + left).atZone(zone)
        return "Ends " + DateTimeFormatter.ofPattern(if (hours24) "HH:mm" else "h:mm a", Locale.US).format(at)
    }

    /** "03 / 20": the card with focus and how many its row has. Null when that card is not in the row, or is all of it. */
    fun place(index: Int, count: Int): String? =
        if (count < 2 || index !in 0 until count) null else "%02d / %02d".format(Locale.US, index + 1, count)

    private fun playable(item: Item) = item.kind == "movie" || item.kind == "episode"
}
