package io.github.pete_builds.vcrx.tv.ui.details

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A movie's page, or a show's own, laid out as Plex's on Google TV (Pete's screens, 2027-01-01): the
 * text on the left over the wash with the backdrop on the right, the clock at the top,
 * one line of buttons, then Cast & Crew on the same screen. What does not have a button
 * of its own is in the panel the last one opens ([TitlePanel]).
 * A show has its seasons too: as tabs at the top and as posters under the buttons.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TitleDetails(item: Item, vm: DetailsViewModel, rowScroll: BringIntoViewSpec, fromContinue: Boolean) {
    val primaryFocus = remember { FocusRequester() }
    val pages = remember { PanelPages() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val headerReveal = remember { BringIntoViewRequester() }
    // Back from a related title: its card takes focus, not Play.
    val returning = remember { vm.openedRelated != null }
    val isShow = item.kind == "show"

    // The rows inside the page keep the TV's own sideways scrolling.
    val keepRowScroll: @Composable (@Composable () -> Unit) -> Unit = { content ->
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll, content = content)
    }
    // Past the header, the backdrop dims so the rows below read on black.
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 120 } }
    Box(Modifier.fillMaxSize()) {
        Backdrop(item, dimmed = scrolled)
        // Only top and bottom padding on the list: the rows inside run the full
        // width with their own side padding, so a focused card has room
        // to grow instead of being cut off at the list's inner edge.
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = 20.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(key = "header") {
                Box(
                    // Coming back up from the cast: the whole header, not just its
                    // buttons. Focus also starts the list's own reveal of
                    // the focused button, which would cancel a scroll launched beside
                    // it; so ask for the header through the same reveal, wait for it
                    // to finish, then settle the list at its top.
                    Modifier.fillMaxWidth().bringIntoViewRequester(headerReveal).padding(horizontal = PAGE_EDGE).onFocusChanged { state ->
                        if (state.hasFocus && headerFits(list)) {
                            scope.launch {
                                headerReveal.bringIntoView()
                                list.animateScrollToItem(0)
                            }
                        }
                    },
                ) {
                    Clock(Modifier.align(Alignment.TopEnd))
                    if (isShow) Tabs(vm, keepRowScroll)
                    Column(Modifier.padding(top = if (isShow) 56.dp else 36.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.widthIn(max = TEXT_WIDTH), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(item.title, style = MaterialTheme.typography.displaySmall, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            HeroChipRow(movieFacts(item), MaterialTheme.typography.labelMedium)
                            HeroChipRow(heroChips(item).filter { it.style == ChipStyle.Score }, MaterialTheme.typography.labelMedium)
                            item.overview?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            directedBy(item)?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = Faded, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Box(Modifier.padding(top = 4.dp)) { TitleButtons(item, vm, primaryFocus, pages::open) }
                        // In the panel while that is open.
                        (vm.actionError ?: vm.mine(item).problem.takeIf { pages.page == null })?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            if (isShow) item(key = "seasons") { keepRowScroll { SeasonPosters(vm) } }
            if (item.cast.isNotEmpty() || item.crew.isNotEmpty()) item(key = "cast") { keepRowScroll { CastRow(item) } }
            if (item.extras.isNotEmpty()) item(key = "extras") { keepRowScroll { ExtrasRow(item, PAGE_EDGE) } }
            if (vm.related.isNotEmpty()) item(key = "related") {
                keepRowScroll {
                    // Play is in the header, which has to be back on screen to take focus.
                    RelatedRow(vm, onCardGone = {
                        scope.launch {
                            list.scrollToItem(0)
                            delay(50)
                            runCatching { primaryFocus.requestFocus() }
                        }
                    })
                }
            }
        }
    }

    LaunchedEffect(item.id) { if (!returning && !vm.tabTakesFocus) runCatching { primaryFocus.requestFocus() } }
    TitlePanel(pages, item, vm, fromContinue)
}

/** The text's column: about half the screen, so the backdrop shows on the right. */
private val TEXT_WIDTH = 480.dp
