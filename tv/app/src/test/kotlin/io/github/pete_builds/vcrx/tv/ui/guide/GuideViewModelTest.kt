package io.github.pete_builds.vcrx.tv.ui.guide

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.LiveProgram
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.tv.live.GuideAction
import io.github.pete_builds.vcrx.tv.live.GuideCell
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideViewModelTest {
    private var time = 1_000_000L
    private val vm = GuideViewModel(ServerApi(OkHttpClient(), { "http://192.168.1.20:3750" }, ApiJson, { null }) {}, -1) { time }

    @Test
    fun okGoesByTheTimeOfThePressNotOfTheDrawing() {
        val start = time + 10_000
        val next = GuideCell(start, start + 60_000, GuideCell.Kind.Programme, LiveProgram(title = "Harbour Lights", start = start, stop = start + 60_000))
        assertEquals("not begun yet", GuideAction.Details, vm.ok(next))
        time = start
        assertEquals("the page is still drawn for before", start - 10_000, vm.now)
        assertEquals("begun since the page was drawn", GuideAction.Tune, vm.ok(next))
        time = next.stop + 1_000
        assertEquals("just ended: the channel plays", GuideAction.Tune, vm.ok(next))
    }
}
