package io.github.pete_builds.vcrx.tv.homescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardInboxTest {
    private val press = CardPress("srv", 7, 1)
    private var now = 10_000L
    private val inbox = CardInbox { now }

    @Test
    fun `a press opens only for the person and server it was published for`() {
        assertTrue(press.opens("srv", 7))
        assertFalse(press.opens("srv", 8))
        assertFalse(press.opens("other", 7))
    }

    @Test
    fun `a press is acted on once`() {
        inbox.press(press, signedIn = true, alwaysAsk = false, invited = false)
        assertNull(inbox.asking.value)
        assertEquals(press, inbox.take())
        assertNull(inbox.take())
    }

    @Test
    fun `signed out, a press is dropped`() {
        inbox.press(press, signedIn = false, alwaysAsk = false, invited = false)
        assertNull(inbox.ready.value)
        inbox.picked()
        assertNull(inbox.ready.value)
    }

    @Test
    fun `when this TV asks who is watching, a press waits for the answer`() {
        inbox.press(press, signedIn = true, alwaysAsk = true, invited = false)
        assertEquals(press, inbox.asking.value?.press)
        assertNull(inbox.take())
        inbox.picked()
        assertNull(inbox.asking.value)
        assertEquals(press, inbox.take())
    }

    @Test
    fun `leaving the picker drops the press`() {
        inbox.press(press, signedIn = true, alwaysAsk = true, invited = false)
        inbox.pickerLeft()
        inbox.picked()
        assertNull(inbox.ready.value)
    }

    @Test
    fun `an invited device never picks`() {
        inbox.press(press, signedIn = true, alwaysAsk = true, invited = true)
        assertEquals(press, inbox.ready.value?.press)
    }

    @Test
    fun `another start of the app drops a waiting press`() {
        inbox.press(press, signedIn = true, alwaysAsk = true, invited = false)
        inbox.press(null, signedIn = true, alwaysAsk = true, invited = false)
        inbox.picked()
        assertNull(inbox.ready.value)
    }

    private fun again() = inbox.press(press, signedIn = true, alwaysAsk = false, invited = false)

    @Test
    fun `the same card pressed again is a new press`() {
        again()
        val first = inbox.ready.value
        inbox.take()
        again()
        assertNotEquals(first, inbox.ready.value)
        assertEquals(press, inbox.take())
    }

    @Test
    fun `a press nobody acted on does not open a title later`() {
        again()
        now += CardInbox.STALE_MS + 1
        assertNull(inbox.take())
        assertNull(inbox.ready.value)

        inbox.press(press, signedIn = true, alwaysAsk = true, invited = false)
        now += CardInbox.STALE_MS + 1
        inbox.picked()
        assertNull(inbox.ready.value)
        assertNull(inbox.asking.value)
    }
}
