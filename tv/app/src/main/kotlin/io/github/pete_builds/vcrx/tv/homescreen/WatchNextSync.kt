package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the home screen's row is filled from. */
interface WatchNextSource {
    suspend fun me(): User

    suspend fun profiles(): List<Profile>

    /** Home's Continue Watching as this person sees it, empty when they took the row off Home. */
    suspend fun continueWatching(): List<Item>

    /** The picture itself, fetched by the app with its session; null when there is none. */
    suspend fun picture(itemId: Long, kind: String): ByteArray?
}

/** Our rows on the home screen, and what is remembered between runs. */
interface WatchNextScreen {
    /** Our rows, or null when they could not be read, which is not the same as none. */
    fun rows(): List<Published>?

    /** [picture] is new bytes for the card, or null to publish it without a new picture. */
    fun insert(card: Card, picture: ByteArray?)

    fun update(row: Published, card: Card, picture: ByteArray?)

    fun delete(row: Published)

    /** Every row and every picture file, whatever state they are in. */
    fun deleteAll()

    var dismissed: Map<String, Long>

    /** The session the rows were published for. */
    var publishedFor: String?
}

/**
 * Keeps the Watch Next row in step with the profile this TV is signed in as.
 * [session] marks that session and the server it is on, or is null when signed
 * out; anything published for another one is taken down before anything else.
 */
class WatchNextSync(
    private val session: () -> String?,
    private val server: () -> String,
    private val source: WatchNextSource,
    private val screen: WatchNextScreen,
    private val now: () -> Long,
) {
    private val running = Mutex()
    private val writing = Any()
    private var cleared = 0
    /** Set by each ask and taken by whoever runs next. */
    private val needed = AtomicBoolean()

    /** Takes everything off the home screen now; a sync under way publishes nothing after this. */
    fun clear() = synchronized(writing) {
        cleared++
        // Unreadable rows leave the memory as it was; they come down all the same.
        screen.rows()?.let { screen.dismissed = WatchNextRules.keepDismissals(it, screen.dismissed) }
        screen.deleteAll()
        screen.publishedFor = null
    }

    suspend fun sync() {
        needed.set(true)
        running.withLock {
            // Asks that piled up behind a run are answered by one more, not one each.
            if (!needed.getAndSet(false)) return@withLock
            try {
                bringUpToDate()
            } catch (e: CancellationException) {
                // Stopped half way: whoever waits still has it to do.
                needed.set(true)
                throw e
            }
        }
    }

    private suspend fun bringUpToDate() {
        val mine = session()
        if (mine == null || screen.publishedFor.let { it != null && it != mine }) clear()
        if (mine == null) return
        val started = synchronized(writing) { cleared }
        try {
            val me = source.me()
            if (!RoomRules.allowed(me, RoomRules.household(me, source::profiles))) {
                clear()
                return
            }
            val row = source.continueWatching()
            // Writing without knowing what is there would double every card.
            val published = screen.rows() ?: return
            val cards = WatchNextRules.cards(row, server(), me.id, published, now())
            val plan = WatchNextRules.plan(cards, published, screen.dismissed)
            // Fetched before anything is written, so clear() never waits for the network.
            val needy = plan.insert + plan.update.filter { WatchNextRules.needsPicture(it.first, it.second) }.map { it.second }
            val pictures = needy.mapNotNull { card ->
                val bytes = card.art?.let { source.picture(card.itemId, it) }
                bytes?.let { card.key to it }
            }.toMap()
            synchronized(writing) {
                if (cleared != started || session() != mine) return
                // Marked first: rows half written by a process that dies are still known to be this session's.
                screen.publishedFor = mine
                screen.dismissed = plan.dismissed
                plan.delete.forEach(screen::delete)
                plan.update.forEach { (old, card) -> screen.update(old, card, pictures[card.key]) }
                plan.insert.forEach { screen.insert(it, pictures[it.key]) }
            }
        } catch (e: ApiException) {
            // Out of reach: what is there was published for this same session, so it
            // stays. A refused session has already cleared it (see AppGraph).
        }
    }
}
