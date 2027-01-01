package io.github.pete_builds.vcrx.tv.ui.details

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Version
import io.github.pete_builds.vcrx.tv.settings.ResumeMode
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.AppIcons
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Shapes
import io.github.pete_builds.vcrx.tv.ui.theme.Surfaces
import io.github.pete_builds.vcrx.tv.ui.theme.White
import java.util.Date
import kotlinx.coroutines.delay

/**
 * A movie page's buttons in one line, as Plex has them on Google TV: round icons, and the
 * one the remote is on opens into a white pill that says what it does. At the line's end,
 * the picture, sound and subtitles the film will play with.
 */
@Composable
internal fun MovieButtons(item: Item, vm: DetailsViewModel, primary: FocusRequester, open: (PanelPage) -> Unit) {
    val actions = LocalAppActions.current
    val mine = vm.movie
    val version = vm.version(item)
    fun play(resume: Boolean) = actions.play(
        item.id, playTitle(item),
        vm.versionId ?: version?.id?.takeIf { mine.needsItsVersion },
        fromStart = !resume, resume = resume, choices = mine.choices,
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.focusRestorer(primary).focusGroup(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val first = Modifier.focusRequester(primary)
            val resumeMs = savedPlace(item)
            if (resumeMs == null) {
                MovieButton("Play", Icons.Filled.PlayArrow, first) { play(resume = false) }
            } else {
                val startOver = vm.resumeMode == ResumeMode.StartOver
                // The time left is not known when nothing says how long the film is.
                val bar = resumeBar(item)
                val resume: @Composable (Modifier) -> Unit = { m ->
                    if (bar == null) {
                        MovieButton("Resume from ${formatTime(resumeMs)}", Icons.Filled.PlayArrow, m) { play(resume = true) }
                    } else {
                        MovieButton("Resume • ${bar.left}", m, icon = { ProgressRing(bar.fraction) }) { play(resume = true) }
                    }
                }
                val restart: @Composable (Modifier) -> Unit = { m ->
                    MovieButton("Play from the start", Icons.Filled.Refresh, m) { play(resume = false) }
                }
                // Settings say start over: that is the first button, and resuming is one step right.
                if (startOver) { restart(first); resume(Modifier) } else { resume(first); restart(Modifier) }
            }
            MovieButton(
                if (item.watchlisted) "Remove from Watchlist" else "Add to Watchlist",
                if (item.watchlisted) AppIcons.BookmarkOn else AppIcons.Bookmark,
                on = item.watchlisted,
            ) { mine.toggleWatchlist(item) }
            MovieButton(
                item.userRating?.let { "Your rating: ${starsText(it)}" } ?: "Rate",
                if (item.userRating != null) Icons.Filled.Star else AppIcons.StarOutline,
                on = item.userRating != null,
            ) { open(PanelPage.Rate) }
            val played = item.watch?.played == true
            MovieButton(if (played) "Mark as Unwatched" else "Mark as Watched", Icons.Filled.Check, on = played) { vm.toggleWatched(item) }
            MovieButton("More", Icons.Filled.MoreVert) { open(PanelPage.More) }
        }
        Spacer(Modifier.width(16.dp))
        if (version != null) PlaysWith(version, mine, Modifier.weight(1f))
    }
}

/** Where the person stopped in a film they have not finished; null when there is no such place. */
internal fun savedPlace(item: Item): Long? = item.watch?.takeIf { !it.played }?.positionMs?.takeIf { it > 0 }

/** "3 stars" for a rating of 6, and "3.5 stars" for one of 7 another app saved. */
internal fun starsText(rating: Int): String {
    val stars = if (rating % 2 == 0) "${rating / 2}" else "${rating / 2}.5"
    return if (rating == 2) "1 star" else "$stars stars"
}

@Composable
private fun MovieButton(label: String, icon: ImageVector, modifier: Modifier = Modifier, on: Boolean = false, onClick: () -> Unit) =
    MovieButton(label, modifier, on, { Icon(icon, contentDescription = null, modifier = Modifier.fillMaxSize()) }, onClick)

@Composable
private fun MovieButton(label: String, modifier: Modifier, on: Boolean = false, icon: @Composable () -> Unit, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.height(BUTTON).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
        shape = ClickableSurfaceDefaults.shape(Shapes.Pill),
        colors = whiteWhenFocused(rest = Surfaces.WashStrong, content = if (on) Accent else White),
        border = ClickableSurfaceDefaults.border(Border.None, Border.None, Border.None),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(Modifier.fillMaxHeight().padding(horizontal = if (focused) 14.dp else (BUTTON - ICON) / 2), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(ICON)) { icon() }
            if (focused) Label(label, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}

private val BUTTON = 36.dp
private val ICON = 20.dp

/** Plex's focus on this page and its panel: white, with black on it. */
@Composable
internal fun whiteWhenFocused(rest: Color, content: Color = White) = ClickableSurfaceDefaults.colors(
    containerColor = rest, contentColor = content,
    focusedContainerColor = White, focusedContentColor = Black,
    pressedContainerColor = White, pressedContentColor = Black,
)

/** How far in the film is, as a ring that fills clockwise. */
@Composable
private fun ProgressRing(fraction: Float) {
    val color = LocalContentColor.current
    Canvas(Modifier.fillMaxSize().padding(2.dp)) {
        val line = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        val inset = line.width / 2
        val box = Size(size.width - line.width, size.height - line.width)
        drawArc(color.copy(alpha = 0.25f), 0f, 360f, false, Offset(inset, inset), box, style = line)
        drawArc(color, -90f, 360f * fraction, false, Offset(inset, inset), box, style = line)
    }
}

/** The picture, sound and subtitles the film will play with, in small dark boxes. */
@Composable
private fun PlaysWith(version: Version, mine: MovieState, modifier: Modifier) {
    val facts = listOfNotNull(
        videoName(version)?.let { null to it },
        mine.audioOf(version)?.let { AppIcons.Audio to audioName(it) },
        AppIcons.Subtitles to (mine.subtitleOf(version)?.let(::subtitleName) ?: "Off"),
    )
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        facts.forEach { (icon, text) ->
            Row(
                // The sound has the longest name, and gives way when the line is full.
                (if (icon == AppIcons.Audio) Modifier.weight(1f, fill = false) else Modifier)
                    .background(Black.copy(alpha = 0.7f), Shapes.Chip).padding(horizontal = 6.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) Icon(icon, contentDescription = null, tint = White, modifier = Modifier.padding(end = 4.dp).size(12.dp))
                Label(text, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), color = White)
            }
        }
    }
}

/** The time, at the top of the page. */
@Composable
internal fun Clock(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val format = remember { DateFormat.getTimeFormat(context) }
    val time by produceState(format.format(Date())) {
        while (true) {
            delay(5_000)
            value = format.format(Date())
        }
    }
    Label(time, modifier.background(Black.copy(alpha = 0.4f), Shapes.Pill).padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, color = Gray)
}
