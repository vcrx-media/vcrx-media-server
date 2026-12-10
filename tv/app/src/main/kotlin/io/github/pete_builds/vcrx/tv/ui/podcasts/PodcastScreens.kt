package io.github.pete_builds.vcrx.tv.ui.podcasts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.music.MusicPlayer
import io.github.pete_builds.vcrx.tv.music.MusicState
import io.github.pete_builds.vcrx.tv.music.PodcastPlayback
import io.github.pete_builds.vcrx.tv.net.ApiException
import io.github.pete_builds.vcrx.tv.net.Podcast
import io.github.pete_builds.vcrx.tv.net.PodcastCategories
import io.github.pete_builds.vcrx.tv.net.PodcastDirectoryShow
import io.github.pete_builds.vcrx.tv.net.PodcastEpisode
import io.github.pete_builds.vcrx.tv.net.PodcastShowResponse
import io.github.pete_builds.vcrx.tv.net.episodeArtworkUrl
import io.github.pete_builds.vcrx.tv.net.podcastArtworkUrl
import io.github.pete_builds.vcrx.tv.net.podcastCategories
import io.github.pete_builds.vcrx.tv.net.podcastChart
import io.github.pete_builds.vcrx.tv.net.podcastContinue
import io.github.pete_builds.vcrx.tv.net.podcastNewEpisodes
import io.github.pete_builds.vcrx.tv.net.podcastProgress
import io.github.pete_builds.vcrx.tv.net.podcastSearch
import io.github.pete_builds.vcrx.tv.net.podcastSetCategories
import io.github.pete_builds.vcrx.tv.net.podcastSetPlayed
import io.github.pete_builds.vcrx.tv.net.podcastShow
import io.github.pete_builds.vcrx.tv.net.podcastSubscribe
import io.github.pete_builds.vcrx.tv.net.podcasts
import io.github.pete_builds.vcrx.tv.ui.browse.BrowseFocus
import io.github.pete_builds.vcrx.tv.ui.browse.PODCASTS
import io.github.pete_builds.vcrx.tv.ui.browse.inFrontNow
import io.github.pete_builds.vcrx.tv.ui.browse.itemFocus
import io.github.pete_builds.vcrx.tv.ui.components.AppIcons
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.BrandChip
import io.github.pete_builds.vcrx.tv.ui.components.BrandRow
import io.github.pete_builds.vcrx.tv.ui.components.EmptyView
import io.github.pete_builds.vcrx.tv.ui.components.FrameCard
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.components.TvTextField
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.lma.FrontRow
import io.github.pete_builds.vcrx.tv.ui.music.LocalMusicNav
import io.github.pete_builds.vcrx.tv.ui.music.MusicCard
import io.github.pete_builds.vcrx.tv.ui.music.SquareArt
import io.github.pete_builds.vcrx.tv.ui.music.clock
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Graphite
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What the dashboard loads for this person on every visit: everything but Popular. */
data class PodcastsMine(val shows: List<Podcast>, val fresh: List<PodcastEpisode>, val continuing: List<PodcastEpisode>)

/** The Podcasts page shows the dashboard, the directory search, or the category picker. */
enum class PodcastsMode { Dashboard, Search, Categories }

class PodcastsViewModel(private val graph: AppGraph) : ViewModel() {
    var mine by mutableStateOf<LoadState<PodcastsMine>>(LoadState.Loading)
        private set

    /** GET /me's podcast_search: Search, Categories and the Popular rows. */
    var search by mutableStateOf(false)
        private set
    var categories by mutableStateOf<PodcastCategories?>(null)
        private set
    val charts = mutableStateMapOf<Int, LoadState<List<PodcastDirectoryShow>>>()

    /** Feeds a subscribe is running for: the one answer the page waits on, never a mark of its own. */
    var adding by mutableStateOf(emptySet<String>())
        private set

    /** The last subscribe's outcome, in words. */
    var notice by mutableStateOf<String?>(null)
        private set
    var allNew by mutableStateOf(false)
    var mode by mutableStateOf(PodcastsMode.Dashboard)
        private set

    // The category picker.
    var picks by mutableStateOf(emptyList<Int>())
        private set
    var saving by mutableStateOf(false)
        private set
    var pickerError by mutableStateOf<String?>(null)
        private set

    // The directory search.
    var query by mutableStateOf("")
    var searched by mutableStateOf("")
        private set
    var results by mutableStateOf<LoadState<List<PodcastDirectoryShow>>?>(null)
        private set

    // Above init, which starts the first load.
    private var job: Job? = null
    private var searchJob: Job? = null
    private var resumeJob: Job? = null
    private var meKnown = false
    private var categoriesLoading = false

    /** The charts being asked for now, so a second ask (Try again pressed twice, a resume) waits for the first. */
    private val asking = HashSet<Int>()

    /** Moves on with every save, so a categories load that started before a save and answers after it is dropped. */
    private var categoriesRevision = 0

    init {
        load()
    }

    /**
     * Loads the person's shows, new episodes and Continue listening at once. [quiet]
     * keeps the page on screen and on failure: the refresh each time Podcasts comes
     * back into view, and the reload after a subscribe. The latest load wins.
     */
    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) mine = LoadState.Loading
        job = viewModelScope.launch {
            if (!meKnown) {
                try {
                    search = graph.api.me().podcastSearch
                    meKnown = true
                } catch (_: ApiException) {
                    // Asked again on the next load; without it the page has no search.
                }
            }
            if (search) {
                if (categories == null) loadCategories() else loadCharts()
            }
            mine = try {
                coroutineScope {
                    val shows = async { graph.api.podcasts() }
                    val fresh = async { graph.api.podcastNewEpisodes(PodcastDashboard.NEW_LIMIT) }
                    val continuing = async { graph.api.podcastContinue() }
                    LoadState.Ready(PodcastsMine(shows.await(), fresh.await(), continuing.await()))
                }
            } catch (e: ApiException) {
                if (quiet && mine is LoadState.Ready) mine else LoadState.Failed(e)
            }
        }
    }

    private fun loadCategories() {
        if (categoriesLoading) return
        categoriesLoading = true
        val startedAt = categoriesRevision
        viewModelScope.launch {
            try {
                val answer = graph.api.podcastCategories()
                if (startedAt == categoriesRevision) {
                    categories = answer
                    // First open: ask, unless the person already went to search.
                    if (PodcastDashboard.shouldAsk(search, answer) && mode == PodcastsMode.Dashboard) openPicker()
                    loadCharts()
                }
            } catch (_: ApiException) {
                // No Popular rows this time; the next visit asks again.
            } finally {
                categoriesLoading = false
            }
        }
    }

    /** Asks for each picked category's chart not already loaded or being asked for; one slow chart holds up no other. */
    private fun loadCharts() {
        val c = categories ?: return
        for (category in PodcastDashboard.pickedRows(c)) {
            if (charts[category.id] !is LoadState.Ready) loadChart(category.id)
        }
    }

    /** A failed row keeps its message and Try again on screen while it asks again, so focus has somewhere to stay. */
    fun loadChart(genreId: Int) {
        if (!asking.add(genreId)) return
        if (charts[genreId] == null) charts[genreId] = LoadState.Loading
        viewModelScope.launch {
            try {
                charts[genreId] = LoadState.Ready(graph.api.podcastChart(genreId).shows)
            } catch (e: ApiException) {
                charts[genreId] = LoadState.Failed(e)
            } finally {
                asking.remove(genreId)
            }
        }
    }

    fun openPicker() {
        val c = categories ?: return
        picks = c.picked
        pickerError = null
        mode = PodcastsMode.Categories
    }

    fun togglePick(id: Int) {
        picks = PodcastDashboard.toggle(picks, id)
    }

    /** Saves [ids] as the person's categories (an empty list is a choice of none) and goes back to the dashboard. */
    fun saveCategories(ids: List<Int>) {
        if (saving) return
        saving = true
        pickerError = null
        viewModelScope.launch {
            try {
                val answer = graph.api.podcastSetCategories(ids)
                categoriesRevision++
                categories = answer
                mode = PodcastsMode.Dashboard
                loadCharts()
            } catch (e: ApiException) {
                pickerError = e.message ?: "Could not save the categories."
            } finally {
                saving = false
            }
        }
    }

    /** Skip on first open saves a choice of none, so the question is asked once, as on the web; later it is Cancel. */
    fun leavePicker() {
        if (categories?.chosen == false) saveCategories(emptyList()) else mode = PodcastsMode.Dashboard
    }

    fun openSearch() {
        mode = PodcastsMode.Search
    }

    fun leaveSearch() {
        mode = PodcastsMode.Dashboard
    }

    /**
     * Searches when asked (the keyboard's search key or the button), never on each
     * keystroke and never after a subscribe: every search sends its words to Apple.
     */
    fun runSearch() = submit(query.trim())

    /** The search that failed, again. */
    fun retrySearch() = submit(searched)

    private fun submit(q: String) {
        searchJob?.cancel()
        searched = q
        if (q.isEmpty()) {
            results = null
            return
        }
        searchJob = viewModelScope.launch {
            results = LoadState.Loading
            results = try {
                LoadState.Ready(PodcastDashboard.eachFeedOnce(graph.api.podcastSearch(q)))
            } catch (e: ApiException) {
                LoadState.Failed(e)
            }
        }
    }

    /**
     * Subscribes to [show], then loads the person's shows and the rows again, so
     * Subscribed comes from the server's list. The show reads Adding until that
     * reload has landed.
     */
    fun subscribe(show: PodcastDirectoryShow) {
        val feed = show.feedUrl
        if (feed.isBlank() || feed in adding) return
        adding = adding + feed
        notice = null
        viewModelScope.launch {
            try {
                val p = graph.api.podcastSubscribe(feed)
                notice = "Subscribed to ${p.title.ifEmpty { show.title }}."
                reloadAndWait()
            } catch (e: ApiException) {
                notice = e.message ?: "Could not add that show."
            } finally {
                adding = adding - feed
            }
        }
    }

    /** Reloads, and waits for the latest load, whichever subscribe started it. */
    private suspend fun reloadAndWait() {
        load(quiet = true)
        while (true) {
            val running = job ?: return
            running.join()
            if (running === job) return
        }
    }

    /**
     * Plays a Continue listening episode from the place the server has for it now
     * (another device may have moved it since the row loaded), or the row's when it
     * does not answer. Only the latest press plays.
     */
    fun resume(episode: PodcastEpisode, play: (PodcastEpisode) -> Unit) {
        resumeJob?.cancel()
        resumeJob = viewModelScope.launch {
            val now = try {
                graph.api.podcastProgress(episode.id).let { episode.copy(positionSeconds = it.positionSeconds, played = it.played) }
            } catch (_: ApiException) {
                episode
            }
            play(now)
        }
    }
}

// Podcast cards share Browse's focus memory with the others, under ids that
// cannot clash with an item's, an album's, an artist's, a band's or a book's.
private fun podcastKey(id: Long) = -(id + (2L shl 40))
private fun episodeKey(id: Long) = -(id + (5L shl 40))
private fun directoryKey(feedUrl: String) = -((feedUrl.hashCode().toLong() and 0xffffffffL) + (6L shl 40))

private val CARD_WIDTH = 150.dp
private val LIST_WIDTH = 760.dp

/**
 * Podcasts in the Browse rail (under More when it is full): the dashboard
 * ([PodcastDashboard]), the directory search, or the category picker. Back from
 * search or the picker returns to the dashboard; Back from the dashboard goes to
 * the rail, as from any section.
 */
@Composable
fun PodcastsSection(focus: BrowseFocus) {
    val vm = graphViewModel(key = PODCASTS) { PodcastsViewModel(it) }
    LifecycleResumeEffect(vm) {
        vm.load(quiet = true)
        onPauseOrDispose { }
    }
    val searchButton = remember { FocusRequester() }
    val categoriesButton = remember { FocusRequester() }
    // The page last drawn, so focus returns to the button that leads back to where the person was.
    val shown = remember { arrayOfNulls<PodcastsMode>(1) }
    when (vm.mode) {
        PodcastsMode.Search -> {
            BackHandler(onBack = vm::leaveSearch)
            PodcastSearch(vm, focus)
        }
        PodcastsMode.Categories -> {
            BackHandler(enabled = !vm.saving, onBack = vm::leavePicker)
            CategoryPicker(vm, focus)
        }
        PodcastsMode.Dashboard -> PodcastDashboardPage(vm, focus, searchButton, categoriesButton)
    }
    LaunchedEffect(vm.mode) {
        val was = shown[0]
        shown[0] = vm.mode
        if (vm.mode != PodcastsMode.Dashboard || was == null || was == PodcastsMode.Dashboard) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (was == PodcastsMode.Search) searchButton else categoriesButton).requestFocus() }
    }
}

@Composable
private fun PodcastDashboardPage(
    vm: PodcastsViewModel,
    focus: BrowseFocus,
    searchButton: FocusRequester,
    categoriesButton: FocusRequester,
) {
    val context = LocalContext.current
    val graph = context.graph
    val api = graph.api
    val nav = LocalMusicNav.current
    val player = remember { MusicPlayer.get(graph, context) }
    val playing by player.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ready = (vm.mine as? LoadState.Ready)?.value
    val page = PodcastDashboard.page(
        search = vm.search,
        continuing = ready?.continuing.orEmpty(),
        fresh = ready?.fresh.orEmpty(),
        shows = ready?.shows.orEmpty(),
        allNew = vm.allNew,
        categories = vm.categories,
        charts = vm.charts,
    )
    val shows = ready?.shows.orEmpty()
    val dates = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM) }

    Column(Modifier.padding(top = 24.dp)) {
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Label("Podcasts", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
            if (page.search) {
                BrandButton("Search", onClick = vm::openSearch, icon = Icons.Filled.Search, modifier = Modifier.focusRequester(searchButton))
            }
            page.categoriesButton?.let { label ->
                BrandButton(label, onClick = vm::openPicker, modifier = Modifier.focusRequester(categoriesButton))
            }
        }
        vm.notice?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(start = 24.dp, top = 8.dp))
        }
        LoadStateContent(vm.mine, onRetry = { vm.load() }) { _ ->
            // With Search on top, the rail hands over to it; otherwise to the first card.
            val firstRow = if (page.search) null else page.rows.firstOrNull()?.key
            LazyColumn(contentPadding = PaddingValues(top = 16.dp, bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(page.rows, key = { it.key }) { row ->
                    val first = row.key == firstRow
                    when (row) {
                        is PodcastDashboard.ContinueRow -> FrontRow("Continue listening") {
                            itemsIndexed(row.episodes, key = { _, e -> e.id }) { index, e ->
                                ContinueCard(
                                    e,
                                    onClick = {
                                        focus.restoreItemId = episodeKey(e.id)
                                        focus.restoreRowId = row.key
                                        if (playing.episode?.id == e.id) {
                                            // The player has the freshest place: carry on from it.
                                            if (!playing.playing) player.toggle()
                                            nav.openNowPlaying()
                                        } else {
                                            vm.resume(e) { now ->
                                                if (lifecycle.inFrontNow()) {
                                                    player.playEpisode(now)
                                                    nav.openNowPlaying()
                                                }
                                            }
                                        }
                                    },
                                    focusModifier = itemFocus(focus, episodeKey(e.id), first = first && index == 0, rowId = row.key),
                                )
                            }
                        }
                        is PodcastDashboard.NewRow -> Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Label("New episodes", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 6.dp))
                            row.episodes.forEachIndexed { index, e ->
                                BrandRow(
                                    onClick = {
                                        focus.restoreItemId = episodeKey(e.id)
                                        focus.restoreRowId = row.key
                                        player.playEpisode(e)
                                        nav.openNowPlaying()
                                    },
                                    selected = playing.episode?.id == e.id,
                                    modifier = Modifier.width(LIST_WIDTH).then(itemFocus(focus, episodeKey(e.id), first = first && index == 0, rowId = row.key)),
                                ) {
                                    EpisodeRow(e, withShow = true) { dates.format(java.util.Date(it)) }
                                }
                            }
                            row.more?.let { BrandButton(it, onClick = { vm.allNew = !vm.allNew }, modifier = Modifier.padding(top = 8.dp)) }
                        }
                        is PodcastDashboard.ShowsRow -> FrontRow("Your shows") {
                            itemsIndexed(row.shows, key = { _, p -> p.id }) { index, p ->
                                MusicCard(
                                    title = p.title,
                                    subtitle = p.author.ifEmpty { null },
                                    imageUrl = if (p.hasArtwork) api.podcastArtworkUrl(p.id) else null,
                                    badge = newBadge(p.newCount),
                                    width = CARD_WIDTH,
                                    onClick = {
                                        focus.restoreItemId = podcastKey(p.id)
                                        focus.restoreRowId = row.key
                                        nav.openPodcast(p.id)
                                    },
                                    focusModifier = itemFocus(focus, podcastKey(p.id), first = first && index == 0, rowId = row.key),
                                )
                            }
                        }
                        is PodcastDashboard.NoShows -> Text(row.text, style = MaterialTheme.typography.bodyMedium, color = Gray, modifier = Modifier.padding(horizontal = 24.dp))
                        is PodcastDashboard.PopularRow -> FrontRow(row.title) {
                            items(row.shows, key = { it.feedUrl }) { s ->
                                val id = PodcastDashboard.subscribedId(s.feedUrl, shows)
                                val adding = s.feedUrl in vm.adding
                                MusicCard(
                                    title = s.title,
                                    subtitle = PodcastDashboard.note(s).ifEmpty { null },
                                    // The directory sends no artwork, and the TV never loads any from Apple: the title on a tile.
                                    imageUrl = null,
                                    // Subscribed shows as the badge; otherwise Subscribe, or Adding while it runs.
                                    badge = if (id != null) PodcastDashboard.subscribeLabel(id, adding) else null,
                                    detail = if (id == null) PodcastDashboard.subscribeLabel(null, adding) else null,
                                    width = CARD_WIDTH,
                                    onClick = {
                                        when (val press = PodcastDashboard.press(s.feedUrl, id, adding)) {
                                            is PodcastDashboard.Press.Open -> {
                                                focus.restoreItemId = directoryKey(s.feedUrl)
                                                focus.restoreRowId = row.key
                                                nav.openPodcast(press.podcastId)
                                            }
                                            PodcastDashboard.Press.Subscribe -> vm.subscribe(s)
                                            PodcastDashboard.Press.Wait -> Unit
                                        }
                                    },
                                    focusModifier = itemFocus(focus, directoryKey(s.feedUrl), first = false, rowId = row.key),
                                )
                            }
                        }
                        is PodcastDashboard.PopularFailed -> Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(row.title, style = MaterialTheme.typography.labelLarge)
                            Text(row.message, style = MaterialTheme.typography.bodySmall, color = Gray)
                            BrandButton("Try again", onClick = { vm.loadChart(row.category.id) })
                        }
                    }
                }
            }
        }
    }
    // The rail handed over: Search takes focus when it is there (the cards take it otherwise, through itemFocus).
    LaunchedEffect(page.search, focus.toContent) {
        if (page.search && focus.toContent && focus.restoreItemId == null && lifecycle.inFrontNow()) {
            runCatching { searchButton.requestFocus() }
            focus.toContent = false
        }
    }
}

/** An episode part way through: its artwork with how far through it is, its title, its show and the time left. */
@Composable
private fun ContinueCard(e: PodcastEpisode, onClick: () -> Unit, focusModifier: Modifier) {
    val api = LocalContext.current.graph.api
    Column(Modifier.width(CARD_WIDTH)) {
        FrameCard(onClick = onClick, modifier = Modifier.fillMaxWidth().then(focusModifier)) {
            SquareArt(api.episodeArtworkUrl(e.id), e.podcastTitle.ifEmpty { e.title })
            PodcastPlayback.progress(e)?.let { done ->
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Graphite)) {
                    Box(Modifier.fillMaxWidth(done).height(4.dp).background(Accent))
                }
            }
        }
        Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        val line = listOfNotNull(e.podcastTitle.ifEmpty { null }, PodcastPlayback.remaining(e)).joinToString(" · ")
        if (line.isNotEmpty()) Label(line, style = MaterialTheme.typography.labelSmall, color = Gray)
    }
}

/**
 * The directory search: a field for the on-screen keyboard and Search, then the
 * shows found, each one press from subscribing, or Subscribed, which opens it.
 */
@Composable
private fun PodcastSearch(vm: PodcastsViewModel, focus: BrowseFocus) {
    val nav = LocalMusicNav.current
    val field = remember { FocusRequester() }
    val shows = (vm.mine as? LoadState.Ready)?.value?.shows.orEmpty()
    Column(Modifier.padding(top = 24.dp)) {
        Label("Search podcasts", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 24.dp, top = 12.dp))
        Text(
            "Your server asks Apple's podcast directory; only the words you type are sent.",
            style = MaterialTheme.typography.bodySmall,
            color = Gray,
            modifier = Modifier.padding(start = 24.dp, top = 4.dp, bottom = 12.dp),
        )
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvTextField(
                value = vm.query,
                onValueChange = { vm.query = it },
                label = "Search for a show",
                imeAction = ImeAction.Search,
                onImeAction = vm::runSearch,
                modifier = Modifier.width(480.dp).focusRequester(field),
            )
            BrandButton("Search", onClick = vm::runSearch, primary = true)
        }
        vm.notice?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(start = 24.dp, top = 8.dp))
        }
        val results = vm.results
        Box(Modifier.padding(top = 8.dp)) {
            if (results != null) {
                LoadStateContent(results, onRetry = vm::retrySearch) { found ->
                    if (found.isEmpty()) {
                        EmptyView("No shows found", "Apple's directory has no show matching \"${vm.searched}\".")
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 48.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(found, key = { it.feedUrl }) { s ->
                                val id = PodcastDashboard.subscribedId(s.feedUrl, shows)
                                val adding = s.feedUrl in vm.adding
                                BrandRow(
                                    onClick = {
                                        when (val press = PodcastDashboard.press(s.feedUrl, id, adding)) {
                                            is PodcastDashboard.Press.Open -> {
                                                focus.restoreItemId = directoryKey(s.feedUrl)
                                                focus.restoreRowId = "search"
                                                nav.openPodcast(press.podcastId)
                                            }
                                            PodcastDashboard.Press.Subscribe -> vm.subscribe(s)
                                            PodcastDashboard.Press.Wait -> Unit
                                        }
                                    },
                                    modifier = Modifier.width(LIST_WIDTH).then(itemFocus(focus, directoryKey(s.feedUrl), first = false, rowId = "search")),
                                ) {
                                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                        Column(Modifier.weight(1f)) {
                                            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            val note = PodcastDashboard.note(s, withGenre = true)
                                            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = Gray, maxLines = 1)
                                        }
                                        Label(PodcastDashboard.subscribeLabel(id, adding), style = MaterialTheme.typography.labelLarge, color = if (id != null) Accent else Color.Unspecified)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        // Not when coming back from a show opened here: that result takes focus again.
        if (focus.restoreItemId == null) runCatching { field.requestFocus() }
        focus.toContent = false
    }
}

/**
 * Pick the categories whose Popular rows to show: Apple's top-level podcast
 * genres as chips, in the order picked. On first open Skip saves a choice of
 * none, so the question is asked once; Categories on the page brings it back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryPicker(vm: PodcastsViewModel, focus: BrowseFocus) {
    val c = vm.categories ?: return
    val first = remember { FocusRequester() }
    val firstOpen = !c.chosen
    Column(Modifier.padding(start = 24.dp, top = 36.dp, end = 48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Label("Podcasts", style = MaterialTheme.typography.labelLarge)
        SectionTitle("What do you like to listen to?")
        Text(
            "Pick categories to see their popular podcasts. You can change them later with Categories.",
            style = MaterialTheme.typography.bodyMedium,
            color = Gray,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            c.categories.forEachIndexed { index, category ->
                BrandChip(
                    category.name,
                    selected = category.id in vm.picks,
                    onClick = { vm.togglePick(category.id) },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
        vm.pickerError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Accent) }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BrandButton(if (vm.saving) "Saving" else "Save", onClick = { vm.saveCategories(vm.picks) }, primary = true, enabled = !vm.saving)
            BrandButton(if (firstOpen) "Skip" else "Cancel", onClick = vm::leavePicker, enabled = !vm.saving)
        }
    }
    LaunchedEffect(Unit) {
        runCatching { first.requestFocus() }
        focus.toContent = false
    }
}

/** "3 new", or nothing when there are none. */
fun newBadge(count: Int): String? = if (count > 0) "$count new" else null

class PodcastShowViewModel(private val graph: AppGraph, private val podcastId: Long) : ViewModel() {
    var state by mutableStateOf<LoadState<PodcastShowResponse>>(LoadState.Loading)
        private set

    init {
        load()
    }

    fun load(quiet: Boolean = false) {
        if (!quiet) state = LoadState.Loading
        viewModelScope.launch {
            state = try {
                LoadState.Ready(graph.api.podcastShow(podcastId))
            } catch (e: ApiException) {
                if (quiet && state is LoadState.Ready) state else LoadState.Failed(e)
            }
        }
    }

    fun setPlayed(episode: PodcastEpisode, played: Boolean, onError: (String?) -> Unit) {
        viewModelScope.launch {
            try {
                graph.api.podcastSetPlayed(episode.id, played)
                load(quiet = true)
            } catch (e: ApiException) {
                onError(e.message)
            }
        }
    }
}

/** A show: artwork and facts on the left, its episodes newest first on the right. OK plays one from its saved place. */
@Composable
fun PodcastShowScreen(podcastId: Long) {
    val vm = graphViewModel(key = "podcast:$podcastId") { PodcastShowViewModel(it, podcastId) }
    val context = LocalContext.current
    val graph = context.graph
    val player = remember { MusicPlayer.get(graph, context) }
    val playing by player.state.collectAsState()
    val nav = LocalMusicNav.current
    val first = remember { FocusRequester() }
    var error by remember { mutableStateOf<String?>(null) }
    val dates = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM) }

    // Back from Now Playing: the places saved while it played show here.
    LifecycleResumeEffect(vm) {
        vm.load(quiet = true)
        onPauseOrDispose { }
    }
    LoadStateContent(vm.state, onRetry = { vm.load() }) { show ->
        val p = show.podcast
        Row(Modifier.fillMaxSize().padding(start = 48.dp, top = 40.dp, end = 32.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SquareArt(if (p.hasArtwork) graph.api.podcastArtworkUrl(p.id) else null, p.title)
                Spacer(Modifier.height(10.dp))
                Label("Podcast", color = Accent)
                Text(p.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (p.author.isNotEmpty()) Text(p.author, style = MaterialTheme.typography.titleMedium, color = Gray, maxLines = 1)
                val facts = listOfNotNull(
                    if (show.total == 1) "1 episode" else "${show.total} episodes",
                    "${p.newCount} new".takeIf { p.newCount > 0 },
                ).joinToString(" · ")
                Text(facts, style = MaterialTheme.typography.bodyMedium, color = Gray)
                if (p.description.isNotEmpty()) {
                    Text(p.description, style = MaterialTheme.typography.bodySmall, color = Gray, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Accent) }
            }
            if (show.episodes.isEmpty()) {
                EmptyView("No episodes yet", "The feed lists none. The server reads it again every few hours.")
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(show.episodes, key = { it.id }) { e ->
                        val isFirst = e.id == show.episodes.first().id
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BrandRow(
                                onClick = {
                                    player.playEpisode(e)
                                    nav.openNowPlaying()
                                },
                                selected = playing.episode?.id == e.id,
                                modifier = Modifier.weight(1f).then(if (isFirst) Modifier.focusRequester(first) else Modifier),
                            ) {
                                EpisodeRow(e) { dates.format(java.util.Date(it)) }
                            }
                            BrandButton(
                                if (e.played) "Unplayed" else "Played",
                                onClick = { vm.setPlayed(e, !e.played) { error = it } },
                            )
                        }
                    }
                }
            }
        }
        LaunchedEffect(p.id) { runCatching { first.requestFocus() } }
    }
}

/** One episode: its title, date and length or time left, and how far through it is. [withShow] adds the show's name, for lists across shows. */
@Composable
private fun EpisodeRow(e: PodcastEpisode, withShow: Boolean = false, date: (Long) -> String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (e.new) Label("New", style = MaterialTheme.typography.labelSmall, color = Accent)
            Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = if (e.played) Gray else Color.Unspecified)
        }
        val show = e.podcastTitle.takeIf { withShow && it.isNotEmpty() }
        val line = listOfNotNull(show, e.publishedAt?.let(date), PodcastPlayback.remaining(e)).joinToString(" · ")
        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, color = Gray, maxLines = 1)
        PodcastPlayback.progress(e)?.let { fraction ->
            Box(Modifier.fillMaxWidth().height(3.dp).background(Graphite, RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(Accent, RoundedCornerShape(2.dp)))
            }
        }
    }
}

/**
 * Now Playing for a podcast episode: the artwork, the episode, a progress bar,
 * play and pause, back 15 and forward 30 seconds, and the speed. The place is
 * saved on the server as it plays (MusicPlayer), so the web and the phone
 * carry on from here.
 */
@Composable
fun PodcastNowPlaying(s: MusicState, player: MusicPlayer) {
    val e = s.episode ?: return
    val api = LocalContext.current.graph.api
    val playPause = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(start = 48.dp, top = 40.dp, end = 48.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            SquareArt(api.episodeArtworkUrl(e.id), e.podcastTitle, Modifier.width(300.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(e.podcastTitle, color = Accent)
                Text(e.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (e.description.isNotEmpty()) {
                    Text(e.description, style = MaterialTheme.typography.bodySmall, color = Gray, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val fraction = if (s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(6.dp).background(Graphite, RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(fraction).height(6.dp).background(Accent, RoundedCornerShape(3.dp)))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock(s.positionMs), style = MaterialTheme.typography.labelSmall, color = Gray)
            Text(clock(s.durationMs), style = MaterialTheme.typography.labelSmall, color = Gray)
        }
        s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Accent, maxLines = 2) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandButton("15 s", onClick = { player.seekBy(-PodcastPlayback.SKIP_BACK_MS) }, icon = AppIcons.Rewind)
            BrandButton(
                if (s.playing) "Pause" else "Play",
                onClick = player::toggle,
                primary = true,
                icon = if (s.playing) AppIcons.Pause else Icons.Filled.PlayArrow,
                modifier = Modifier.focusRequester(playPause),
            )
            BrandButton("30 s", onClick = { player.seekBy(PodcastPlayback.SKIP_FORWARD_MS) }, icon = AppIcons.Forward)
            BrandButton("Speed ${PodcastPlayback.speedLabel(s.speed)}", onClick = player::cycleSpeed)
            BrandButton("Stop", onClick = player::stop)
        }
    }
    LaunchedEffect(e.id) { runCatching { playPause.requestFocus() } }
}
