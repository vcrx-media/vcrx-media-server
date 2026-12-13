package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The resting rail is a column of circles; each icon has to sit dead centre in its own. */
class RailGeometryTest {
    @Test
    fun aRestingIconFillsItsSizeAndSitsCentred() {
        // Start inset, icon and end padding must add up to the button exactly: any more
        // and Compose shrinks the icon to fit, which also shifts it left of centre.
        assertEquals(RAIL_ITEM, RAIL_ICON_INSET + RAIL_ICON + railItemEnd(open = false))
        assertEquals(RAIL_ICON_INSET, railItemEnd(open = false))
    }

    @Test
    fun theButtonsSitCentredInThePill() {
        assertEquals(RAIL_CLOSED, RAIL_PAD + RAIL_ITEM + RAIL_PAD)
    }

    @Test
    fun anOpenRailLeavesRoomAfterTheLabel() {
        assertTrue(railItemEnd(open = true) >= 12.dp)
    }
}
