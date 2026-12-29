package io.github.pete_builds.vcrx.tv.ui.guide

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.LiveChannel
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.live.Guide
import io.github.pete_builds.vcrx.tv.live.GuideAction
import io.github.pete_builds.vcrx.tv.live.GuideCache
import io.github.pete_builds.vcrx.tv.live.GuideCell
import io.github.pete_builds.vcrx.tv.live.GuideCursor
import io.github.pete_builds.vcrx.tv.live.GuideExtras
import io.github.pete_builds.vcrx.tv.live.GuideKey
import io.github.pete_builds.vcrx.tv.live.LivePlayerActivity
import io.github.pete_builds.vcrx.tv.live.LiveTv
import io.github.pete_builds.vcrx.tv.live.OkPress
import io.github.pete_builds.vcrx.tv.ui.browse.LiveRows
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.BrandDialog
import io.github.pete_builds.vcrx.tv.ui.components.EmptyView
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.LoadingCursor
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.AccentTint
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.FocusStroke
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Shapes
import io.github.pete_builds.vcrx.tv.ui.theme.Surfaces
import io.github.pete_builds.vcrx.tv.ui.theme.White
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The channels of one entry in the group bar. */
internal class GuideGroup(val id: String, val title: String, val channels: List<LiveChannel>)

/** What the guide holds: the lineup, what is read of it, and where focus is. */
internal class GuideViewModel(
    private val api: ServerApi,
    private val startChannel: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    var state by mutableStateOf<LoadState<List<LiveChannel>>>(LoadState.Loading)
        private set
    var groups by mutableStateOf<List<GuideGroup>>(emptyList())
        private set
    /** The time the page is drawn for, up to half a minute old: see [ok]. */
    var now by mutableStateOf(clock())
        private set
    var cursor by mutableStateOf(GuideCursor(row = 0, at = now, view = Guide.slot(now, ZoneId.systemDefault())))
        private set

    /** Bumped when the cache changes, so what reads it draws again. */
    var version by mutableIntStateOf(0)
        private set

    /** The rows that fit on screen, as last measured. */
    var rows by mutableIntStateOf(1)

    val cache = GuideCache()
    private val extras = GuideExtras()
    private var placed = false
    private var loads = 0

    val zone: ZoneId get() = ZoneId.systemDefault()

    val group: GuideGroup? get() = groups.firstOrNull { it.id == cursor.group } ?: groups.firstOrNull()
    val channels: List<LiveChannel> get() = group?.channels.orEmpty()

    val line = Guide.Line { row, from, to -> channels.getOrNull(row)?.let { cache.line(it.id, from, to) }.orEmpty() }

    /** The channel list, again on each return (grants and channels change). [quiet] keeps the grid on failure. */
    fun load(quiet: Boolean) {
        if (!quiet) state = LoadState.Loading
        val load = ++loads
        viewModelScope.launch {
            try {
                val list = api.liveChannels()
                // The groups are extras: without them the grid still lists every channel.
                val favourites = extra { api.liveFavourites() }?.map { it.id }
                val recent = extra { api.liveRecent() }?.map { it.id }
                if (load != loads) return@launch
                extras.take(favourites, recent)
                val focused = if (placed) channels.getOrNull(cursor.row)?.id else startChannel
                groups = listOf(GuideGroup(Guide.ALL, "All channels", list)) +
                    LiveRows.build(list, extras.favourites, extras.recent).map { GuideGroup(it.id, it.title, it.channels) }
                val row = channels.indexOfFirst { it.id == focused }.takeIf { it >= 0 } ?: cursor.row
                val moved = cursor.copy(group = group?.id ?: Guide.ALL, row = row, top = if (placed) cursor.top else row)
                cursor = Guide.settle(moved, channels.size, rows, now, zone)
                placed = true
                state = LoadState.Ready(list)
            } catch (e: ApiException) {
                if (load == loads && !(quiet && state is LoadState.Ready)) state = LoadState.Failed(e)
            }
        }
    }

    private suspend fun extra(call: suspend () -> List<LiveChannel>): List<LiveChannel>? =
        try {
            call()
        } catch (_: ApiException) {
            null
        }

    /** Reads whatever near the screen is missing or old. */
    fun fetch() {
        for (request in cache.wanted(channels.map { it.id }, cursor.top, rows, cursor.view, now)) {
            cache.begin(request)
            viewModelScope.launch {
                try {
                    val answer = api.liveGuide(request.channels, request.from, request.to)
                    cache.loaded(request, answer.channels.associate { it.id to it.programs }, clock())
                } catch (_: ApiException) {
                    cache.failed(request, clock())
                }
                version++
            }
        }
        version++
    }

    fun retry() {
        cache.retry()
        fetch()
    }

    fun tick() {
        now = clock()
        cursor = Guide.settle(cursor, channels.size, rows, now, zone)
        fetch()
    }

    fun resize(count: Int) {
        if (count == rows) return
        rows = count
        cursor = Guide.settle(cursor, channels.size, rows, now, zone)
    }

    /** What OK does on [cell], by the time of the press: a programme that has just begun plays. */
    fun ok(cell: GuideCell?): GuideAction = Guide.action(cell, clock())

    fun press(key: GuideKey) {
        now = clock()
        val moved = Guide.move(cursor, key, channels.size, rows, groups.map { it.id }, now, zone, line)
        cursor = if (moved.group != cursor.group) {
            // Another group: stay on the same channel when it has it.
            val same = channels.getOrNull(cursor.row)?.id
            val list = groups.firstOrNull { it.id == moved.group }?.channels.orEmpty()
            val row = list.indexOfFirst { it.id == same }.coerceAtLeast(0)
            Guide.settle(moved.copy(row = row, top = row), list.size, rows, now, zone)
        } else {
            moved
        }
    }
}

private val ROW_HEIGHT = 44.dp
private val CHANNEL_WIDTH = 168.dp
private val INFO_HEIGHT = 128.dp

/** How long focus rests before the guide reads what is near it, so holding a key down asks for little. */
private const val FETCH_DELAY_MS = 200L

/**
 * The IPTV guide: channels down, time across, a line for now. The programme
 * with focus is described at the top; OK on one that is on now plays the
 * channel, OK on a later one shows its details. Back leaves.
 */
@Composable
fun GuideScreen(channelId: Long) {
    val vm = graphViewModel(key = "guide") { GuideViewModel(it.api, channelId) }
    LifecycleResumeEffect(vm) {
        vm.load(quiet = vm.state is LoadState.Ready)
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize().background(Black)) {
        LoadStateContent(vm.state, onRetry = { vm.load(quiet = false) }) { all ->
            if (all.isEmpty()) {
                EmptyView("No channels", "An admin lists playlists under live_tv on the server, and grants IPTV in Settings.")
            } else {
                Grid(vm)
            }
        }
    }
}

@Composable
private fun Grid(vm: GuideViewModel) {
    val context = LocalContext.current
    val time = remember(context) { DateFormat.getTimeFormat(context) }
    val clock = { ms: Long -> time.format(Date(ms)) }
    val cursor = vm.cursor
    val now = vm.now
    val zone = vm.zone
    // Reading it here draws again when a read lands.
    val version = vm.version
    val focused = if (cursor.onGroups) null else Guide.focused(cursor, now, zone, vm.line)
    val channel = vm.channels.getOrNull(cursor.row)
    var details by remember { mutableStateOf<Pair<LiveChannel, GuideCell>?>(null) }
    val ok = remember { OkPress() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // The now line moves, what has ended drops off, and old reads are renewed.
    LaunchedEffect(vm) {
        while (true) {
            delay(30_000)
            vm.tick()
        }
    }
    LaunchedEffect(cursor.group, cursor.top, cursor.view, vm.rows, vm.groups) {
        delay(FETCH_DELAY_MS)
        vm.fetch()
    }
    val watch = { c: LiveChannel -> context.startActivity(LivePlayerActivity.intent(context, c.id)) }
    val description = listOfNotNull(channel?.let(LiveTv::label), focused?.let { cellTitle(it) }, focused?.program?.let { clock(it.start) })
        .joinToString(", ")

    Column(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onKeyEvent { event ->
                val key = Guide.key(event.nativeKeyEvent.keyCode) ?: return@onKeyEvent false
                val down = event.type == KeyEventType.KeyDown
                if (key != GuideKey.Ok || cursor.onGroups) {
                    if (down) vm.press(key)
                    return@onKeyEvent true
                }
                // OK acts on release, so the press does not carry into what it opens.
                if (ok.released(down, event.nativeKeyEvent.repeatCount)) {
                    when (vm.ok(focused)) {
                        GuideAction.Tune -> channel?.let(watch)
                        GuideAction.Details -> if (channel != null && focused != null) details = channel to focused
                        GuideAction.Retry -> vm.retry()
                        GuideAction.None -> Unit
                    }
                }
                true
            }
            .focusable()
            .semantics { contentDescription = description }
            .padding(horizontal = 32.dp, vertical = 16.dp),
    ) {
        Info(channel, focused, now, zone, clock, onGroups = cursor.onGroups, failed = vm.cache.anyFailed(
            vm.channels.drop(cursor.top).take(vm.rows).map { it.id }, cursor.view, cursor.view + Guide.SPAN_MS,
        ))
        GroupBar(vm.groups, cursor)
        // The day of what is on screen, then the half hours.
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp).weight(1f)) {
            val gridWidth = maxWidth - CHANNEL_WIDTH
            val perMs = gridWidth.value / Guide.SPAN_MS
            val x = { ms: Long -> ((ms - cursor.view) * perMs).dp }
            val locale = LocalConfiguration.current.locales[0]
            val count = ((maxHeight - HEADER_HEIGHT) / ROW_HEIGHT).toInt().coerceAtLeast(1)
            LaunchedEffect(count) { vm.resize(count) }
            Box(Modifier.height(HEADER_HEIGHT).fillMaxWidth()) {
                Label(Guide.day(cursor.view, now, zone, locale), style = MaterialTheme.typography.labelLarge, color = White)
                for (tick in Guide.ticks(cursor.view)) {
                    val text = if (tick != cursor.view && Guide.startsDay(tick, zone)) {
                        Guide.day(tick, now, zone, locale) + "  " + clock(tick)
                    } else {
                        clock(tick)
                    }
                    Label(text, Modifier.offset(x = CHANNEL_WIDTH + x(tick) + 6.dp), style = MaterialTheme.typography.labelMedium, color = Gray)
                }
            }
            Column(Modifier.padding(top = HEADER_HEIGHT)) {
                val to = cursor.view + Guide.SPAN_MS
                for (row in cursor.top until minOf(vm.channels.size, cursor.top + count)) {
                    val c = vm.channels[row]
                    val here = row == cursor.row && !cursor.onGroups
                    Row(Modifier.fillMaxWidth().height(ROW_HEIGHT)) {
                        ChannelName(c, here)
                        Box(Modifier.width(gridWidth).fillMaxHeight()) {
                            for (cell in remember(c.id, cursor.view, version) { vm.cache.line(c.id, cursor.view, to) }) {
                                val inFocus = here && cursor.at >= cell.start && cursor.at < cell.stop
                                val early = (cell.program?.start ?: cell.start) < cursor.view
                                Cell(cell, x(cell.start), x(cell.stop) - x(cell.start), inFocus && cell.program != null, early)
                                if (inFocus && cell.program == null) {
                                    val (from, until) = Guide.lit(cell, cursor.at, zone)
                                    Box(
                                        Modifier.offset(x = x(from)).width(x(until) - x(from)).fillMaxHeight().padding(1.dp)
                                            .background(AccentTint.copy(alpha = 0.5f), Shapes.Chip).border(FocusStroke, Accent, Shapes.Chip),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (now >= cursor.view && now < cursor.view + Guide.SPAN_MS) {
                Box(Modifier.offset(x = CHANNEL_WIDTH + x(now)).padding(top = HEADER_HEIGHT).width(2.dp).fillMaxHeight().background(White.copy(alpha = 0.7f)))
            }
        }
    }
    if (vm.cache.loading()) LoadingCursor(description = "Loading the guide")
    details?.let { (c, cell) -> Details(c, cell, now, zone, clock, onWatch = { details = null; watch(c) }, onClose = { details = null }) }
}

private val HEADER_HEIGHT = 24.dp

private fun cellTitle(cell: GuideCell): String = when (cell.kind) {
    GuideCell.Kind.Programme -> cell.program?.title.orEmpty()
    GuideCell.Kind.Gap -> "No guide"
    GuideCell.Kind.Loading -> ""
    GuideCell.Kind.Failed -> "Could not load. OK to retry"
}

private fun times(start: Long, stop: Long, now: Long, zone: ZoneId, clock: (Long) -> String): String =
    "${Guide.day(start, now, zone, Locale.getDefault())}  ${clock(start)} to ${clock(stop)}"

/** The top of the guide: the programme with focus, described. */
@Composable
private fun Info(
    channel: LiveChannel?,
    cell: GuideCell?,
    now: Long,
    zone: ZoneId,
    clock: (Long) -> String,
    onGroups: Boolean,
    failed: Boolean,
) {
    Column(Modifier.fillMaxWidth().height(INFO_HEIGHT), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val p = cell?.program
        Label(if (channel == null || onGroups) "Guide" else LiveTv.label(channel), style = MaterialTheme.typography.labelMedium, color = Accent, caps = true)
        val title = when {
            onGroups -> "Left and Right choose the channels, Down returns to the guide"
            cell != null -> cellTitle(cell)
            else -> ""
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (p != null) {
            val facts = listOfNotNull(times(p.start, p.stop, now, zone, clock), p.episode, p.subTitle, p.categories.firstOrNull())
            Label(facts.filter { it.isNotBlank() }.joinToString("   "), style = MaterialTheme.typography.labelMedium, color = Gray)
            p.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(640.dp))
            }
        }
        if (failed) Label("Part of the guide did not load. It is tried again shortly.", style = MaterialTheme.typography.labelMedium, color = Gray)
    }
}

/** All channels, Favourites, Recently Watched and the playlist's groups, as the IPTV screen has them. */
@Composable
private fun GroupBar(groups: List<GuideGroup>, cursor: GuideCursor) {
    val list = rememberLazyListState()
    val at = groups.indexOfFirst { it.id == cursor.group }.coerceAtLeast(0)
    LaunchedEffect(at, groups.size) { list.animateScrollToItem((at - 1).coerceAtLeast(0)) }
    LazyRow(state = list, userScrollEnabled = false, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(FocusStroke)) {
        items(groups, key = { it.id }) { group ->
            val chosen = group.id == cursor.group
            val focused = chosen && cursor.onGroups
            val look = when {
                focused -> Modifier.background(AccentTint, Shapes.Pill).border(FocusStroke, Accent, Shapes.Pill)
                chosen -> Modifier.background(White, Shapes.Pill)
                else -> Modifier.background(Surfaces.Wash, Shapes.Pill)
            }
            Box(look.padding(horizontal = 14.dp, vertical = 5.dp)) {
                Label(group.title, style = MaterialTheme.typography.labelMedium, color = if (chosen && !focused) Black else White)
            }
        }
    }
}

@Composable
private fun ChannelName(c: LiveChannel, focused: Boolean) {
    val api = LocalContext.current.graph.api
    Row(
        Modifier.width(CHANNEL_WIDTH).fillMaxHeight().padding(end = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val logo = if (c.hasLogo) api.liveLogoUrl(c.id) else null
        Box(Modifier.size(width = 48.dp, height = 27.dp), contentAlignment = Alignment.Center) {
            if (logo != null) {
                AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                Label(c.number.orEmpty(), style = MaterialTheme.typography.labelMedium, color = Gray)
            }
        }
        Label(if (logo != null) LiveTv.label(c) else c.name, style = MaterialTheme.typography.labelMedium, color = if (focused) White else Gray)
    }
}

@Composable
private fun Cell(cell: GuideCell, x: Dp, width: Dp, focused: Boolean, early: Boolean) {
    val fill = when {
        focused -> AccentTint
        cell.kind == GuideCell.Kind.Programme -> Surfaces.Raised
        else -> Surfaces.Wash.copy(alpha = 0.04f)
    }
    val ring = if (focused) Modifier.border(FocusStroke, Accent, Shapes.Chip) else Modifier
    Box(
        Modifier.offset(x = x).width(width).fillMaxHeight().padding(1.dp).clip(Shapes.Chip).background(fill).then(ring),
        contentAlignment = Alignment.CenterStart,
    ) {
        val title = cellTitle(cell)
        // A sliver has no room for a word.
        if (width > 28.dp && title.isNotEmpty()) {
            Label(
                if (early && cell.program != null) "‹ $title" else title,
                Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (cell.kind == GuideCell.Kind.Programme || focused) White else Gray,
            )
        }
    }
}

/** A later programme in full, with the way to the channel. */
@Composable
private fun Details(
    c: LiveChannel,
    cell: GuideCell,
    now: Long,
    zone: ZoneId,
    clock: (Long) -> String,
    onWatch: () -> Unit,
    onClose: () -> Unit,
) {
    val p = cell.program ?: return
    val first = remember { FocusRequester() }
    BrandDialog(title = p.title, onDismiss = onClose) {
        Label(LiveTv.label(c), style = MaterialTheme.typography.labelLarge, color = Accent)
        Label(times(p.start, p.stop, now, zone, clock), style = MaterialTheme.typography.labelMedium, color = Gray)
        listOfNotNull(p.episode, p.subTitle, p.categories.joinToString(", ")).filter { it.isNotBlank() }.forEach {
            Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
        }
        p.description?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = White, modifier = Modifier.padding(top = 8.dp))
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BrandButton("Close", onClose, modifier = Modifier.focusRequester(first), primary = true)
            BrandButton("Watch this channel now", onWatch)
        }
    }
    LaunchedEffect(cell) { runCatching { first.requestFocus() } }
}
