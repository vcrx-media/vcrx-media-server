package io.github.pete_builds.vcrx.splash

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The VCRX splash over an app's first screen, for one activity. The activity
 * makes it in onCreate, gives it every key event first, and draws [Cover] after
 * its content, so the content loads underneath.
 */
class ColdStartSplash private constructor(showing: Boolean) {
    var showing by mutableStateOf(showing)
        private set
    private val keys = SplashKeys()

    fun end() {
        showing = false
    }

    fun takes(event: KeyEvent): Boolean =
        keys.takes(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, showing, ::end)

    /**
     * The black cover, with code falling inside the letters of the name until they
     * turn solid. [wordmark] is the brand artwork and [green] the brand green. A tap, a key or Back ends it.
     */
    @Composable
    fun Cover(wordmark: Painter, name: String, green: Color) {
        if (!showing) return
        val resolver = LocalContext.current.contentResolver
        val still = remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
        val glyphs = remember { if (still) null else CodeGlyphs() }
        val bright = remember(green) { ColorFilter.tint(green.brighter()) }
        val pale = remember { ColorFilter.tint(Color(0xFF8CF299)) }
        // Frame time, not an animation: the device's animator scale must not stretch it.
        var ms by remember { mutableLongStateOf(0L) }
        // Back registers two frames in, after the screen underneath has registered its own, so this one wins.
        var takeBack by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val length = SplashPlan.durationMs(still)
            if (still) {
                withFrameMillis {}
                withFrameMillis {}
                takeBack = true
                delay(length)
            } else {
                val start = withFrameMillis { it }
                var frames = 0
                while (ms < length) {
                    ms = withFrameMillis { it } - start
                    if (++frames == 2) takeBack = true
                }
            }
            end()
        }
        if (takeBack) BackHandler { end() }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (still) 1f else SplashPlan.coverAlpha(ms) }
                .background(Color.Black)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        end()
                    }
                }
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) {
            val art = wordmark.intrinsicSize
            Canvas(
                Modifier.widthIn(max = 480.dp).fillMaxWidth(0.6f).aspectRatio(art.width / art.height)
                    // Its own layer, so the letters cut the code and not the cover behind it.
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
            ) {
                if (still) {
                    with(wordmark) { draw(size) }
                    return@Canvas
                }
                val shown = SplashPlan.nameAlpha(ms)
                val solid = SplashPlan.solid(ms)
                if (glyphs != null && solid < 1f) {
                    drawCode(glyphs, ms, shown * (1f - solid), bright, pale)
                    // Only what falls inside the letters stays.
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(size.toRect(), Paint().apply { blendMode = BlendMode.DstIn })
                        with(wordmark) { draw(size) }
                        canvas.restore()
                    }
                }
                // A trace of the solid name from the start keeps the letters' edges clean.
                with(wordmark) { draw(size, alpha = shown * maxOf(solid, 0.1f)) }
            }
        }
    }

    companion object {
        private var opened = false

        /** For the launcher activity's onCreate. [request] says the intent carries something to open. */
        fun of(intent: Intent?, savedInstanceState: Bundle?, request: Boolean = false): ColdStartSplash {
            val first = !opened
            opened = true
            return ColdStartSplash(
                SplashPlan.shows(first, savedInstanceState != null, intent?.action, intent?.categories.orEmpty(), request),
            )
        }
    }
}
