package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.net.ApiJson
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** A Cast device on this computer, answering as the published documents describe. A test changes what it says. */
class FakeCastDevice(private val server: ServerSocket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())) : AutoCloseable {
    val port: Int get() = server.localPort

    /** Everything the phone sent, but its pings. */
    val got = LinkedBlockingQueue<CastMessage>()

    /** Answers a request itself, returning true, instead of the usual answer. */
    @Volatile var instead: (JsonObject) -> Boolean = { false }

    @Volatile var answersPings = true

    @Volatile var session = "s-1"

    @Volatile var running = false

    /** Its player is open, with nothing in it. */
    @Volatile var nothingOn = false

    /** The number of what it plays. */
    @Volatile var media = 7

    @Volatile private var volume = "0.5"

    /** Where the last load or move put it. */
    @Volatile private var place = "0"

    private val pongs = Semaphore(0)

    @Volatile private var phone = "*"

    @Volatile private var socket: Socket? = null

    fun connect(): Socket = Socket(InetAddress.getLoopbackAddress(), port)

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val s = server.accept()
                    socket = s
                    runCatching { while (true) answer(CastWire.read(s.getInputStream())) }
                }
            }
        }
    }

    private fun answer(m: CastMessage) {
        phone = m.source
        val body = ApiJson.parseToJsonElement(m.text!!) as JsonObject
        val type = body.text("type")
        if (type == "PING") {
            if (answersPings) say("""{"type":"PONG"}""", "tp.heartbeat")
            return
        }
        got += m
        if (type == "PONG") pongs.release()
        if (instead(body)) return
        val id = body["requestId"]?.toString() ?: return
        when (type) {
            "LAUNCH" -> { running = true; status(id) }
            "STOP" -> { running = false; status(id) }
            "GET_STATUS" -> if (m.destination == "receiver-0") status(id) else if (nothingOn) nothing(id) else playing("PLAYING", id)
            "SET_VOLUME" -> {
                volume = (body["volume"] as JsonObject).text("level")!!
                status(id)
            }
            "PAUSE" -> playing("PAUSED", id, at = place)
            else -> {
                body["currentTime"]?.let { place = it.toString() }
                playing("PLAYING", id, at = place)
            }
        }
    }

    fun status(id: String = "0", app: String = CastConnection.PLAYER_APP) {
        val apps = if (running) """{"appId":"$app","sessionId":"$session","transportId":"t-$session"}""" else ""
        say("""{"type":"RECEIVER_STATUS","requestId":$id,"status":{"applications":[$apps],"volume":{"level":$volume}}}""", "receiver")
    }

    fun playing(state: String, id: String = "0", at: String = "12.5", media: Int = this.media, reason: String? = null) {
        val why = reason?.let { ""","idleReason":"$it"""" }.orEmpty()
        say("""{"type":"MEDIA_STATUS","requestId":$id,"status":[{"mediaSessionId":$media,"playerState":"$state","currentTime":$at$why}]}""", "media", "t-$session")
    }

    private fun nothing(id: String) = say("""{"type":"MEDIA_STATUS","requestId":$id,"status":[]}""", "media", "t-$session")

    fun say(text: String, namespace: String, from: String = "receiver-0", to: String = phone) =
        raw(CastWire.frame(CastMessage(from, to, "urn:x-cast:com.google.cast.$namespace", text)))

    @Synchronized
    fun raw(bytes: ByteArray) = socket!!.getOutputStream().run {
        write(bytes)
        flush()
    }

    /** Returns once the phone has read everything said so far: it answers in order. */
    fun allRead() {
        say("""{"type":"PING"}""", "tp.heartbeat")
        if (!pongs.tryAcquire(20, TimeUnit.SECONDS)) throw AssertionError("the phone does not answer")
    }

    fun hangUp() = socket!!.close()

    /** The next message of [type] the phone sent. */
    fun next(type: String): Pair<CastMessage, JsonObject> {
        while (true) {
            val m = got.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("the phone never sent $type")
            val body = ApiJson.parseToJsonElement(m.text!!) as JsonObject
            if (body.text("type") == type) return m to body
        }
    }

    override fun close() {
        server.close()
        socket?.close()
    }

    companion object {
        fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.jsonPrimitive?.content
    }
}
