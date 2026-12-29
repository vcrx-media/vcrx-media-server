package io.github.pete_builds.vcrx.mobile.cast

import android.annotation.SuppressLint
import io.github.pete_builds.vcrx.net.ApiJson
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** How far a connection has come, for saying where one failed. */
enum class CastStep {
    /** Reaching the address. */
    Reach,

    /** Making the connection private (TLS). */
    Secure,

    /** The first question, which a device that refuses this phone does not answer. */
    Ask,

    /** Opening the player. */
    Open,

    /** The player is open. */
    Play,
}

/** Told what is sent and received: kinds of messages only, never an address or a ticket. */
fun interface CastTrace {
    fun on(step: CastStep, what: String)
}

/**
 * A [CastDevice] over the network: the Cast protocol, spoken directly (sources and
 * known risks in docs/CAST.md). It opens Google's default player on the device,
 * plays there, and follows that one player only.
 *
 * The device is not trusted. It may be anything on the home network that answers
 * on the port, so messages are limited in size, a silent device is given up, only
 * the fields used are read, and none of it can do more than end this connection.
 */
class CastConnection private constructor(
    private val socket: Socket,
    private val clock: () -> Long,
    private val times: Times,
    private val trace: CastTrace,
) : CastDevice {
    /** How long to wait; a test waits less. */
    data class Times(val answerMs: Long = 10_000, val openMs: Long = 30_000, val pingMs: Long = 5_000, val silenceMs: Int = 15_000)

    private val current = MutableStateFlow(CastState())
    override val state: StateFlow<CastState> = current.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writing = Mutex()
    private val ids = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()

    /** The player opened on the device: its session and the address of its messages. */
    private data class Player(val session: String, val transport: String)

    @Volatile private var player: Player? = null

    @Volatile private var opened = CompletableDeferred<Player>()

    @Volatile private var media: Int? = null

    /** The load the device has not answered yet. Until it does, what it says is still about the film before. */
    @Volatile private var loading: Int? = null

    @Volatile private var step = CastStep.Ask

    /** Identifies this phone to the player among other senders. */
    private val sender = "sender-" + Random.nextInt(1, 1_000_000)

    private fun start() {
        scope.launch { readAll() }
        scope.launch {
            while (true) {
                delay(times.pingMs)
                runCatching { send(DEVICE, HEARTBEAT) { put("type", "PING") } }
            }
        }
    }

    /** Opens the player, or takes up the one [session] left running on the device. */
    private suspend fun open(session: String?) {
        send(DEVICE, CONNECTION) { put("type", "CONNECT") }
        val status = ask(DEVICE, RECEIVER) { put("type", "GET_STATUS") }
        if (session != null) {
            val left = players(status).firstOrNull { it.session == session } ?: throw CastException("The Cast device has stopped playing.", gone = true)
            follow(left)
            ask(left.transport, MEDIA) { put("type", "GET_STATUS") }
            // The player is still open, but what it played is over: there is nothing to take up.
            if (current.value.phase == CastState.Phase.Connecting) throw CastException("The Cast device has stopped playing.", gone = true)
            return
        }
        opened = CompletableDeferred()
        step = CastStep.Open
        val answer = ask(DEVICE, RECEIVER, times.openMs) {
            put("type", "LAUNCH")
            put("appId", PLAYER_APP)
        }
        // The answer may come before the player is ready, which a later status then says.
        val ready = players(answer).firstOrNull() ?: withTimeoutOrNull(times.openMs) { opened.await() }
            ?: throw CastException("The Cast device did not open its player. It needs the internet for that.")
        follow(ready)
        current.update { it.copy(phase = CastState.Phase.Ready) }
    }

    private suspend fun follow(ready: Player) {
        player = ready
        step = CastStep.Play
        send(ready.transport, CONNECTION) { put("type", "CONNECT") }
    }

    override val session: String? get() = player?.session

    override suspend fun load(media: CastMedia) {
        val request = ids.incrementAndGet()
        loading = request
        this.media = null
        current.update { CastState(CastState.Phase.Buffering, media.positionMs, clock(), media.durationMs, volume = it.volume) }
        try {
            command("LOAD", needsMedia = false, request) {
                put("media", media.information())
                put("autoplay", true)
                put("currentTime", media.positionMs / 1000.0)
            }
        } finally {
            if (loading == request) loading = null
        }
    }

    override suspend fun play() = command("PLAY")

    override suspend fun pause() = command("PAUSE")

    override suspend fun seek(positionMs: Long) = command("SEEK") { put("currentTime", positionMs.coerceAtLeast(0) / 1000.0) }

    override suspend fun showSubtitle(id: Int?) = command("EDIT_TRACKS_INFO") { putJsonArray("activeTrackIds") { id?.let { add(it) } } }

    override suspend fun setVolume(level: Double) {
        ask(DEVICE, RECEIVER) {
            put("type", "SET_VOLUME")
            putJsonObject("volume") { put("level", level.coerceIn(0.0, 1.0)) }
        }
    }

    override suspend fun stop() {
        val p = player ?: return
        try {
            ask(DEVICE, RECEIVER) {
                put("type", "STOP")
                put("sessionId", p.session)
            }
        } catch (e: CastException) {
            // The device may close the player before it answers.
            if (current.value.phase != CastState.Phase.Stopped) throw e
        }
        end(CastState.Phase.Stopped)
    }

    override fun close() {
        scope.cancel()
        // Closing a TLS socket writes to it, which Android refuses on the main thread.
        Thread { runCatching { socket.close() } }.start()
        failWaiting(CastException(GONE))
    }

    private suspend fun command(type: String, needsMedia: Boolean = true, request: Int = ids.incrementAndGet(), fields: JsonObjectBuilder.() -> Unit = {}) {
        val p = player ?: throw CastException(GONE)
        val session = media
        if (needsMedia && session == null) throw CastException("The Cast device is not playing anything.")
        ask(p.transport, MEDIA, id = request) {
            put("type", type)
            if (needsMedia) put("mediaSessionId", session)
            fields()
        }
    }

    private suspend fun ask(to: String, namespace: String, waitMs: Long = times.answerMs, id: Int = ids.incrementAndGet(), fields: JsonObjectBuilder.() -> Unit): JsonObject {
        if (current.value.phase.over) throw CastException(current.value.message ?: GONE)
        val answer = CompletableDeferred<JsonObject>()
        waiting[id] = answer
        try {
            send(to, namespace) {
                put("requestId", id)
                fields()
            }
            return withTimeoutOrNull(waitMs) { answer.await() } ?: throw CastException("The Cast device did not answer.")
        } finally {
            waiting.remove(id)
        }
    }

    private suspend fun send(to: String, namespace: String, fields: JsonObjectBuilder.() -> Unit) = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject(fields)
            val bytes = CastWire.frame(CastMessage(sender, to, namespace, body.toString()))
            writing.withLock {
                socket.getOutputStream().run {
                    write(bytes)
                    flush()
                }
            }
            tell("sent", namespace, body)
        } catch (e: IOException) {
            throw CastException(GONE, e)
        }
    }

    private suspend fun readAll() {
        try {
            val from = socket.getInputStream().buffered()
            while (true) handle(CastWire.read(from))
        } catch (e: IOException) {
            trace.on(step, if (e is SocketTimeoutException) "the device fell silent" else "the connection ended")
            end(CastState.Phase.Lost, GONE)
        }
    }

    private suspend fun handle(message: CastMessage) {
        val text = message.text
        if (text == null) {
            tell("got", message.namespace, null)
            return
        }
        if (message.destination != sender && message.destination != "*") return
        val body = try {
            ApiJson.parseToJsonElement(text) as? JsonObject ?: return
        } catch (_: SerializationException) {
            return
        }
        tell("got", message.namespace, body)
        // The published documents name the answers' kind both ways.
        val type = body.text("type") ?: body.text("responseType") ?: return
        when (message.namespace) {
            HEARTBEAT -> if (type == "PING") runCatching { send(message.source, HEARTBEAT) { put("type", "PONG") } }
            CONNECTION -> if (type == "CLOSE") {
                when (message.source) {
                    DEVICE -> end(CastState.Phase.Lost, GONE)
                    player?.transport -> end(CastState.Phase.Stopped)
                }
            }
            RECEIVER -> if (message.source == DEVICE) receiver(type, body)
            MEDIA -> if (message.source == player?.transport) media(type, body)
        }
        val id = (body["requestId"] as? JsonPrimitive)?.intOrNull ?: return
        val asked = waiting[id] ?: return
        when (type) {
            "RECEIVER_STATUS", "MEDIA_STATUS" -> asked.complete(body)
            "LAUNCH_ERROR" -> asked.completeExceptionally(CastException("The Cast device could not open its player. It needs the internet for that."))
            "LOAD_FAILED" -> asked.completeExceptionally(CastException(CANNOT_PLAY))
            "LOAD_CANCELLED" -> asked.completeExceptionally(CastException("Something else was sent to the Cast device."))
            "INVALID_REQUEST", "INVALID_PLAYER_STATE" -> asked.completeExceptionally(CastException("The Cast device refused that."))
        }
    }

    private fun receiver(type: String, body: JsonObject) {
        if (type != "RECEIVER_STATUS") return
        val status = body["status"] as? JsonObject ?: return
        ((status["volume"] as? JsonObject)?.number("level"))?.let { level -> current.update { it.copy(volume = level.coerceIn(0.0, 1.0)) } }
        val running = players(body)
        running.firstOrNull()?.let { opened.complete(it) }
        // Another app or another phone's player took the device.
        val ours = player
        if (ours != null && "applications" in status && running.none { it.session == ours.session }) end(CastState.Phase.Stopped)
    }

    private fun players(body: JsonObject): List<Player> {
        val apps = (body["status"] as? JsonObject)?.get("applications") as? JsonArray ?: return emptyList()
        return apps.filterIsInstance<JsonObject>().filter { it.text("appId") == PLAYER_APP }.mapNotNull {
            Player(it.text("sessionId") ?: return@mapNotNull null, it.text("transportId") ?: return@mapNotNull null)
        }
    }

    private fun media(type: String, body: JsonObject) {
        val answers = (body["requestId"] as? JsonPrimitive)?.intOrNull
        fun isOfTheFilmBefore() = loading.let { it != null && it != answers }
        if (isOfTheFilmBefore()) return
        if (type == "LOAD_FAILED") current.update { it.copy(phase = CastState.Phase.Failed, message = CANNOT_PLAY) }
        if (type != "MEDIA_STATUS") return
        val status = (body["status"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
        val id = (status["mediaSessionId"] as? JsonPrimitive)?.intOrNull ?: return
        val idle = status.text("playerState") == "IDLE"
        // The end of what played before this is not the end of this.
        if (idle && id != media) return
        media = id
        val phase = when (status.text("playerState")) {
            "PLAYING" -> CastState.Phase.Playing
            "PAUSED" -> CastState.Phase.Paused
            "BUFFERING", "LOADING" -> CastState.Phase.Buffering
            "IDLE" -> when (status.text("idleReason")) {
                "FINISHED" -> CastState.Phase.Finished
                "ERROR" -> CastState.Phase.Failed
                "CANCELLED" -> CastState.Phase.Ready
                // INTERRUPTED: the next film is on its way.
                else -> return
            }
            else -> return
        }
        current.update {
            // Asked again here: a load may have begun since, and its state must not be written over.
            if (isOfTheFilmBefore()) return
            it.copy(
                phase = phase,
                // At an end the place is where it last was: a device then says 0.
                positionMs = status.number("currentTime")?.takeIf { !idle }?.let(::milliseconds) ?: it.positionAt(clock()),
                atMs = clock(),
                saidDurationMs = (status["media"] as? JsonObject)?.number("duration")?.let(::milliseconds) ?: it.saidDurationMs,
                message = if (phase == CastState.Phase.Failed) CANNOT_PLAY else null,
            )
        }
    }

    private fun end(phase: CastState.Phase, message: String? = null) {
        current.update {
            if (it.phase.over) it else it.copy(phase = phase, positionMs = it.positionAt(clock()), atMs = clock(), message = message)
        }
        close()
    }

    /** The kind of a message, and the reason it gives. A device's words are cut to plain letters. */
    private fun tell(way: String, namespace: String, body: JsonObject?) {
        if (namespace == HEARTBEAT) return
        val words = if (body == null) listOf("bytes") else listOfNotNull(body.text("type") ?: body.text("responseType"), body.text("reason"))
        trace.on(step, (listOf(way) + words + "on" + namespace.substringAfterLast('.')).joinToString(" ") { w -> w.filter { it.isLetterOrDigit() || it == '_' }.take(40) })
    }

    private fun failWaiting(why: CastException) = waiting.values.forEach { it.completeExceptionally(why) }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.take(MAX_TEXT)

    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    private fun milliseconds(seconds: Double): Long = (seconds.coerceIn(0.0, MAX_SECONDS) * 1000).roundToLong()

    companion object {
        /** Google's default media receiver, which needs no registration. */
        const val PLAYER_APP = "CC1AD845"

        private const val DEVICE = "receiver-0"
        private const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        private const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
        private const val MEDIA = "urn:x-cast:com.google.cast.media"

        private const val GONE = "The connection to the Cast device was lost."
        private const val CANNOT_PLAY = "The Cast device could not play this."
        private const val CONNECT_MS = 5_000
        private const val MAX_TEXT = 200
        private const val MAX_SECONDS = 1_000_000.0

        /** Opens the player on [device]. Throws [CastException] when that does not work. */
        suspend fun open(device: FoundCastDevice, trace: CastTrace = CastTrace { _, _ -> }, clock: () -> Long): CastConnection = connect(device, null, trace, clock)

        /** Takes up the player [session] this phone opened on [device] before it lost the connection. */
        suspend fun rejoin(device: FoundCastDevice, session: String, clock: () -> Long): CastConnection = connect(device, session, { _, _ -> }, clock)

        private suspend fun connect(device: FoundCastDevice, session: String?, trace: CastTrace, clock: () -> Long): CastConnection {
            // Checked again here: the phone may be on another network since it was found.
            if (!FoundCastDevices.mayConnect(device.host)) throw CastException("That Cast device is not on your home network.")
            return over(clock, session, trace = trace) { secure(device.host, device.port, trace) }
        }

        /** For tests too, with any [socket]. */
        internal suspend fun over(
            clock: () -> Long,
            session: String? = null,
            times: Times = Times(),
            trace: CastTrace = CastTrace { _, _ -> },
            socket: () -> Socket,
        ): CastConnection {
            // Kept from the moment it is made: a cancel in between drops what the block returns.
            var made: Socket? = null
            var done = false
            try {
                withContext(Dispatchers.IO) {
                    try {
                        socket().also { made = it }.soTimeout = times.silenceMs
                    } catch (e: IOException) {
                        throw CastException("The Cast device could not be reached.", e)
                    }
                }
                val connection = CastConnection(made!!, clock, times, trace)
                try {
                    connection.start()
                    connection.open(session)
                    done = true
                    return connection
                } finally {
                    if (!done) connection.close()
                }
            } finally {
                if (!done) withContext(NonCancellable + Dispatchers.IO) { runCatching { made?.close() } }
            }
        }

        /**
         * A Cast device shows a certificate it signed itself, so there is nothing to check
         * it against: the connection is private from others, but does not prove which device
         * answered (docs/SECURITY-AND-PRIVACY.md). This trust is for this socket only.
         */
        internal fun secure(host: String, port: Int, trace: CastTrace = CastTrace { _, _ -> }): Socket {
            val plain = Socket()
            try {
                trace.on(CastStep.Reach, "connecting")
                plain.connect(InetSocketAddress(host, port), CONNECT_MS)
                trace.on(CastStep.Secure, "reached")
                plain.soTimeout = CONNECT_MS
                val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnyDevice), null) }
                return (context.socketFactory.createSocket(plain, host, port, true) as javax.net.ssl.SSLSocket).apply { startHandshake() }
            } catch (e: IOException) {
                plain.close()
                throw e
            }
        }

        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        private object AnyDevice : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }
}
