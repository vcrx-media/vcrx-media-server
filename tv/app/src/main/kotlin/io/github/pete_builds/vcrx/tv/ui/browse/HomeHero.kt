package io.github.pete_builds.vcrx.tv.ui.browse

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.settings.ResumeMode
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.episodeCode
import io.github.pete_builds.vcrx.tv.ui.details.formatRuntime
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Rajdhani
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.delay

/**
 * The top of Home: a title's backdrop out to the edges of the screen, its name,
 * details and plot, and no buttons. It shows the day's featured title
 * ([featured] true) until focus moves into the rows, then whichever card has
 * focus, so the rows need no titles under their posters. Selecting a card opens
 * its Details, where Play lives (Pete, 2026-11-03: "remove the play and more
 * info buttons ... users will just click on the movie"). A half-watched title
 * has a VCR's counter above its name, stopped where the tape is.
 */
@Composable
fun HomeHero(
    item: Item,
    featured: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // An episode borrows its show's backdrop.
    val artId = if (item.kind == "episode") item.showId ?: item.id else item.id
    val hasArt = item.hasBackdrop || item.kind == "episode"
    HeroFrame(if (hasArt) context.graph.api.artworkUrl(artId, "backdrop", 1280) else null, modifier) {
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = Space.Page, top = HERO_TEXT_TOP).width(440.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val stopped = TapeTime.stoppedAt(item)
            if (stopped != null) {
                TapeCounter(stopped)
            } else if (featured) {
                Label(if (item.kind == "show") "Featured show" else "Featured movie", style = MaterialTheme.typography.labelSmall, color = Accent, caps = true)
            }
            item.showTitle?.takeIf { item.kind == "episode" }?.let {
                Label("$it  ${episodeCode(item).orEmpty()}", style = MaterialTheme.typography.labelMedium, color = Gray)
            }
            Text(item.title, style = MaterialTheme.typography.headlineMedium, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            HeroMetaLine(item)
            (item.overview ?: item.tagline)?.takeIf { it.isNotBlank() }?.let {
                // Measured last, so after a long name it gives up a line rather than push the cast out.
                Text(it, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = White, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            // The first three names of the cast, quiet.
            item.cast.take(3).map { it.name }.takeIf { it.isNotEmpty() }?.let {
                Label(it.joinToString(", "), style = MaterialTheme.typography.labelMedium, color = Gray)
            }
        }
    }
}

/** Settings, Playback: whether Play on a half-watched title begins it again. */
@Composable
private fun startsOver(): Boolean {
    val prefs by LocalContext.current.graph.preferences.flow.collectAsState()
    return prefs.playback.resume == ResumeMode.StartOver
}

/** The year and the rest, then when it would end if played now, which moves on while the page sits open. */
@Composable
private fun HeroMetaLine(item: Item) {
    val context = LocalContext.current
    val hours24 = remember(context) { DateFormat.is24HourFormat(context) }
    val now by produceState(System.currentTimeMillis(), item) {
        while (true) {
            value = System.currentTimeMillis()
            delay(20_000)
        }
    }
    listOfNotNull(heroMeta(item).ifEmpty { null }, TapeTime.ends(item, now, hours24, startOver = TapeTime.stoppedAt(item) != null && startsOver())).joinToString("   ").ifEmpty { null }?.let {
        Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
    }
}

/**
 * A VCR's counter with its pause mark, where the tape stopped. Rajdhani's digits
 * differ in width and it has no fixed-width set, so each one gets a cell as wide
 * as the widest.
 */
@Composable
private fun TapeCounter(ms: Long) {
    val text = TapeTime.counter(ms)
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "Stopped at $text" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(2) { Box(Modifier.padding(end = 3.dp).width(4.dp).height(13.dp).background(Accent)) }
        Spacer(Modifier.width(6.dp))
        text.forEach { c ->
            Box(Modifier.width(if (c == ':') 6.dp else 11.5.dp), contentAlignment = Alignment.Center) {
                Text(c.toString(), style = COUNTER, color = Accent, maxLines = 1, softWrap = false)
            }
        }
    }
}

private val COUNTER = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 22.sp)

/** Year, rating, runtime or seasons, resolution and score, as the web's hero chips. */
fun heroMeta(item: Item): String = listOfNotNull(
    item.year?.toString(),
    item.contentRating?.takeIf { it.isNotBlank() },
    item.runtimeMs?.takeIf { item.kind != "show" }?.let { formatRuntime(it) },
    item.childCount?.takeIf { item.kind == "show" && it > 0 }?.let { "$it season${if (it == 1) "" else "s"}" },
    item.resolution,
    (item.ratings["imdb"] ?: item.ratings["tmdb"])?.let { "★ %.1f".format(java.util.Locale.US, it) },
).joinToString("   ")
