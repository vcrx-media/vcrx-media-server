package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PagedList
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.keeping
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The most titles the server gives in one answer. */
private const val PAGE = 500

/** How far from the last title held the next page is asked for: about ten rows on a phone. */
private const val AHEAD = 30

/**
 * One library's titles, A to Z, a page at a time. Kept while a title's page is
 * open over it. [place] is the title at the top of the screen when Android closed
 * the app and brings it back: the first load reads as far as that.
 */
class LibraryModel(api: ServerApi, libraryId: Long, private val place: Int) : ViewModel() {
    private val pages = PagedList<Item>({ it.id }) { offset ->
        api.libraryItems(libraryId, "title", "asc", PAGE, offset).let { it.items to it.total }
    }
    var state by mutableStateOf<Load<List<Item>>>(Load.Loading)
        private set
    var complete by mutableStateOf(false)
        private set

    /** Why the next page did not come. */
    var error by mutableStateOf<String?>(null)
        private set

    private val oneAtATime = Mutex()
    private var more: Job? = null

    init {
        load()
    }

    fun load() {
        state = Load.Loading
        viewModelScope.launch {
            try {
                read { pages.read(place + 1) }
            } catch (e: ApiException) {
                state = Load.Failed(e.message ?: "Something went wrong.")
            }
        }
    }

    fun loadMore() {
        if (more?.isActive == true || complete) return
        error = null
        more = viewModelScope.launch {
            try {
                read { pages.loadMore() }
            } catch (e: ApiException) {
                error = e.message ?: "The next titles did not load."
            }
        }
    }

    /** Back on this screen: what was watched meanwhile shows, and the list stays as it is until the answer is in. */
    fun refresh() {
        if (state !is Load.Ready) return
        viewModelScope.launch {
            try {
                read { pages.read(pages.items.size) }
            } catch (_: ApiException) {
                // The titles already shown stay usable.
            }
        }
    }

    private suspend fun read(step: suspend () -> Unit) = oneAtATime.withLock {
        step()
        val shown = (state as? Load.Ready)?.value.orEmpty()
        state = Load.Ready(pages.items.keeping(shown))
        complete = pages.complete
    }
}

/** One library's titles, A to Z; more load as the list nears its end. */
@Composable
fun LibraryScreen(libraryId: Long, onItem: (Long) -> Unit) {
    val api = LocalContext.current.graph.api
    val grid = rememberLazyGridState()
    val model = viewModel { LibraryModel(api, libraryId, place = grid.firstVisibleItemIndex) }
    LaunchedEffect(model) { model.refresh() }
    LoadView(model.state, onRetry = model::load) { items ->
        if (items.isEmpty()) return@LoadView Message("This library is empty.")
        val nearEnd by remember(items.size) {
            derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= items.size - AHEAD }
        }
        LaunchedEffect(nearEnd, items.size) { if (nearEnd) model.loadMore() }
        ItemGrid(items, onItem, grid, footer = if (model.complete) null else ({ MoreToCome(model.error, onRetry = model::loadMore) }))
    }
}
