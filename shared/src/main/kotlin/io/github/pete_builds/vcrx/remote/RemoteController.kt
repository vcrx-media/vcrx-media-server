package io.github.pete_builds.vcrx.remote

import android.os.SystemClock
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.REMOTE_EVENTS
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.remoteCommand
import io.github.pete_builds.vcrx.net.remoteDevices
import io.github.pete_builds.vcrx.net.remoteTransfer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/**
 * The phone's side of the remote: the paired TVs as they are now, and commands to
 * them. [run] keeps [devices] fresh and is cancelled when the remote leaves the
 * screen. Every other call throws [ApiException], whose message can be shown.
 */
class RemoteController(private val api: ServerApi, clock: () -> Long = SystemClock::elapsedRealtime) {
    private val time = ServerClock(clock)
    private val current = MutableStateFlow<List<RemoteDevice>>(emptyList())
    private val connected = MutableStateFlow(false)
    private val link = RemoteLink({ api.events(REMOTE_EVENTS) }, { up ->
        connected.value = up
        if (!up) time.lost()
    })

    /** One lock per TV: a press goes once the one before it is answered, which keeps their order. */
    private val lanes = ConcurrentHashMap<Long, Mutex>()

    val devices: StateFlow<List<RemoteDevice>> get() = current

    /** False while the connection to the server is being made again. */
    val live: StateFlow<Boolean> get() = connected

    suspend fun run() = link.run { event ->
        when (event.name) {
            "devices" -> take(ApiJson.decodeFromString(RemoteDevices.serializer(), event.data))
            "ping" -> time.heard(ApiJson.decodeFromString(Ping.serializer(), event.data).now)
        }
    }

    fun retryNow() = link.retryNow()

    /** Asks once, for a screen that sends a title without showing the remote. */
    suspend fun refresh(): List<RemoteDevice> {
        take(api.remoteDevices())
        return current.value
    }

    private fun take(list: RemoteDevices) {
        time.heard(list.now)
        current.value = list.devices
    }

    /** Where a playback is now, for the position bar. */
    fun positionOf(playback: RemotePlayback): Long? = playback.positionAt(time.now())

    /**
     * Sends one press. [command] needs only its type and values. One that waited
     * more than five seconds for those before it is dropped, not sent late. A
     * screen that keeps a press waiting itself has it [pressed] first.
     */
    suspend fun send(deviceId: Long, command: RemoteCommand) {
        val stamped = if (command.id.isEmpty()) pressed(command) else command
        lanes.getOrPut(deviceId) { Mutex() }.withLock {
            if (time.now() >= stamped.expiresAt) return
            once(stamped.expiresAt, mustAnswer = false) { api.remoteCommand(deviceId, stamped) }
        }
    }

    /** [command] as pressed now: its five seconds begin here, not when it is sent. */
    fun pressed(command: RemoteCommand): RemoteCommand = command.copy(id = newId(), expiresAt = time.now() + PRESS_MS)

    /**
     * Starts a title on a TV and returns once it plays there. With no position the
     * TV resumes where its own profile left the title. To move playback from this
     * device, pass its position and stop here only after this returns.
     */
    suspend fun open(deviceId: Long, itemId: Long, positionMs: Long? = null) {
        val command = RemoteCommand(RemoteType.OPEN, newId(), time.now() + OPEN_MS, itemId = itemId, positionMs = positionMs)
        once(command.expiresAt, mustAnswer = true) { api.remoteCommand(deviceId, command) }
    }

    /** Moves a playback from one TV to another; the first stops only once the other plays. */
    suspend fun transfer(from: Long, playbackId: String, to: Long) {
        val id = newId()
        val expires = time.now() + OPEN_MS
        once(expires, mustAnswer = true) { api.remoteTransfer(from, id, expires, playbackId, to) }
    }

    /**
     * Tries again after a lost connection until the command is too old. The server
     * refuses a second copy, so a copy it already has means the first arrived. For
     * a title being opened that is not enough: whether it plays is then unknown,
     * and nothing may stop on a guess.
     */
    private suspend fun once(expiresAt: Long, mustAnswer: Boolean, call: suspend () -> Unit) {
        var again = false
        while (true) {
            try {
                return call()
            } catch (e: ApiException) {
                if (again && e is ApiException.Http && e.code == "duplicate_command") {
                    if (mustAnswer) throw ApiException.Http(504, "no_answer", "The connection dropped before the TV answered.")
                    return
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
    }
}
