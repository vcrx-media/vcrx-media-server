// The player's Settings menu, and what goes over the picture: the clock and the facts about the stream.
package io.github.pete_builds.vcrx.tv.player

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import io.github.pete_builds.vcrx.tv.ui.components.BrandDialog
import io.github.pete_builds.vcrx.tv.ui.components.BrandRow
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import java.util.Date
import kotlinx.coroutines.delay

@Composable
internal fun SettingsMenu(settings: FilmSettings, bars: ControlsOverlay, page: MenuPage) {
    // Back from a list goes to the menu, and from the menu to the controls.
    BrandDialog(page.title, onDismiss = { bars.openMenu(if (page == MenuPage.Main) null else MenuPage.Main) }) {
        MenuRows(settings, bars, page)
    }
}

/** The lines of [page]. Focus goes to what is chosen; back on the menu, to the list just left. */
@Composable
internal fun MenuRows(settings: FilmSettings, bars: ControlsOverlay, page: MenuPage) {
    var left by remember { mutableStateOf<MenuPage?>(null) }
    key(page) {
        val rows = settings.rows(page)
        val focus = remember { FocusRequester() }
        val first = remember { rows.indexOfFirst { it.selected || (it.opens != null && it.opens == left) }.coerceAtLeast(0) }
        rows.forEachIndexed { index, row ->
            BrandRow(
                onClick = {
                    bars.openMenu(row.opens)
                    row.choose()
                },
                selected = row.selected,
                modifier = if (index == first) Modifier.focusRequester(focus) else Modifier,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Label(row.label)
                    row.value?.let { Label(it, color = Gray) }
                }
            }
        }
        LaunchedEffect(Unit) {
            runCatching { focus.requestFocus() }
            if (page != MenuPage.Main) left = page
        }
    }
}

/** The time now, and when the film is over if it plays on from here. */
@Composable
internal fun EndsAt(film: PlaybackRemote, speed: Float) {
    val context = LocalContext.current
    val format = remember { DateFormat.getTimeFormat(context) }
    // While the film stands still only the clock moves, and the end with it.
    val still by produceState(0, film.isPlaying) {
        while (!film.isPlaying) {
            delay(CLOCK_MS)
            value++
        }
    }
    // The position moves twice a second and the text once a minute: only a new text is drawn.
    val text by remember(film, speed) {
        derivedStateOf {
            // The clock is read as the film moves: one of them older than the other would move the end.
            still
            val now = System.currentTimeMillis()
            val end = PlayerChoices.endsAt(now, film.positionMs, film.durationMs, speed)
            listOfNotNull(format.format(Date(now)), end?.let { "Ends at ${format.format(Date(it))}" }).joinToString("  ·  ")
        }
    }
    Label(text, style = MaterialTheme.typography.labelLarge, color = Gray)
}

private const val CLOCK_MS = 5_000L

/** What is being played and how well, on a black field like all text over the picture. */
@Composable
internal fun InfoPanel(read: () -> List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val facts by produceState(read()) {
        while (true) {
            delay(1_000)
            value = read()
        }
    }
    Column(
        modifier.background(Black, RoundedCornerShape(6.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        facts.forEach { (name, value) ->
            Row {
                Label(name, Modifier.width(130.dp), style = MaterialTheme.typography.labelMedium, color = Gray)
                Label(value, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
