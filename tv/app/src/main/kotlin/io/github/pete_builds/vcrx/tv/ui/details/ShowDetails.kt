package io.github.pete_builds.vcrx.tv.ui.details

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.player.PlayerChoices
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.Artwork
import io.github.pete_builds.vcrx.tv.ui.components.BrandChip
import io.github.pete_builds.vcrx.tv.ui.components.FrameCard
import io.github.pete_builds.vcrx.tv.ui.components.ItemCard
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadingView
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The kinds that get the show layout below rather than a movie's. */
internal val SHOW_KINDS = setOf("show", "season", "episode")

/** The show a season or an episode is of; null for anything else. */
internal fun showIdOf(item: Item): Long? = when (item.kind) {
    "season" -> item.showId ?: item.parentId
    "episode" -> item.showId
    else -> null
}

/**
 * A season or episode, laid out as Plex does on Google TV (Pete's screens, 2026-11-03
 * and 2027-01-01): the show and its seasons as tabs along the top; the show's name,
 * then the focused episode's title, facts, plot and director; a sideways strip with
 * the season itself and its episodes as wide stills; the buttons of the one in focus
 * under it; then Cast & Crew and the Related row. Moving along the strip changes what
 * the header says and what the buttons are for. The show's own page is [TitleDetails].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShowDetails(item: Item, vm: DetailsViewModel, rowScroll: BringIntoViewSpec) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val stripReveal = remember { BringIntoViewRequester() }
    val stripFocus = remember { FocusRequester() }
    val episodes = (vm.episodes as? LoadState.Ready)?.value.orEmpty()
    val season = vm.season
    val focusedId = vm.focusedId?.takeIf { id -> id == season?.id || episodes.any { it.id == id } } ?: startEpisode(item, episodes)?.id
    // The header follows focus along the strip; the full details (date, director,
    // guest cast) come a moment later, once focus has settled on one episode.
    LaunchedEffect(focusedId) {
        if (focusedId == null) return@LaunchedEffect
        delay(DETAIL_SETTLE_MS)
        vm.loadDetails(focusedId)
    }
    // None while a season loads: the buttons must not change what they are for under an open panel.
    val target = (episodes.firstOrNull { it.id == focusedId } ?: season)?.takeIf { vm.episodes !is LoadState.Loading }?.let(vm::full)
    // Subtitles picked on another episode are this one's too.
    LaunchedEffect(target?.id) { target?.let { vm.mine(it).recall() } }
    val episode = target?.takeIf { it.kind == "episode" }
    val pages = remember { PanelPages() }
    val onButtons = remember { mutableStateOf(false) }
    BackHandler(enabled = vm.cameFromShow) { vm.openShow() }
    val showTitle = if (item.kind == "show") item.title else item.showTitle ?: item.title
    val keepRowScroll: @Composable (@Composable () -> Unit) -> Unit = { content ->
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll, content = content)
    }
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 2 } }

    Box(Modifier.fillMaxSize()) {
        Backdrop(item, dimmed = scrolled)
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = 20.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "seasons") {
                Box(Modifier.fillMaxWidth().padding(horizontal = PAGE_EDGE)) {
                    Clock(Modifier.align(Alignment.CenterEnd))
                    Tabs(vm, keepRowScroll)
                }
            }
            item(key = "header") { EpisodeHeader(showTitle, episode, target ?: item) }
            item(key = "strip") {
                // Back up to the strip from below: the whole top of the page again, header included.
                Box(
                    Modifier.focusRequester(stripFocus).bringIntoViewRequester(stripReveal).onFocusChanged { state ->
                        if (state.hasFocus && (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0)) {
                            scope.launch {
                                stripReveal.bringIntoView()
                                list.animateScrollToItem(0)
                            }
                        }
                    },
                ) { keepRowScroll { EpisodeStrip(vm, season, item, episodes, focusedId, onButtons) } }
            }
            if (target != null) item(key = "actions") {
                val primary = remember { FocusRequester() }
                Column(Modifier.padding(horizontal = PAGE_EDGE).onFocusChanged { onButtons.value = it.hasFocus }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TitleButtons(target, vm, primary, pages::open)
                    // In the panel while that is open.
                    (vm.actionError ?: vm.mine(target).problem.takeIf { pages.page == null })?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            if (item.extras.isNotEmpty()) item(key = "extras") { keepRowScroll { ExtrasRow(item, PAGE_EDGE) } }
            // The focused episode's cast (its guests, then the show's) once known, else the show's.
            val people = episode?.takeIf { it.cast.isNotEmpty() || it.crew.isNotEmpty() } ?: item
            if (people.cast.isNotEmpty() || people.crew.isNotEmpty()) item(key = "cast") { keepRowScroll { CastRow(people) } }
            if (vm.related.isNotEmpty()) item(key = "related") {
                keepRowScroll {
                    // The episode strip is what plays on this page: back to it, on screen again.
                    RelatedRow(vm, onCardGone = {
                        scope.launch {
                            list.scrollToItem(0)
                            delay(50)
                            runCatching { stripFocus.requestFocus() }
                        }
                    })
                }
            }
        }
    }
    if (target != null) TitlePanel(pages, target, vm, fromContinue = false)
}

/** How long focus rests on an episode before its full details are fetched. */
private const val DETAIL_SETTLE_MS = 250L

/**
 * The episode the strip starts on: the page's own episode, else the one Play
 * would start (the show's next episode), else the first unwatched, else the first.
 */
internal fun startEpisode(item: Item, episodes: List<Item>): Item? =
    episodes.firstOrNull { it.id == item.id }
        ?: episodes.firstOrNull { it.id == item.nextEpisode?.id }
        ?: episodes.firstOrNull { it.watch?.played != true }
        ?: episodes.firstOrNull()

/** The episode's facts in a line, as Plex: "S4 · E3", the air date, then the usual chips (length, rating, scores). */
internal fun episodeChips(episode: Item): List<HeroChip> {
    val code = episode.seasonNumber?.let { s -> episode.episodeNumber?.let { e -> "S$s · E$e" } }
    val aired = airDate(episode.premiereDate)
    val rest = heroChips(episode).filterNot { aired != null && it.text == episode.year?.toString() }
    return listOfNotNull(code?.let { HeroChip(it, ChipStyle.Plain) }, aired?.let { HeroChip(it, ChipStyle.Plain) }) + rest
}

/** "Oct 5, 1999" for "1999-10-05", short as Plex writes it; null for anything else. */
internal fun airDate(ymd: String?): String? = try {
    ymd?.let { java.time.LocalDate.parse(it).format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.ENGLISH)) }
} catch (_: java.time.format.DateTimeParseException) {
    null
}

/** The show and its seasons as tabs in a dark track, the one that is on lit, as Plex's. */
@Composable
internal fun Tabs(vm: DetailsViewModel, rowScroll: @Composable (@Composable () -> Unit) -> Unit) {
    if (vm.seasons.isEmpty()) return
    val at = if (vm.onShow) 0 else vm.seasons.indexOfFirst { it.id == vm.seasonId } + 1
    val row = rememberLazyListState(initialFirstVisibleItemIndex = (at - 1).coerceAtLeast(0))
    val lit = remember { FocusRequester() }
    rowScroll {
        LazyRow(
            // The clock has the line's right end.
            Modifier.padding(end = 120.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.35f)).focusRestorer(lit),
            state = row,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            fun tab(on: Boolean) = if (on) Modifier.focusRequester(lit) else Modifier
            item(key = "show") { BrandChip("Show", selected = at == 0, onClick = { if (!vm.onShow) vm.openShow(byTab = true) }, modifier = tab(at == 0)) }
            itemsIndexed(vm.seasons, key = { _, s -> s.id }) { i, season ->
                BrandChip(season.title, selected = at == i + 1, onClick = { vm.openSeason(season.id, byTab = true) }, modifier = tab(at == i + 1))
            }
        }
    }
    // The show's page and a season's are two layouts: the tab pressed has focus on the new one too.
    LaunchedEffect(Unit) {
        if (vm.tabTakesFocus) {
            delay(50)
            runCatching { lit.requestFocus() }
            vm.tabTakesFocus = false
        }
    }
}

/** The seasons as posters, on the show's page. */
@Composable
internal fun SeasonPosters(vm: DetailsViewModel) {
    val n = vm.seasons.size
    if (n == 0) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(if (n == 1) "1 Season" else "$n Seasons", modifier = Modifier.padding(start = PAGE_EDGE))
        LazyRow(
            Modifier.focusRestorer(),
            contentPadding = PaddingValues(horizontal = PAGE_EDGE, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(vm.seasons, key = { _, s -> s.id }) { _, season ->
                ItemCard(season, onClick = { vm.openSeason(season.id, byTab = false) })
            }
        }
    }
}

/** The text above the strip. A fixed height, so moving between episodes never moves the strip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodeHeader(showTitle: String, episode: Item?, page: Item) {
    Column(
        Modifier.padding(horizontal = PAGE_EDGE).height(HEADER_HEIGHT).widthIn(max = HEADER_TEXT_WIDTH),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(showTitle, style = MaterialTheme.typography.headlineMedium, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (episode == null) {
            if (page.kind == "season") Text(page.title, style = MaterialTheme.typography.titleLarge, color = White, maxLines = 1)
            HeroChipRow(heroChips(page), MaterialTheme.typography.labelMedium)
            page.overview?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            return@Column
        }
        Text(episode.title, style = MaterialTheme.typography.titleLarge, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        HeroChipRow(episodeChips(episode), MaterialTheme.typography.labelMedium)
        episode.overview?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        directedBy(episode)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Faded, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** Show name, episode title, facts, three lines of plot and the director, without the strip moving. */
private val HEADER_HEIGHT = 192.dp
private val HEADER_TEXT_WIDTH = 560.dp

/**
 * The season, then its episodes as wide stills in a row: the number in a corner, a bar
 * for how far in, a tick once watched. Focus picks what the header and the buttons are
 * about; select plays it (the player asks or resumes, per Settings), and on the season
 * the episode that is next. While focus is [onButtons], the cards they are not for go dark.
 */
@Composable
private fun EpisodeStrip(vm: DetailsViewModel, season: Item?, page: Item, episodes: List<Item>, focusedId: Long?, onButtons: State<Boolean>) {
    val actions = LocalAppActions.current
    when (val state = vm.episodes) {
        null -> return
        LoadState.Loading -> { LoadingView(Modifier.padding(start = PAGE_EDGE).height(EPISODE_WIDTH * 9 / 16)); return }
        is LoadState.Failed -> { Text(state.error.message ?: "Could not load episodes.", Modifier.padding(start = PAGE_EDGE)); return }
        is LoadState.Ready -> if (episodes.isEmpty()) {
            Label("No episodes of this season on the server.", Modifier.padding(start = PAGE_EDGE), color = Gray)
            return
        }
    }
    val strip = rememberLazyListState()
    val start = remember { FocusRequester() }
    val lead = if (season == null) 0 else 1
    val startIndex = if (focusedId == season?.id) 0 else episodes.indexOfFirst { it.id == focusedId }.coerceAtLeast(0) + lead
    // Opening the page, or another season: the strip starts on its episode. Focus
    // goes there only when the page opens; picking a season leaves it on the pill.
    LaunchedEffect(vm.seasonId, episodes.size, vm.stripAsked) {
        // With the first episode the season's card beside it is in view too.
        strip.scrollToItem(if (startIndex == lead) 0 else startIndex)
        if (vm.stripAnswered != vm.stripAsked) {
            delay(50)
            if (runCatching { start.requestFocus() }.isSuccess) vm.stripAnswered = vm.stripAsked
        }
    }
    LazyRow(
        Modifier.focusRestorer(start).focusGroup(),
        state = strip,
        contentPadding = PaddingValues(horizontal = PAGE_EDGE, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (season != null) item(key = season.id) {
            FrameCard(
                onClick = { vm.nextOf(season)?.let { actions.play(it.id, playTitle(it), choices = PlayerChoices(quality = vm.mine(season).quality)) } },
                modifier = Modifier.width(EPISODE_WIDTH).then(darkUnlessChosen(season.id, vm, onButtons))
                    .then(if (startIndex == 0) Modifier.focusRequester(start) else Modifier)
                    .onFocusChanged { if (it.isFocused) vm.focusedId = season.id },
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    val art = vm.show ?: page
                    Artwork(art.id, "backdrop", art.hasBackdrop, page.showTitle ?: page.title, 480)
                    Corner(season.title, Modifier.align(Alignment.TopEnd))
                }
            }
        }
        itemsIndexed(episodes, key = { _, e -> e.id }) { index, ep ->
            FrameCard(
                onClick = { actions.play(ep.id, playTitle(ep), vm.versionToPlay(vm.full(ep)), choices = vm.mine(ep).choices) },
                modifier = Modifier.width(EPISODE_WIDTH).then(darkUnlessChosen(ep.id, vm, onButtons))
                    .then(if (index + lead == startIndex) Modifier.focusRequester(start) else Modifier)
                    .onFocusChanged { if (it.isFocused) vm.focusedId = ep.id },
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    Artwork(ep.id, if (ep.hasThumb) "thumb" else "backdrop", ep.hasThumb || ep.hasBackdrop, ep.title, 480)
                    ep.episodeNumber?.let { n ->
                        Corner("E$n", Modifier.align(Alignment.TopEnd))
                    }
                    if (ep.watch?.played == true) {
                        Corner("✓", Modifier.align(Alignment.TopStart), color = Accent)
                    }
                    episodeProgress(ep)?.let { fraction ->
                        Box(
                            Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp).fillMaxWidth().height(4.dp)
                                .clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.3f)),
                        ) {
                            Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(Accent))
                        }
                    }
                }
            }
        }
    }
}

/** Kept, and read only as it draws, so neither playback nor moving to the buttons composes every card again. */
@Composable
private fun darkUnlessChosen(id: Long, vm: DetailsViewModel, onButtons: State<Boolean>): Modifier = remember(id, vm, onButtons) {
    Modifier.graphicsLayer { alpha = if (onButtons.value && vm.focusedId != null && vm.focusedId != id) 0.4f else 1f }
}

/** A word in a still's corner. */
@Composable
private fun Corner(text: String, modifier: Modifier, color: Color = White) = Label(
    text,
    modifier.padding(6.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    style = MaterialTheme.typography.labelMedium,
    color = color,
)

/** A quarter of the screen and a bit: three and a half stills across, as Plex. */
private val EPISODE_WIDTH = 256.dp

/** How far into an episode someone is, 0..1, for the bar on its still; null when not started or finished. */
internal fun episodeProgress(ep: Item): Float? {
    val w = ep.watch ?: return null
    if (w.played || w.positionMs <= 0) return null
    val total = w.durationMs ?: ep.runtimeMs ?: return null
    if (total <= 0) return null
    return (w.positionMs.toFloat() / total).coerceIn(0.02f, 1f)
}
