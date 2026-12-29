package io.github.pete_builds.vcrx.tv.ui.browse

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Sends IPTV favourite changes to the server: one write per channel at a time,
 * and holds of OK that come while one is in flight fold into the newest state,
 * sent once it lands. Run on one thread (the ViewModel's main scope).
 */
class FavouriteWrites(
    private val scope: CoroutineScope,
    private val send: suspend (channelId: Long, on: Boolean) -> Unit,
    /** The server refused the newest state for a channel: put the screen back to [on], the last state it confirmed. */
    private val failed: (channelId: Long, on: Boolean) -> Unit,
    /** No write is on its way any more. */
    private val idle: () -> Unit = {},
) {
    private val wanted = HashMap<Long, Boolean>()
    private val writing = HashSet<Long>()
    private var edits = 0

    /** What a reload of the favourites list saw when it started: see [current]. */
    data class Mark(val edits: Int, val idle: Boolean)

    fun mark(): Mark = Mark(edits, writing.isEmpty())

    /** Whether no write is on its way. */
    val isIdle: Boolean get() = writing.isEmpty()

    /**
     * Whether a favourites list fetched since [start] may replace the screen's:
     * no change was made since and none was on its way, so the server's answer
     * cannot predate one.
     */
    fun current(start: Mark): Boolean = start.idle && start.edits == edits && writing.isEmpty()

    /** The channel should now be a favourite ([on]) or not; it was the opposite until now. */
    fun set(channelId: Long, on: Boolean) {
        edits++
        wanted[channelId] = on
        if (!writing.add(channelId)) return
        scope.launch {
            var stored = !on
            try {
                while (true) {
                    val want = wanted[channelId] ?: break
                    val ok = try {
                        send(channelId, want)
                        stored = want
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    // Held again meanwhile: send the newest, if it differs.
                    if (wanted[channelId] != want) continue
                    wanted.remove(channelId)
                    if (!ok && stored != want) failed(channelId, stored)
                }
            } finally {
                writing.remove(channelId)
                if (writing.isEmpty()) idle()
            }
        }
    }
}
