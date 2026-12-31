@file:OptIn(InternalComposeTracingApi::class, ExperimentalCoroutinesApi::class)

package io.github.pete_builds.vcrx.compose

import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.View
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Counts how often the app's own composables run, on the Compose runtime alone:
 * no device, no screen, nothing measured or drawn. The compiler reports each
 * composable it runs by name, and says nothing for one it skips, so the counts
 * are of the real functions with no counting code in them.
 *
 * A lazy row or grid makes its cards while it is measured, which never happens
 * here: a test calls the card itself, once per item.
 */
class CompositionCounter private constructor(private val scope: TestScope) {
    private val counts = HashMap<String, Int>()
    private val clock = BroadcastFrameClock()
    private var frame = 0L

    /** Runs [change], then draws until nothing is left to do, and returns the runs of each composable by its short name. */
    fun during(change: () -> Unit): Map<String, Int> {
        counts.clear()
        change()
        settle()
        return HashMap(counts)
    }

    private fun settle() {
        repeat(5) {
            Snapshot.sendApplyNotifications()
            scope.runCurrent()
            clock.sendFrame(frame++ * 16_000_000)
            scope.runCurrent()
        }
    }

    /** What a window gives its content, as far as composing needs it. */
    private object Window : ContextWrapper(null), ViewConfiguration, GraphicsContext {
        override fun getApplicationContext() = this
        override val longPressTimeoutMillis = 500L
        override val doubleTapTimeoutMillis = 300L
        override val doubleTapMinTimeMillis = 40L
        override val touchSlop = 8f
        override fun createGraphicsLayer(): GraphicsLayer = error("nothing is drawn here")
        override fun releaseGraphicsLayer(layer: GraphicsLayer) = Unit
    }

    private object Nodes : AbstractApplier<Any>(Unit) {
        override fun insertTopDown(index: Int, instance: Any) = Unit
        override fun insertBottomUp(index: Int, instance: Any) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    companion object {
        @Composable
        private fun Surroundings(content: @Composable () -> Unit) = CompositionLocalProvider(
            LocalContext provides Window,
            LocalConfiguration provides Configuration(),
            LocalView provides View(Window),
            LocalViewConfiguration provides Window,
            LocalGraphicsContext provides Window,
            LocalFontFamilyResolver provides createFontFamilyResolver(Window),
            LocalDensity provides Density(1f),
            LocalLayoutDirection provides LayoutDirection.Ltr,
            content = content,
        )

        /** Adds each run of a composable to [counts], by its short name, until [stop]: for a test with a window of its own. */
        fun count(counts: MutableMap<String, Int>) = Composer.setTracer(object : CompositionTracer {
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                // "io.github.app.ItemCard (PosterCard.kt:59)"
                val name = info.substringBefore(" (").substringAfterLast('.')
                counts.merge(name, 1, Int::plus)
            }

            override fun traceEventEnd() = Unit
            override fun isTraceInProgress() = true
        })

        fun stop() = Composer.setTracer(null)

        /** Composes [content], lets it settle, then hands the counter to [test]. */
        fun of(content: @Composable () -> Unit, test: CompositionCounter.() -> Unit) = runTest {
            val counter = CompositionCounter(this)
            count(counter.counts)
            val recomposer = Recomposer(coroutineContext + counter.clock)
            val loop = launch(counter.clock) { recomposer.runRecomposeAndApplyChanges() }
            val composition = Composition(Nodes, recomposer)
            try {
                composition.setContent { Surroundings(content) }
                counter.settle()
                counter.test()
            } finally {
                composition.dispose()
                recomposer.cancel()
                loop.join()
                stop()
            }
        }
    }
}
