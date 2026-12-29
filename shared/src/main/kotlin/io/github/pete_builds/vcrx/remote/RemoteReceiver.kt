package io.github.pete_builds.vcrx.remote

import android.os.SystemClock
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.TV_EVENTS
import io.github.pete_builds.vcrx.net.tvReport
import io.github.pete_builds.vcrx.net.tvResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the TV app does for the remote. Called on the dispatcher [RemoteReceiver.run] runs on. */
interface RemoteTarget {
    /** What the TV is doing now, to be sent to the phones: a command that follows is about this. */
    fun status(): TvStatus

    /** The [TvPlayback.id] of what plays now, null when nothing does. */
    val playbackId: String?

    /** Carries out one command that is still in time and about what plays now. */
    fun obey(command: RemoteCommand)

    /**
     * Starts a title and returns true once its picture is up, false when it cannot
     * play. It is cancelled when its time is up, another title is sent or the
     * connection is lost, and must then not start: the phone was told that it did
     * not, and plays on. With [justThis] nothing may start by itself before or after it.
     */
    suspend fun open(itemId: Long, positionMs: Long?, justThis: Boolean): Boolean
}

/**
 * The TV's side of the remote. While [run] runs, paired phones can control this TV:
 * run it while the app is in front and remote control is on. Commands come in order.
 */
class RemoteReceiver(
    private val api: ServerApi,
    private val target: RemoteTarget,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val time = ServerClock(clock)
    private val paired = MutableStateFlow<List<RemotePhone>>(emptyList())
    private val connected = MutableStateFlow(false)
    private val link = RemoteLink({ api.events(TV_EVENTS) }, { up ->
        connected.value = up
        if (!up) {
            time.lost()
            reports?.cancel()
            opening?.cancel()
        }
    })
    private var reports: Job? = null
    private var opening: Job? = null
    private val change = Channel<Unit>(Channel.CONFLATED)

    val phones: StateFlow<List<RemotePhone>> get() = paired

    /** True while the server can reach this TV. A pairing code needs a new one after it was false. */
    val live: StateFlow<Boolean> get() = connected

    /** Something [RemoteTarget.status] says has changed: tell the phones. */
    fun changed() {
        change.trySend(Unit)
    }

    /** Another person or server: the phones of the last one are not theirs to see. */
    fun forget() {
        paired.value = emptyList()
    }

    fun retryNow() = link.retryNow()

    suspend fun run() = coroutineScope {
        link.run { event ->
            when (event.name) {
                "hello" -> {
                    val hello = ApiJson.decodeFromString(Hello.serializer(), event.data)
                    time.heard(hello.now)
                    paired.value = hello.phones
                    reports?.cancel()
                    reports = launch { report(hello) }
                }
                "phones" -> paired.value = ApiJson.decodeFromString(Phones.serializer(), event.data).phones
                "ping" -> time.heard(ApiJson.decodeFromString(Ping.serializer(), event.data).now)
                "command" -> {
                    val command = ApiJson.decodeFromString(RemoteCommand.serializer(), event.data)
                    when {
                        time.now() >= command.expiresAt -> Unit
                        command.type == RemoteType.OPEN -> {
                            // The one before lets go of the player first.
                            opening?.cancelAndJoin()
                            opening = open(command)
                        }
                        command.playbackId == null || command.playbackId == target.playbackId -> target.obey(command)
                    }
                }
            }
        }
    }

    /**
     * In a job of its own, so a pause or a stop does not wait for a slow start,
     * and begun at once, so the press that came after it is not carried out first.
     */
    private fun CoroutineScope.open(command: RemoteCommand) = launch(start = CoroutineStart.UNDISPATCHED) {
        val itemId = command.itemId ?: return@launch
        val ok = withTimeoutOrNull(command.expiresAt - time.now()) { target.open(itemId, command.positionMs, command.justThis == true) } ?: false
        try {
            api.tvResult(command.id, ok)
        } catch (_: ApiException) {
            // The phone is told there was no answer, and what plays shows in the next report.
        }
        changed()
    }

    /** Reports at once, on every change, and often enough that the server knows the TV is there. */
    private suspend fun report(hello: Hello) {
        var seq = 0L
        while (true) {
            val sent = clock()
            var wait = hello.reportEveryMs
            try {
                api.tvReport(hello.connection, ++seq, target.status())
            } catch (e: ApiException) {
                // This connection is over, and the next hello reports afresh. A sign-in
                // that is over ends the stream itself; one the server no longer knows
                // may look open here until its silence is noticed.
                if (e is ApiException.Unauthorized) return
                if (e is ApiException.Http && e.code == "not_connected") return link.reopen()
                wait = RETRY_MS + clock() - sent
            }
            delay(MIN_GAP_MS)
            // From when the last one was sent: a slow answer must not make the next one late.
            withTimeoutOrNull(sent + wait - clock()) { change.receive() }
        }
    }

    @Serializable
    private data class Hello(
        val connection: String,
        val now: Long,
        @SerialName("report_every_ms") val reportEveryMs: Long = 15_000,
        val phones: List<RemotePhone> = emptyList(),
    )

    @Serializable
    private data class Phones(val phones: List<RemotePhone> = emptyList())

    @Serializable
    private data class Ping(val now: Long)

    private companion object {
        const val MIN_GAP_MS = 250L
        const val RETRY_MS = 2_000L
    }
}
