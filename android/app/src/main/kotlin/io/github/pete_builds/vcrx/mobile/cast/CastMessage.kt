package io.github.pete_builds.vcrx.mobile.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

/**
 * One message between the phone and a Cast device: JSON [text] on a [namespace],
 * from one end's id to the other's. [text] is null when the device sent bytes
 * instead, which nothing here uses.
 */
data class CastMessage(val source: String, val destination: String, val namespace: String, val text: String?)

/**
 * The form of a [CastMessage] on the wire: a four-byte length, then the protocol
 * buffer CastMessage of Open Screen's cast_channel.proto (sources in docs/CAST.md).
 * Seven small fields, so they are written and read here rather than with a
 * library. What arrives is untrusted: every length is checked against what is
 * there, and anything else is an [IOException], which ends the connection.
 */
object CastWire {
    /** The longest message sent or read. */
    const val MAX_BYTES = 64 * 1024

    private const val VARINT = 0
    private const val FIXED64 = 1
    private const val BYTES = 2
    private const val FIXED32 = 5

    fun frame(message: CastMessage): ByteArray {
        val body = encode(message)
        if (body.size > MAX_BYTES) throw IOException("The message is too long for a Cast device")
        return byteArrayOf((body.size ushr 24).toByte(), (body.size ushr 16).toByte(), (body.size ushr 8).toByte(), body.size.toByte()) + body
    }

    /** The next message, waiting for it. Throws at the end of the connection too. */
    fun read(from: InputStream): CastMessage {
        val data = DataInputStream(from)
        val size = data.readInt()
        if (size !in 1..MAX_BYTES) throw IOException("The Cast device sent a message of $size bytes")
        return decode(ByteArray(size).also(data::readFully))
    }

    internal fun encode(message: CastMessage): ByteArray {
        val out = ByteArrayOutputStream()
        fun varint(value: Int) {
            var v = value
            while (v > 0x7f) {
                out.write((v and 0x7f) or 0x80)
                v = v ushr 7
            }
            out.write(v)
        }
        fun number(field: Int, value: Int) {
            varint(field shl 3 or VARINT)
            varint(value)
        }
        fun string(field: Int, value: String) {
            val bytes = value.toByteArray()
            varint(field shl 3 or BYTES)
            varint(bytes.size)
            out.write(bytes)
        }
        number(1, 0) // protocol_version CASTV2_1_0
        string(2, message.source)
        string(3, message.destination)
        string(4, message.namespace)
        number(5, 0) // payload_type STRING
        string(6, message.text.orEmpty())
        return out.toByteArray()
    }

    internal fun decode(body: ByteArray): CastMessage {
        var at = 0
        fun bad(): Nothing = throw IOException("The Cast device sent a message that cannot be read")
        fun varint(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                if (at >= body.size) bad()
                val b = body[at++].toInt()
                value = value or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return value
            }
            bad()
        }
        fun skip(count: Long): Int {
            if (count < 0 || count > body.size - at) bad()
            return at.also { at += count.toInt() }
        }
        val strings = arrayOfNulls<String>(7)
        var binary = false
        while (at < body.size) {
            val key = varint()
            val field = key ushr 3
            when ((key and 7).toInt()) {
                VARINT -> {
                    val value = varint()
                    if (field == 5L) binary = value != 0L
                    // A message cut into parts: never asked for, and half of one is no message.
                    if (field == 8L && value != 0L) bad()
                }
                BYTES -> {
                    val size = varint()
                    val from = skip(size)
                    if (field in 2L..4L || field == 6L) strings[field.toInt()] = String(body, from, size.toInt(), Charsets.UTF_8)
                }
                FIXED64 -> skip(8)
                FIXED32 -> skip(4)
                else -> bad()
            }
        }
        return CastMessage(strings[2] ?: bad(), strings[3] ?: bad(), strings[4] ?: bad(), strings[6].takeUnless { binary })
    }
}
