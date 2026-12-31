package io.github.pete_builds.vcrx.remote

import android.os.SystemClock
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.REMOTE_EVENTS
import io.github.pete_builds.vcrx.net.RemoteTransferRequest
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.remoteCommand
import io.github.pete_builds.vcrx.net.remoteDevices
import io.github.pete_builds.vcrx.net.remoteTransfer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** A command and when it was pressed, on this device's own clock. See [RemoteController.pressed]. */
class RemotePress internal constructor(internal val command: RemoteCommand, internal val at: Long) {
    /** The server may have it already, and then refuses a second copy. */
    @Volatile
    internal var sent = false
}

/**
 * The phone's side of the remote: the paired TVs as they are now, and commands to
 * them. [run] keeps [devices] fresh and is cancelled when the remote leaves the
 * screen. Every other call throws [ApiException], whose message can be shown.
 */
class RemoteController(private val api: ServerApi, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private val time = ServerClock(clock)
    private val current = MutableStateFlow<List<RemoteDevice>>(emptyList())
    private val connected = MutableStateFlow(false)
    private val link = RemoteLink({ api.events(REMOTE_EVENTS) }, { up ->
        connected.value = up
        if (!up) time.lost()
    })

    /** How many lists the stream has given. */
    private val lists = AtomicInteger()

    /** One lock per TV: a press goes once the one before it is answered, which keeps their order. */
    private val lanes = ConcurrentHashMap<Long, Mutex>()

    val devices: StateFlow<List<RemoteDevice>> get() = current

    /** False while the connection to the server is being made again. */
    val live: StateFlow<Boolean> get() = connected

    suspend fun run() = link.run { event ->
        when (event.name) {
            "devices" -> {
                val list = ApiJson.decodeFromString(RemoteDevices.serializer(), event.data)
                synchronized(lists) {
                    lists.incrementAndGet()
                    take(list)
                }
            }
            "ping" -> time.heard(ApiJson.decodeFromString(Ping.serializer(), event.data).now)
        }
    }

    fun retryNow() = link.retryNow()

    /** Asks once, for a screen that sends a title without showing the remote. */
    suspend fun refresh(): List<RemoteDevice> {
        val before = lists.get()
        val list = api.remoteDevices()
        synchronized(lists) {
            if (lists.get() != before) {
                time.heard(list.now) // the stream has given a newer list meanwhile
            } else {
                // With no stream open this is the newest word there is, a clock set back included.
                if (!connected.value) time.lost()
                take(list)
            }
        }
        return current.value
    }

    /** Expiry times mean nothing before the server has told the time. */
    private suspend fun learnTime() {
        if (!time.known) refresh()
    }

    private fun take(list: RemoteDevices) {
        time.heard(list.now)
        current.value = list.devices
    }

    /** Where a playback is now, for the position bar. */
    fun positionOf(playback: RemotePlayback): Long? = playback.positionAt(time.now())

    /**
     * Sends one press. [command] needs only its type and values, with the playback
     * it was meant for. One that waited more than five seconds for those before it
     * is dropped, not sent late. A screen that keeps a press waiting itself has it
     * [pressed] first.
     */
    suspend fun send(deviceId: Long, command: RemoteCommand) = send(deviceId, pressed(command))

    suspend fun send(deviceId: Long, press: RemotePress) {
        lanes.getOrPut(deviceId) { Mutex() }.withLock {
            if (tooOld(press)) return
            learnTime()
            if (tooOld(press)) return // the answer took its time
            val command = press.command.copy(expiresAt = time.at(press.at) + PRESS_MS)
            val again = press.sent
            press.sent = true
            once(command.expiresAt, mustAnswer = false, again) { api.remoteCommand(deviceId, command) }
        }
    }

    private fun tooOld(press: RemotePress) = clock() - press.at >= PRESS_MS

    /** [command] as pressed now: its five seconds begin here, not when it is sent. Sent twice, it is carried out once. */
    fun pressed(command: RemoteCommand) = RemotePress(command.copy(id = newId()), clock())

    /**
     * Starts a title on a TV and returns once it plays there. With no position the
     * TV resumes where its own profile left the title. To move playback from this
     * device, give its position and stop here only after this returns. [positionMs]
     * is asked when the title is sent, since what plays here goes on until then.
     * With [justThis] the TV starts nothing by itself before or after it.
     */
    suspend fun open(deviceId: Long, itemId: Long, justThis: Boolean = false, positionMs: () -> Long? = { null }) {
        learnTime()
        val command = RemoteCommand(RemoteType.OPEN, newId(), time.now() + OPEN_MS, itemId = itemId, positionMs = positionMs(), justThis = true.takeIf { justThis })
        once(command.expiresAt, mustAnswer = true) { api.remoteCommand(deviceId, command, only = PLAYS) }
    }

    /**
     * Moves a playback from one TV to another; the first stops only once the other
     * plays. False when the other plays and the first could not be stopped: say so,
     * it may still be playing.
     */
    suspend fun transfer(from: Long, playbackId: String, to: Long): Boolean {
        learnTime()
        val request = RemoteTransferRequest(newId(), time.now() + OPEN_MS, playbackId, to)
        return once(request.expiresAt, mustAnswer = true) { api.remoteTransfer(from, request).sourceStopped } ?: false
    }

    /**
     * Tries again after a lost connection until the command is too old. The server
     * refuses a second copy, so a copy it already has means the first arrived. For
     * a title being opened that is not enough: whether it plays is then unknown,
     * and nothing may stop on a guess.
     */
    private suspend fun <T> once(expiresAt: Long, mustAnswer: Boolean, sentBefore: Boolean = false, call: suspend () -> T): T? {
        var again = sentBefore
        while (true) {
            try {
                return call()
            } catch (e: ApiException) {
                if (again && e is ApiException.Http && e.code == "duplicate_command") {
                    if (mustAnswer) throw ApiException.Http(504, "no_answer", "The connection dropped before the TV answered.")
                    return null
                }
                if (e !is ApiException.Unreachable || time.now() + RETRY_MS >= expiresAt) throw e
            }
            again = true
            delay(RETRY_MS)
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    @Serializable
    private data class Ping(val now: Long)

    private companion object {
        const val PRESS_MS = 5_000L
        const val OPEN_MS = 20_000L
        const val RETRY_MS = 500L

        /** The answer to an open that says the title plays. */
        const val PLAYS = 204
    }
}
