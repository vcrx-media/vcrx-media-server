package io.github.pete_builds.vcrx.tv.ui.details

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.BiasAlignment
import io.github.pete_builds.vcrx.tv.ui.components.CircleCard
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import io.github.pete_builds.vcrx.tv.ui.components.revealWithMargin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.keeping
import io.github.pete_builds.vcrx.net.relatedItems
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Version
import io.github.pete_builds.vcrx.picks.itemWithPick
import io.github.pete_builds.vcrx.tv.settings.ResumeMode
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.Reveal
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.components.episodeCode
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Motion
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.launch

class DetailsViewModel(private val graph: AppGraph, private val itemId: Long, private val episodeId: Long?) : ViewModel() {
    /** Settings > Playback > Resume, which orders the play buttons. */
    val resumeMode: ResumeMode get() = graph.preferences.current.playback.resume

    var state by mutableStateOf<LoadState<Item>>(LoadState.Loading)
        private set
    var seasons by mutableStateOf<List<Item>>(emptyList())
        private set
    var seasonId by mutableStateOf<Long?>(null)
        private set
    var episodes by mutableStateOf<LoadState<List<Item>>?>(null)
        private set
    /** On a show, season or episode page: the episode the strip has focus on, whose facts the header shows. */
    var focusedId by mutableStateOf<Long?>(null)

    /** Counts the times focus was sent to the strip: on opening a page, not on picking a season's tab. */
    var stripAsked by mutableStateOf(1)
        private set
    var stripAnswered = 0

    /** Full details by id, of the show, the season and the episodes the page is about: each fetched once wanted. */
    private val details = mutableStateMapOf<Long, Item>()

    /** All that is known of [item], with its newest watched state. */
    fun full(item: Item): Item = details[item.id]?.copy(watch = item.watch) ?: edits[item.id].orEmpty().fold(item) { it, edit -> edit(it) }

    /** What was changed here, by id and in order: for a title whose full details are not in yet, and for an answer that was under way then. */
    private val edits = mutableStateMapOf<Long, List<(Item) -> Item>>()

    /** The show the page is about, once known. */
    val show: Item? get() = (state as? LoadState.Ready)?.value?.let { page -> if (page.kind == "show") page else showIdOf(page)?.let { details[it] } }

    /** The season whose episodes are in the strip. */
    val season: Item? get() = seasons.firstOrNull { it.id == seasonId }

    /** The show's own page is on, rather than one of its seasons. */
    var onShow by mutableStateOf(false)
        private set
    private var placed = false

    /** The season was opened from the show's page here, so Back returns to that. */
    var cameFromShow by mutableStateOf(false)
        private set

    /** A tab was pressed, and its page has to put focus back on it. */
    var tabTakesFocus = false

    /** The Related row, fetched after the page; empty is no row. */
    private val relatedState = RelatedState { graph.api.relatedItems(it) }
    val related: List<Item> get() = relatedState.items

    /** The related title opened from this page, whose card takes focus on the way back. */
    var openedRelated: Long? = null

    var actionError by mutableStateOf<String?>(null)
        private set
    private var loadedAt = 0L

    private val states = HashMap<Long, TitleState>()

    /** What the buttons of [item] show and change. */
    fun mine(item: Item): TitleState = states.getOrPut(item.id) {
        TitleState(graph, viewModelScope, item.id, showIdOf(item), update = ::change, reload = { load(quiet = true) })
    }

    private fun change(id: Long, change: (Item) -> Item) {
        (state as? LoadState.Ready)?.value?.takeIf { it.id == id }?.let { state = LoadState.Ready(change(it)) }
        details[id]?.let { details[id] = change(it) }
        edits[id] = edits[id].orEmpty() + change
    }

    /** Asks for a title, and puts back what was changed while the answer was on its way. */
    private suspend fun fetch(id: Long, ask: suspend () -> Item): Item {
        val before = edits[id].orEmpty().size
        return ask().let { answer -> edits[id].orEmpty().drop(before).fold(answer) { it, edit -> edit(it) } }
    }

    /** Whether [item], or the show it is of, is on the watchlist. */
    fun watchlisted(item: Item): Boolean {
        val showId = showIdOf(item) ?: return item.watchlisted
        return (show ?: full(Item(id = showId, kind = "show", title = ""))).watchlisted
    }

    /** The file Play plays: the one picked, else the best. */
    fun version(item: Item): Version? = item.versions.firstOrNull { it.id == mine(item).versionId } ?: item.versions.firstOrNull()

    /** The file to name when [item] is played; null leaves it to the server, which picks the best. */
    fun versionToPlay(item: Item): Long? = mine(item).let { it.versionId ?: version(item)?.id?.takeIf { _ -> it.needsItsVersion } }

    /** The episode Watch plays on a show or season; null when the whole of a show has been watched. */
    fun nextOf(item: Item): Item? = if (item.kind == "show") {
        item.nextEpisode
    } else {
        // The server knows which was watched last; until it has said, the first not watched.
        full(item).nextEpisode ?: (episodes as? LoadState.Ready)?.value?.let { all -> all.firstOrNull { it.watch?.played != true } ?: all.firstOrNull() }
    }

    /** What Play All plays: the season, or all of the show's but its specials. */
    fun seasonsOf(item: Item): List<Long> =
        if (item.kind == "season") listOf(item.id) else seasons.filter { it.seasonNumber != 0 }.ifEmpty { seasons }.map { it.id }

    /** The show's own page. [byTab]: its tab was pressed, and keeps focus. */
    fun openShow(byTab: Boolean = false) {
        actionError = null
        viewModelScope.launch {
            if (show == null) (state as? LoadState.Ready)?.value?.let(::showIdOf)?.let { fetchDetails(it) }
            if (show == null) {
                actionError = "Could not open the show."
                return@launch
            }
            tabTakesFocus = byTab
            cameFromShow = false
            onShow = true
        }
    }

    /** A season's tab, or its poster on the show's page, which moves focus to the episodes. */
    fun openSeason(id: Long, byTab: Boolean) {
        if (onShow) {
            tabTakesFocus = byTab
            cameFromShow = !byTab
        }
        // On its tab, focus stays there.
        if (byTab) stripAnswered = stripAsked else stripAsked++
        if (id != seasonId || onShow) focusedId = null
        onShow = false
        selectSeason(id)
    }

    /** From an episode to the season's own card, first in the strip. */
    fun goToSeason() {
        focusedId = seasonId
        stripAsked++
    }

    init {
        load()
    }

    fun load(quiet: Boolean = false) {
        if (!quiet) state = LoadState.Loading
        states.values.forEach { it.recall() }
        viewModelScope.launch {
            try {
                val item = fetch(itemId) { graph.api.itemWithPick(itemId, episodeId) }
                when (item.kind) {
                    "show" -> {
                        seasons = graph.api.children(item.id)
                        val wanted = seasonId
                            ?: item.nextEpisode?.parentId?.takeIf { id -> seasons.any { it.id == id } }
                            ?: seasons.firstOrNull()?.id
                        if (wanted != null) loadEpisodes(wanted, quiet)
                    }
                    // A season or an episode opens on its show's seasons, at its own.
                    "season" -> {
                        (item.showId ?: item.parentId)?.let { seasons = graph.api.children(it) }
                        loadEpisodes(seasonId ?: item.id, quiet)
                    }
                    "episode" -> {
                        item.showId?.let { seasons = graph.api.children(it) }
                        if (focusedId == null) focusedId = item.id
                        (seasonId ?: item.parentId)?.let { loadEpisodes(it, quiet) }
                    }
                }
                // Back from playing or after Mark watched: what the page shows in full may have changed.
                if (quiet) setOfNotNull(focusedId, seasonId, showIdOf(item)).filter { it in details }.forEach { fetchDetails(it) }
                if (!placed) {
                    placed = true
                    onShow = item.kind == "show" && episodeId == null
                }
                state = LoadState.Ready(item)
                loadedAt = SystemClock.elapsedRealtime()
                showIdOf(item)?.let(::loadDetails)
                viewModelScope.launch { relatedState.load(item) }
            } catch (e: ApiException) {
                if (!quiet || state !is LoadState.Ready) state = LoadState.Failed(e)
            }
        }
    }

    fun refreshIfStale() {
        if (state is LoadState.Ready && SystemClock.elapsedRealtime() - loadedAt > 3_000) load(quiet = true)
    }

    /** Fetches the full details of an episode, season or show the first time they are wanted. */
    fun loadDetails(id: Long) {
        if (id !in details) viewModelScope.launch { fetchDetails(id) }
    }

    private suspend fun fetchDetails(id: Long) {
        try {
            details[id] = fetch(id) { graph.api.item(id) }
        } catch (_: ApiException) {
            // The page goes on with the short ones.
        }
    }

    private fun selectSeason(id: Long) {
        if (id == seasonId) return
        viewModelScope.launch { loadEpisodes(id, quiet = false) }
    }

    private suspend fun loadEpisodes(id: Long, quiet: Boolean) {
        seasonId = id
        // Also when it is known: which episode is next may have changed since. A quiet load asks again itself.
        if (!quiet || id !in details) viewModelScope.launch { fetchDetails(id) }
        if (!quiet) episodes = LoadState.Loading
        episodes = try {
            val answer = graph.api.children(id)
            // After playback one still changed; the others stay as they are (SeasonPageTest).
            LoadState.Ready(answer.keeping((episodes as? LoadState.Ready)?.value.orEmpty()))
        } catch (e: ApiException) {
            if (quiet && episodes is LoadState.Ready) episodes else LoadState.Failed(e)
        }
    }

    /** Set once Remove from Continue Watching has gone through, which hides the button on a film with no resume point. */
    var removed by mutableStateOf(false)
        private set

    /** Remove from Continue Watching: forgets the resume point, and the server dismisses the film's series. */
    fun forgetProgress(item: Item) {
        actionError = null
        viewModelScope.launch {
            try {
                graph.api.clearProgress(item.id)
                removed = true
                load(quiet = true)
            } catch (e: ApiException) {
                actionError = e.message
            }
        }
    }

    fun toggleWatched(item: Item) {
        actionError = null
        viewModelScope.launch {
            try {
                graph.api.setWatched(item.id, !(item.watch?.played ?: false))
                load(quiet = true)
            } catch (e: ApiException) {
                actionError = e.message
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailsScreen(itemId: Long, fromContinue: Boolean = false, episodeId: Long? = null) {
    val vm = graphViewModel(key = "details:$itemId") { DetailsViewModel(it, itemId, episodeId) }
    // The resume position changes during playback, which runs in its own activity.
    LifecycleResumeEffect(vm) {
        vm.refreshIfStale()
        onPauseOrDispose { }
    }
    // The page scrolls only to show what is cut off, so the poster and title
    // stay on screen while Play has focus; Details hands the TV's own scrolling
    // back to the rows inside it.
    val rowScroll = LocalBringIntoViewSpec.current
    LoadStateContent(vm.state, onRetry = { vm.load() }) { item ->
        // A focused row stops a page margin short of the screen's bottom edge.
        val density = LocalDensity.current
        val reveal = remember(density) { revealWithMargin(with(density) { REVEAL_MARGIN.toPx() }) }
        CompositionLocalProvider(LocalBringIntoViewSpec provides reveal) {
            // As Plex: a show has a page of its own, and each season one with the
            // focused episode's facts and a sideways strip of episodes.
            val show = vm.show
            // Here, so that it plays on from one of a show's pages to the next.
            if (item.kind in SHOW_KINDS) ThemeMusic(show?.takeIf { vm.onShow } ?: item)
            when {
                item.kind !in SHOW_KINDS -> TitleDetails(item, vm, rowScroll, fromContinue)
                vm.onShow && show != null -> TitleDetails(show, vm, rowScroll, fromContinue = false)
                else -> ShowDetails(item, vm, rowScroll)
            }
        }
    }
}

/** How far the page's text and rows sit in from the screen's edges. */
internal val PAGE_EDGE = 48.dp

/** "Directed by" and the names, for under the plot; null with no directors. */
internal fun directedBy(item: Item): String? =
    item.directors.takeIf { it.isNotEmpty() }?.let { "Directed by ${it.joinToString(", ")}" }

/** The space a focused row keeps from the top and bottom of the screen. */
internal val REVEAL_MARGIN = 48.dp

/** The hero's facts in a line, as the web's chips: plain text, boxed facts, then star scores. */
@Composable
internal fun HeroChipRow(chips: List<HeroChip>, style: TextStyle = MaterialTheme.typography.labelLarge) {
    if (chips.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEach { c ->
            when (c.style) {
                ChipStyle.Plain -> Label(c.text, Modifier.align(Alignment.CenterVertically), style = style, color = Faded)
                ChipStyle.Boxed -> Label(
                    c.text,
                    Modifier.align(Alignment.CenterVertically).border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = Faded,
                )
                ChipStyle.Score -> Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                    Text("★", style = style, color = ScoreStar)
                    Text(" ${c.text}", style = style, color = White)
                    Text(" ${c.source.orEmpty()}", style = MaterialTheme.typography.labelSmall, color = Faded)
                }
            }
        }
    }
}

/** Small text over the wash, which takes the picture's colors: a fixed gray is lost on some of them. */
internal val Faded = White.copy(alpha = 0.78f)

/** The IMDb star's yellow, as on the web. */
internal val ScoreStar = Color(0xFFF5C518)

/**
 * Cast & Crew as on Google TV: the cast in billing order, then the directors,
 * each a big round photo with the name under it and the part under that. The
 * circles take focus so the D-pad can reach the panel below.
 */
@Composable
internal fun CastRow(item: Item) {
    val api = LocalContext.current.graph.api
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("Cast & Crew", modifier = Modifier.padding(start = PAGE_EDGE))
        LazyRow(
            Modifier.focusRestorer(),
            contentPadding = PaddingValues(horizontal = PAGE_EDGE, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(castAndCrew(item), key = { "${it.role == DIRECTOR}:${it.name}" }) { member ->
                Column(Modifier.width(CAST_CIRCLE + 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircleCard(onClick = {}, modifier = Modifier.size(CAST_CIRCLE)) {
                        val photo = member.personId?.takeIf { member.hasPhoto }?.let { api.castPhotoUrl(item.id, it) }
                        CastPhoto(member.name, photo)
                    }
                    Text(
                        member.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    member.role?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The circle's size: big, as on Google TV, about an eighth of the screen's width. */
private val CAST_CIRCLE = 112.dp

private const val DIRECTOR = "Director"

/** The cast, then the directors, in one row. */
internal fun castAndCrew(item: Item) = item.cast + item.crew

/**
 * A round headshot over the person's initials, which show while it loads and when there is none.
 * TMDb headshots are 2:3 portraits: the photo fills the circle's width and keeps its top, so the
 * whole head (hair, hats) stays in and only the shoulders go. It is not zoomed past that.
 */
@Composable
private fun CastPhoto(name: String, url: String?) {
    Box(Modifier.fillMaxSize().clip(CircleShape).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
        Text(castInitials(name), style = MaterialTheme.typography.titleLarge, color = Gray)
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = BiasAlignment(0f, -0.75f),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Up to two initials, from the first letters of the name's words. */
internal fun castInitials(name: String): String =
    name.split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase()

/**
 * Behind the page, as on Google TV: a wash of the backdrop's own colours across
 * the whole screen, and the backdrop itself on the right two thirds, fading out
 * to its left and bottom edges. An episode or season borrows its show's. The
 * picture dims once the page scrolls past the header; the wash stays.
 */
@Composable
internal fun Backdrop(item: Item, dimmed: Boolean) {
    val api = LocalContext.current.graph.api
    val borrows = item.kind == "episode" || item.kind == "season"
    val artId = if (borrows) item.showId ?: item.id else item.id
    val url = if (item.hasBackdrop || borrows) api.artworkUrl(artId, "backdrop", 1280) else null
    val alpha by animateFloatAsState(if (dimmed) 0.2f else 1f, tween(Motion.SLOW, easing = Motion.Ease), label = "backdrop")
    WashBackground(rememberWash(url))
    if (url != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxWidth(BACKDROP_WIDTH).aspectRatio(16f / 9f)
                    .graphicsLayer { this.alpha = alpha; compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.42f to Color.Black), blendMode = BlendMode.DstIn)
                        drawRect(Brush.verticalGradient(0.5f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                    },
            )
        }
    }
}

/** How much of the screen's width the backdrop takes, from the right. */
private const val BACKDROP_WIDTH = 0.7f

/**
 * Whether the header fits on screen whole, so scrolling back to the top shows
 * all of it; one taller than the screen would push its buttons off the bottom.
 */
internal fun headerFits(list: LazyListState): Boolean {
    val info = list.layoutInfo
    val header = info.visibleItemsInfo.firstOrNull { it.key == "header" } ?: return false
    return Reveal.fitsAtTop(header.size, info.beforeContentPadding, info.viewportSize.height)
}

fun versionLabel(v: Version): String =
    v.label?.takeIf { it.isNotBlank() }
        ?: listOfNotNull(v.resolution, v.videoCodec?.uppercase(), v.hdrType?.uppercase()).joinToString(" ").ifEmpty { v.fileName }

internal fun versionDetail(v: Version): String = listOfNotNull(
    v.container?.uppercase(),
    v.videoProfile,
    v.bitDepth?.let { "$it-bit" },
    v.audioTracks.firstOrNull()?.let { listOfNotNull(it.codec?.uppercase(), it.channels?.let { c -> "${c}ch" }).joinToString(" ") },
    "%.1f GB".format(v.size / 1_000_000_000.0),
).joinToString("   ")

/** What the player shows at the top: the title, with show and episode code for episodes. */
internal fun playTitle(item: Item): String =
    if (item.kind == "episode") listOfNotNull(item.showTitle, episodeCode(item), item.title).joinToString("  ") else item.title

fun formatTime(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatRuntime(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}
