package io.github.pete_builds.vcrx.tv.ui.browse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.Mark
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.AccentTint
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.FocusStroke
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Motion
import io.github.pete_builds.vcrx.tv.ui.theme.Shapes
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import io.github.pete_builds.vcrx.tv.ui.theme.Surfaces
import io.github.pete_builds.vcrx.tv.ui.theme.White
import java.util.Date
import kotlinx.coroutines.launch

private val BAR_TOP = 14.dp
private val BAR_HEIGHT = 42.dp
private val BAR_PAD = 4.dp
private val TAB_HEIGHT = BAR_HEIGHT - BAR_PAD * 2

private val CLOCK_PAD = 10.dp

/** The longest name a tab shows: with every tab there and [TopBarPlaces.MAX_LIBRARIES] long names, the pill still ends short of the time. */
private val TAB_LABEL = 70.dp

/** Where a page without a picture of its own starts: below the bar. */
val TOP_BAR_CLEAR = BAR_TOP + BAR_HEIGHT + Space.S

/** Where a tab sits in the bar, in pixels. */
private data class Span(val x: Float, val width: Float)

/**
 * The menu: one pill, centred at the top, as on DewFront (Pete, 2027-01-01:
 * "make the top menu as single pill like dewfront centered with search icon"),
 * over the V mark on the left and the time on the right. One highlight slides
 * between the tabs: a quiet wash on the open page, the app's green tint and
 * ring once the remote is in the bar.
 */
@Composable
fun TopBar(
    places: List<TopBarPlaces.Place>,
    selected: String,
    requester: (String) -> FocusRequester,
    page: FocusRequester,
    onFocus: (Boolean) -> Unit,
    onChoose: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().padding(top = BAR_TOP).height(BAR_HEIGHT)) {
        Mark(Modifier.align(Alignment.CenterStart).padding(start = Space.Page), height = 20.dp)
        Tabs(places, selected, requester, page, onFocus, onChoose, Modifier.align(Alignment.Center))
        Clock(Modifier.align(Alignment.CenterEnd).padding(end = Space.Page))
    }
}

@Composable
private fun Tabs(
    places: List<TopBarPlaces.Place>,
    selected: String,
    requester: (String) -> FocusRequester,
    page: FocusRequester,
    onFocus: (Boolean) -> Unit,
    onChoose: (String) -> Unit,
    modifier: Modifier,
) {
    var focused by remember { mutableStateOf<String?>(null) }
    val spans = remember { mutableStateMapOf<String, Span>() }
    val x = remember { Animatable(0f) }
    val width = remember { Animatable(0f) }
    val target = spans[focused ?: selected]
    LaunchedEffect(target) {
        if (target == null) return@LaunchedEffect
        // The first time it is simply there; after that it slides.
        if (width.value == 0f) {
            x.snapTo(target.x)
            width.snapTo(target.width)
        } else {
            launch { x.animateTo(target.x, tween(Motion.NORMAL, easing = Motion.Ease)) }
            width.animateTo(target.width, tween(Motion.NORMAL, easing = Motion.Ease))
        }
    }
    // The tab with the remote on it went (Settings, once there is a More to hold it): the open page's takes over.
    val gone = focused?.let { f -> places.none { it.key == f } } ?: false
    LaunchedEffect(places) { if (gone) runCatching { requester(selected).requestFocus() } }
    Row(
        modifier
            .background(Surfaces.Raised.copy(alpha = if (focused != null) 0.96f else 0.78f), Shapes.Pill)
            .border(1.dp, Surfaces.Wash, Shapes.Pill)
            .padding(BAR_PAD)
            // Drawn, not composed: the slide only draws the pill again.
            .drawBehind {
                if (focused != null && focused != selected) spans[selected]?.let { capsule(Surfaces.Wash, it.x, it.width) }
                if (width.value > 0f) {
                    capsule(if (focused != null) AccentTint else Surfaces.WashStrong, x.value, width.value)
                    if (focused != null) ring(x.value, width.value)
                }
            }
            .onFocusChanged {
                if (!it.hasFocus) focused = null
                onFocus(it.hasFocus)
            }
            // However the remote comes in, it starts on the page that is open.
            .focusProperties { onEnter = { requester(selected).requestFocus() } }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        places.forEach { place ->
            // By its place and not its position: libraries arrive after the bar is first drawn,
            // and the tab with the remote on it must not turn into another.
            key(place.key) {
                Tab(
                    place,
                    selected = place.key == selected,
                    onClick = { onChoose(place.key) },
                    modifier = Modifier
                        .onPlaced { spans[place.key] = Span(it.positionInParent().x, it.size.width.toFloat()) }
                        .focusRequester(requester(place.key))
                        // Said outright: a page that runs up behind the bar is not below it to the focus search.
                        .focusProperties { down = page }
                        .onFocusChanged { if (it.isFocused) focused = place.key },
                )
            }
        }
    }
}

private fun DrawScope.capsule(color: Color, x: Float, width: Float) =
    drawRoundRect(color, Offset(x, 0f), Size(width, size.height), CornerRadius(size.height / 2))

private fun DrawScope.ring(x: Float, width: Float) {
    val stroke = FocusStroke.toPx()
    drawRoundRect(
        Accent,
        Offset(x + stroke / 2, stroke / 2),
        Size(width - stroke, size.height - stroke),
        CornerRadius((size.height - stroke) / 2),
        Stroke(stroke),
    )
}

/** One tab: its name, or the magnifier for Search. The bar draws the highlight behind it. */
@Composable
private fun Tab(place: TopBarPlaces.Place, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val rest = if (selected) White else Gray
    Surface(
        onClick = onClick,
        modifier = modifier.height(TAB_HEIGHT).semantics {
            contentDescription = place.label
            this.selected = selected
        },
        shape = ClickableSurfaceDefaults.shape(Shapes.Pill),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = rest,
            focusedContainerColor = Color.Transparent,
            focusedContentColor = White,
            pressedContainerColor = Color.Transparent,
            pressedContentColor = White,
        ),
        glow = ClickableSurfaceDefaults.glow(Glow.None, Glow.None, Glow.None),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Box(Modifier.fillMaxHeight().padding(horizontal = if (place.kind == TopBarPlaces.Kind.Search) 10.dp else 15.dp), contentAlignment = Alignment.Center) {
            if (place.kind == TopBarPlaces.Kind.Search) {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            } else {
                Label(place.label, Modifier.widthIn(max = TAB_LABEL), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** The time, in the TV's own 12 or 24 hour style, on a pill of its own to read over any picture. The system says when the minute changes. */
@Composable
private fun Clock(modifier: Modifier) {
    val context = LocalContext.current
    var now by remember { mutableStateOf(Date()) }
    DisposableEffect(context) {
        val tick = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                now = Date()
            }
        }
        val changes = IntentFilter(Intent.ACTION_TIME_TICK).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        context.registerReceiver(tick, changes)
        onDispose { context.unregisterReceiver(tick) }
    }
    Label(
        DateFormat.getTimeFormat(context).format(now),
        modifier.background(Black.copy(alpha = 0.6f), Shapes.Pill).padding(horizontal = CLOCK_PAD, vertical = Space.XS),
        style = MaterialTheme.typography.labelMedium,
        color = White,
    )
}
