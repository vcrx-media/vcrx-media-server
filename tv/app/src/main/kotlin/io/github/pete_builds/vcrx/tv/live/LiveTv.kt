// What IPTV shows and how the remote moves through channels. Pure, so the
// rules are unit tested without a TV.
package io.github.pete_builds.vcrx.tv.live

import android.view.KeyEvent
import io.github.pete_builds.vcrx.tv.net.ApiException
import io.github.pete_builds.vcrx.tv.net.LiveChannel
import io.github.pete_builds.vcrx.tv.net.LiveProgram
import io.github.pete_builds.vcrx.tv.net.LiveProvider

object LiveTv {
    /** What a remote key does in the live player. */
    enum class Key { ChannelUp, ChannelDown, Ok, Info, Left, Right, Other }

    /**
     * Up and the remote's channel-up key go up the list, Down and channel-down
     * go down, as on cable; OK and the Info button show what is on; OK also
     * makes a half full screen, and Left and Right work split screen.
     */
    fun key(code: Int): Key = when (code) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> Key.ChannelUp
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> Key.ChannelDown
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> Key.Ok
        KeyEvent.KEYCODE_INFO -> Key.Info
        KeyEvent.KEYCODE_DPAD_LEFT -> Key.Left
        KeyEvent.KEYCODE_DPAD_RIGHT -> Key.Right
        else -> Key.Other
    }

    /**
     * The channel [delta] places from [current] in the guide's order, wrapping
     * round at either end and passing over every id in [skip]; null when no
     * channel is left. A current channel no longer listed starts from the top.
     */
    fun step(channels: List<LiveChannel>, current: Long, delta: Int, skip: Set<Long> = emptySet()): LiveChannel? {
        if (channels.isEmpty()) return null
        val at = channels.indexOfFirst { it.id == current }.coerceAtLeast(0)
        val way = if (delta < 0) -1 else 1
        var i = Math.floorMod(at + delta, channels.size)
        repeat(channels.size) {
            if (channels[i].id !in skip) return channels[i]
            i = Math.floorMod(i + way, channels.size)
        }
        return null
    }

    /** What Left, Right or OK does to split screen. */
    sealed interface Split {
        /** A second channel opens beside the first and takes focus. */
        data object Open : Split

        /** Focus, and the sound, move to the other half. */
        data class Focus(val pane: Int) : Split

        /** The focused half goes full screen, as Back does. */
        data object Full : Split

        /** Nothing: the key goes on to the system. */
        data object Pass : Split
    }

    /**
     * Right on one channel opens split screen; with two, Left and Right move
     * focus to the half on that side and OK makes the focused half full
     * screen. [panes] is how many are on screen and [focus] which one has
     * focus, 0 on the left.
     */
    fun split(key: Key, panes: Int, focus: Int): Split = when {
        key == Key.Ok && panes == 2 -> Split.Full
        key == Key.Right && panes == 1 -> Split.Open
        key == Key.Right && panes == 2 && focus == 0 -> Split.Focus(1)
        key == Key.Left && panes == 2 && focus == 1 -> Split.Focus(0)
        else -> Split.Pass
    }

    /** How far into [p] the time [nowMs] is, 0 to 1. */
    fun progress(p: LiveProgram, nowMs: Long): Float {
        val span = p.stop - p.start
        if (span <= 0) return 0f
        return ((nowMs - p.start).toFloat() / span).coerceIn(0f, 1f)
    }

    /** "4.1  Example News", or the name alone with no number. */
    fun label(c: LiveChannel): String = listOfNotNull(c.number?.takeIf { it.isNotBlank() }, c.name).joinToString("  ")

    /** "4.1  Example News · TRX": the label with its provider's name, when there is one to tell apart. */
    fun label(c: LiveChannel, provider: String?): String = listOfNotNull(label(c), provider).joinToString(" · ")

    /**
     * The channels the other half rules out for this one: its own, shown or
     * held ([taken]), and every channel of a provider whose streams those
     * already use up, since the server would refuse it. With one-stream
     * accounts that leaves this half the other provider's channels.
     */
    fun blocked(channels: List<LiveChannel>, providers: List<LiveProvider>, taken: Set<Long>): Set<Long> {
        val limit = providers.associate { it.id to it.maxStreams }
        val byId = channels.associateBy { it.id }
        val used = taken.mapNotNull { byId[it]?.providerId }.groupingBy { it }.eachCount()
        val full = used.filter { (provider, n) -> (limit[provider] ?: 0) in 1..n }.keys
        if (full.isEmpty()) return taken
        return taken + channels.filter { it.providerId in full }.map { it.id }
    }

    /** What is on now, with its episode; "No guide" for a channel without one. */
    fun nowLine(c: LiveChannel): String =
        c.now?.let { p -> listOfNotNull(p.title, p.episode?.takeIf { it.isNotBlank() }).joinToString("  ") } ?: "No guide"

    /** "Next  8:00 PM  Late News", or empty. [time] formats a Unix millisecond. */
    fun nextLine(c: LiveChannel, time: (Long) -> String): String =
        c.next?.let { "Next  ${time(it.start)}  ${it.title}" } ?: ""

    /**
     * What a half says when its player stops. With two channels on screen, a
     * decoder that would not start, failed mid-stream or was taken back
     * usually means the TV has one video decoder and the other channel has it.
     * Media3 numbers the rest of its decoder errors 4000 to 4999 too: a format
     * beyond this TV, which is this channel's fault either way.
     */
    fun stopped(errorCode: Int, split: Boolean): String = when {
        split && errorCode in DECODER_TAKEN -> "This TV's video decoder went to the other channel, so it may not play two at once. Press Back for one channel."
        errorCode in 4000..4999 -> "This TV cannot decode this channel. Press Up or Down for another."
        else -> "The channel stopped playing. Press Up or Down for another."
    }

    /** Decoder would not start (4001), failed while playing (4003), or was taken back (4006, DECODING_RESOURCES_RECLAIMED). */
    private val DECODER_TAKEN = setOf(4001, 4003, 4006)

    /** What the player says when a channel will not start. */
    fun failure(e: Throwable, provider: String? = null): String = when {
        e is ApiException.Http && e.code == "streams_busy" && provider != null ->
            "Every $provider stream is in use. Try a channel from another provider, or again when someone stops watching."
        e is ApiException.Http && e.code == "streams_busy" -> "Every live stream is in use. Try again when someone stops watching a channel."
        e is ApiException.Http && e.status == 404 -> "This channel is no longer available."
        e is ApiException.Unreachable -> "Cannot reach the server."
        else -> e.message ?: "This channel will not play."
    }
}
