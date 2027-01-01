package io.github.pete_builds.vcrx.tv.ui.podcasts

import android.os.SystemClock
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import io.github.pete_builds.vcrx.music.PodcastPlayback
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.music.MusicPlayer
import io.github.pete_builds.vcrx.tv.music.MusicState
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Podcast
import io.github.pete_builds.vcrx.net.PodcastCategories
import io.github.pete_builds.vcrx.net.PodcastDirectoryShow
import io.github.pete_builds.vcrx.net.PodcastEpisode
import io.github.pete_builds.vcrx.net.PodcastShowResponse
import io.github.pete_builds.vcrx.net.episodeArtworkUrl
import io.github.pete_builds.vcrx.net.podcastArtworkUrl
import io.github.pete_builds.vcrx.net.podcastCategories
import io.github.pete_builds.vcrx.net.podcastChart
import io.github.pete_builds.vcrx.net.podcastContinue
import io.github.pete_builds.vcrx.net.podcastNewEpisodes
import io.github.pete_builds.vcrx.net.podcastProgress
import io.github.pete_builds.vcrx.net.podcastSearch
import io.github.pete_builds.vcrx.net.podcastSetCategories
import io.github.pete_builds.vcrx.net.podcastSetPlayed
import io.github.pete_builds.vcrx.net.podcastSubscribe
import io.github.pete_builds.vcrx.net.podcasts
import io.github.pete_builds.vcrx.net.wholePodcastShow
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the dashboard loads for this person on every visit: everything but Popular. */
data class PodcastsMine(val shows: List<Podcast>, val fresh: List<PodcastEpisode>, val continuing: List<PodcastEpisode>)

/** The Podcasts page shows the dashboard, the directory search, or the category picker. */
enum class PodcastsMode { Dashboard, Search, Categories }

class PodcastsViewModel(private val graph: AppGraph) : ViewModel() {
    var mine by mutableStateOf<LoadState<PodcastsMine>>(LoadState.Loading)
        private set

    /** Moves on with each list of shows and episodes the server answers, for checks that run after a reload lands. */
    var mineVersion by mutableIntStateOf(0)
        private set

    /** GET /me's podcast_search: Search, Categories and the Popular rows. Asked again on each entry. */
    var search by mutableStateOf(false)
        private set
    var categories by mutableStateOf<PodcastCategories?>(null)
        private set

    /** The categories were loaded on this entry, so a save from the picker starts from the person's current choice. */
    var categoriesFresh by mutableStateOf(false)
        private set
    val charts = mutableStateMapOf<Int, LoadState<List<PodcastDirectoryShow>>>()

    /** When each Ready chart was loaded (elapsed realtime), for [PodcastDashboard.chartStale]. */
    private val chartLoadedAt = HashMap<Int, Long>()

    /** A chart whose Try again just worked while its button had focus: its first card takes focus once. */
    var focusChart by mutableStateOf<Int?>(null)

    /** The chart whose Try again button has focus now, if any. */
    var retryFocused: Int? = null

    /**
     * False from an entry until that entry's reload has answered: the rows on screen
     * are the old ones, so the card to return to waits ([PodcastDashboard.restoreStep]).
     */
    var settled by mutableStateOf(false)
        private set

    /** Feeds a subscribe is running for. */
    var adding by mutableStateOf(emptySet<String>())
        private set

    /** The server's answers to subscribes (feed to show id), until a list of shows loaded after them replaces them. */
    var confirmed by mutableStateOf(emptyMap<String, Long>())
        private set

    /** The last subscribe's outcome, in words, for a few seconds or until the next action. */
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

    private var job: Job? = null
    private var searchJob: Job? = null
    private var resumeJob: Job? = null
    private var noticeJob: Job? = null
    private var categoriesJob: Job? = null

    /** The charts being asked for now, so a second ask (Try again pressed twice, an entry) waits for the first. */
    private val asking = HashSet<Int>()

    /** Charts whose Try again was pressed while an ask was already running: its answer hands focus over. */
    private val retryWaiting = HashSet<Int>()

    /** Continue listening, asked again after the player saves a place ([Refetch]). */
    private val continueRefetch = Refetch(
        viewModelScope,
        CONTINUE_QUIET_MS,
        fetch = { graph.api.podcastContinue() },
        publish = { list, token ->
            // Kept apart from the page, so a refetch that lands while a load runs is not lost to the load's older answer (#196).
            latestContinue = token to list
            (mine as? LoadState.Ready)?.value?.let { page ->
                mine = LoadState.Ready(page.copy(continuing = list))
                // An episode joined or left the row: New episodes and Your shows' counts may have moved too (#196).
                if (page.continuing.map { it.id }.toSet() != list.map { it.id }.toSet()) load(quiet = true)
            }
        },
    )

    /** The newest Continue listening answer and its ask's number ([Refetch.ask]). */
    private var latestContinue: Pair<Int, List<PodcastEpisode>>? = null

    /**
     * Moves on when a save answers. A categories load that was already under way
     * then may answer with the choice from before the save, after it: such an
     * answer is dropped, so a save is never undone by an older read.
     */
    private var categoriesRevision = 0

    /**
     * Each time Podcasts comes into view: asks GET /me again (podcast search may
     * have been switched), the categories (another device may have changed them),
     * charts older than [PodcastDashboard.CHART_MAX_AGE_MS], and the person's shows
     * and episodes. What is on screen stays while it asks.
     */
    fun enter() {
        // The picker only ever shows this entry's choice: it closes, and a first-open one comes back once that has loaded.
        if (mode == PodcastsMode.Categories) go(PodcastsMode.Dashboard)
        // Only this entry's categories may count as fresh.
        categoriesJob?.cancel()
        categoriesFresh = false
        settled = false
        revalidating = true
        load(quiet = mine is LoadState.Ready)
    }

    /** An entry's checks are still to run; a load that replaces the entry's load (a save, a subscribe) runs them instead. */
    private var revalidating = false

    /**
     * Loads the person's shows, new episodes and Continue listening at once.
     * [quiet] keeps the page on screen and on failure. The latest load wins.
     */
    fun load(quiet: Boolean = false) {
        job?.cancel()
        if (!quiet) mine = LoadState.Loading
        job = viewModelScope.launch {
            if (revalidating) {
                try {
                    search = graph.api.me().podcastSearch
                } catch (_: ApiException) {
                    // Kept as it was; asked again on the next entry.
                }
                // Search was switched off on the server: no search page or picker to stay on.
                if (!search && mode != PodcastsMode.Dashboard) go(PodcastsMode.Dashboard)
                if (search) loadCategories()
                revalidating = false
            }
            // A subscribe confirmed before this load started is in the list this load brings.
            val replacing = confirmed.keys
            val continueAsk = continueRefetch.ask()
            try {
                val loaded = coroutineScope {
                    val shows = async { graph.api.podcasts() }
                    val fresh = async { graph.api.podcastNewEpisodes(PodcastDashboard.NEW_LIMIT) }
                    val continuing = async { graph.api.podcastContinue() }
                    PodcastsMine(shows.await(), fresh.await(), continuing.await())
                }
                // A Continue refetch asked after this load began, and answered, has the newer row (#196).
                val newer = latestContinue?.takeIf { it.first > continueAsk }?.second
                if (newer == null) latestContinue = continueAsk to loaded.continuing
                mine = LoadState.Ready(loaded.copy(continuing = newer ?: loaded.continuing))
                confirmed = confirmed - replacing
                mineVersion++
            } catch (e: ApiException) {
                if (!(quiet && mine is LoadState.Ready)) mine = LoadState.Failed(e)
            }
            settled = true
        }
    }

    /** The player saved a place: Continue listening is asked for again once the saves stop for a moment. */
    fun onEpisodeSaved() = continueRefetch.poke()

    private fun loadCategories() {
        categoriesJob?.cancel()
        val startedAt = categoriesRevision
        categoriesJob = viewModelScope.launch {
            try {
                val answer = graph.api.podcastCategories()
                if (startedAt != categoriesRevision) return@launch
                categories = answer
                categoriesFresh = true
                askIfNeverChosen()
                loadCharts()
            } catch (_: ApiException) {
                // No Popular rows this time; the next entry asks again.
            }
        }
    }

    /** First open: the picker, unless the person is in search, where it waits for the return to the dashboard. */
    private fun askIfNeverChosen() {
        if (mode == PodcastsMode.Dashboard && PodcastDashboard.shouldAsk(search, categories)) openPicker()
    }

    /** Asks for each picked category's chart that is missing or older than an hour; one slow chart holds up no other. */
    private fun loadCharts() {
        val c = categories ?: return
        val now = SystemClock.elapsedRealtime()
        for (category in PodcastDashboard.pickedRows(c)) {
            val shown = charts[category.id] is LoadState.Ready
            if (!shown || PodcastDashboard.chartStale(chartLoadedAt[category.id], now)) loadChart(category.id)
        }
    }

    /**
     * Asks for one chart. A chart on screen stays there while it is asked for again,
     * and stays if that fails; a failed one keeps its Try again until the answer.
     */
    fun loadChart(genreId: Int, retry: Boolean = false) {
        if (!asking.add(genreId)) {
            // Already being asked for (an entry): Try again's focus goes with that answer (#196).
            if (retry) retryWaiting += genreId
            return
        }
        if (charts[genreId] == null) charts[genreId] = LoadState.Loading
        viewModelScope.launch {
            try {
                charts[genreId] = LoadState.Ready(graph.api.podcastChart(genreId).shows)
                chartLoadedAt[genreId] = SystemClock.elapsedRealtime()
                if (PodcastDashboard.focusAfterRetry(retry || retryWaiting.remove(genreId), retryFocused, genreId)) focusChart = genreId
            } catch (e: ApiException) {
                if (charts[genreId] !is LoadState.Ready) charts[genreId] = LoadState.Failed(e)
            } finally {
                asking.remove(genreId)
                retryWaiting.remove(genreId)
            }
        }
    }

    /** Opens the picker on this entry's choice; until that has loaded it does not open. */
    fun openPicker() {
        if (!categoriesFresh) return
        val c = categories ?: return
        clearNotice()
        picks = c.picked
        pickerError = null
        go(PodcastsMode.Categories)
    }

    fun togglePick(id: Int) {
        if (!categoriesFresh) return
        picks = PodcastDashboard.toggle(picks, id)
    }

    /** Saves [ids] as the person's categories (an empty list is a choice of none) and goes back to the dashboard. */
    fun saveCategories(ids: List<Int>) {
        if (saving || !categoriesFresh) return
        saving = true
        pickerError = null
        viewModelScope.launch {
            try {
                val answer = graph.api.podcastSetCategories(ids)
                categoriesRevision++
                categories = answer
                // The save's answer is the person's choice now, whatever an entry meanwhile did (#196).
                categoriesFresh = true
                // Only from the picker that saved: not if the person moved on to Search meanwhile (#196).
                if (mode == PodcastsMode.Categories) go(PodcastsMode.Dashboard)
                loadCharts()
            } catch (e: ApiException) {
                pickerError = e.message ?: "Could not save the categories."
            } finally {
                saving = false
            }
        }
    }

    /** Skip on first open saves a choice of none, so the question is asked once, as on the web; later it is Cancel. */
    fun skipPicker() {
        if (categories?.chosen == false) saveCategories(emptyList()) else go(PodcastsMode.Dashboard)
    }

    /** Back on the picker ([PodcastDashboard.pickerBack]). */
    fun backFromPicker() {
        when (val back = PodcastDashboard.pickerBack(categories?.chosen == false, picks)) {
            is PodcastDashboard.PickerBack.Save -> saveCategories(back.picks)
            PodcastDashboard.PickerBack.Close -> go(PodcastsMode.Dashboard)
        }
    }

    fun openSearch() {
        clearNotice()
        go(PodcastsMode.Search)
    }

    fun leaveSearch() {
        clearNotice()
        go(PodcastsMode.Dashboard)
        askIfNeverChosen()
    }

    /**
     * Every change of page goes through here: leaving the dashboard forgets a
     * Continue press still waiting for the server, and any change forgets a Try
     * again's focus hand-over.
     */
    private fun go(to: PodcastsMode) {
        if (to != PodcastsMode.Dashboard) cancelResume()
        if (to != mode) focusChart = null
        mode = to
    }

    /**
     * Searches when asked (the keyboard's search key or the button), never on each
     * keystroke and never after a subscribe: every search sends its words to Apple.
     */
    fun runSearch() = submit(query.trim())

    /** The search that failed, again. */
    fun retrySearch() = submit(searched)

    private fun submit(q: String) {
        clearNotice()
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
     * Subscribed comes from the server's list. The server's answer stands in
     * ([confirmed]) until a list loaded after it arrives, in case that reload fails.
     */
    fun subscribe(show: PodcastDirectoryShow) {
        val feed = show.feedUrl
        if (feed.isBlank() || feed in adding) return
        adding = adding + feed
        clearNotice()
        viewModelScope.launch {
            try {
                val p = graph.api.podcastSubscribe(feed)
                confirmed = confirmed + (feed to p.id)
                say("Subscribed to ${p.title.ifEmpty { show.title }}.")
                reloadAndWait()
            } catch (e: ApiException) {
                say(e.message ?: "Could not add that show.")
            } finally {
                adding = adding - feed
            }
        }
    }

    private fun say(text: String) {
        noticeJob?.cancel()
        notice = text
        noticeJob = viewModelScope.launch {
            delay(NOTICE_MS)
            notice = null
        }
    }

    private fun clearNotice() {
        noticeJob?.cancel()
        notice = null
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
     * does not answer. Only the latest press plays; [play] decides whether the answer
     * still applies ([PodcastDashboard.resumeStillApplies]).
     */
    fun resume(episode: PodcastEpisode, play: (PodcastEpisode) -> Unit) {
        clearNotice()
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

    /** Forgets a Continue press still waiting for the server: the page left, or something else started playing. */
    fun cancelResume() {
        resumeJob?.cancel()
        resumeJob = null
    }

    private companion object {
        const val NOTICE_MS = 5_000L

        /** How long the player's saves must stop before Continue listening is asked for again. */
        const val CONTINUE_QUIET_MS = 1_000L
    }
}

private val CARD_WIDTH = 150.dp
private val LIST_WIDTH = 760.dp

/**
 * Podcasts in the top bar (under More when it is full): the dashboard
 * ([PodcastDashboard]), the directory search, or the category picker. Back from
 * search or the picker returns to the dashboard; Back from the dashboard goes to
 * the top bar, as from any section.
 */
@Composable
fun PodcastsSection(focus: BrowseFocus) {
    val vm = graphViewModel(key = PODCASTS) { PodcastsViewModel(it) }
    val context = LocalContext.current
    val player = remember { MusicPlayer.get(context.graph, context) }
    LifecycleResumeEffect(vm) {
        vm.enter()
        onPauseOrDispose { }
    }
    // A Continue press waiting for the server does not play once the page has gone.
    DisposableEffect(vm) {
        onDispose { vm.cancelResume() }
    }
    LaunchedEffect(player) {
        player.episodeSaves.collect { vm.onEpisodeSaved() }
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
            BackHandler(enabled = !vm.saving, onBack = vm::backFromPicker)
            CategoryPicker(vm, focus)
        }
        PodcastsMode.Dashboard -> PodcastDashboardPage(vm, focus, player, searchButton, categoriesButton)
    }
    LaunchedEffect(vm.mode) {
        val was = shown[0]
        shown[0] = vm.mode
        if (vm.mode != PodcastsMode.Dashboard || was == null || was == PodcastsMode.Dashboard) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (was == PodcastsMode.Search) searchButton else categoriesButton).requestFocus() }
    }
}

/**
 * A dashboard card's focus: Browse's usual rules ([itemFocus]) once the entry's
 * reload has answered; until then no card takes focus, so a card to return to is
 * not used up on a row that is about to change.
 */
@Composable
private fun cardFocus(settled: Boolean, focus: BrowseFocus, key: Long, first: Boolean, rowId: String): Modifier =
    if (settled) itemFocus(focus, key, first = first, rowId = rowId) else Modifier

/** Sets the card to take focus back on return. */
private fun BrowseFocus.restoreTo(r: PodcastDashboard.Restore) {
    restoreItemId = r.itemId
    restoreRowId = r.rowId
}

@Composable
private fun PodcastDashboardPage(
    vm: PodcastsViewModel,
    focus: BrowseFocus,
    player: MusicPlayer,
    searchButton: FocusRequester,
    categoriesButton: FocusRequester,
) {
    val api = LocalContext.current.graph.api
    val nav = LocalMusicNav.current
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

    /** Plays a New episodes row's episode, from the top or its saved place. */
    fun play(e: PodcastEpisode) {
        vm.cancelResume()
        focus.restoreTo(PodcastDashboard.episodeRestore(e.id))
        player.playEpisode(e)
        nav.openNowPlaying()
    }

    /** A Continue listening card: the episode the player holds carries on; any other asks the server for its place first. */
    fun resume(e: PodcastEpisode) {
        val pressed = player.state.value
        if (PodcastDashboard.holds(pressed, e.id)) {
            vm.cancelResume()
            focus.restoreTo(PodcastDashboard.episodeRestore(e.id))
            if (!pressed.playing) player.toggle()
            nav.openNowPlaying()
            return
        }
        vm.resume(e) { now ->
            // Browse may still be in front while something else started playing meanwhile.
            if (lifecycle.inFrontNow() && PodcastDashboard.resumeStillApplies(pressed, player.state.value)) {
                focus.restoreTo(PodcastDashboard.episodeRestore(now.id))
                player.playEpisode(now)
                nav.openNowPlaying()
            }
        }
    }

    // Focus moved into the page by hand: the bar's pending hand-over is spent, so a slow reload settling
    // later does not pull focus to the first card (#196).
    Column(Modifier.padding(top = Space.S).onFocusChanged { if (it.hasFocus && focus.toContent && focus.restoreItemId == null) focus.toContent = false }) {
        Row(Modifier.padding(horizontal = Space.Page), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Label("Podcasts", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
            if (page.search) {
                BrandButton("Search", onClick = vm::openSearch, icon = Icons.Filled.Search, modifier = Modifier.focusRequester(searchButton))
            }
            page.categoriesButton?.let { label ->
                BrandButton(label, onClick = vm::openPicker, modifier = Modifier.focusRequester(categoriesButton))
            }
        }
        vm.notice?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(start = Space.Page, top = 8.dp))
        }
        LoadStateContent(vm.mine, onRetry = vm::enter) { _ ->
            // With Search on top, the top bar hands over to it; otherwise to the first card.
            val firstRow = if (page.search) null else page.rows.firstOrNull()?.key
            LazyColumn(contentPadding = PaddingValues(top = 16.dp, bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(page.rows, key = { it.key }) { row ->
                    val first = row.key == firstRow
                    when (row) {
                        is PodcastDashboard.ContinueRow -> FrontRow("Continue listening") {
                            itemsIndexed(row.episodes, key = { _, e -> e.id }) { index, e ->
                                ContinueCard(
                                    e,
                                    onClick = { resume(e) },
                                    focusModifier = cardFocus(vm.settled, focus, PodcastDashboard.episodeKey(e.id), first = first && index == 0, rowId = row.key),
                                )
                            }
                        }
                        is PodcastDashboard.NewRow -> Column(Modifier.padding(horizontal = Space.Page), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Label("New episodes", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 6.dp))
                            row.episodes.forEachIndexed { index, e ->
                                // Keyed by episode, so each row's focus memory stays with its episode as the list changes.
                                key(e.id) {
                                    BrandRow(
                                        onClick = { play(e) },
                                        selected = playing.episode?.id == e.id,
                                        modifier = Modifier.width(LIST_WIDTH).then(
                                            cardFocus(vm.settled, focus, PodcastDashboard.episodeKey(e.id), first = first && index == 0, rowId = row.key),
                                        ),
                                    ) {
                                        EpisodeRow(e, withShow = true) { dates.format(java.util.Date(it)) }
                                    }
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
                                        focus.restoreTo(PodcastDashboard.Restore(PodcastDashboard.podcastKey(p.id), row.key))
                                        nav.openPodcast(p.id)
                                    },
                                    focusModifier = cardFocus(vm.settled, focus, PodcastDashboard.podcastKey(p.id), first = first && index == 0, rowId = row.key),
                                )
                            }
                        }
                        is PodcastDashboard.NoShows -> Text(row.text, style = MaterialTheme.typography.bodyMedium, color = Gray, modifier = Modifier.padding(horizontal = Space.Page))
                        is PodcastDashboard.PopularRow -> {
                            val firstCard = remember { FocusRequester() }
                            FrontRow(row.title) {
                                itemsIndexed(row.shows, key = { _, s -> s.feedUrl }) { index, s ->
                                    val id = PodcastDashboard.subscribedId(s.feedUrl, shows, vm.confirmed)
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
                                                    focus.restoreTo(PodcastDashboard.Restore(PodcastDashboard.directoryKey(s.feedUrl), row.key))
                                                    nav.openPodcast(press.podcastId)
                                                }
                                                PodcastDashboard.Press.Subscribe -> vm.subscribe(s)
                                                PodcastDashboard.Press.Wait -> Unit
                                            }
                                        },
                                        focusModifier = cardFocus(vm.settled, focus, PodcastDashboard.directoryKey(s.feedUrl), first = false, rowId = row.key)
                                            .then(if (index == 0) Modifier.focusRequester(firstCard) else Modifier),
                                    )
                                }
                            }
                            // Try again worked: the button that had focus is gone, so the row's first card takes it.
                            LaunchedEffect(vm.focusChart) {
                                if (vm.focusChart != row.category.id) return@LaunchedEffect
                                withFrameNanos { }
                                runCatching { firstCard.requestFocus() }
                                vm.focusChart = null
                            }
                        }
                        is PodcastDashboard.PopularFailed -> Column(Modifier.padding(horizontal = Space.Page), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(row.title, style = MaterialTheme.typography.labelLarge)
                            Text(row.message, style = MaterialTheme.typography.bodySmall, color = Gray)
                            BrandButton(
                                "Try again",
                                onClick = { vm.loadChart(row.category.id, retry = true) },
                                modifier = Modifier.onFocusChanged {
                                    val id = row.category.id
                                    if (it.isFocused) vm.retryFocused = id else if (vm.retryFocused == id) vm.retryFocused = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    // The top bar handed over: Search takes focus when it is there (the cards take it otherwise, through itemFocus).
    // Keyed on the restore too: once a lost one is cleared, the hand-over to Search can happen.
    LaunchedEffect(page.search, focus.toContent, focus.restoreItemId) {
        if (page.search && focus.toContent && focus.restoreItemId == null && lifecycle.inFrontNow()) {
            runCatching { searchButton.requestFocus() }
            focus.toContent = false
        }
    }
    // Once the entry's reload has answered (and after each later one, and each Continue change: #196), a card to
    // return to that no card can take is forgotten.
    val cardsNow = remember(page) { PodcastDashboard.cards(page) }
    LaunchedEffect(vm.settled, vm.mineVersion, cardsNow) {
        if (vm.mine !is LoadState.Ready) return@LaunchedEffect
        val step = PodcastDashboard.restoreStep(vm.settled, focus.restoreItemId, focus.restoreRowId, cardsNow)
        if (step == PodcastDashboard.RestoreStep.Lost) {
            focus.restoreItemId = null
            focus.restoreRowId = null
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
    Column(Modifier.padding(top = Space.S)) {
        Label("Search podcasts", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = Space.Page, top = 12.dp))
        Text(
            "Your server asks Apple's podcast directory; only the words you type are sent.",
            style = MaterialTheme.typography.bodySmall,
            color = Gray,
            modifier = Modifier.padding(start = Space.Page, top = 4.dp, bottom = 12.dp),
        )
        Row(Modifier.padding(horizontal = Space.Page), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
            Text(it, style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(start = Space.Page, top = 8.dp))
        }
        val results = vm.results
        Box(Modifier.padding(top = 8.dp)) {
            if (results != null) {
                LoadStateContent(results, onRetry = vm::retrySearch) { found ->
                    if (found.isEmpty()) {
                        EmptyView("No shows found", "Apple's directory has no show matching \"${vm.searched}\".")
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(start = Space.Page, end = Space.Page, top = 8.dp, bottom = 48.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(found, key = { it.feedUrl }) { s ->
                                val id = PodcastDashboard.subscribedId(s.feedUrl, shows, vm.confirmed)
                                val adding = s.feedUrl in vm.adding
                                BrandRow(
                                    onClick = {
                                        when (val press = PodcastDashboard.press(s.feedUrl, id, adding)) {
                                            is PodcastDashboard.Press.Open -> {
                                                focus.restoreTo(PodcastDashboard.Restore(PodcastDashboard.directoryKey(s.feedUrl), "search"))
                                                nav.openPodcast(press.podcastId)
                                            }
                                            PodcastDashboard.Press.Subscribe -> vm.subscribe(s)
                                            PodcastDashboard.Press.Wait -> Unit
                                        }
                                    },
                                    modifier = Modifier.width(LIST_WIDTH).then(itemFocus(focus, PodcastDashboard.directoryKey(s.feedUrl), first = false, rowId = "search")),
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
 * none and Back saves the chips toggled so far, so the question is asked once;
 * Categories on the page brings it back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryPicker(vm: PodcastsViewModel, focus: BrowseFocus) {
    val c = vm.categories ?: return
    val first = remember { FocusRequester() }
    val firstOpen = !c.chosen
    Column(Modifier.padding(start = Space.Page, top = 20.dp, end = 48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            // Saves only once this entry's categories have loaded, so an old picker never overwrites a newer choice.
            BrandButton(if (vm.saving) "Saving" else "Save", onClick = { vm.saveCategories(vm.picks) }, primary = true, enabled = !vm.saving && vm.categoriesFresh)
            BrandButton(if (firstOpen) "Skip" else "Cancel", onClick = vm::skipPicker, enabled = !vm.saving)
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
    private var job: Job? = null

    init {
        load()
    }

    fun load(quiet: Boolean = false) {
        // A long show takes several requests: an older load must not finish last.
        job?.cancel()
        if (!quiet) state = LoadState.Loading
        job = viewModelScope.launch {
            state = try {
                LoadState.Ready(graph.api.wholePodcastShow(podcastId))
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
    PodcastPlayingContent(s, e, LocalContext.current.graph.api.episodeArtworkUrl(e.id)) { it(player) }
}

/** The page itself, apart from the player, so a test can measure it. [press] hands a button's action the player. */
@Composable
internal fun PodcastPlayingContent(s: MusicState, e: PodcastEpisode, artwork: String?, press: (MusicPlayer.() -> Unit) -> Unit) {
    val playPause = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(start = 48.dp, top = 40.dp, end = 48.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            SquareArt(artwork, e.podcastTitle, Modifier.width(300.dp))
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
            BrandButton("15 s", onClick = { press { seekBy(-PodcastPlayback.SKIP_BACK_MS) } }, icon = AppIcons.Rewind)
            BrandButton(
                if (s.playing) "Pause" else "Play",
                onClick = { press { toggle() } },
                primary = true,
                icon = if (s.playing) AppIcons.Pause else Icons.Filled.PlayArrow,
                modifier = Modifier.focusRequester(playPause),
            )
            BrandButton("30 s", onClick = { press { seekBy(PodcastPlayback.SKIP_FORWARD_MS) } }, icon = AppIcons.Forward)
            BrandButton("Speed ${PodcastPlayback.speedLabel(s.speed)}", onClick = { press { cycleSpeed() } })
            BrandButton("Stop", onClick = { press { stop() } })
        }
    }
    LaunchedEffect(e.id) { runCatching { playPause.requestFocus() } }
}
