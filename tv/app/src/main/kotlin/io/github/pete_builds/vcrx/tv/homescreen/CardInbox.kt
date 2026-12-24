package io.github.pete_builds.vcrx.tv.homescreen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A card pressed on the home screen: whose it is, on which server, and the title. */
data class CardPress(val server: String, val userId: Long, val itemId: Long) {
    /** Whether this press may open its title now: only for the person and server it was published for. */
    fun opens(server: String, userId: Long) = this.server == server && this.userId == userId
}

/**
 * Holds a pressed card until the app may act on it. A press never goes around
 * "Who's watching?": when this TV asks every time, the card waits for a profile
 * to be chosen, and is dropped if the picker is left instead.
 */
class CardInbox {
    private data class Waiting(val press: CardPress, val pick: Boolean)

    private var waiting: Waiting? = null
    private val readyState = MutableStateFlow<CardPress?>(null)

    private val askingState = MutableStateFlow<CardPress?>(null)

    /** The press waiting for the picker, so the app can put the picker up. */
    val asking: StateFlow<CardPress?> = askingState.asStateFlow()

    /** The press that may be acted on now. */
    val ready: StateFlow<CardPress?> = readyState.asStateFlow()

    /** A start of the app: a card's [press], or null for any other start, which drops a waiting card. */
    fun press(press: CardPress?, signedIn: Boolean, alwaysAsk: Boolean, invited: Boolean) {
        waiting = if (press == null || !signedIn) null else Waiting(press, pick = alwaysAsk && !invited)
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

    fun take(): CardPress? = ready.value?.also {
        waiting = null
        publish()
    }

    private fun publish() {
        askingState.value = waiting?.takeIf { it.pick }?.press
        readyState.value = waiting?.takeUnless { it.pick }?.press
    }
}
