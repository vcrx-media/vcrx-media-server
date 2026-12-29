package io.github.pete_builds.vcrx.tv.ui.picks

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.net.Pick
import io.github.pete_builds.vcrx.net.PicksAnswer
import io.github.pete_builds.vcrx.net.PicksOptions
import io.github.pete_builds.vcrx.picks.PicksChoices
import io.github.pete_builds.vcrx.picks.PicksState
import io.github.pete_builds.vcrx.picks.resumes
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.browse.RowsSnapThemselves
import io.github.pete_builds.vcrx.tv.ui.components.Artwork
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.episodeCode
import io.github.pete_builds.vcrx.tv.ui.details.playTitle
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.launch

/** The first pick's Play, or with no picks the first button: [PicksFocus.comeBack] says which. */
internal const val FIRST_PICK = "first"

/** The picks, large, one under the other; the one the remote is on sits at the top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PicksResults(vm: PicksViewModel, state: PicksState, options: PicksOptions, answer: PicksAnswer) {
    val focus = vm.focus
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val snap = { at: Int -> Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(at) } } }
    // A dismissal that did not work leaves its button, and focus, where they were.
    LaunchedEffect(state.notice) { if (state.notice != null) focus.wanted = null }
    // A row out of sight is not there to take the remote: the list goes to it first.
    val row = focus.wanted?.let { PicksFocus.rowOf(it, answer.picks) }
    LaunchedEffect(row) { if (row != null) list.scrollToItem(row) }
    val actions = LocalAppActions.current
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides RowsSnapThemselves,
        LocalAppActions provides if (answer.restricted) actions.alone() else actions,
    ) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 48.dp, vertical = 27.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item(key = "head") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (answer.picks.isEmpty()) "What should we watch?" else "How about these?", style = MaterialTheme.typography.headlineMedium, color = White)
                    Text(PicksChoices.summary(state.want, options), style = MaterialTheme.typography.bodyMedium, color = Gray)
                    (answer.relaxed.map { it.text } + listOfNotNull(answer.message, state.notice)).forEach {
                        Text(it, style = MaterialTheme.typography.bodyLarge, color = White)
                    }
                }
            }
            itemsIndexed(answer.picks, key = { _, pick -> pick.item.id }) { i, pick ->
                // With the first pick the heading, and what had to be dropped, stay in sight.
                Box(snap(if (i == 0) 0 else i + 1)) {
                    if (pick.item.id in state.dismissed) Dismissed(vm, pick) else PickCard(vm, pick)
                }
            }
            item(key = "foot") {
                Column(snap(answer.picks.size + 1), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    state.end?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Gray) }
                    // Down from a pick enters at the main button, not at whichever is nearest.
                    val main = remember { FocusRequester() }
                    Row(Modifier.focusRestorer(main).focusGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val first = focus.target(if (answer.picks.isEmpty()) FIRST_PICK else FOOT, main)
                        val asks = state.more || state.ranOut
                        if (asks) {
                            BrandButton(if (state.more) "Show me others" else "Start again", {
                                focus.wanted = FIRST_PICK
                                if (state.more) vm.model.others() else vm.model.startAgain()
                            }, first, primary = true)
                        }
                        BrandButton(CHANGE_CHOICES, {
                            focus.wanted = FIND
                            vm.model.change()
                        }, (if (asks) focus.target(CHANGE) else first).focusProperties { right = FocusRequester.Cancel })
                    }
                }
            }
        }
    }
}

@Composable
private fun PickCard(vm: PicksViewModel, pick: Pick) {
    val actions = LocalAppActions.current
    val item = pick.item
    val play = pick.episode ?: item
    val code = pick.episode?.let(::episodeCode)
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Box(Modifier.width(360.dp).aspectRatio(16f / 9f)) {
            Artwork(item.id, if (item.hasBackdrop) "backdrop" else "poster", item.hasBackdrop || item.hasPoster, item.title, 960)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.title, style = MaterialTheme.typography.headlineSmall, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            PicksChoices.facts(pick).takeIf { it.isNotEmpty() }?.let { Label(it.joinToString("   "), style = MaterialTheme.typography.labelMedium, color = Gray) }
            pick.episode?.let { Text(listOfNotNull(code, it.title).joinToString("  "), style = MaterialTheme.typography.bodyMedium, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            pick.reasons.forEach { reason ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = Accent, modifier = Modifier.size(18.dp))
                    Text(reason.text, style = MaterialTheme.typography.bodyMedium, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (pick.overview.isNotBlank()) {
                Text(pick.overview, style = MaterialTheme.typography.bodySmall, color = Gray, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val main = remember { FocusRequester() }
            Row(Modifier.padding(top = 6.dp).focusRestorer(main).focusGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrandButton(listOfNotNull(if (pick.resumes) "Resume" else "Play", code).joinToString(" "), {
                    // A film from the beginning, as on its own page, so the profile's trailers come first.
                    actions.play(play.id, playTitle(play), fromStart = play.kind == "movie" && !pick.resumes, resume = pick.resumes)
                }, vm.focus.target(PicksFocus.play(item.id), main), primary = true, icon = Icons.Filled.PlayArrow)
                BrandButton("Details", { actions.openDetails(item.id, episodeId = pick.episode?.id) }, vm.focus.target("details-${item.id}"), icon = Icons.Filled.Info)
                BrandButton("Not this", {
                    vm.focus.wanted = "undo-${item.id}"
                    vm.model.dismiss(pick)
                }, vm.focus.target("not-${item.id}"), icon = Icons.Filled.Close)
            }
        }
    }
}

@Composable
private fun Dismissed(vm: PicksViewModel, pick: Pick) {
    val id = pick.item.id
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${pick.item.title} will not be picked for you again.", style = MaterialTheme.typography.bodyLarge, color = White)
        BrandButton("Undo", {
            vm.focus.wanted = PicksFocus.play(id)
            vm.model.undo(id)
        }, vm.focus.target("undo-$id"))
    }
}
