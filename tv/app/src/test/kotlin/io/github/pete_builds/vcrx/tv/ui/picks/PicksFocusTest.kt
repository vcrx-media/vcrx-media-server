package io.github.pete_builds.vcrx.tv.ui.picks

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Pick
import org.junit.Assert.assertEquals
import org.junit.Test

class PicksFocusTest {
    private val picks = listOf(7L, 17L).map { Pick(Item(id = it, kind = "movie", title = "Film $it")) }

    private fun back(last: String?, picks: List<Pick>?, wanted: String? = null) =
        PicksFocus().also { it.last = last; it.wanted = wanted; it.comeBack(picks) }.wanted

    @Test
    fun theRemoteComesBackToWhereItWas() {
        assertEquals("details-17", back("details-17", picks))
        assertEquals(FOOT, back(FOOT, picks))
        assertEquals(CHANGE, back(CHANGE, picks))
        assertEquals(FIND, back(null, null))
    }

    @Test
    fun aControlThatWentMeanwhileLeavesTheRemoteOnTheFirst() {
        assertEquals("its title may not show any more", FIRST_PICK, back("details-27", picks))
        assertEquals("no picks are left", FIRST_PICK, back(FOOT, emptyList()))
        assertEquals("the choices show instead", FIND, back("details-17", null))
        assertEquals("a new question", FIRST_PICK, back(FIND, picks, wanted = FIRST_PICK))
    }
}
