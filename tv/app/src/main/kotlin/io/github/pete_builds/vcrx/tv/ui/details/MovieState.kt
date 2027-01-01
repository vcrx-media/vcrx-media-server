package io.github.pete_builds.vcrx.tv.ui.details

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.SubtitleHit
import io.github.pete_builds.vcrx.net.SubtitleSearch
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.net.UserList
import io.github.pete_builds.vcrx.net.Version
import io.github.pete_builds.vcrx.net.createList
import io.github.pete_builds.vcrx.net.deleteList
import io.github.pete_builds.vcrx.net.downloadSubtitle
import io.github.pete_builds.vcrx.net.searchSubtitles
import io.github.pete_builds.vcrx.net.setInList
import io.github.pete_builds.vcrx.net.setRating
import io.github.pete_builds.vcrx.net.setWatchlisted
import io.github.pete_builds.vcrx.net.userLists
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.player.PlaybackPolicy
import io.github.pete_builds.vcrx.tv.player.PlayerChoices
import io.github.pete_builds.vcrx.tv.player.StickyChoice
import io.github.pete_builds.vcrx.tv.player.SubtitleCandidate
import io.github.pete_builds.vcrx.tv.player.SubtitlePicker
import io.github.pete_builds.vcrx.tv.settings.QualityCap
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What a movie page's buttons and its More panel show and change: how the film will
 * play, and what this person keeps about it. [update] changes the title on the page,
 * and [reload] fetches it again.
 */
class MovieState(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val itemId: Long,
    private val update: ((Item) -> Item) -> Unit,
    private val reload: () -> Unit,
) {
    /** What went wrong with the last press; null when nothing did. */
    var problem by mutableStateOf<String?>(null)

    /** The quality to play at; null leaves it to Settings > Playback. */
    var quality by mutableStateOf<QualityCap?>(null)
    val shownQuality: QualityCap get() = quality ?: graph.preferences.current.playback.quality

    /** The sound track picked here; null leaves it to Settings > Audio. */
    var audio by mutableStateOf<Track?>(null)

    /** The subtitle track picked here, by its id; null leaves it to what is remembered and Settings. */
    private var subtitleId by mutableStateOf<Long?>(null)

    /** A track belongs to one file, so that is the one to play. */
    val needsItsVersion: Boolean get() = audio != null || subtitleId != null

    val choices: PlayerChoices get() = PlayerChoices(quality = quality, audioIndex = audio?.index, subtitleId = subtitleId)

    /** The subtitle choice remembered for this film, here or in the player. */
    private var sticky by mutableStateOf<StickyChoice?>(null)

    /** Null while they load. */
    var lists by mutableStateOf<List<UserList>?>(null)
        private set
    var found by mutableStateOf<SubtitleSearch?>(null)
        private set

    private var search: Job? = null
    private var choicesSeen = 0

    /** Counts what is picked here, so a download that ends late does not undo it. */
    private var picks = 0

    init {
        recall()
    }

    /** Back from the player, which may have changed the subtitle choice. */
    fun recall() {
        sticky = graph.preferences.stickySubtitle(itemId, null)
        if (graph.preferences.choicesMade != choicesSeen) subtitleId = null
        choicesSeen = graph.preferences.choicesMade
    }

    private fun attempt(act: suspend () -> Unit): Job {
        problem = null
        return scope.launch {
            try {
                act()
            } catch (e: ApiException) {
                problem = e.message
            }
        }
    }

    /** Another file of the film is to play: its tracks are not these. */
    fun otherVersion() {
        picks++
        audio = null
        subtitleId = null
    }

    fun toggleWatchlist(item: Item) = attempt {
        graph.api.setWatchlisted(itemId, !item.watchlisted)
        update { it.copy(watchlisted = !item.watchlisted) }
    }

    /** One to five stars; null clears them. */
    fun rate(stars: Int?) = attempt {
        graph.api.setRating(itemId, stars?.let { it * 2 })
        update { it.copy(userRating = stars?.let { s -> s * 2 }) }
    }

    fun loadLists() = attempt { lists = graph.api.userLists(itemId) }

    fun toggleList(list: UserList) = attempt {
        graph.api.setInList(list.id, itemId, !list.hasItem)
        lists = graph.api.userLists(itemId)
    }

    fun makeList(name: String, made: () -> Unit) = attempt {
        graph.api.createList(name, itemId)
        lists = graph.api.userLists(itemId)
        made()
    }

    fun dropList(list: UserList) = attempt {
        graph.api.deleteList(list.id)
        lists = graph.api.userLists(itemId)
    }

    fun findSubtitles(version: Version) {
        // A slow answer for another file must not become this one's.
        search?.cancel()
        found = null
        search = attempt { found = graph.api.searchSubtitles(version.id) }
    }

    fun download(version: Version, hit: SubtitleHit, done: () -> Unit) = attempt {
        val before = picks
        val track = graph.api.downloadSubtitle(version.id, hit)
        // It was asked for, so it is what shows, unless another was picked meanwhile.
        if (picks == before) remember(SubtitleCandidate(track.toString(), hit.language ?: hit.languageCode))
        reload()
        done()
    }

    /** The sound track that will play. */
    fun audioOf(version: Version): Track? =
        audio?.takeIf { it in version.audioTracks }
            ?: PlaybackPolicy.convertedAudioIndex(version.audioTracks, graph.preferences.current.audio, Locale.getDefault().language)
                ?.let { index -> version.audioTracks.firstOrNull { it.index == index } }
            ?: version.audioTracks.firstOrNull { it.isDefault } ?: version.audioTracks.firstOrNull()

    /** The subtitle track that will show, as the player decides it; null is none. */
    fun subtitleOf(version: Version): Track? {
        val tracks = version.subtitleTracks
        tracks.firstOrNull { it.id == subtitleId }?.let { return it }
        val chosen = SubtitlePicker.choose(
            graph.preferences.current.subtitles, tracks.map(::candidate), audioOf(version)?.language, sticky, Locale.getDefault().language,
        )
        return tracks.firstOrNull { it.id.toString() == chosen?.id }
    }

    fun chooseSubtitle(track: Track?) = remember(track?.let(::candidate))

    private fun remember(chosen: SubtitleCandidate?) {
        val choice = SubtitlePicker.sticky(chosen)
        graph.preferences.rememberSubtitle(itemId, null, choice)
        choicesSeen = graph.preferences.choicesMade
        picks++
        sticky = choice
        subtitleId = chosen?.id?.toLong()
    }

    private fun candidate(t: Track) = SubtitleCandidate(t.id.toString(), t.language, t.isForced, t.isDefault, t.title)
}
