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
import io.github.pete_builds.vcrx.tv.player.PlayerChoices
import io.github.pete_builds.vcrx.tv.player.StickyChoice
import io.github.pete_builds.vcrx.tv.player.SubtitleCandidate
import io.github.pete_builds.vcrx.tv.player.SubtitlePicker
import io.github.pete_builds.vcrx.tv.settings.QualityCap
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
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

    val choices: PlayerChoices get() = PlayerChoices(quality = quality, audioIndex = audio?.index)

    /** The subtitle choice remembered for this film, here or in the player. */
    private var sticky by mutableStateOf<StickyChoice?>(null)

    /** Null while they load. */
    var lists by mutableStateOf<List<UserList>?>(null)
        private set
    var found by mutableStateOf<SubtitleSearch?>(null)
        private set

    init {
        recall()
    }

    /** Back from the player, which may have changed the subtitle choice. */
    fun recall() {
        sticky = graph.preferences.stickySubtitle(itemId, null)
    }

    private fun attempt(act: suspend () -> Unit) {
        problem = null
        scope.launch {
            try {
                act()
            } catch (e: ApiException) {
                problem = e.message
            }
        }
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
        found = null
        attempt { found = graph.api.searchSubtitles(version.id) }
    }

    fun download(version: Version, hit: SubtitleHit, done: () -> Unit) = attempt {
        graph.api.downloadSubtitle(version.id, hit)
        // It was asked for, so it is what shows.
        remember(SubtitleCandidate("", hit.language ?: hit.languageCode, label = hit.release))
        reload()
        done()
    }

    /** The sound track that will play. */
    fun audioOf(version: Version): Track? =
        audio?.takeIf { it in version.audioTracks } ?: version.audioTracks.firstOrNull { it.isDefault } ?: version.audioTracks.firstOrNull()

    /** The subtitle track that will show, as the player decides it; null is none. */
    fun subtitleOf(version: Version): Track? {
        val tracks = version.subtitleTracks
        val chosen = SubtitlePicker.choose(
            graph.preferences.current.subtitles, tracks.map(::candidate), audioOf(version)?.language, sticky, Locale.getDefault().language,
        )
        return tracks.firstOrNull { it.id.toString() == chosen?.id }
    }

    fun chooseSubtitle(track: Track?) = remember(track?.let(::candidate))

    private fun remember(chosen: SubtitleCandidate?) {
        graph.preferences.rememberSubtitle(itemId, null, SubtitlePicker.sticky(chosen))
        recall()
    }

    private fun candidate(t: Track) = SubtitleCandidate(t.id.toString(), t.language, t.isForced, t.isDefault, t.title)
}
