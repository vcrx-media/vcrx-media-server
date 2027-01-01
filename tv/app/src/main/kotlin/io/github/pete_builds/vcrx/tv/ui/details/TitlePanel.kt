package io.github.pete_builds.vcrx.tv.ui.details

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Version
import io.github.pete_builds.vcrx.tv.settings.Describe
import io.github.pete_builds.vcrx.tv.settings.Languages
import io.github.pete_builds.vcrx.tv.settings.QualityCap
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.AppIcons
import io.github.pete_builds.vcrx.tv.ui.components.BrandDialog
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.TvTextField
import io.github.pete_builds.vcrx.tv.ui.music.MusicIcons
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.Shapes
import io.github.pete_builds.vcrx.tv.ui.theme.Surfaces
import io.github.pete_builds.vcrx.tv.ui.theme.White

/** What the panel at a page's right shows. */
enum class PanelPage(val title: String) {
    More("More Actions"), Audio("Audio"), Subtitles("Subtitles"), FindSubtitles("Find Subtitles"), Quality("Quality"), Version("Version"),
    Lists("Choose a List"), NewList("New List"), DeleteList("Delete a List"), Rate("Rate"), FileInfo("File Info"), Watched("Watched"),
}

/** The pages open, each over the one it was opened from. None: the panel is closed. */
class PanelPages {
    private val open = mutableStateListOf<PanelPage>()
    val page: PanelPage? get() = open.lastOrNull()

    /** The page just left, whose row takes the focus back. */
    var left: PanelPage? = null
        private set

    /** Counts the moves, so an answer that comes late knows whether its page is still the one open. */
    var visit = 0
        private set

    fun open(page: PanelPage) {
        visit++
        left = null
        open.add(page)
    }

    fun back() {
        visit++
        left = open.removeLastOrNull()
    }

    /** Back from the page opened at [visit], unless the viewer has left it. */
    fun backFrom(visit: Int) {
        if (visit == this.visit) back()
    }

    fun close() {
        visit++
        open.clear()
    }
}

/** A line of the panel. [chosen] is null for what is not a choice. */
private class PanelRow(
    val label: String,
    val icon: ImageVector? = null,
    val value: String? = null,
    val detail: String? = null,
    val chosen: Boolean? = null,
    val opens: PanelPage? = null,
    val press: () -> Unit = {},
)

/**
 * The panel, as Plex's on Google TV: over the right of the page, which goes dark behind
 * it. Back goes to the page before, and from the first one closes it.
 */
@Composable
internal fun TitlePanel(pages: PanelPages, item: Item, vm: DetailsViewModel, fromContinue: Boolean) {
    val page = pages.page ?: return
    val mine = vm.mine(item)
    val version = vm.version(item)
    BrandDialog(page.title, onDismiss = { mine.problem = null; pages.back() }, atSide = true) {
        key(page) {
            when (page) {
                PanelPage.More -> Rows(pages, moreRows(pages, item, vm, fromContinue))
                PanelPage.Audio -> Rows(pages, version?.audioTracks.orEmpty().map { track ->
                    PanelRow(audioName(track), detail = track.title, chosen = track == version?.let(mine::audioOf)) { mine.audio = track; pages.back() }
                })
                PanelPage.Subtitles -> Rows(pages, subtitleRows(pages, version, mine))
                PanelPage.FindSubtitles -> if (version != null) FindSubtitles(pages, version, mine)
                PanelPage.Quality -> Rows(pages, QualityCap.entries.map { cap ->
                    PanelRow(Describe.quality(cap), chosen = cap == mine.shownQuality) { mine.quality = cap; pages.back() }
                })
                PanelPage.Version -> Rows(pages, item.versions.map { v ->
                    PanelRow(versionLabel(v), detail = versionDetail(v), chosen = v == version) {
                        if (v != version) mine.playVersion(v.id)
                        pages.back()
                    }
                })
                PanelPage.Lists -> Lists(pages, vm.watchlisted(item), mine)
                PanelPage.NewList -> NewList(pages, mine)
                PanelPage.DeleteList -> Rows(pages, mine.lists.orEmpty().map { list ->
                    PanelRow("Delete ${list.name}", Icons.Filled.Delete, detail = titles(list.itemCount)) { mine.dropList(list) }
                }, empty = "You have no lists.")
                PanelPage.Rate -> Rate(pages, item, mine)
                PanelPage.Watched -> Rows(pages, watchedRows(pages, item, vm))
                PanelPage.FileInfo -> Rows(pages, webFacts(item).map { PanelRow(it.value, detail = it.label) }, factual = true)
            }
        }
        mine.problem?.let { Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun moreRows(pages: PanelPages, item: Item, vm: DetailsViewModel, fromContinue: Boolean): List<PanelRow> {
    val context = LocalContext.current
    val actions = LocalAppActions.current
    val mine = vm.mine(item)
    val version = vm.version(item)
    val trailer = trailerOf(context, item)
    val played = item.watch?.played == true
    // A series' next film has no resume point: removing it dismisses the
    // series until another of its films is finished (#198).
    val removable = savedPlace(item) != null || (fromContinue && !played && !vm.removed)
    return buildList {
        if (version != null) {
            if (version.audioTracks.size > 1) add(PanelRow("Audio", AppIcons.Audio, mine.audioOf(version)?.let(::audioName), opens = PanelPage.Audio))
            add(PanelRow("Subtitles", AppIcons.Subtitles, mine.subtitleOf(version)?.let(::subtitleName) ?: "Off", opens = PanelPage.Subtitles))
            add(PanelRow("Quality", Icons.Filled.Build, Describe.quality(mine.shownQuality), opens = PanelPage.Quality))
            if (item.versions.size > 1) add(PanelRow("Version", AppIcons.Movie, versionLabel(version), opens = PanelPage.Version))
        }
        val ofShow = item.kind == "season" || item.kind == "episode"
        add(PanelRow(if (ofShow) "Add Show to List" else "Add to List", AppIcons.Bookmark, opens = PanelPage.Lists))
        if (ofShow) add(PanelRow("Go to Show", Icons.AutoMirrored.Filled.List) { pages.close(); vm.openShow() })
        val season = vm.season
        if (item.kind == "episode" && season != null) {
            add(PanelRow("Go to ${season.title}", Icons.AutoMirrored.Filled.List) { pages.close(); vm.goToSeason() })
        }
        if (item.kind in CONTAINERS) {
            val visit = pages.visit
            fun play(shuffle: Boolean) = mine.playAll(vm.seasonsOf(item), shuffle) { episodes ->
                // Not once the viewer has left the panel.
                if (pages.visit == visit) {
                    pages.close()
                    actions.playInOrder(episodes, mine.quality)
                }
            }
            // Picked by stricter rules than this person's: nothing follows what it plays.
            if (!actions.alone) {
                add(PanelRow("Play All", Icons.Filled.PlayArrow) { play(shuffle = false) })
                add(PanelRow(if (item.kind == "show") "Shuffle Show" else "Shuffle Season", MusicIcons.Shuffle) { play(shuffle = true) })
            }
            add(PanelRow("Quality", Icons.Filled.Build, Describe.quality(mine.shownQuality), opens = PanelPage.Quality))
        }
        if (trailer != null) add(PanelRow("Watch Trailer", AppIcons.Movie) {
            mine.problem = playTrailer(context, actions, item, trailer)
            if (mine.problem == null) pages.close()
        })
        val mark = if (played) "Mark as Unwatched" else "Mark as Watched"
        add(if (item.kind in CONTAINERS) PanelRow(mark, Icons.Filled.Check, opens = PanelPage.Watched) else PanelRow(mark, Icons.Filled.Check) { vm.toggleWatched(item); pages.close() })
        if (removable) add(PanelRow("Remove from Continue Watching", Icons.Filled.Close) { vm.forgetProgress(item); pages.close() })
        item.collections.forEach { c ->
            add(PanelRow("More in ${c.name}", Icons.AutoMirrored.Filled.List) { pages.close(); actions.openCollection(c.id, c.name) })
        }
        if (version != null) add(PanelRow("File Info", Icons.Filled.Info, opens = PanelPage.FileInfo))
    }
}

/** Asks before every episode of a show or season is marked: the places kept in them go. */
private fun watchedRows(pages: PanelPages, item: Item, vm: DetailsViewModel): List<PanelRow> = listOf(
    PanelRow(
        if (item.watch?.played == true) "Mark Every Episode Unwatched" else "Mark Every Episode Watched", Icons.Filled.Check,
        detail = item.title,
    ) { vm.toggleWatched(item); pages.close() },
    PanelRow("Cancel", Icons.Filled.Close) { pages.back() },
)

private fun subtitleRows(pages: PanelPages, version: Version?, mine: TitleState): List<PanelRow> {
    if (version == null) return emptyList()
    val showing = mine.subtitleOf(version)
    val tracks = version.subtitleTracks.map { track ->
        PanelRow(subtitleName(track), detail = track.title, chosen = track == showing) { mine.chooseSubtitle(track); pages.back() }
    }
    return listOf(PanelRow("Off", chosen = showing == null) { mine.chooseSubtitle(null); pages.back() }) + tracks +
        PanelRow("Find Subtitles", Icons.Filled.Search, opens = PanelPage.FindSubtitles)
}

@Composable
private fun FindSubtitles(pages: PanelPages, version: Version, mine: TitleState) {
    val visit = remember { pages.visit }
    LaunchedEffect(Unit) { mine.findSubtitles(version) }
    val found = mine.found
    when {
        found == null -> if (mine.problem == null) Note("Searching…")
        !found.canDownload -> Note("This account may not download subtitles. An admin can allow it.")
        else -> Rows(pages, found.results.take(MAX_HITS).map { hit ->
            val about = listOfNotNull(
                Languages.name(hit.language ?: hit.languageCode),
                "made for this file".takeIf { hit.hashMatch },
                "for the hard of hearing".takeIf { hit.hearingImpaired },
            )
            PanelRow(hit.release.ifBlank { hit.fileName }, detail = about.joinToString(" · ")) { mine.download(version, hit, done = { pages.backFrom(visit) }) }
        }, empty = "No subtitles were found.")
    }
}

/** Enough to choose from; the best come first. */
private const val MAX_HITS = 20

@Composable
private fun Lists(pages: PanelPages, watchlisted: Boolean, mine: TitleState) {
    LaunchedEffect(Unit) { mine.loadLists() }
    val lists = mine.lists.orEmpty()
    Rows(pages, buildList {
        add(PanelRow("Add New List", Icons.Filled.Add, opens = PanelPage.NewList))
        add(PanelRow("Watchlist", chosen = watchlisted) { mine.setWatchlisted(!watchlisted) })
        lists.forEach { list -> add(PanelRow(list.name, detail = titles(list.itemCount), chosen = list.hasItem) { mine.toggleList(list) }) }
        if (lists.isNotEmpty()) add(PanelRow("Delete a List", Icons.Filled.Delete, opens = PanelPage.DeleteList))
    })
}

private fun titles(n: Int) = if (n == 1) "1 title" else "$n titles"

@Composable
private fun NewList(pages: PanelPages, mine: TitleState) {
    var name by remember { mutableStateOf("") }
    val field = remember { FocusRequester() }
    val visit = remember { pages.visit }
    val save = { mine.makeList(name, made = { pages.backFrom(visit) }) }
    TvTextField(name, { name = it }, "The list's name", Modifier.padding(bottom = 12.dp).focusRequester(field), imeAction = ImeAction.Done, onImeAction = { save() })
    Row(PanelRow("Save", Icons.Filled.Check) { save() }, Modifier)
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
}

/** Five stars in a line: the remote lights them up to where it is, and a press saves. */
@Composable
private fun Rate(pages: PanelPages, item: Item, mine: TitleState) {
    val saved = item.userRating?.let { (it + 1) / 2 }
    var at by remember { mutableStateOf<Int?>(null) }
    val first = remember { FocusRequester() }
    Text(item.title, Modifier.padding(start = 12.dp, bottom = 12.dp), style = MaterialTheme.typography.titleMedium, color = Gray, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        for (star in 1..5) {
            Surface(
                onClick = { mine.rate(star); pages.back() },
                modifier = Modifier.size(44.dp).semantics { contentDescription = starsText(star * 2) }
                    .then(if (star == (saved ?: 1)) Modifier.focusRequester(first) else Modifier)
                    .onFocusChanged { if (it.isFocused) at = star else if (at == star) at = null },
                shape = ClickableSurfaceDefaults.shape(Shapes.Circle),
                colors = ClickableSurfaceDefaults.colors(Color.Transparent, focusedContainerColor = Surfaces.WashStrong, pressedContainerColor = Surfaces.WashStrong),
                border = ClickableSurfaceDefaults.border(Border.None, focusedBorder = Border(BorderStroke(2.dp, White)), pressedBorder = Border.None),
            ) {
                val lit = star <= (at ?: saved ?: 0)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(if (lit) Icons.Filled.Star else AppIcons.StarOutline, null, Modifier.size(30.dp), tint = if (lit) ScoreStar else Gray)
                }
            }
        }
    }
    if (saved != null) Row(PanelRow("Clear Rating", Icons.Filled.Close) { mine.rate(null); pages.back() }, Modifier.padding(top = 16.dp))
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = Gray)

/** The page's lines. Focus starts on the one just come back from, else on what is chosen, else on the first. */
@Composable
private fun Rows(pages: PanelPages, rows: List<PanelRow>, factual: Boolean = false, empty: String? = null) {
    val focus = remember { FocusRequester() }
    val start = remember(rows.isEmpty()) {
        val from = rows.indexOfFirst { it.opens != null && it.opens == pages.left }
        // A page to tick several on, such as the lists, starts at its top.
        val chosen = if (rows.firstOrNull()?.opens != null) -1 else rows.indexOfFirst { it.chosen == true }
        listOf(from, chosen, 0).first { it >= 0 }
    }
    if (rows.isEmpty()) empty?.let { Note(it) }
    rows.forEachIndexed { i, row ->
        Row(row, if (i == start) Modifier.focusRequester(focus) else Modifier, factual) { row.opens?.let(pages::open) }
    }
    LaunchedEffect(rows.isEmpty()) { runCatching { focus.requestFocus() } }
}

@Composable
private fun Row(row: PanelRow, modifier: Modifier, factual: Boolean = false, go: () -> Unit = {}) {
    Surface(
        onClick = { row.press(); go() },
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(if (factual) Shapes.Control else Shapes.Pill),
        colors = whiteWhenFocused(Color.Transparent),
        border = ClickableSurfaceDefaults.border(Border.None, Border.None, Border.None),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(
            Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val quiet = LocalContentColor.current.copy(alpha = 0.7f)
            row.icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(18.dp)) }
            Column(if (row.value == null) Modifier.weight(1f) else Modifier) {
                val detail: @Composable () -> Unit = {
                    row.detail?.takeIf { it.isNotBlank() }?.let { Label(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
                }
                // A fact's name goes above it.
                if (factual) detail()
                Label(row.label, style = MaterialTheme.typography.labelMedium, maxLines = if (factual) 12 else 1)
                if (!factual) detail()
            }
            row.value?.let {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Label(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
            }
            when (row.chosen) {
                true -> Icon(Icons.Filled.Check, contentDescription = "Chosen", modifier = Modifier.size(18.dp))
                false -> Box(Modifier.padding(2.dp).size(14.dp).border(1.dp, quiet, Shapes.Circle))
                null -> Unit
            }
        }
    }
}
