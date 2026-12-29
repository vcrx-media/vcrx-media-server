package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.mobile.offline.DownloadEntry
import io.github.pete_builds.vcrx.mobile.offline.DownloadGroups
import io.github.pete_builds.vcrx.mobile.offline.DownloadMeta
import io.github.pete_builds.vcrx.mobile.offline.Downloads
import io.github.pete_builds.vcrx.mobile.offline.OfflineAudioStore
import io.github.pete_builds.vcrx.net.AudiobookDetail
import io.github.pete_builds.vcrx.net.PodcastEpisode

/** The audio kept on the phone, and the listener's place in it: what plays with no server. */
interface PhoneAudio {
    /** Whether the download [key] (a DownloadKeys key) is complete. */
    fun has(key: String): Boolean

    fun tracks(): List<DownloadedTrack>

    /** Books with every file on the phone. */
    fun books(): List<DownloadedBook>

    fun episodes(): List<DownloadedEpisode>

    fun recentEpisodes(): List<PodcastEpisode>

    fun book(bookId: Long): AudiobookDetail?

    fun episode(episodeId: Long): PodcastEpisode?

    /** Where to start, in seconds; see [OfflineAudioStore.resumeFor]. */
    fun resumeFor(kind: String, id: Long, serverS: Double?, serverFinished: Boolean = false): Double
}

/** [PhoneAudio] from the app's downloads and its store of places. */
class DownloadedAudio(private val downloads: Downloads, private val store: OfflineAudioStore) : PhoneAudio {
    private val entries: List<DownloadEntry> get() = downloads.entries.value

    override fun has(key: String): Boolean = downloads.isDownloaded(key)

    override fun tracks(): List<DownloadedTrack> = entries
        .filter { it.done && it.meta.kind == DownloadMeta.TRACK }
        .map { DownloadedTrack(it.meta.trackId, it.meta.title, it.meta.subtitle.substringBefore(" · "), it.meta.albumId) }

    override fun books(): List<DownloadedBook> = DownloadGroups.books(entries)
        .filter { it.done }
        .map { DownloadedBook(it.bookId, it.title, it.author) }

    override fun episodes(): List<DownloadedEpisode> = DownloadGroups.episodes(entries)
        .filter { it.done }
        .map { DownloadedEpisode(it.meta.episodeId, it.meta.title, it.meta.subtitle) }

    override fun recentEpisodes(): List<PodcastEpisode> = store.recentEpisodes()

    override fun book(bookId: Long): AudiobookDetail? = store.book(bookId)

    override fun episode(episodeId: Long): PodcastEpisode? = store.episode(episodeId)

    override fun resumeFor(kind: String, id: Long, serverS: Double?, serverFinished: Boolean): Double =
        store.resumeFor(kind, id, serverS, serverFinished)
}
