package io.github.pete_builds.vcrx.tv.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOnTest {
    // Without the call the screensaver starts during an album, and leaving the
    // screen stops the music. Kotlin does not fail a build over a private
    // composable nothing calls, which is how it went unwired.
    @Test
    fun theAppKeepsTheScreenOnWhileMusicPlays() {
        val activity = File("src/main/kotlin/io/github/pete_builds/vcrx/tv/ui/MainActivity.kt").readText()
        val app = activity.substringAfter("private fun App(").substringBefore("\n    }\n")
        assertTrue(app, "KeepScreenOnWhileMusicPlays()" in app)
    }
}
