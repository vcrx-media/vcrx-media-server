package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.remote.RemoteDevice
import io.github.pete_builds.vcrx.remote.RemotePlayback
import org.junit.Assert.assertEquals
import org.junit.Test

class TvToControlTest {
    private val den = RemoteDevice(4, "Den TV", online = true)
    private val attic = RemoteDevice(5, "Attic TV", online = true)
    private val porch = RemoteDevice(6, "Porch TV", online = true)
    private var devices by mutableStateOf(emptyList<RemoteDevice>())
    private var picked by mutableStateOf(0L)
    private var shown: RemoteDevice? = null

    private fun RemoteDevice.playing() = copy(playback = RemotePlayback("p$id"))

    private fun remote(test: CompositionCounter.() -> Unit) = CompositionCounter.of({ shown = tvToControl(devices, picked) }, test)

    @Test
    fun anotherTvThatStartsToPlayDoesNotTakeTheRemote() = remote {
        during { devices = listOf(den, attic) }
        assertEquals(4L, shown?.id)
        during { devices = listOf(den, attic.playing()) }
        assertEquals(4L, shown?.id)
        during { devices = listOf(den.copy(online = false), attic.playing()) }
        assertEquals("it may only be starting again", 4L, shown?.id)
        during { devices = listOf(attic.playing()) }
        assertEquals("its pairing is gone", 5L, shown?.id)
    }

    @Test
    fun theTvThatPlaysIsShownFirst() = remote {
        during { devices = listOf(den, attic.playing()) }
        assertEquals(5L, shown?.id)
        during { devices = listOf(den.playing(), attic) }
        assertEquals(5L, shown?.id)
    }

    @Test
    fun aPickCountsAndANewPairingWaitsForItsPlaceInTheList() = remote {
        during { devices = listOf(den, attic) }
        during { picked = 5 }
        assertEquals(5L, shown?.id)
        during { picked = 6 }
        during { devices = listOf(den.playing(), attic) }
        assertEquals("until it is listed", 5L, shown?.id)
        during { devices = listOf(den.playing(), attic, porch) }
        assertEquals(6L, shown?.id)
    }
}
