package io.github.pete_builds.vcrx.tv.ui.browse

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.net.ApiException
import io.github.pete_builds.vcrx.tv.net.HomeRow
import io.github.pete_builds.vcrx.tv.net.Item
import io.github.pete_builds.vcrx.tv.net.Library
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.CardShape
import io.github.pete_builds.vcrx.tv.ui.components.EmptyView
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** How many titles each genre row asks for. */
private const val GENRE_ROW_ITEMS = 20

/**
 * A movie or TV library's Recommended rows ([MovieRows], [ShowRows]): one Home
 * request, the library's genre counts, then a request per leading genre (and,
 * for films, per largest collection), all at once. Kept per library so the
 * rows and the chosen mode survive a trip to Details.
 */
class LibraryRowsViewModel(private val graph: AppGraph, private val library: Library) : ViewModel() {
    var state by mutableStateOf<LoadState<List<HomeRow>>>(LoadState.Loading)
        private set

    /** Recommended (rows) or the full grid. */
    var recommended by mutableStateOf(true)

    private var loadedAt = 0L

    init {
        load()
    }

    fun load(quiet: Boolean = false) {
        if (!quiet) state = LoadState.Loading
        viewModelScope.launch {
            state = try {
                val rows = coroutineScope {
                    val home = async { graph.api.home() }
                    val collections = async { if (library.kind == "movie") collectionRows() else emptyList() }
                    val genres = genreRows()
                    if (library.kind == "movie") {
                        MovieRows.build(library.id, home.await(), collections.await(), genres)
                    } else {
                        ShowRows.build(library.id, home.await(), genres)
                    }
                }
                loadedAt = SystemClock.elapsedRealtime()
                LoadState.Ready(rows)
            } catch (e: ApiException) {
                if (quiet && state is LoadState.Ready) state else LoadState.Failed(e)
            }
        }
    }

    /** Genre rows are extras: if they fail, the Home-derived rows still show. */
    private suspend fun genreRows(): List<Pair<String, List<Item>>> = try {
        coroutineScope {
            val genres = ShowRows.topGenres(graph.api.libraryFilters(library.id).genres.map { it.value to it.count })
            genres.map { name ->
                async { name to graph.api.libraryItems(library.id, "added", "desc", GENRE_ROW_ITEMS, 0, genre = name).items }
            }.awaitAll()
        }
    } catch (_: ApiException) {
        emptyList()
    }

    /** The library's largest collections as rows; extras too, so a failure leaves them out. */
    private suspend fun collectionRows(): List<HomeRow> = try {
        coroutineScope {
            MovieRows.topCollections(graph.api.libraryCollections(library.id)).map { c ->
                async {
                    HomeRow(id = "collection:${c.id}", title = c.name, kind = "collection", items = graph.api.collection(c.id).items)
                }
            }.awaitAll()
        }
    } catch (_: ApiException) {
        emptyList()
    }

    /** Continue Watching moves after playback, which happens in another activity. */
    fun refreshIfStale() {
        if (state is LoadState.Ready && SystemClock.elapsedRealtime() - loadedAt > 3_000) load(quiet = true)
    }
}

/**
 * A movie or TV library: Recommended rows of posters first (Continue
 * Watching, Recently Added, then more categories), or All movies / All
 * shows, the full sortable grid, which is still the only way to reach every
 * title. The two buttons sit in one header that never changes place, so
 * switching keeps focus on the button. Back from the grid returns to the
 * rows, on their first card; Back from the rows goes to the rail.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryRowsSection(library: Library, focus: BrowseFocus) {
    val vm = graphViewModel(key = "libraryrows:${library.id}") { LibraryRowsViewModel(it, library) }
    LifecycleResumeEffect(vm) {
        vm.refreshIfStale()
        onPauseOrDispose { }
    }
    var hasFocus by remember { mutableStateOf(false) }
    BackHandler(enabled = hasFocus && !vm.recommended) {
        focus.restoreItemId = null
        focus.restoreRowId = null
        focus.toContent = true
        vm.recommended = true
    }
    val films = library.kind == "movie"
    Column(Modifier.padding(top = 24.dp).onFocusChanged { hasFocus = it.hasFocus }) {
        val grid = if (vm.recommended) null else libraryGridModel(library)
        LibraryHeader(library.name) {
            BrandButton("Recommended", onClick = { vm.recommended = true }, primary = vm.recommended)
            BrandButton(if (films) "All movies" else "All shows", onClick = { vm.recommended = false }, primary = !vm.recommended)
            if (grid != null) SortButtons(grid)
        }
        if (grid != null) {
            LibraryGrid(grid, focus)
        } else {
            LoadStateContent(vm.state, onRetry = { vm.load() }) { rows ->
                if (rows.isEmpty()) {
                    EmptyView(
                        "Nothing to recommend yet",
                        if (films) "Choose All movies to browse every film in this library." else "Choose All shows to browse every show in this library.",
                    )
                } else {
                    val list = rememberLazyListState()
                    val scope = rememberCoroutineScope()
                    val rowScroll = LocalBringIntoViewSpec.current
                    CompositionLocalProvider(LocalBringIntoViewSpec provides RowsSnapThemselves) {
                        LazyColumn(
                            state = list,
                            contentPadding = PaddingValues(top = 20.dp, bottom = 48.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                                HomeRowView(
                                    row, focus, firstRow = index == 0, onFocused = { },
                                    rowScroll = rowScroll,
                                    shape = CardShape.Poster,
                                    modifier = Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(index) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
