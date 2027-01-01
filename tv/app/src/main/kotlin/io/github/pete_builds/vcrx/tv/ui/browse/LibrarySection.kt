package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.LIBRARY_GONE
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.net.PagedList
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.gone
import io.github.pete_builds.vcrx.net.keeping
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import io.github.pete_builds.vcrx.tv.ui.components.EmptyView
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Posters per row in library and search grids: two rows fit under the top bar on a 16:9 screen. */
const val POSTER_COLUMNS = 6

enum class SortField(val api: String, val label: String, val defaultOrder: String) {
    Title("title", "Title", "asc"),
    Added("added", "Recently added", "desc"),
    Year("year", "Year", "desc"),
}

class LibraryViewModel(private val api: ServerApi, private val libraryId: Long) : ViewModel() {
    var sort by mutableStateOf(SortField.Title)
        private set
    var order by mutableStateOf(SortField.Title.defaultOrder)
        private set
    var items by mutableStateOf<List<Item>>(emptyList())
        private set
    var state by mutableStateOf<LoadState<Unit>>(LoadState.Loading)
        private set
    private var pages = pages()
    private var job: Job? = null

    init {
        reload()
    }

    fun chooseSort(field: SortField) {
        if (field == sort) {
            order = if (order == "asc") "desc" else "asc"
        } else {
            sort = field
            order = field.defaultOrder
        }
        reload()
    }

    fun reload() {
        job?.cancel()
        state = LoadState.Loading
        items = emptyList()
        pages = pages()
        job = viewModelScope.launch {
            state = try {
                pages.loadMore()
                items = pages.items
                LoadState.Ready(Unit)
            } catch (e: ApiException) {
                LoadState.Failed(e)
            }
        }
    }

    fun loadMore() {
        if (job?.isActive == true || state !is LoadState.Ready || pages.complete) return
        job = viewModelScope.launch {
            try {
                pages.loadMore()
                items = pages.items.keeping(items)
            } catch (e: ApiException) {
                if (e.gone) {
                    items = emptyList()
                    state = LoadState.Failed(Exception(LIBRARY_GONE, e))
                }
                // After any other failure the next scroll retries; the items already shown stay usable.
            }
        }
    }

    private fun pages(): PagedList<Item> {
        val (by, direction) = sort.api to order
        return PagedList({ it.id }) { offset -> api.libraryItems(libraryId, by, direction, PAGE, offset).let { it.items to it.total } }
    }

    private companion object {
        const val PAGE = 100
    }
}

private fun orderLabel(field: SortField, order: String): String = when (field) {
    SortField.Title -> if (order == "asc") "A to Z" else "Z to A"
    SortField.Added, SortField.Year -> if (order == "desc") "newest" else "oldest"
}

/** The library's grid model, one per library, so sort and scroll survive a trip to Details. */
@Composable
fun libraryGridModel(library: Library): LibraryViewModel =
    graphViewModel(key = librarySection(library.id)) { LibraryViewModel(it.api, library.id) }

@Composable
fun LibrarySection(library: Library, focus: BrowseFocus) {
    val vm = libraryGridModel(library)
    Column(Modifier.padding(top = Space.S)) {
        LibraryHeader(library.name) { SortButtons(vm) }
        LibraryGrid(vm, focus)
    }
}

/** A library page's top line: its name, then the page's own buttons. */
@Composable
fun LibraryHeader(name: String, buttons: @Composable () -> Unit) {
    Row(
        Modifier.padding(horizontal = Space.Page),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label(name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp, top = 12.dp))
        buttons()
    }
}

@Composable
fun SortButtons(vm: LibraryViewModel) {
    SortField.entries.forEach { field ->
        val selected = field == vm.sort
        BrandButton(
            text = if (selected) "${field.label}, ${orderLabel(field, vm.order)}" else field.label,
            onClick = { vm.chooseSort(field) },
            primary = selected,
        )
    }
}

/** Every title in the library as a poster grid, paged in as it scrolls. */
@Composable
fun LibraryGrid(vm: LibraryViewModel, focus: BrowseFocus) {
    val grid = rememberLazyGridState()
    StartsOver(grid, focus)
    Column {
        LoadStateContent(vm.state, onRetry = vm::reload) {
            if (vm.items.isEmpty()) {
                EmptyView("This library is empty", "Scan it on the server, or check that its folder is mounted.")
            } else {
                LazyVerticalGrid(
                    state = grid,
                    columns = GridCells.Fixed(POSTER_COLUMNS),
                    contentPadding = PaddingValues(start = Space.Page, end = Space.Page, top = 20.dp, bottom = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    itemsIndexed(vm.items, key = { _, item -> item.id }) { index, item ->
                        GridCard(item, index, focus)
                    }
                }
                LaunchedEffect(grid, vm.items.size) {
                    snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                        .collect { last -> if (last >= vm.items.size - 24) vm.loadMore() }
                }
            }
        }
    }
}
