package io.github.pete_builds.vcrx.tv.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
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

/**
 * What a page's Related row holds. Every load of the page fetches it again, as a
 * title in it may have been watched since. An empty answer, which is also what a
 * failed request gives, leaves the row on screen as it is.
 */
internal class RelatedState(private val fetch: suspend (Long) -> List<Item>) {
    var items by mutableStateOf<List<Item>>(emptyList())
        private set

    suspend fun load(page: Item) {
        val id = relatedIdOf(page) ?: return
        items = fetch(id).ifEmpty { items }
    }
}

/** Whether focus was on a card that the row no longer holds, so that nothing on screen has it. */
internal fun cardGone(focused: Long?, row: List<Item>): Boolean = focused != null && row.none { it.id == focused }

/**
 * The titles like this one. Back from one of them returns focus to its card. The
 * row is fetched again then, and if the card is no longer in it, [onCardGone]
 * puts focus on the page's Play.
 */
@Composable
internal fun RelatedRow(vm: DetailsViewModel, onCardGone: () -> Unit) {
    val actions = LocalAppActions.current
    val opened = remember { FocusRequester() }
    // The card focus was last on: forgotten when focus moves off it, not when it leaves the row.
    var focused by remember { mutableStateOf(vm.openedRelated) }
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
                    focusModifier = (if (item.id == vm.openedRelated) Modifier.focusRequester(opened) else Modifier)
                        .onFocusChanged {
                            if (it.isFocused) {
                                focused = item.id
                            } else if (focused == item.id && !cardGone(focused, vm.related)) {
                                focused = null
                            }
                        },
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
    LaunchedEffect(vm.related) {
        if (cardGone(focused, vm.related)) {
            focused = null
            onCardGone()
        }
    }
}
