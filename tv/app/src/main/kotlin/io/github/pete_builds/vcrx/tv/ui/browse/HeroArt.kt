package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Motion
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** How tall the hero stands; the rows scroll beneath it. The first row still fits whole under it. */
val HERO_HEIGHT = 290.dp

/** The top of the page belongs to the menu, the mark and the clock: nothing to read or focus above this. */
val HERO_TEXT_TOP = TOP_BAR_CLEAR

/** Where a page with no hero starts, under the same menu. */
val PAGE_TOP = TOP_BAR_CLEAR + Space.S

/** Where the hero crops its backdrop: centred on the top third of the picture (-1 is the top edge, 0 the middle). */
private val HERO_ART_ALIGNMENT = BiasAlignment(horizontalBias = 0f, verticalBias = -0.67f)

/** The picture's share of the screen's width, from the right edge. Less than all of it, so less of its height is cropped. */
private const val ART_WIDTH = 0.78f

/**
 * A hero: a picture out to the screen's top and right edges, washed to black
 * toward the text on the left and the rows below, with [content] over it.
 */
@Composable
internal fun HeroFrame(url: String?, modifier: Modifier = Modifier, imageLoader: ImageLoader? = null, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth().height(HERO_HEIGHT)) {
        Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(ART_WIDTH).fillMaxHeight()) {
            CrossfadingArt(url, imageLoader)
            // The left wash starts solid, so the picture has no edge of its own.
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Black, 0.38f to Black.copy(alpha = 0.72f), 0.85f to Color.Transparent)))
            // Under the menu and the clock, a little darker, so they read over a bright sky.
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Black.copy(alpha = 0.5f), 0.28f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 0.8f to Black.copy(alpha = 0.65f), 1f to Black)))
        }
        content()
    }
}

/** Leaves the bottom picture and the newest over it. */
internal fun <T> trimmed(layers: MutableList<T>) {
    while (layers.size > 2) layers.removeAt(1)
}

/** One picture in the stack; its alpha is read as it draws, so a fade recomposes nothing. */
private class ArtLayer(val url: String) {
    /** Null until the picture has loaded (true) or failed (false). */
    var loaded by mutableStateOf<Boolean?>(null)
    val alpha = Animatable(0f)
}

/**
 * The newest picture fades in over the one before it, and only once it has
 * loaded: the old one stays until then, so there is never a flash to black.
 */
@Composable
private fun CrossfadingArt(url: String?, imageLoader: ImageLoader?) {
    val layers = remember { mutableStateListOf<ArtLayer>() }
    // The whole stack's, for a title with no picture: faint layers must not lose the solid one under them.
    val stack = remember { Animatable(1f) }
    LaunchedEffect(url, imageLoader) {
        layers.removeAll { it.loaded != true }
        // A fast run along a row cuts fades short. The bottom one stays: it is the only one sure to be
        // solid, and without it the faint ones over it would show as near black.
        trimmed(layers)
        val next = url?.let(::ArtLayer)
        if (next != null) {
            layers.add(next)
            if (snapshotFlow { next.loaded }.first { it != null } == true) {
                launch { stack.animateTo(1f, tween(Motion.SLOW, easing = Motion.Ease)) }
                next.alpha.animateTo(1f, tween(Motion.SLOW, easing = Motion.Ease))
                layers.removeAll { it !== next }
                return@LaunchedEffect
            }
            layers.remove(next)
        }
        // No picture for this title: what shows leaves softly too, all together.
        stack.animateTo(0f, tween(Motion.SLOW, easing = Motion.Ease))
        layers.clear()
        stack.snapTo(1f)
    }
    if (layers.isEmpty()) return
    val loader = imageLoader ?: SingletonImageLoader.get(LocalContext.current)
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = stack.value }) {
        layers.forEach { layer ->
            key(layer) {
                AsyncImage(
                    model = layer.url,
                    imageLoader = loader,
                    contentDescription = null,
                    // Cropped around the picture's top third, not its middle: backdrops put
                    // faces high, and a centred crop cut off heads (Pete, 2026-11-02).
                    contentScale = ContentScale.Crop,
                    alignment = HERO_ART_ALIGNMENT,
                    onSuccess = { layer.loaded = true },
                    onError = { layer.loaded = false },
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = layer.alpha.value },
                )
            }
        }
    }
}
