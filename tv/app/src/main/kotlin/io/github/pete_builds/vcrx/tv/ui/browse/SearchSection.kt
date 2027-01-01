package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.remote.RemoteWant
import io.github.pete_builds.vcrx.tv.ui.components.EmptyView
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.TvTextField
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SearchViewModel(private val graph: AppGraph) : ViewModel() {
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf<LoadState<List<Item>>?>(null)
        private set
    private var job: Job? = null

    /** The words came from a phone: the results take the focus, not the field and its keyboard. */
    var sent by mutableStateOf(false)
        private set

    fun onSent(text: String) {
        onQuery(text, immediate = true)
        sent = true
    }

    /** Searches as the user types, after a short pause so each keystroke is not a request. */
    fun onQuery(text: String, immediate: Boolean = false) {
        query = text
        sent = false
        job?.cancel()
        val q = text.trim()
        if (q.isEmpty()) {
            results = null
            return
        }
        job = viewModelScope.launch {
            if (!immediate) delay(350)
            results = LoadState.Loading
            results = try {
                LoadState.Ready(graph.api.search(q))
            } catch (e: ApiException) {
                LoadState.Failed(e)
            }
        }
    }
}

@Composable
fun SearchSection(focus: BrowseFocus) {
    val vm = graphViewModel(key = SEARCH) { SearchViewModel(it) }
    val fieldFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val remote = LocalContext.current.graph.phoneRemote
    val want by remote.want.collectAsState()
    LaunchedEffect(want) {
        (want as? RemoteWant.Search)?.let {
            vm.onSent(it.text)
            remote.want.value = null
        }
    }

    Column(Modifier.padding(top = Space.S)) {
        TvTextField(
            value = vm.query,
            onValueChange = { vm.onQuery(it) },
            label = "Search movies, shows and episodes",
            imeAction = ImeAction.Search,
            onImeAction = { vm.onQuery(vm.query, immediate = true) },
            modifier = Modifier.padding(horizontal = Space.Page).width(560.dp).focusRequester(fieldFocus),
        )
        val results = vm.results
        Box(Modifier.padding(top = 8.dp)) {
            when {
                results == null -> Label(
                    "Type a title",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = Space.Page, vertical = 24.dp),
                )
                else -> LoadStateContent(results, onRetry = { vm.onQuery(vm.query, immediate = true) }) { items ->
                    if (items.isEmpty()) {
                        if (vm.sent) {
                            // Nothing else can take the focus here.
                            LaunchedEffect(items) {
                                runCatching { fieldFocus.requestFocus() }
                                keyboard?.hide()
                                focus.toContent = false
                            }
                        }
                        EmptyView("No matches", "Nothing on this server matches \"${vm.query.trim()}\".")
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(POSTER_COLUMNS),
                            contentPadding = PaddingValues(start = Space.Page, end = Space.Page, top = 16.dp, bottom = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                                // Only a returning card, or the first one for a phone's search, takes focus here; the field keeps it while typing.
                                GridCard(item, index = if (focus.restoreItemId == item.id || (vm.sent && index == 0)) 0 else -1, focus = focus)
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        if (focus.toContent && focus.restoreItemId == null && !vm.sent) {
            runCatching { fieldFocus.requestFocus() }
            focus.toContent = false
        }
    }
}
