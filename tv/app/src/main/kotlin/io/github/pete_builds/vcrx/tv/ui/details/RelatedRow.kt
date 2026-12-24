package io.github.pete_builds.vcrx.tv.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.ItemCard
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import kotlinx.coroutines.delay

/**
 * Whose Related row a page shows: a movie's or a show's own. A season's and an
 * episode's pages have the show's layout here, and the show's row.
 */
internal fun relatedIdOf(item: Item): Long? = when (item.kind) {
    "movie", "show" -> item.id
    "season", "episode" -> item.showId
    else -> null
}

/** The titles like this one. Back from one of them returns focus to its card. */
@Composable
internal fun RelatedRow(vm: DetailsViewModel) {
    val actions = LocalAppActions.current
    val opened = remember { FocusRequester() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("Related", modifier = Modifier.padding(start = PAGE_EDGE))
        LazyRow(
            Modifier.focusRestorer(),
            contentPadding = PaddingValues(horizontal = PAGE_EDGE, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(vm.related, key = { it.id }) { item ->
                ItemCard(
                    item = item,
                    onClick = {
                        vm.openedRelated = item.id
                        actions.openDetails(item.id)
                    },
                    focusModifier = if (item.id == vm.openedRelated) Modifier.focusRequester(opened) else Modifier,
                )
            }
        }
    }
    LaunchedEffect(Unit) {
        if (vm.openedRelated != null) {
            delay(50)
            runCatching { opened.requestFocus() }
            vm.openedRelated = null
        }
    }
}
