package io.github.pete_builds.vcrx.tv.ui.picks

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.picks.PicksChoices
import io.github.pete_builds.vcrx.picks.PicksModel
import io.github.pete_builds.vcrx.picks.PicksQuestion
import io.github.pete_builds.vcrx.picks.PicksState
import io.github.pete_builds.vcrx.net.Pick
import io.github.pete_builds.vcrx.net.PicksOptions
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.BrandChip
import io.github.pete_builds.vcrx.tv.ui.components.ErrorView
import io.github.pete_builds.vcrx.tv.ui.components.LoadingView
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.components.revealWithMargin
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White

class PicksViewModel(graph: AppGraph) : ViewModel() {
    val model = PicksModel(graph.api, viewModelScope)
    val focus = PicksFocus()
    var moreOpen by mutableStateOf(false)
}

/**
 * Where the remote is, by name. The page changes under it (an answer arrives, a
 * pick turns into Undo, Details opens and closes), and each time something must
 * hold focus: the control named in [wanted] takes it as soon as it is drawn.
 */
class PicksFocus {
    var wanted by mutableStateOf<String?>(null)
    var last: String? = null

    /**
     * The page is drawn anew, with [picks] or, when null, the choices: the control
     * asked for or left last takes the remote, or the first one when it is not here.
     */
    fun comeBack(picks: List<Pick>?) {
        val name = wanted ?: last
        wanted = when {
            picks == null -> name.takeIf { it == DISMISSED } ?: FIND
            name != null && name != FIRST_PICK && rowOf(name, picks) != null -> name
            else -> picks.firstOrNull()?.let { play(it.item.id) } ?: FIRST_PICK
        }
    }

    /** The list of dismissed titles goes, and with it a button of its that had the remote. */
    fun leaveDismissed() {
        if (last?.startsWith(TAKE_BACK) == true) wanted = DISMISSED
    }

    companion object {
        /** The Play button of a pick, wherever the pick stands. */
        fun play(itemId: Long) = "play-$itemId"

        /** Where the control [name] is in the list of [picks]: the heading is with the first one, the buttons follow the last. */
        fun rowOf(name: String, picks: List<Pick>): Int? = when (name) {
            FIRST_PICK, FOOT, CHANGE -> (picks.size + 1).takeIf { picks.isEmpty() == (name == FIRST_PICK) }
            else -> picks.indexOfFirst { name.endsWith("-${it.item.id}") }.takeIf { it >= 0 }?.let { if (it == 0) 0 else it + 1 }
        }
    }
}

@Composable
internal fun PicksFocus.target(name: String, requester: FocusRequester = remember { FocusRequester() }): Modifier {
    val take = wanted == name
    LaunchedEffect(take) {
        // Twice: coming from outside, a row of buttons gives focus to its first, and then the second asks from inside.
        if (take && runCatching { repeat(2) { requester.requestFocus() } }.isSuccess) wanted = null
    }
    return Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) last = name }
}

internal const val FIND = "find"
internal const val FOOT = "foot"
internal const val CHANGE = "change"
internal const val CHANGE_CHOICES = "Change choices"
private const val MORE = "more"
private const val DISMISSED = "dismissed"
private const val TAKE_BACK = "take-back-"

/** "What should we watch?": one press for a few picks, or choices first. Back leaves from anywhere on it. */
@Composable
fun PicksScreen() {
    val vm = graphViewModel(key = "picks") { PicksViewModel(it) }
    val state by vm.model.state.collectAsStateWithLifecycle()
    // Back from the player, Details or a new visit: the picks are asked about again.
    var looked by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        vm.focus.leaveDismissed()
        vm.model.lookAgain()
        looked = true
        onPauseOrDispose { }
    }
    // Once the page is drawn again, the control that had the remote takes it.
    LaunchedEffect(state.asking, state.answer) { if (!state.asking) vm.focus.comeBack(state.answer?.picks) }
    Box(Modifier.fillMaxSize().background(Black)) {
        val options = state.options
        val failed = state.failed
        val answer = state.answer
        when {
            state.asking || (answer != null && !looked) -> LoadingView()
            failed != null -> ErrorView(
                failed,
                onRetry = { vm.focus.wanted = if (options == null) FIND else FIRST_PICK; vm.model.retry() },
                another = if (options == null) null else CHANGE_CHOICES to { vm.focus.wanted = FIND; vm.model.change() },
            )
            options == null -> LoadingView()
            answer != null -> PicksResults(vm, state, options, answer)
            else -> Choices(vm, state, options)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Choices(vm: PicksViewModel, state: PicksState, options: PicksOptions) {
    val model = vm.model
    val focus = vm.focus
    val density = LocalDensity.current
    val find = { surprise: Boolean ->
        focus.wanted = FIRST_PICK
        model.find(surprise)
    }
    Column(Modifier.fillMaxSize()) {
        // Always in sight, above the choices: one press answers.
        Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 27.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("What should we watch?", style = MaterialTheme.typography.headlineMedium, color = White)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrandButton("Find something", { find(false) }, focus.target(FIND), primary = true, icon = Icons.Filled.Search)
                BrandButton("Surprise me", { find(true) }, icon = Icons.Filled.Star)
            }
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = White) }
        }
        // A focused row near the bottom keeps clear of the screen's edge, its ring whole.
        CompositionLocalProvider(LocalBringIntoViewSpec provides remember(density) { revealWithMargin(with(density) { 48.dp.toPx() }) }) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                questions(PicksChoices.main, state, model)
                if (options.people.isNotEmpty()) {
                    item(key = "with") {
                        ChipRow("Who else is watching?", "Every pick will be open to each of you. Nobody sees what anyone else has watched.") {
                            items(options.people, key = { it.id }) { p ->
                                val on = p.id in state.want.with
                                BrandChip(p.name, selected = on, onClick = { model.include(p.id, !on) })
                            }
                        }
                    }
                }
                item(key = MORE) {
                    BrandButton(if (vm.moreOpen) "Fewer choices" else "More choices", { vm.moreOpen = !vm.moreOpen }, Modifier.padding(start = 48.dp))
                }
                if (vm.moreOpen) questions(PicksChoices.more(options), state, model)
                val sharing = options.sharing
                if (sharing?.canChange == true) {
                    item(key = "sharing") {
                        ChipRow("Let others in the household include me", "They get titles you may both open. They never see what you have watched.") {
                            items(listOf(false, true)) { on ->
                                BrandChip(if (on) "Yes" else "No", selected = sharing.on == on, onClick = { model.setSharing(on) })
                            }
                        }
                    }
                }
                dismissed(vm, state)
            }
        }
    }
}

private fun LazyListScope.questions(questions: List<PicksQuestion>, state: PicksState, model: PicksModel) {
    items(questions, key = { it.title }) { q ->
        ChipRow(q.title) {
            items(q.answers, key = { it.label }) { a -> BrandChip(a.label, selected = a.isIn(state.want), onClick = { model.choose(a) }) }
        }
    }
}

/** The titles dismissed before, each with a way back into the picks. */
private fun LazyListScope.dismissed(vm: PicksViewModel, state: PicksState) {
    item(key = DISMISSED) {
        Column(Modifier.padding(horizontal = 48.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandButton("Dismissed titles", { vm.model.loadDismissed() }, vm.focus.target(DISMISSED))
            if (state.dismissedBefore?.isEmpty() == true) Text("You have not dismissed anything.", style = MaterialTheme.typography.bodyMedium, color = Gray)
        }
    }
    items(state.dismissedBefore.orEmpty(), key = { "dismissed-${it.id}" }) { item ->
        BrandButton("Take back ${item.title}", {
            // The button goes with its title, so focus moves off it first.
            vm.focus.wanted = DISMISSED
            vm.model.undo(item.id)
        }, Modifier.padding(start = 48.dp).then(vm.focus.target("$TAKE_BACK${item.id}")))
    }
}

@Composable
private fun ChipRow(title: String, hint: String? = null, chips: LazyListScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title, Modifier.padding(start = 48.dp), style = MaterialTheme.typography.titleMedium)
        if (hint != null) Text(hint, Modifier.padding(horizontal = 48.dp), style = MaterialTheme.typography.bodySmall, color = Gray)
        LazyRow(
            Modifier.focusRestorer(),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            content = chips,
        )
    }
}
