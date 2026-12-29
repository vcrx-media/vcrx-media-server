package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.pete_builds.vcrx.mobile.R
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.mobile.player.VideoPlayerActivity
import io.github.pete_builds.vcrx.net.Pick
import io.github.pete_builds.vcrx.net.PicksAnswer
import io.github.pete_builds.vcrx.net.PicksOptions
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.picks.PicksChoices
import io.github.pete_builds.vcrx.picks.PicksModel
import io.github.pete_builds.vcrx.picks.PicksQuestion
import io.github.pete_builds.vcrx.picks.PicksState
import io.github.pete_builds.vcrx.picks.resumes

class PicksViewModel(api: ServerApi) : ViewModel() {
    val model = PicksModel(api, viewModelScope)
}

/** "What should we watch?": one tap for a few picks from the library, or choices first. */
@Composable
fun PicksScreen(onItem: (id: Long, alone: Boolean) -> Unit) {
    val api = LocalContext.current.graph.api
    val model = viewModel { PicksViewModel(api) }.model
    val state by model.state.collectAsStateWithLifecycle()
    // Back from the player, a title's page or another app: the picks are asked about again.
    var looked by remember { mutableStateOf(false) }
    LifecycleResumeEffect(model) {
        model.lookAgain()
        looked = true
        onPauseOrDispose { }
    }
    val options = state.options
    val failed = state.failed
    val answer = state.answer
    when {
        failed != null -> Centered {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(failed.message.orEmpty(), textAlign = TextAlign.Center, color = Brand.Muted)
                BrandButton("Try again", onClick = model::retry)
                if (options != null) QuietButton("Change choices", onClick = model::change)
            }
        }
        state.asking || options == null || (answer != null && !looked) -> Centered { CircularProgressIndicator(color = Brand.Green) }
        answer != null -> Results(model, state, options, answer, onItem)
        else -> Choices(model, state, options)
    }
}

@Composable
private fun Choices(model: PicksModel, state: PicksState, options: PicksOptions) {
    var more by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item(key = "lead") { Text("A few titles from your own library. Choose what matters tonight, or nothing at all.", color = Brand.Muted) }
            questions(PicksChoices.main, state, model)
            if (options.people.isNotEmpty()) {
                item(key = "with") {
                    Question("Who else is watching?", "Every pick will be open to each of you. Nobody sees what anyone else has watched.") {
                        options.people.forEach { p ->
                            val on = p.id in state.want.with
                            Chip(p.name, on) { model.include(p.id, !on) }
                        }
                    }
                }
            }
            item(key = "more") { QuietButton(if (more) "Fewer choices" else "More choices", onClick = { more = !more }) }
            if (more) questions(PicksChoices.more(options), state, model)
            val sharing = options.sharing
            if (sharing?.canChange == true) {
                item(key = "sharing") {
                    Question("Let others in the household include me", "They get titles you may both open. They never see what you have watched.") {
                        listOf(false, true).forEach { on -> Chip(if (on) "Yes" else "No", sharing.on == on) { model.setSharing(on) } }
                    }
                }
            }
            item(key = "dismissed") {
                QuietButton("Dismissed titles", onClick = model::loadDismissed)
                if (state.dismissedBefore?.isEmpty() == true) Text("You have not dismissed anything.", color = Brand.Muted)
            }
            items(state.dismissedBefore.orEmpty(), key = { "dismissed-${it.id}" }) { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.title, Modifier.weight(1f))
                    QuietButton("Take back", onClick = { model.undo(item.id) })
                }
            }
        }
        // Always in reach, whatever the choices are scrolled to.
        state.notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BrandButton("Find something", onClick = { model.find() }, modifier = Modifier.weight(1f))
            QuietButton("Surprise me", onClick = { model.find(surprise = true) }, modifier = Modifier.weight(1f))
        }
    }
}

private fun LazyListScope.questions(questions: List<PicksQuestion>, state: PicksState, model: PicksModel) {
    items(questions, key = { it.title }) { q ->
        Question(q.title) { q.answers.forEach { a -> Chip(a.label, a.isIn(state.want)) { model.choose(a) } } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Question(title: String, hint: String? = null, chips: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = Brand.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) = FilterChip(
    selected = on,
    onClick = onClick,
    label = { Text(label) },
    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.Tint),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Results(model: PicksModel, state: PicksState, options: PicksOptions, answer: PicksAnswer, onItem: (id: Long, alone: Boolean) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(PicksChoices.summary(state.want, options), color = Brand.Muted)
                (answer.relaxed.map { it.text } + listOfNotNull(answer.message, state.notice)).forEach { Text(it) }
            }
        }
        items(answer.picks, key = { it.item.id }) { pick ->
            if (pick.item.id in state.dismissed) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${pick.item.title} will not be picked for you again.", Modifier.weight(1f))
                    QuietButton("Undo", onClick = { model.undo(pick.item.id) })
                }
            } else {
                PickCard(pick, answer.restricted, onItem, onDismiss = { model.dismiss(pick) })
            }
        }
        item(key = "foot") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.end?.let { Text(it, color = Brand.Muted) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.more) BrandButton("Show me others", onClick = model::others) else if (state.ranOut) BrandButton("Start again", onClick = model::startAgain)
                    QuietButton("Change choices", onClick = model::change)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickCard(pick: Pick, alone: Boolean, onItem: (id: Long, alone: Boolean) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val api = context.graph.api
    val item = pick.item
    val play = pick.episode ?: item
    val code = pick.episode?.takeIf { it.seasonNumber != null && it.episodeNumber != null }?.let { "S${it.seasonNumber} E${it.episodeNumber}" }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Brand.Surface)) {
        Art(if (item.hasBackdrop) api.artworkUrl(item.id, "backdrop", 1280) else api.cardArt(item, 640), Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.title, style = MaterialTheme.typography.headlineSmall)
            FactLine(PicksChoices.facts(pick))
            pick.episode?.let { Text(listOfNotNull(code, it.title).joinToString(" · ")) }
            pick.reasons.forEach { reason ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = Brand.Green)
                    Text(reason.text, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (pick.overview.isNotBlank()) {
                Text(pick.overview, style = MaterialTheme.typography.bodySmall, color = Brand.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrandButton(
                    listOfNotNull(if (pick.resumes) "Resume" else "Play", code).joinToString(" "),
                    onClick = { VideoPlayerActivity.playItem(context, play.id, null, fromStart = !pick.resumes, title = play.title, alone = alone) },
                    leading = { Icon(painterResource(R.drawable.ic_play), null, Modifier.size(18.dp).padding(end = 4.dp)) },
                )
                QuietButton("Details", onClick = { onItem(item.id, alone) })
                QuietButton("Not this", onClick = onDismiss)
            }
        }
    }
}
