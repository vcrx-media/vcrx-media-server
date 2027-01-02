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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Library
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
 * request, this library's own Continue Watching,
 * the library's genre counts, then a request per leading genre (and, for
 * films, per chosen collection), all at once. Kept per library so the rows
 * and the chosen mode survive a trip to Details.
 */
class LibraryRowsViewModel(private val graph: AppGraph, private val library: Library) : ViewModel() {
    private val shown = ShownRows()
    val state: LoadState<List<HomeRow>> get() = shown.state

    /** Recommended (rows) or the full grid. */
    var recommended by mutableStateOf(true)

    private var loadedAt = 0L

    private val films = library.kind == "movie"

    init {
        load()
    }

    fun load(quiet: Boolean = false) {
        if (!quiet) shown.loading()
        viewModelScope.launch {
            try {
                val rows = coroutineScope {
                    val home = async { graph.api.home() }
                    val own = async { ownRow(ShowRows.CONTINUE) }
                    val collections = async { if (films) shelf() else Shelf(emptySet(), emptyList()) }
                    val genres = genreRows()
                    val homeRows = LibraryRows.withOwnRows(home.await(), listOfNotNull(own.await()))
                    if (films) {
                        val shelf = collections.await()
                        MovieRows.build(library.id, homeRows, shelf.rows, shelf.ids, genres)
                    } else {
                        ShowRows.build(library.id, homeRows, genres)
                    }
                }
                loadedAt = SystemClock.elapsedRealtime()
                shown.show(rows)
            } catch (e: ApiException) {
                shown.failed(e, quiet)
            }
        }
    }

    /** This library's own version of a personal row; null (Home's is kept) if it fails, as from an older server. */
    private suspend fun ownRow(id: String): HomeRow? = try {
        graph.api.homeRow("$id:${library.id}")
    } catch (_: ApiException) {
        null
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

    /** The library's collections: their ids, and the chosen few as rows. */
    private class Shelf(val ids: Set<Long>, val rows: List<HomeRow>)

    /**
     * Collection rows are extras too. If the list fails, no collection row
     * shows, Home's included, since which of those the library shows is then
     * unknown.
     */
    private suspend fun shelf(): Shelf = try {
        coroutineScope {
            val all = graph.api.libraryCollections(library.id)
            val rows = MovieRows.topCollections(all).map { c ->
                async {
                    val items = graph.api.collection(c.id, MovieRows.COLLECTION_ROW_ITEMS).items
                    HomeRow(id = "collection:${c.id}", title = c.name, kind = "collection", items = items)
                }
            }.awaitAll()
            Shelf(all.map { it.id }.toSet(), rows)
        }
    } catch (_: ApiException) {
        Shelf(emptySet(), emptyList())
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
 * rows, on their first card (on Recommended when there are none); Back from
 * the rows goes to the top bar.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryRowsSection(library: Library, name: String, focus: BrowseFocus) {
    val vm = graphViewModel(key = "libraryrows:${library.id}") { LibraryRowsViewModel(it, library) }
    LifecycleResumeEffect(vm) {
        vm.refreshIfStale()
        onPauseOrDispose { }
    }
    var hasFocus by remember { mutableStateOf(false) }
    val recommendedButton = remember { FocusRequester() }
    // Handed over only once the grid is gone: its own first card took the focus otherwise,
    // as it went, and the focus fell to the top bar.
    var backToRows by remember { mutableStateOf(false) }
    LaunchedEffect(vm.recommended) {
        if (backToRows) {
            backToRows = false
            focus.toContent = true
        }
    }
    BackHandler(enabled = hasFocus && !vm.recommended) {
        focus.restoreItemId = null
        focus.restoreRowId = null
        vm.recommended = true
        // With rows to show, their first card takes focus; with none (empty,
        // failed or still loading), the Recommended button, so focus is never lost.
        if ((vm.state as? LoadState.Ready)?.value.isNullOrEmpty()) {
            runCatching { recommendedButton.requestFocus() }
        } else {
            backToRows = true
        }
    }
    val films = library.kind == "movie"
    Column(Modifier.padding(top = Space.S).onFocusChanged { hasFocus = it.hasFocus }) {
        val grid = if (vm.recommended) null else libraryGridModel(library)
        LibraryHeader(name) {
            BrandButton(
                "Recommended", onClick = { vm.recommended = true }, primary = vm.recommended,
                modifier = Modifier.focusRequester(recommendedButton),
            )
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
                    StartsOver(list, focus)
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
