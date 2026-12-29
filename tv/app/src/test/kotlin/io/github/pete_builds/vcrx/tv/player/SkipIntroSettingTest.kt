package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.tv.settings.SkipIntroMode
import org.junit.Assert.assertEquals
import org.junit.Test

class SkipIntroSettingTest {
    @Test
    fun settingsRowMapsToTheServersValue() {
        for (mode in SkipIntroMode.entries) assertEquals(mode, skipIntroMode(mode.wire()))
        assertEquals("button", SkipIntroMode.ShowButton.wire())
        assertEquals("auto", SkipIntroMode.Automatic.wire())
        assertEquals("off", SkipIntroMode.Off.wire())
        // A value from a newer server falls back to the button.
        assertEquals(SkipIntroMode.ShowButton, skipIntroMode("sometimes"))
    }
}
