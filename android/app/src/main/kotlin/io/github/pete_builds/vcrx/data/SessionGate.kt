package io.github.pete_builds.vcrx.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which session the app acts for, as a number that moves on at every sign-in,
 * profile switch and sign-out. A refresh notes it before asking the server and
 * publishes what it learnt (who this is, whether a kid) only if it is still
 * the same session, so an answer about the previous person can never land
 * after a switch (a slow refresh for an adult must not mark a kid an adult).
 * Within one session the refresh that began last wins: an older answer that
 * arrives after a newer one (no cap, then a cap) is dropped (#187).
 * Players watch [generation] to stop what the previous session was playing.
 */
class SessionGate {
    private val gen = MutableStateFlow(0L)
    val generation: StateFlow<Long> = gen.asStateFlow()

    /** One refresh: the session it began in, and its place in line. */
    data class Ticket(val session: Long, val number: Long)

    private var issued = 0L
    private var published = 0L
    private var failed = 0L

    /** Taken before asking the server. */
    @Synchronized
    fun begin(): Ticket = Ticket(gen.value, ++issued)

    fun isCurrentSession(ticket: Ticket): Boolean = gen.value == ticket.session

    /** A new session: every refresh started before this is stale. */
    @Synchronized
    fun bump() {
        gen.value = gen.value + 1
    }

    /** Runs [write] and returns true when [ticket] is of the current session and no later one has published; otherwise does nothing. */
    @Synchronized
    fun publish(ticket: Ticket, write: () -> Unit): Boolean {
        if (gen.value != ticket.session || ticket.number < published) return false
        published = ticket.number
        write()
        return true
    }

    /**
     * For a refresh that failed: runs [write] under the same rule as
     * [publish], but learnt nothing about who this is, so an answer still on
     * its way from an earlier refresh may land after it. An earlier failure may not.
     */
    @Synchronized
    fun publishFailure(ticket: Ticket, write: () -> Unit) {
        if (gen.value != ticket.session || ticket.number < maxOf(published, failed)) return
        failed = ticket.number
        write()
    }
}
