package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ShownRowsTest {
    private val rows = ShownRows()
    private val ready get() = (rows.state as LoadState.Ready).value

    private fun row(vararg ids: Long) = HomeRow("recent", "Recently added", items = ids.map { Item(id = it, kind = "movie", title = "Tape $it") })

    @Test
    fun aRefreshKeepsTheTitlesOnScreen() {
        rows.show(listOf(row(1, 2)))
        val before = ready.single().items
        rows.show(listOf(row(3, 1)))
        assertEquals(listOf(3L, 1L), ready.single().items.map { it.id })
        assertSame(before[0], ready.single().items[1])
    }

    @Test
    fun onlyAQuietFailureLeavesTheRowsOnScreen() {
        val error = IOException("gone")
        rows.failed(error, quiet = true)
        assertEquals(LoadState.Failed(error), rows.state)
        rows.show(listOf(row(1)))
        rows.failed(error, quiet = true)
        assertEquals(listOf(row(1)), ready)
        rows.failed(error, quiet = false)
        assertEquals(LoadState.Failed(error), rows.state)
        rows.loading()
        assertEquals(LoadState.Loading, rows.state)
    }
}
