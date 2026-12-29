package io.github.pete_builds.vcrx.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceDescriptionTest {
    @Test
    fun manufacturerIsNotRepeated() {
        assertEquals("TCL 55S546", deviceModel("TCL", "55S546", "Android TV"))
        assertEquals("TCL Smart TV", deviceModel("TCL", "TCL Smart TV", "Android TV"))
        assertEquals("sdk_google_atv_x86", deviceModel("", "sdk_google_atv_x86", "Android TV"))
        assertEquals("Google", deviceModel("Google", null, "Android TV"))
        assertEquals("Android TV", deviceModel(null, null, "Android TV"))
    }
}
