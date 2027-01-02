package io.github.pete_builds.vcrx.tv.ui.browse

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import io.github.pete_builds.vcrx.compose.HomeRowMark
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PeerTitle
import io.github.pete_builds.vcrx.net.PeersHome
import io.github.pete_builds.vcrx.net.picksOptions
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.settings.HomeLayout
import io.github.pete_builds.vcrx.tv.ui.AppActions
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.CardShape
import io.github.pete_builds.vcrx.tv.ui.components.ItemCard
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.MessageView
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.friends.FRIENDS_ROW
import io.github.pete_builds.vcrx.tv.ui.friends.FriendHero
import io.github.pete_builds.vcrx.tv.ui.friends.Friends
import io.github.pete_builds.vcrx.tv.ui.friends.FriendsRow
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Space
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long after a "not answering yet" the friends' row is asked for once more. */
private const val FRIENDS_AGAIN_MS = 5_000L

class HomeViewModel(private val graph: AppGraph) : ViewModel() {
    private val shown = ShownRows()
    val state: LoadState<List<HomeRow>> get() = shown.state
    private var loadedAt = 0L

    /** The hero's title: the day's featured one, then whichever card has focus. */
    var hero by mutableStateOf<Item?>(null)
        private set
    var heroFeatured by mutableStateOf(true)
        private set
    private var featuredId: Long? = null

    /** The friends' row; null until their servers have been asked, or with none to show. */
    var friends by mutableStateOf<PeersHome?>(null)
        private set

    /** The server picks titles ("What should we watch?"); an older one does not, and Home has no way in. */
    var picks by mutableStateOf(false)
        private set

    private fun loadPicks() {
        viewModelScope.launch {
            try {
                graph.api.picksOptions()
                picks = true
            } catch (e: ApiException) {
                if (e !is ApiException.Unreachable) picks = false
            }
        }
    }

    /** The friend's title the hero shows, while its card has focus. */
    var friendHero by mutableStateOf<PeerTitle?>(null)

    private var friendsJob: Job? = null

    private fun takeFriends(answer: PeersHome) {
        friends = answer.takeIf { it.peers.isNotEmpty() }
        friendHero = Friends.stillThere(friendHero, friends)
    }

    /**
     * Asked apart from Home's own rows, so a friend's server that is off or slow
     * never holds them up. A device the server will not show them to gets none.
     */
    private fun loadFriends() {
        friendsJob?.cancel()
        friendsJob = viewModelScope.launch {
            try {
                val first = Friends.tidy(graph.api.peersHome())
                takeFriends(first)
                if (Friends.askAgain(first)) {
                    delay(FRIENDS_AGAIN_MS)
                    takeFriends(Friends.tidy(graph.api.peersHome()))
                }
            } catch (e: ApiException) {
                if (e !is ApiException.Unreachable) {
                    friends = null
                    friendHero = null
                }
            }
        }
    }
    private val details = HashMap<Long, Item>()
    private var heroJob: Job? = null

    /**
     * Show [item] in the hero: its summary at once, its details (plot, rating,
     * next episode) after focus has rested a moment, so a fast scroll along a
     * row does not ask the server about every card it passes.
     */
    fun showInHero(item: Item, featured: Boolean = false) {
        heroFeatured = featured
        friendHero = null
        hero = details[item.id] ?: item
        heroJob?.cancel()
        if (details.containsKey(item.id)) return
        heroJob = viewModelScope.launch {
            if (!featured) delay(HERO_DETAIL_DELAY_MS)
            val full = try {
                graph.api.item(item.id)
            } catch (e: ApiException) {
                return@launch
            }
            details[item.id] = full
            if (hero?.id == item.id) hero = full
        }
    }

    /** The title the hero kept through a refresh, asked for again: its counter moves with what was played. */
    private fun refreshHero() {
        val id = hero?.id ?: return
        // In the hero's own job, so the newest request is the only one left to answer.
        heroJob?.cancel()
        heroJob = viewModelScope.launch {
            val full = try {
                graph.api.item(id)
            } catch (_: ApiException) {
                return@launch
            }
            details[id] = full
            if (hero?.id == id) hero = full
        }
    }

    private fun feature(rows: List<HomeRow>) {
        val pick = HomeRows.featured(rows, System.currentTimeMillis() / 86_400_000L)
        if (pick == null) {
            hero = null
            return
        }
        // A refresh after playback keeps whatever the hero was showing.
        if (pick.id == featuredId && hero != null) return refreshHero()
        featuredId = pick.id
        showInHero(pick, featured = true)
    }

    init {
        load()
    }

    /** [quiet] keeps the current rows on screen and on failure, for refreshes after playback. */
    fun load(quiet: Boolean = false) {
        if (!quiet) shown.loading()
        loadFriends()
        loadPicks()
        viewModelScope.launch {
            try {
                val rows = HomeRows.toShow(graph.api.home())
                loadedAt = SystemClock.elapsedRealtime()
                // Played since? Details come again, for resume points.
                details.clear()
                feature(rows)
                shown.show(rows)
            } catch (e: ApiException) {
                shown.failed(e, quiet)
            }
        }
    }

    fun refreshIfStale() {
        if (state is LoadState.Ready && SystemClock.elapsedRealtime() - loadedAt > 3_000) load(quiet = true)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeSection(focus: BrowseFocus, onRetry: () -> Unit) {
    val vm = graphViewModel(key = HOME) { HomeViewModel(it) }
    // Settings > Home screen: hidden rows left out, the rest in the viewer's order.
    val homePrefs by LocalContext.current.graph.preferences.flow.collectAsState()
    // Continue Watching changes after playback, which happens in another activity.
    LifecycleResumeEffect(vm) {
        vm.refreshIfStale()
        onPauseOrDispose { }
    }
    LoadStateContent(vm.state, onRetry = { vm.load(); onRetry() }, Modifier.padding(top = PAGE_TOP, start = 24.dp)) { loaded ->
        val rows = remember(loaded, homePrefs.home) { HomeLayout.arrange(loaded, homePrefs.home) { it.id } }
        val friends = vm.friends
        if (rows.isEmpty() && friends == null) {
            val actions = LocalAppActions.current
            // The rows can be hidden, here or for everyone, and the library still be full.
            val picks = ("What should we watch?" to actions::openPicks).takeIf { vm.picks }
            if (loaded.isNotEmpty()) MessageView("Every row is hidden", "Show them again in Settings, Home screen.", primary = picks)
            else MessageView("Nothing here yet", "Add a library on the server and scan it, or ask the server admin to grant you one.", primary = picks)
        } else {
            HomeContent(
                rows, friends, focus,
                picks = vm.picks,
                hero = { vm.hero },
                heroFeatured = { vm.heroFeatured },
                friendHero = { vm.friendHero },
                onFocused = { vm.showInHero(it) },
                onFriendFocused = { vm.friendHero = it },
            )
        }
    }
}

/**
 * The hero over the rows. Every press along a row changes the hero, so the
 * hero comes as functions that only [HeroSlot] calls: a press redraws the hero
 * and leaves the rows alone (HomeRecompositionTest).
 */
@Composable
internal fun HomeContent(
    rows: List<HomeRow>,
    friends: PeersHome?,
    focus: BrowseFocus,
    hero: () -> Item?,
    heroFeatured: () -> Boolean,
    friendHero: () -> PeerTitle?,
    onFocused: (Item) -> Unit,
    onFriendFocused: (PeerTitle) -> Unit,
    picks: Boolean = false,
) {
    val heroShown by remember(hero, friendHero) { derivedStateOf { hero() != null || friendHero() != null } }
    Column(Modifier.fillMaxSize()) {
        HeroSlot(hero, heroFeatured, friendHero)
        HomeRowList(rows, friends, focus, picks, underHero = heroShown, onFocused, onFriendFocused, Modifier.weight(1f))
    }
}

@Composable
private fun HeroSlot(hero: () -> Item?, featured: () -> Boolean, friendHero: () -> PeerTitle?) {
    val friend = friendHero()
    val item = hero()
    if (friend != null) FriendHero(friend) else if (item != null) HomeHero(item, featured())
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeRowList(
    rows: List<HomeRow>,
    friends: PeersHome?,
    focus: BrowseFocus,
    picks: Boolean,
    underHero: Boolean,
    onFocused: (Item) -> Unit,
    onFriendFocused: (PeerTitle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val list = rememberLazyListState()
    StartsOver(list, focus)
    val scope = rememberCoroutineScope()
    val rowScroll = LocalBringIntoViewSpec.current
    // The row with focus sits at the top of the list, right under the
    // hero; the rows above it go behind the hero whole. The TV's own
    // scroll stopped wherever the focused card came into view, which
    // left a strip of the row above cut off under the hero (Pete,
    // 2026-11-02: "the hero section should cover the recent videos above").
    CompositionLocalProvider(LocalBringIntoViewSpec provides RowsSnapThemselves) {
        LazyColumn(
            modifier,
            state = list,
            contentPadding = PaddingValues(top = if (underHero) 8.dp else PAGE_TOP, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // What should we watch? and the friends' row, when there are any, take their place among the others.
            val extras = listOfNotNull(PICKS_ROW.takeIf { picks }, FRIENDS_ROW.takeIf { friends != null })
            val extrasAt = Friends.rowPosition(rows.map { it.id })
            val snap = { at: Int -> Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(at) } } }
            fun homeRows(from: Int, part: List<HomeRow>, shift: Int) {
                itemsIndexed(part, key = { _, row -> row.id }) { i, row ->
                    // The hero has no buttons, so the bar hands over to the first card.
                    HomeRowView(
                        row, focus, firstRow = from + i == 0, onFocused = onFocused,
                        rowScroll = rowScroll,
                        modifier = snap(from + i + shift),
                        cards = HomeRowMark,
                    )
                }
            }
            homeRows(0, rows.take(extrasAt), 0)
            extras.forEachIndexed { i, extra ->
                val at = extrasAt + i
                item(key = extra) {
                    if (extra == PICKS_ROW) {
                        PicksEntry(focus, first = at == 0, modifier = snap(at))
                    } else if (friends != null) {
                        FriendsRow(friends, focus, firstRow = at == 0, onFocused = onFriendFocused, rowScroll = rowScroll,
                            modifier = snap(at))
                    }
                }
            }
            homeRows(extrasAt, rows.drop(extrasAt), extras.size)
        }
    }
}

/**
 * Takes a list back to its start when its first card is to take focus: while it is
 * scrolled away that card does not exist, so nothing would. Home pressed on a phone,
 * or in the bar, comes here from anywhere on Home. It draws nothing again.
 */
@Composable
internal fun StartsOver(list: LazyListState, focus: BrowseFocus) = StartsOver(list, focus) { list.scrollToItem(0) }

/** The same for a library's poster grid. */
@Composable
internal fun StartsOver(grid: LazyGridState, focus: BrowseFocus) = StartsOver(grid, focus) { grid.scrollToItem(0) }

@Composable
private fun StartsOver(state: ScrollableState, focus: BrowseFocus, toStart: suspend () -> Unit) {
    LaunchedEffect(state, focus) {
        // In a job of its own: another scroll cancels this one, and must not end the watch.
        snapshotFlow { focus.toContent && focus.restoreItemId == null }.collect { if (it) launch { toStart() } }
    }
}

/** The way in to "What should we watch?". */
@Composable
private fun PicksEntry(focus: BrowseFocus, first: Boolean, modifier: Modifier) {
    val actions = LocalAppActions.current
    BrandButton(
        "What should we watch?",
        onClick = {
            focus.restoreItemId = PICKS_BUTTON
            focus.restoreRowId = PICKS_ROW
            actions.openPicks()
        },
        modifier = modifier.padding(start = Space.Page).then(itemFocus(focus, PICKS_BUTTON, first = first, rowId = PICKS_ROW)),
        icon = Icons.Filled.Star,
    )
}

/** The button's place in Home's focus rules; no title has this id. */
private const val PICKS_BUTTON = -1L
private const val PICKS_ROW = "picks"

/** Home's list never scrolls to a focused card itself: each row scrolls the list to its own top as it takes focus. */
@OptIn(ExperimentalFoundationApi::class)
internal val RowsSnapThemselves: BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

private fun shapeFor(row: HomeRow): CardShape = if (HomeRows.wide(row)) CardShape.Wide else CardShape.Poster

/** Home's cards, smaller than the grids' toward Plex's density: about 20 percent. */
private val HOME_POSTER_WIDTH = 116.dp
private val HOME_WIDE_WIDTH = 200.dp

/** How long focus rests on a card before the hero asks for its details. */
private const val HERO_DETAIL_DELAY_MS = 350L

/** One titled row of cards. [shape] forces every card's shape; null lets the row decide ([HomeRows.wide]). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeRowView(
    row: HomeRow,
    focus: BrowseFocus,
    firstRow: Boolean,
    onFocused: (Item) -> Unit,
    rowScroll: BringIntoViewSpec,
    modifier: Modifier = Modifier,
    shape: CardShape? = null,
    cards: Modifier = Modifier,
) {
    val actions = LocalAppActions.current
    val place = remember { RowPlace() }
    Column(modifier.then(place.watch), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowTitle(row.title) { place.text(row.items) { it.id } }
        // The row keeps the TV's own sideways scrolling.
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll) {
            HomeRowCards(row, focus, firstRow, { place.card = it.id; onFocused(it) }, actions, shape ?: shapeFor(row), cards)
        }
    }
}

@Composable
private fun HomeRowCards(row: HomeRow, focus: BrowseFocus, firstRow: Boolean, onFocused: (Item) -> Unit, actions: AppActions, shape: CardShape, modifier: Modifier) {
    val state = rememberLazyListState()
    if (firstRow) StartsOver(state, focus)
    LazyRow(
        modifier = modifier.focusRestorer(),
        state = state,
        contentPadding = PaddingValues(horizontal = Space.Page),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(row.items, key = { _, item -> item.id }) { index, item ->
            HomeCard(row.id, item, shape, focus, first = firstRow && index == 0, onFocused, actions)
        }
    }
}

/**
 * Which of a row's cards has focus. Only the row's counter reads it, so a press
 * along the row redraws the counter and nothing else.
 */
internal class RowPlace {
    var card by mutableStateOf<Long?>(null)
    private var inRow by mutableStateOf(false)
    val watch = Modifier.onFocusChanged { inRow = it.hasFocus }

    /** "03 / 20" while the row has focus, else null. */
    fun <T> text(items: List<T>, id: (T) -> Long): String? =
        if (inRow) TapeTime.place(items.indexOfFirst { id(it) == card }, items.size) else null
}

/** A row's title and, while the row has focus, a tape counter for the card the remote is on. */
@Composable
internal fun RowTitle(title: String, place: () -> String?) {
    Row(Modifier.padding(horizontal = Space.Page), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(title, Modifier.alignByBaseline().weight(1f, fill = false), style = MaterialTheme.typography.titleMedium)
        RowCounter(place, Modifier.alignByBaseline())
    }
}

@Composable
private fun RowCounter(place: () -> String?, modifier: Modifier) {
    place()?.let { Label(it, modifier, style = MaterialTheme.typography.labelSmall, color = Gray) }
}

/**
 * One card of a row. It takes the row's id, never the row: a row is another
 * object as soon as one of its titles changes, and a card that held it would
 * be drawn again for every other card's change.
 */
@Composable
internal fun HomeCard(rowId: String, item: Item, shape: CardShape, focus: BrowseFocus, first: Boolean, onFocused: (Item) -> Unit, actions: AppActions) {
    ItemCard(
        item = item,
        shape = shape,
        width = if (shape == CardShape.Poster) HOME_POSTER_WIDTH else HOME_WIDE_WIDTH,
        showTitle = false,
        timeLeft = rowId == ShowRows.CONTINUE,
        onFocused = { onFocused(item) },
        onClick = {
            focus.restoreItemId = item.id
            focus.restoreRowId = rowId
            actions.openDetails(item.id, fromContinue = rowId == ShowRows.CONTINUE)
        },
        focusModifier = itemFocus(focus, item.id, first = first, rowId = rowId),
    )
}

/**
 * Attaches a requester to a card and takes focus when Browse wants it here: the
 * card that opened Details, or the first card after the bar handed focus over.
 */
@Composable
fun itemFocus(focus: BrowseFocus, itemId: Long, first: Boolean, rowId: String? = null): Modifier {
    val requester = remember { FocusRequester() }
    val restoring = HomeRows.restores(focus.restoreItemId, focus.restoreRowId, itemId, rowId)
    val take = HomeRows.cardTakesFocus(browseInFront(), restoring, first, focus.toContent, focus.restoreItemId)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(take) {
        // Not in the frame a click navigates away in (browseInFront).
        if (take && lifecycle.inFrontNow()) {
            // The page and the row each send focus that comes in to the card they remember
            // (focusRestorer). Once it is inside, the next request reaches this card.
            repeat(3) { runCatching { requester.requestFocus() } }
            focus.toContent = false
            if (restoring) {
                focus.restoreItemId = null
                focus.restoreRowId = null
            }
        }
    }
    return Modifier.focusRequester(requester)
}

/** Grid helper shared by Library and Search: the same card and focus rules as Home. */
@Composable
fun GridCard(item: Item, index: Int, focus: BrowseFocus) {
    val actions = LocalAppActions.current
    ItemCard(
        item = item,
        onClick = {
            focus.restoreItemId = item.id
            focus.restoreRowId = null
            actions.openDetails(item.id)
        },
        // Grids size their own cells, so the card fills the cell.
        width = null,
        focusModifier = itemFocus(focus, item.id, first = index == 0),
    )
}
