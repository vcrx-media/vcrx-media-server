package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.pete_builds.vcrx.compose.CompositionCounter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhileInFrontTest {
    private val app = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    private var shown by mutableStateOf(true)
    private lateinit var page: () -> CoroutineScope

    @Test
    fun homeEndsWhatThePageAskedForAndComingBackDoesNotReviveIt() {
        app.lifecycle.currentState = Lifecycle.State.RESUMED
        CompositionCounter.of({ CompositionLocalProvider(LocalLifecycleOwner provides app) { if (shown) page = whileInFront() } }) {
            val asked = page()
            assertTrue(asked.isActive)
            during { app.lifecycle.currentState = Lifecycle.State.CREATED }
            assertFalse(asked.isActive)
            assertFalse(page().isActive)
            during { app.lifecycle.currentState = Lifecycle.State.RESUMED }
            assertFalse(asked.isActive)
            assertTrue(page().isActive)
            during { shown = false }
            assertFalse(page().isActive)
        }
    }
}
