package io.github.pete_builds.vcrx.tv.ui.browse

import org.junit.Assert.assertEquals
import org.junit.Test

class HeroArtTest {
    @Test
    fun aFastRunKeepsTheSolidPictureUnderTheFaintOnes() {
        val layers = mutableListOf("solid", "faint", "fainter", "newest")
        trimmed(layers)
        assertEquals(listOf("solid", "newest"), layers)
    }
}
