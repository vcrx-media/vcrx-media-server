package io.github.pete_builds.vcrx.tv.ui.browse

import android.text.format.DateFormat
import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.live.LivePlayerActivity
import io.github.pete_builds.vcrx.tv.live.LiveTv
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.LiveChannel
import io.github.pete_builds.vcrx.tv.ui.components.EmptyView
import io.github.pete_builds.vcrx.tv.ui.components.FrameCard
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.CornerRadius
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Shapes
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LiveViewModel(private val graph: AppGraph) : ViewModel() {
    var state by mutableStateOf<LoadState<List<LiveChannel>>>(LoadState.Loading)
        private set

    /** The user's favourite channels, kept on the server for each person. */
    var favourites by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** The channels the user started last, newest first, as the server recorded them. */
    var recent by mutableStateOf<List<Long>>(emptyList())
        private set

    /** Counts channel lists received, equal or not, so the guide's next reload is planned after each. */
    var received by mutableIntStateOf(0)
        private set

    /** Counts quiet reloads that failed, so a failure plans a retry too. */
    var failedReloads by mutableIntStateOf(0)
        private set

    /** When the newest load began (wall clock, ms) and whether it failed: for [LiveRows.reloadDelay]. */
    var lastLoadAt = 0L
        private set
    var lastLoadFailed = false
        private set

    /** The channel the hero shows: whichever card has focus. */
    var heroId by mutableStateOf<Long?>(null)

    /** Each row's scroll, by row id. Kept here so a card is still in view on Back from the guide. */
    val rowStates = HashMap<String, LazyListState>()

    /** Favourite changes on their way to the server, one write per channel at a time. */
    private val writes = FavouriteWrites(
        viewModelScope,
        send = { id, on -> graph.api.setLiveFavourite(id, on) },
        failed = { id, on -> favourites = if (on) favourites - id else favourites + id },
        idle = { if (favouritesDropped) loadFavourites() },
    )

    /**
     * A favourites answer was dropped because a change was made or on its
     * way while it was read (#197): it is read again once the writes are done,
     * so a change made on another device meanwhile still shows.
     */
    private var favouritesDropped = false

    private fun loadFavourites() {
        favouritesDropped = false
        val mark = writes.mark()
        viewModelScope.launch {
            extra { graph.api.liveFavourites() }?.let { list -> takeFavourites(list, mark) }
        }
    }

    private fun takeFavourites(list: List<LiveChannel>, mark: FavouriteWrites.Mark) {
        if (writes.current(mark)) {
            favourites = list.map { it.id }.toSet()
        } else if (writes.isIdle) {
            loadFavourites()
        } else {
            favouritesDropped = true
        }
    }

    /** Counts loads, so an older load's answer never replaces a newer one's. */
    private var loads = 0

    init {
        load()
    }

    /**
     * [quiet] keeps the rows on screen and on failure, for the refresh when Live
     * comes back. The channels show as soon as they arrive; Favourites and
     * Recently Watched join as their own answers come, so a slow one never
     * holds the page, and a server without them still lists its channels.
     */
    fun load(quiet: Boolean = false) {
        if (!quiet) state = LoadState.Loading
        val load = ++loads
        lastLoadAt = System.currentTimeMillis()
        val mark = writes.mark()
        viewModelScope.launch {
            launch {
                // Not if a change was made or on its way since: the answer may predate it.
                extra { graph.api.liveFavourites() }?.let { list -> if (load == loads) takeFavourites(list, mark) }
            }
            launch { extra { graph.api.liveRecent() }?.let { list -> if (load == loads) recent = list.map { it.id } } }
            try {
                val channels = graph.api.liveChannels()
                if (load == loads) {
                    state = LoadState.Ready(channels)
                    lastLoadFailed = false
                    received++
                }
            } catch (e: ApiException) {
                if (load == loads) {
                    lastLoadFailed = true
                    if (quiet && state is LoadState.Ready) failedReloads++ else state = LoadState.Failed(e)
                }
            }
        }
    }

    private suspend fun extra(call: suspend () -> List<LiveChannel>): List<LiveChannel>? =
        try {
            call()
        } catch (_: ApiException) {
            null
        }

    /** Adds the channel to Favourites or takes it off at once; it goes back if the server refuses. */
    fun toggleFavourite(id: Long) {
        val on = id !in favourites
        favourites = if (on) favourites + id else favourites - id
        writes.set(id, on)
    }
}

/** How wide a channel card is: Home's wide cards. */
private val CHANNEL_CARD_WIDTH = 200.dp

/** How long focus rests on a channel before the hero asks for the programme's picture. */
private const val HERO_ART_DELAY_MS = 400L

/**
 * IPTV in the Browse rail: a hero for the channel with focus (its logo large,
 * what is on now with its description and time left, what is next, and the
 * programme's picture when the guide has one), then rows of 16x9 channel
 * cards: Favourites, Recently Watched, then each playlist group in the
 * lineup's order ([LiveRows]). OK plays a channel; holding OK adds it to
 * Favourites or takes it off.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveSection(focus: BrowseFocus) {
    val vm = graphViewModel(key = "live") { LiveViewModel(it) }
    // What is on, and Recently Watched, change while a channel plays in its own activity.
    LifecycleResumeEffect(vm) {
        vm.load(quiet = true)
        onPauseOrDispose { }
    }
    LoadStateContent(vm.state, onRetry = { vm.load() }) { channels ->
        if (channels.isEmpty()) {
            EmptyView("No channels", "An admin lists playlists under live_tv on the server, and grants IPTV in Settings.")
            return@LoadStateContent
        }
        val rows = remember(channels, vm.favourites, vm.recent) { LiveRows.build(channels, vm.favourites, vm.recent) }
        val byId = remember(channels) { channels.associateBy { it.id } }
        val hero = vm.heroId?.let { byId[it] } ?: rows.firstOrNull()?.channels?.firstOrNull()
        // Progress and time left move on while the page sits open.
        val now by produceState(System.currentTimeMillis()) {
            while (true) {
                delay(30_000)
                value = System.currentTimeMillis()
            }
        }
        // Ask again when the focused channel's programme ends, only while this
        // screen is in front (not under the player), at most once a minute,
        // and after a failed reload too ([LiveRows.reloadDelay]).
        val inFront = browseInFront()
        LaunchedEffect(inFront, hero?.id, vm.received, vm.failedReloads) {
            if (!inFront) return@LaunchedEffect
            val wait = LiveRows.reloadDelay(hero, System.currentTimeMillis(), vm.lastLoadAt, vm.lastLoadFailed) ?: return@LaunchedEffect
            delay(wait)
            vm.load(quiet = true)
        }
        val list = rememberLazyListState()
        // Each row's scroll, by row id, so a card can be brought into view from outside its row.
        val rowStates = vm.rowStates
        val focused = remember { FocusedCard() }
        // Coming from the rail, only the first card takes the handover: a saved
        // sideways scroll would leave it out of the row, so the row starts over.
        LaunchedEffect(focus.toContent) {
            if (focus.toContent && focus.restoreItemId == null) rowStates[rows.firstOrNull()?.id]?.requestScrollToItem(0)
        }
        // A reload can move the focused card (Back from the player puts its
        // channel first in Recently Watched): bring it back into view.
        LaunchedEffect(rows) {
            val row = rows.firstOrNull { it.id == focused.rowId } ?: return@LaunchedEffect
            val at = row.channels.indexOfFirst { it.id == focused.channelId }
            val state = rowStates[row.id]
            if (at >= 0 && state != null && state.layoutInfo.visibleItemsInfo.none { it.key == focused.channelId }) state.requestScrollToItem(at)
        }
        val scope = rememberCoroutineScope()
        val rowScroll = LocalBringIntoViewSpec.current
        val toggle = rememberFavouriteToggle(rows, focus, list, rowStates, favourites = { vm.favourites }, onToggle = vm::toggleFavourite)
        val tookFocus = { rowId: String, channelId: Long ->
            vm.heroId = channelId
            focused.rowId = rowId
            focused.channelId = channelId
        }
        val actions = LocalAppActions.current
        val guideButton = remember { FocusRequester() }
        // Back from the guide lands where it was opened from: its button, or (the
        // remote's Guide key) the card that had focus.
        val openGuide = { fromButton: Boolean ->
            focus.restoreItemId = if (fromButton) GUIDE_BUTTON else focused.channelId
            focus.restoreRowId = if (fromButton) GUIDE_ROW else focused.rowId
            actions.openGuide(if (fromButton) hero?.id ?: -1L else focused.channelId)
        }
        Column(
            Modifier.fillMaxSize().onPreviewKeyEvent {
                if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_GUIDE) return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyDown) openGuide(false)
                true
            },
        ) {
            Box {
                if (hero != null) LiveHero(hero, favourite = hero.id in vm.favourites, now = now)
                BrandButton(
                    "Guide",
                    onClick = { openGuide(true) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 24.dp)
                        .focusRequester(guideButton)
                        .then(itemFocus(focus, GUIDE_BUTTON, first = false, rowId = GUIDE_ROW)),
                )
            }
            // As on Home: the row with focus sits right under the hero.
            CompositionLocalProvider(LocalBringIntoViewSpec provides RowsSnapThemselves) {
                LazyColumn(
                    Modifier.weight(1f),
                    state = list,
                    contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                        Column(
                            Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(index) } },
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SectionTitle(row.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 24.dp))
                            CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll) {
                                LazyRow(
                                    state = rowStates.getOrPut(row.id) { LazyListState() },
                                    modifier = Modifier.focusRestorer(),
                                    contentPadding = PaddingValues(horizontal = 24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    itemsIndexed(row.channels, key = { _, c -> c.id }) { i, c ->
                                        LiveCard(
                                            row.id, c, now, favourite = c.id in vm.favourites, first = index == 0 && i == 0, focus,
                                            onFocused = tookFocus,
                                            onHold = toggle,
                                            // Up from the first row reaches the Guide button, wherever the card is.
                                            above = if (index == 0) guideButton else null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * What holding OK on a card does. The function stays the same one while the
 * rows and favourites change under it, so adding one channel redraws that
 * channel's cards and no other (LiveRecompositionTest).
 */
@Composable
internal fun rememberFavouriteToggle(
    rows: List<LiveRow>,
    focus: BrowseFocus,
    list: LazyListState,
    rowStates: MutableMap<String, LazyListState>,
    favourites: () -> Set<Long>,
    onToggle: (Long) -> Unit,
): (String, Long) -> Unit {
    val now by rememberUpdatedState(Triple(rows, favourites, onToggle))
    return remember(focus, list, rowStates) {
        { rowId, channelId ->
            val (shown, favourite, send) = now
            // Unfavouriting from the Favourites row takes the card away: focus
            // moves to its neighbour there, or to the channel in its group row.
            if (rowId == LiveRows.FAVOURITES && channelId in favourite()) {
                LiveRows.focusAfterUnfavourite(shown, channelId)?.let { (nextRow, nextChannel) ->
                    focus.restoreItemId = nextChannel
                    focus.restoreRowId = nextRow
                    if (nextRow != LiveRows.FAVOURITES) {
                        // The Favourites row goes with its last card, one place above.
                        val target = shown.indexOfFirst { it.id == nextRow }
                        val at = shown.getOrNull(target)?.channels?.indexOfFirst { it.id == nextChannel } ?: -1
                        if (target > 0) list.requestScrollToItem(target - 1)
                        if (at >= 0) rowStates.getOrPut(nextRow) { LazyListState() }.requestScrollToItem(at)
                    }
                }
            }
            send(channelId)
        }
    }
}

/** One channel in one row. It takes the row's id, not the row, as Home's [HomeCard] does. */
@Composable
internal fun LiveCard(
    rowId: String,
    c: LiveChannel,
    now: Long,
    favourite: Boolean,
    first: Boolean,
    focus: BrowseFocus,
    onFocused: (rowId: String, channelId: Long) -> Unit,
    onHold: (rowId: String, channelId: Long) -> Unit,
    /** Where Up goes from the first row. Never the row's place: that moves when a row comes or goes, and would redraw every card. */
    above: FocusRequester? = null,
) {
    val context = LocalContext.current
    ChannelCard(
        c,
        now = now,
        favourite = favourite,
        onFocused = { onFocused(rowId, c.id) },
        onLongClick = { onHold(rowId, c.id) },
        onClick = {
            // Back from the player lands on this card.
            focus.restoreItemId = c.id
            focus.restoreRowId = rowId
            context.startActivity(LivePlayerActivity.intent(context, c.id))
        },
        modifier = itemFocus(focus, c.id, first = first, rowId = rowId)
            .then(if (above != null) Modifier.focusProperties { up = above } else Modifier),
    )
}

/** The card with focus, for bringing it back into view after a reload; not state, so it draws nothing. */
private class FocusedCard(var rowId: String? = null, var channelId: Long = -1)

/** The Guide button's place in [BrowseFocus], which names cards by id and row. */
private const val GUIDE_BUTTON = -1L
private const val GUIDE_ROW = "guide"

/** A channel's tile colour: a dark tint of its own, so a row of logos is not one grey band. */
private fun tint(c: LiveChannel): Color = Color.hsv(Math.floorMod(c.name.hashCode(), 360).toFloat(), 0.35f, 0.22f)

/** A channel's logo centred on its tinted 16x9 tile, or its name when it has none. */
@Composable
private fun ChannelTile(c: LiveChannel, modifier: Modifier = Modifier, logoPadding: Dp = 18.dp) {
    val context = LocalContext.current
    Box(
        modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(CornerRadius)).background(tint(c)),
        contentAlignment = Alignment.Center,
    ) {
        val logo = if (c.hasLogo) context.graph.api.liveLogoUrl(c.id) else null
        if (logo != null) {
            AsyncImage(model = logo, contentDescription = c.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(logoPadding))
        } else {
            Text(c.name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(12.dp))
        }
    }
}

@Composable
private fun ChannelCard(
    c: LiveChannel,
    now: Long,
    favourite: Boolean,
    onFocused: () -> Unit,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
    /** On the focusable frame: [itemFocus]'s requester. */
    modifier: Modifier = Modifier,
) {
    Column(Modifier.width(CHANNEL_CARD_WIDTH)) {
        FrameCard(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().then(modifier).onFocusChanged { if (it.isFocused) onFocused() },
        ) {
            Box {
                ChannelTile(c)
                // The lineup is number-driven, so the number is always on the card.
                c.number?.takeIf { it.isNotBlank() }?.let {
                    Box(Modifier.align(Alignment.TopStart).padding(6.dp).background(Black.copy(alpha = 0.72f), Shapes.Pill).padding(horizontal = 7.dp, vertical = 1.dp)) {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = White)
                    }
                }
                if (favourite) {
                    Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = Accent,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp))
                }
            }
        }
        Text(c.now?.title ?: c.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp))
        c.now?.let { p -> ProgressLine(LiveTv.progress(p, now), Modifier.padding(top = 6.dp).fillMaxWidth()) }
    }
}

@Composable
private fun ProgressLine(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.height(3.dp).background(Gray.copy(alpha = 0.3f), Shapes.Pill)) {
        Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(Accent, Shapes.Pill))
    }
}

/**
 * The top of the IPTV page: the focused channel's logo large, its number and
 * name, what is on now with its description, how far in and how long is left,
 * what is next, and the programme's picture behind it when the guide has one.
 * It reads only what the channel list already holds, so moving along a row
 * asks the server for nothing but that picture, once focus rests.
 */
@Composable
private fun LiveHero(c: LiveChannel, favourite: Boolean, now: Long) {
    val context = LocalContext.current
    val api = context.graph.api
    val time = remember(context) { DateFormat.getTimeFormat(context) }
    var artFor by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(c.id) {
        artFor = null
        delay(HERO_ART_DELAY_MS)
        artFor = c.id
    }
    val p = c.now
    Box(Modifier.fillMaxWidth().height(HERO_HEIGHT)) {
        val art = if (p != null && p.hasArt && artFor == c.id) api.liveArtUrl(c.id, p.start) else null
        if (art != null) {
            AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, alignment = HERO_ART_ALIGNMENT, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Black, 0.55f to Black.copy(alpha = 0.8f), 1f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Black)))
        }
        Row(
            Modifier.align(Alignment.CenterStart).padding(start = 24.dp, top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelTile(c, Modifier.width(260.dp), logoPadding = 28.dp)
            Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(LiveTv.label(c), style = MaterialTheme.typography.labelMedium, color = Accent, caps = true)
                    if (favourite) Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = Accent, modifier = Modifier.size(16.dp))
                }
                Text(p?.title ?: c.name, style = MaterialTheme.typography.headlineSmall, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p != null) {
                    listOfNotNull(p.episode, p.subTitle, p.categories.firstOrNull()).filter { it.isNotBlank() }.joinToString("   ").takeIf { it.isNotEmpty() }?.let {
                        Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
                    }
                    p.description?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProgressLine(LiveTv.progress(p, now), Modifier.width(220.dp))
                        Label(LiveRows.timeLeft(p.stop, now), style = MaterialTheme.typography.labelMedium, color = Gray)
                    }
                } else {
                    Label("No guide for this channel", style = MaterialTheme.typography.labelMedium, color = Gray)
                }
                LiveTv.nextLine(c) { time.format(java.util.Date(it)) }.takeIf { it.isNotEmpty() }?.let {
                    Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
                }
                Label(if (favourite) "Hold OK to remove from Favorites" else "Hold OK to add to Favorites",
                    style = MaterialTheme.typography.labelSmall, color = Gray.copy(alpha = 0.7f))
            }
        }
    }
}
