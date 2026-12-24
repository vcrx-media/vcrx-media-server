package io.github.pete_builds.vcrx.tv.homescreen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A card pressed on the home screen: whose it is, on which server, and the title. */
data class CardPress(val server: String, val userId: Long, val itemId: Long) {
    /** Whether this press may open its title now: only for the person and server it was published for. */
    fun opens(server: String, userId: Long) = this.server == server && this.userId == userId
}

/** A press as the inbox hands it on. [id] tells two presses of one card apart. */
data class Arrival(val id: Long, val press: CardPress)

/**
 * Holds a pressed card until the app may act on it. A press never goes around
 * "Who's watching?": when this TV asks every time, the card waits for a profile
 * to be chosen, and is dropped if the picker is left instead. A press nobody
 * acted on within [STALE_MS] is dropped too, so it cannot open a title later.
 */
class CardInbox(private val now: () -> Long) {
    private data class Waiting(val arrival: Arrival, val pick: Boolean, val at: Long)

    private var waiting: Waiting? = null
    private var count = 0L
    private val readyState = MutableStateFlow<Arrival?>(null)
    private val askingState = MutableStateFlow<Arrival?>(null)

    /** The press waiting for the picker, so the app can put the picker up. */
    val asking: StateFlow<Arrival?> = askingState.asStateFlow()

    /** The press that may be acted on now. */
    val ready: StateFlow<Arrival?> = readyState.asStateFlow()

    /** A start of the app: a card's [press], or null for any other start, which drops a waiting card. */
    fun press(press: CardPress?, signedIn: Boolean, alwaysAsk: Boolean, invited: Boolean) {
        waiting = if (press == null || !signedIn) null else Waiting(Arrival(++count, press), alwaysAsk && !invited, now())
        publish()
    }

    /** A profile was chosen on the picker. */
    fun picked() {
        waiting = waiting?.copy(pick = false)
        publish()
    }

    /** The picker was left without choosing. */
    fun pickerLeft() {
        if (waiting?.pick == true) waiting = null
        publish()
    }

    /** The press to act on, once: null when there is none, it still waits for the picker, or it is stale. */
    fun take(): CardPress? {
        publish()
        val press = ready.value?.press ?: return null
        waiting = null
        publish()
        return press
    }

    private fun publish() {
        waiting = waiting?.takeIf { now() - it.at <= STALE_MS }
        askingState.value = waiting?.takeIf { it.pick }?.arrival
        readyState.value = waiting?.takeUnless { it.pick }?.arrival
    }

    companion object {
        /** Long enough to pick a profile and type its PIN. */
        const val STALE_MS = 2 * 60_000L
    }
}
