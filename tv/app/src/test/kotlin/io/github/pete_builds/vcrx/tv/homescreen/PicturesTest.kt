package io.github.pete_builds.vcrx.tv.homescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PicturesTest {
    @Test
    fun `only one random name opens a picture`() {
        val name = Pictures.newName()
        assertEquals(name, Pictures.name(listOf(name)))
        assertNotEquals(name, Pictures.newName())
        for (other in listOf(emptyList(), listOf(".."), listOf("..", name), listOf("$name.jpg"), listOf("auth.xml"), listOf(name.uppercase()))) {
            assertNull(other.toString(), Pictures.name(other))
        }
    }
}
