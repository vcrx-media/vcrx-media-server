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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    /** Every title picked since the question was asked, for "Show me others" to leave out. */
    val shown: List<Long> = emptyList(),
    val asking: Boolean = false,
    /** Why the last question got no answer; [PicksModel.retry] asks it again. */
    val failed: ApiException? = null,
    /** A small thing that did not work, such as a dismissal, in words to show. */
    val notice: String? = null,
) {
    /** Leaving out fewer than were shown would bring the first ones back. */
    private val full: Boolean get() = shown.size > MAX_EXCLUDE

    /** "Show me others" would find some. */
    val more: Boolean get() = answer?.more == true && !full

    /** There are no others to ask for, only the beginning. */
    val ranOut: Boolean get() = answer != null && !more && (answer.picks.isNotEmpty() || answer.empty in BEGIN_AGAIN)

    /** Why there are no others, to show under the last picks. */
    val end: String? get() = when {
        !ranOut || answer?.picks.isNullOrEmpty() -> null
        full -> "You have been shown ${shown.size} titles. Start again to see more."
        else -> "That is everything that fits."
    }

    private companion object {
        /** The most titles the server takes to leave out. */
        const val MAX_EXCLUDE = 1000
        val BEGIN_AGAIN = setOf(PicksAnswer.RAN_OUT, PicksAnswer.GONE)
    }
}

/**
 * A title for its own page. Opened from a pick of a show, its next episode is the
 * one picked, which everyone there may see; the show's own goes by the rules of
 * the person signed in alone. Fails when that episode is gone, never falling back.
 */
suspend fun ServerApi.itemWithPick(id: Long, episodeId: Long?): Item =
    item(id).let { if (episodeId == null) it else it.copy(nextEpisode = item(episodeId)) }

/**
 * "What should we watch?" for both apps: what is chosen, the server's answer, and
 * what happens to it. The server picks; the only thing kept here for "Show me
 * others" is the seed and the titles already shown. Picks shown before are asked
 * about again before they show another time ([lookAgain]).
 */
class PicksModel(private val api: ServerApi, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(PicksState())
    val state: StateFlow<PicksState> = _state.asStateFlow()

    private val sharing = api.sharingChanges
    private var job: Job? = null
    private var listing: Job? = null
    private var last: () -> Unit = ::load

    /** Someone chosen was refused, and who still shares has not been read since. */
    private var regroup = false

    /** Asks what can be chosen. */
    private fun load(): Unit = ask(::load) { readOptions() }

    fun choose(choice: PicksChoice) = _state.update { it.copy(want = choice.choose(it.want)) }

    fun include(personId: Long, on: Boolean) = _state.update {
        val others = it.want.with - personId
        if (on && others.size >= MAX_WITH) it.copy(notice = TOO_MANY)
        else it.copy(want = it.want.copy(with = if (on) others + personId else others), notice = null)
    }

    /** A new question, with a new shuffle. Surprise me asks for any mood. */
    fun find(surprise: Boolean = false) {
        _state.update {
            val mood = if (surprise) PicksChoices.SURPRISE else it.want.mood.takeIf { m -> m != PicksChoices.SURPRISE }.orEmpty()
            it.copy(want = it.want.copy(mood = mood), shown = emptyList())
        }
        send(_state.value.want)
    }

    /** The same question again, without what was shown. */
    fun others() = _state.value.let { send(it.want.copy(seed = it.answer?.seed, exclude = it.shown)) }

    /** After running out: the same question from the beginning. */
    fun startAgain() = find(surprise = _state.value.want.mood == PicksChoices.SURPRISE)

    fun retry() = last()

    /**
     * The page is in front: for the first time, or again after the player, another
     * page or the TV's sleep. What may show can have changed since, and so has the
     * place to resume from: no pick shows until the server has answered for it. A
     * question still out is asked again, since its answer can be from before.
     */
    fun lookAgain() {
        listing?.cancel()
        _state.update { it.copy(dismissedBefore = null) }
        val before = _state.value
        when {
            before.options == null || before.asking -> last()
            before.answer == null -> small { readOptions() }
            else -> checkPicks()
        }
    }

    private fun checkPicks(): Unit = ask(::checkPicks) { if (readOptions()) askAboutPicks() }

    /** False when someone included no longer shares, which ends the picks made together. */
    private suspend fun readOptions(): Boolean {
        var options: PicksOptions
        var stalled: Job?
        do {
            // A change of sharing made meanwhile, or on a page left since: these options may be from before it.
            val change = sharing.last
            withTimeoutOrNull(api.silenceLimitMs) { change?.join() }
            stalled = change?.takeIf { !it.isCompleted }
            options = api.picksOptions()
        } while (sharing.last !== change)
        // The page does not wait longer for that change, and is read again once it is in.
        stalled?.let { small { it.join(); readOptions() } }
        regroup = false
        val with = _state.value.want.with.filter { id -> options.people.any { it.id == id } }
        val same = with == _state.value.want.with
        _state.update {
            if (same) it.copy(options = options)
            else it.copy(options = options, want = it.want.copy(with = with), answer = null, notice = STOPPED_SHARING)
        }
        return same
    }

    private suspend fun askAboutPicks() {
        val state = _state.value
        val answer = state.answer ?: return
        val ids = answer.picks.map { it.item.id } - state.dismissed
        // No need to ask about none.
        val now = if (ids.isEmpty()) answer.copy(picks = emptyList()) else api.picks(state.want.copy(seed = answer.seed, only = ids))
        _state.update {
            it.copy(answer = answer.copy(picks = now.picks, restricted = now.restricted, empty = now.empty, message = now.message), dismissed = emptySet())
        }
    }

    /**
     * Back to the choices, as they were. When someone chosen was refused, the people
     * are read again first; if that fails too, the choices come with nobody included.
     */
    fun change() {
        job?.cancel()
        if ((_state.value.failed as? ApiException.Http)?.code == NOT_SHARING) return readPeople()
        val alone = regroup
        regroup = false
        _state.update {
            it.copy(
                want = if (alone) it.want.copy(with = emptyList()) else it.want,
                answer = null, asking = false, failed = null, notice = if (alone) STOPPED_SHARING else null,
            )
        }
    }

    private fun readPeople() {
        regroup = true
        _state.update { it.copy(answer = null) }
        ask(::readPeople) { readOptions() }
    }

    fun dismiss(pick: Pick) {
        setDismissed(pick.item.id, true)
    }

    /** Takes a dismissal back, from the picks or from the list of all of them. */
    fun undo(itemId: Long) {
        setDismissed(itemId, false)
    }

    private fun setDismissed(id: Long, on: Boolean) = small {
        api.setPickDismissed(id, on)
        _state.update {
            it.copy(dismissed = if (on) it.dismissed + id else it.dismissed - id, dismissedBefore = if (on) null else it.dismissedBefore?.filter { d -> d.id != id })
        }
    }

    fun loadDismissed() {
        listing?.cancel()
        listing = small {
            val items = api.dismissedPicks()
            _state.update { it.copy(dismissedBefore = items) }
        }
    }

    /**
     * One change at a time: two at once could reach the server in the other order.
     * The last press made meanwhile goes out next, also when the change before it
     * failed or the page is left, but never for someone else who signed in since.
     */
    fun setSharing(on: Boolean) {
        val press = ++sharing.presses
        val before = sharing.last
        val session = api.session
        sharing.last = small {
            withContext(NonCancellable) {
                before?.join()
                if (press != sharing.presses || session != api.session) return@withContext
                _state.update { it.copy(notice = null) }
                api.setSharedPicks(on)
                _state.update { it.copy(options = it.options?.copy(sharing = it.options.sharing?.copy(on = on))) }
            }
        }
    }

    /** Asks [request], and again just as it is on Retry: the choices kept for the page can have changed since. */
    private fun send(request: PicksRequest): Unit = ask({ send(request) }) {
        val answer = api.picks(request)
        _state.update {
            it.copy(
                want = request.copy(seed = null, exclude = emptyList()),
                answer = answer, shown = it.shown + answer.picks.map { p -> p.item.id }, dismissed = emptySet(),
            )
        }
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
    private fun small(action: suspend () -> Unit): Job = scope.launch {
        try {
            _state.update { it.copy(notice = null) }
            action()
        } catch (e: ApiException) {
            _state.update { it.copy(notice = e.message) }
        }
    }

    private companion object {
        /** The most other people the server takes. */
        const val MAX_WITH = 10
        const val TOO_MANY = "You can include ten other people at most."
        const val NOT_SHARING = "not_sharing"
        const val STOPPED_SHARING = "Someone you picked is not sharing picks any more. Choose who is watching again."
    }
}
