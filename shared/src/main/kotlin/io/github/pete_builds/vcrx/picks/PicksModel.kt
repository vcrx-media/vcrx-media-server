package io.github.pete_builds.vcrx.picks

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Pick
import io.github.pete_builds.vcrx.net.PicksAnswer
import io.github.pete_builds.vcrx.net.PicksOptions
import io.github.pete_builds.vcrx.net.PicksRequest
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.dismissedPicks
import io.github.pete_builds.vcrx.net.picks
import io.github.pete_builds.vcrx.net.picksOptions
import io.github.pete_builds.vcrx.net.setPickDismissed
import io.github.pete_builds.vcrx.net.setSharedPicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PicksState(
    /** Null until the server has said what can be chosen. */
    val options: PicksOptions? = null,
    val want: PicksRequest = PicksRequest(),
    /** Null while choosing. */
    val answer: PicksAnswer? = null,
    /** Picks of [answer] dismissed since, which offer Undo. */
    val dismissed: Set<Long> = emptySet(),
    /** Every title dismissed before; null until asked for. */
    val dismissedBefore: List<Item>? = null,
    val asking: Boolean = false,
    /** Why the last question got no answer; [PicksModel.retry] asks it again. */
    val failed: ApiException? = null,
    /** A small thing that did not work, such as a dismissal, in words to show. */
    val notice: String? = null,
) {
    /** Everything that fits has been shown. */
    val ranOut: Boolean get() = answer != null && !answer.more && (answer.picks.isNotEmpty() || answer.empty == PicksAnswer.RAN_OUT)
}

/**
 * "What should we watch?" for both apps: what is chosen, the server's answer, and
 * what happens to it. The server picks; the only thing kept here for "Show me
 * others" is the seed and the titles already shown.
 */
class PicksModel(private val api: ServerApi, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(PicksState())
    val state: StateFlow<PicksState> = _state.asStateFlow()

    private var shown: List<Long> = emptyList()
    private var job: Job? = null
    private var last: () -> Unit = ::load

    init {
        load()
    }

    /** Asks what can be chosen. */
    private fun load() = ask(::load) {
        val options = api.picksOptions()
        _state.update { it.copy(options = options) }
    }

    fun choose(choice: PicksChoice) = _state.update { it.copy(want = choice.choose(it.want)) }

    fun include(personId: Long, on: Boolean) = _state.update {
        it.copy(want = it.want.copy(with = if (on) it.want.with - personId + personId else it.want.with - personId))
    }

    /** A new question, with a new shuffle. Surprise me asks for any mood. */
    fun find(surprise: Boolean = false) {
        _state.update {
            val mood = if (surprise) PicksChoices.SURPRISE else it.want.mood.takeIf { m -> m != PicksChoices.SURPRISE }.orEmpty()
            it.copy(want = it.want.copy(mood = mood))
        }
        shown = emptyList()
        send(null)
    }

    /** The same question again, without what was shown. */
    fun others() = send(_state.value.answer?.seed)

    /** After running out: the same question from the beginning. */
    fun startAgain() = find(surprise = _state.value.want.mood == PicksChoices.SURPRISE)

    fun retry() = last()

    /** Back to the choices, as they were. */
    fun change() {
        job?.cancel()
        _state.update { it.copy(answer = null, asking = false, failed = null, notice = null) }
    }

    fun dismiss(pick: Pick) = setDismissed(pick.item.id, true)

    /** Takes a dismissal back, from the picks or from the list of all of them. */
    fun undo(itemId: Long) = setDismissed(itemId, false)

    private fun setDismissed(id: Long, on: Boolean) = small {
        api.setPickDismissed(id, on)
        _state.update {
            it.copy(dismissed = if (on) it.dismissed + id else it.dismissed - id, dismissedBefore = if (on) null else it.dismissedBefore?.filter { d -> d.id != id })
        }
    }

    fun loadDismissed() = small {
        val items = api.dismissedPicks()
        _state.update { it.copy(dismissedBefore = items) }
    }

    fun setSharing(on: Boolean) = small {
        api.setSharedPicks(on)
        _state.update { it.copy(options = it.options?.copy(sharing = it.options.sharing?.copy(on = on))) }
    }

    private fun send(seed: Long?): Unit = ask({ send(seed) }) {
        val answer = api.picks(_state.value.want.copy(seed = seed, exclude = shown))
        shown = (shown + answer.picks.map { it.item.id }).takeLast(MAX_EXCLUDE)
        _state.update { it.copy(answer = answer, dismissed = emptySet()) }
    }

    /** One question at a time: a later one gives the earlier up. */
    private fun ask(again: () -> Unit, question: suspend () -> Unit) {
        last = again
        job?.cancel()
        _state.update { it.copy(asking = true, failed = null, notice = null) }
        job = scope.launch {
            try {
                question()
                _state.update { it.copy(asking = false) }
            } catch (e: ApiException) {
                _state.update { it.copy(asking = false, failed = e) }
            }
        }
    }

    /** Something small beside the page: a failure is a line, never the page. */
    private fun small(action: suspend () -> Unit) {
        scope.launch {
            try {
                _state.update { it.copy(notice = null) }
                action()
            } catch (e: ApiException) {
                _state.update { it.copy(notice = e.message) }
            }
        }
    }

    private companion object {
        /** The most titles the server takes to leave out. */
        const val MAX_EXCLUDE = 1000
    }
}
