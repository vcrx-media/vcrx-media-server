package io.github.pete_builds.vcrx.mobile.cast

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CastWireTest {
    private val message = CastMessage("a", "b", "n", "{}")

    /** Worked out by hand from cast_channel.proto: field number times eight, plus the kind, before each value. */
    private val bytes = bytes(0x08, 0, 0x12, 1, 'a'.code, 0x1a, 1, 'b'.code, 0x22, 1, 'n'.code, 0x28, 0, 0x32, 2, '{'.code, '}'.code)

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun aMessageIsWrittenAsThePublishedFormatSays() {
        assertArrayEquals(bytes, CastWire.encode(message))
        assertArrayEquals(bytes(0, 0, 0, bytes.size) + bytes, CastWire.frame(message))
    }

    @Test
    fun whatIsWrittenIsReadBack() {
        for (text in listOf("", "é 日本", "x".repeat(127), "x".repeat(128), "x".repeat(60_000))) {
            val m = CastMessage("sender-1", "receiver-0", "urn:x-cast:test", text)
            assertEquals(m, CastWire.read(ByteArrayInputStream(CastWire.frame(m))))
        }
    }

    @Test
    fun fieldsFromANewerVersionArePassedOver() {
        val newer = bytes(0x50, 0x96, 1, 0x5a, 2, 9, 9, 0x5d, 1, 2, 3, 4, 0x59, 1, 2, 3, 4, 5, 6, 7, 8, 0x40, 0)
        assertEquals(message, CastWire.decode(newer + bytes + newer))
    }

    @Test
    fun bytesInsteadOfTextAreNoText() {
        assertNull(CastWire.decode(bytes + bytes(0x28, 1, 0x3a, 1, 5)).text)
    }

    @Test
    fun aMessageThatDoesNotAddUpIsRefused() {
        for (n in 1 until bytes.size) {
            // Cut between two fields it can still be whole, all but its text.
            runCatching { CastWire.decode(bytes.copyOf(n)) }.onFailure { assertEquals("cut at $n", IOException::class.java, it.javaClass) }
        }
        val bad = mapOf(
            "a text longer than the message" to bytes(0x32, 0x7f, 1),
            "a length that is negative" to bytes(0x32, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 1),
            "a number that never ends" to ByteArray(20) { 0xff.toByte() },
            "a kind that does not exist" to bytes(0x0b),
            "part of a longer message" to bytes(0x40, 1),
            "no text to pass over" to bytes(0x59, 1),
        )
        for ((what, b) in bad) assertThrows(what, IOException::class.java) { CastWire.decode(bytes + b) }
        assertThrows(IOException::class.java) { CastWire.decode(bytes(0x08, 0)) }
    }

    @Test
    fun aLengthOutsideTheLimitIsRefusedBeforeAnythingIsRead() {
        for (size in listOf(bytes(0, 1, 0, 1), bytes(0x7f, 0xff, 0xff, 0xff), bytes(0xff, 0xff, 0xff, 0xff), bytes(0, 0, 0, 0))) {
            val e = assertThrows(IOException::class.java) { CastWire.read(ByteArrayInputStream(size)) }
            assertEquals(true, e.message!!.startsWith("The Cast device sent a message of"))
        }
        assertThrows(IOException::class.java) { CastWire.frame(message.copy(text = "x".repeat(CastWire.MAX_BYTES))) }
    }
}
