package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.mobile.music.BookSpan
import io.github.pete_builds.vcrx.mobile.music.BookTimeline
import io.github.pete_builds.vcrx.mobile.offline.DownloadKeys
import io.github.pete_builds.vcrx.mobile.offline.ListenPlace
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Capabilities
import io.github.pete_builds.vcrx.net.LmaShow
import io.github.pete_builds.vcrx.net.MusicAlbum
import io.github.pete_builds.vcrx.net.MusicQueueRequest
import io.github.pete_builds.vcrx.net.MusicTrack
import io.github.pete_builds.vcrx.net.PodcastEpisode
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.audiobookQueue
import io.github.pete_builds.vcrx.net.lmaShow
import io.github.pete_builds.vcrx.net.musicAlbum
import io.github.pete_builds.vcrx.net.musicQueue
import io.github.pete_builds.vcrx.net.podcastEpisode
import io.github.pete_builds.vcrx.net.wholePodcastShow

/** One thing in the play queue. Pure data; [AudioItems] makes the player's item from it. */
data class AudioEntry(
    val mediaId: String,
    /** The path on the server, or for a file on the home network its marked address (DlnaUri). */
    val path: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val type: Type = Type.Track,
    val art: ArtRef? = null,
    /** Set when it plays from the phone. */
    val cacheKey: String? = null,
    val trackId: Long = 0,
    val bookId: Long = 0,
    val fileId: Long = 0,
    val episodeId: Long = 0,
    /** Where a converted book file's stream begins, which the player's position does not include. */
    val convertedStartMs: Long = 0,
    /** A home network file the service allowed ([AudioItems.homeNetworkQueue]); never set for what the server answers. */
    val homeNetwork: Boolean = false,
    /** A home network file whose server takes no byte ranges. */
    val noSeek: Boolean = false,
) {
    enum class Type { Track, BookFile, Episode }
}

/** A resolved queue: its entries, where to start, and the book or episode it is, if one. */
data class AudioQueue(
    val entries: List<AudioEntry> = emptyList(),
    val index: Int = 0,
    /** Into the start entry; null leaves it to the controller. */
    val positionMs: Long? = null,
    val book: BookTimeline? = null,
    val episode: PodcastEpisode? = null,
) {
    val kind: AudioKind get() = entries.firstOrNull()?.let { BrowseId.audioKind(it.mediaId) } ?: AudioKind.Music
}

/**
 * Turns the ids a controller asked to play into a queue: an album (from a
 * track), an artist (shuffled), a book, an episode, or downloads, which play
 * with no network. [say] tells the person holding the phone why something does
 * not play, and [playedAlbum] notes the album for Continue listening.
 */
class AudioQueues(
    private val api: ServerApi,
    private val phone: PhoneAudio,
    private val capabilities: () -> Capabilities,
    private val say: (String?) -> Unit,
    private val playedAlbum: (MusicAlbum) -> Unit,
) {
    suspend fun resolve(ids: List<String>, startIndex: Int): AudioQueue {
        val parsed = ids.mapNotNull { BrowseId.parse(it) }
        val first = parsed.getOrNull(startIndex) ?: parsed.firstOrNull() ?: return AudioQueue()
        return try {
            when {
                parsed.size > 1 && parsed.all { it is BrowseId.AlbumTrack } -> {
                    val trackIds = parsed.map { (it as BrowseId.AlbumTrack).trackId }
                    AudioQueue(playable(api.musicQueue(MusicQueueRequest(trackIds = trackIds, capabilities = capabilities()))), startIndex)
                }
                first is BrowseId.Album -> album(first.albumId, null)
                first is BrowseId.AlbumTrack -> album(first.albumId, first.trackId)
                first is BrowseId.Artist ->
                    AudioQueue(playable(api.musicQueue(MusicQueueRequest(artistId = first.artistId, shuffle = true, capabilities = capabilities()))))
                first is BrowseId.DownloadedTrack -> offlineTracks(first.trackId)
                first is BrowseId.Book -> book(first.bookId, first.atMs?.let { it / 1000.0 })
                first is BrowseId.BookFile -> book(first.bookId, null, fromFileId = first.fileId)
                first is BrowseId.DownloadedBook -> offlineBook(first.bookId, null) ?: AudioQueue()
                first is BrowseId.Episode -> episode(first.episodeId)
                // A show asked for by name (a voice request) plays its newest unplayed episode.
                // The server lists newest first, so the first unplayed one read is the one to play.
                first is BrowseId.Show -> BrowseTree.showEpisodeToPlay(
                    api.wholePodcastShow(first.podcastId, keepRead = true) { read -> read.any { !it.played } }.episodes,
                )
                    ?.let { episode(it.id) } ?: AudioQueue()
                first is BrowseId.DownloadedEpisode -> offlineEpisode(first.episodeId) ?: AudioQueue()
                first is BrowseId.LmaTrack -> archiveShow(api.lmaShow(first.showId), first.n)
                else -> AudioQueue()
            }
        } catch (e: ApiException) {
            // No server: whatever of it is downloaded still plays.
            when (first) {
                is BrowseId.AlbumTrack -> offlineTracks(first.trackId)
                is BrowseId.DownloadedTrack -> offlineTracks(first.trackId)
                is BrowseId.Book -> offlineBook(first.bookId, first.atMs?.let { it / 1000.0 })
                is BrowseId.BookFile -> offlineBook(first.bookId, null)
                is BrowseId.Episode -> offlineEpisode(first.episodeId)
                else -> null
            } ?: run {
                say(e.message)
                AudioQueue()
            }
        }
    }

    private suspend fun album(albumId: Long, fromTrackId: Long?): AudioQueue {
        val tracks = api.musicQueue(MusicQueueRequest(albumId = albumId, capabilities = capabilities()))
        runCatching { api.musicAlbum(albumId) }.getOrNull()?.let {
            playedAlbum(MusicAlbum(id = it.id, title = it.title, artistId = it.artistId, artistName = it.artistName, year = it.year, hasCover = it.hasCover))
        }
        // Last, so a download that finished while the album was asked for counts.
        val entries = playable(tracks)
        val at = if (fromTrackId == null) 0 else entries.indexOfFirst { it.trackId == fromTrackId }
        return AudioQueue(entries, at.coerceAtLeast(0))
    }

    /** Every downloaded track, starting at [trackId]. */
    private fun offlineTracks(trackId: Long): AudioQueue {
        val tracks = phone.tracks()
        val entries = tracks.map { t -> track(t.trackId, t.title, t.artist, "", t.albumId, DownloadKeys.trackPath(t.trackId), DownloadKeys.track(t.trackId)) }
        return AudioQueue(entries, tracks.indexOfFirst { it.trackId == trackId }.coerceAtLeast(0))
    }

    private fun playable(tracks: List<MusicTrack>): List<AudioEntry> = tracks.mapNotNull { t ->
        val key = DownloadKeys.track(t.id)
        when {
            phone.has(key) -> track(t.id, t.title, t.artistName, t.albumTitle, t.albumId, DownloadKeys.trackPath(t.id), key)
            t.stream != null -> track(t.id, t.title, t.artistName, t.albumTitle, t.albumId, t.stream.url, null)
            else -> null
        }
    }

    private fun track(id: Long, title: String, artist: String, album: String, albumId: Long, path: String, cacheKey: String?) = AudioEntry(
        BrowseId.albumTrack(albumId, id), path, title, artist, album,
        art = ArtRef(ArtRef.ALBUM, albumId), cacheKey = cacheKey, trackId = id,
    )

    /**
     * A book from the server: its files as the playlist, starting at [atS], at
     * the start of [fromFileId], or where the listener left off. A file on the
     * phone plays from there; a converted file started part way asks its stream
     * to begin at that place (start_ms), as the TV does.
     */
    suspend fun book(bookId: Long, atS: Double?, fromFileId: Long? = null): AudioQueue {
        val q = api.audiobookQueue(bookId, capabilities())
        val onPhone = q.files.map { phone.has(DownloadKeys.bookFile(it.id)) }
        val refused = q.files.indices.firstOrNull { !onPhone[it] && q.files[it].stream == null }
        if (q.files.isEmpty() || refused != null) {
            say(refused?.let { q.files[it].refusal?.message } ?: "This book cannot play on this device.")
            return AudioQueue()
        }
        val spans = q.files.mapIndexed { i, f -> BookSpan(f.id, f.startS, f.durationS, seekable = onPhone[i] || f.stream?.seekable == true) }
        val timeline = BookTimeline(bookId, q.durationS, spans, q.chapters)
        val pos = atS ?: q.files.firstOrNull { it.id == fromFileId }?.startS
            ?: phone.resumeFor(ListenPlace.BOOK, bookId, q.progress.positionS, q.progress.finished)
        val start = timeline.start(pos)
        val entries = q.files.mapIndexed { i, f ->
            val converted = if (i == start.index) start.convertedStartMs else 0L
            val stream = f.stream?.url.orEmpty()
            val path = when {
                onPhone[i] -> DownloadKeys.bookFilePath(f.id)
                converted > 0 -> stream + (if ('?' in stream) "&" else "?") + "start_ms=$converted"
                else -> stream
            }
            bookFile(bookId, f.id, q.title, q.author, q.hasCover, path, if (onPhone[i]) DownloadKeys.bookFile(f.id) else null, converted)
        }
        return AudioQueue(entries, start.index, if (start.convertedStartMs > 0) 0L else start.offsetMs, book = timeline)
    }

    /** A downloaded book with no server: its files from the phone, from [atS] or the place the phone last saw. */
    private fun offlineBook(bookId: Long, atS: Double?): AudioQueue? {
        val detail = phone.book(bookId) ?: return null
        if (phone.books().none { it.bookId == bookId }) return null
        val spans = detail.files.map { BookSpan(it.id, it.startS, it.durationS, seekable = true) }
        val timeline = BookTimeline(bookId, detail.durationS, spans, detail.chapters)
        val start = timeline.start(atS ?: phone.resumeFor(ListenPlace.BOOK, bookId, null))
        val entries = detail.files.map { f ->
            bookFile(bookId, f.id, detail.title, detail.author, detail.hasCover, DownloadKeys.bookFilePath(f.id), DownloadKeys.bookFile(f.id), 0L)
        }
        return AudioQueue(entries, start.index, start.offsetMs, book = timeline)
    }

    private fun bookFile(bookId: Long, fileId: Long, title: String, author: String, hasCover: Boolean, path: String, cacheKey: String?, convertedStartMs: Long) = AudioEntry(
        BrowseId.bookFile(bookId, fileId), path, title, author, title, AudioEntry.Type.BookFile,
        art = if (hasCover) ArtRef(ArtRef.BOOK, bookId) else null,
        cacheKey = cacheKey, bookId = bookId, fileId = fileId, convertedStartMs = convertedStartMs,
    )

    private suspend fun episode(episodeId: Long): AudioQueue {
        val e = api.podcastEpisode(episodeId)
        val key = DownloadKeys.episode(e.id)
        val onPhone = phone.has(key)
        if (!onPhone && e.streamUrl.isEmpty()) {
            say("This episode has no audio to play.")
            return AudioQueue()
        }
        val atS = phone.resumeFor(ListenPlace.EPISODE, e.id, e.positionSeconds, e.played)
        return episodeQueue(e, if (onPhone) DownloadKeys.episodePath(e.id) else e.streamUrl, if (onPhone) key else null, atS)
    }

    private fun offlineEpisode(episodeId: Long): AudioQueue? {
        val key = DownloadKeys.episode(episodeId)
        if (!phone.has(key)) return null
        val e = phone.episode(episodeId) ?: return null
        return episodeQueue(e, DownloadKeys.episodePath(e.id), key, phone.resumeFor(ListenPlace.EPISODE, e.id, null))
    }

    private fun episodeQueue(e: PodcastEpisode, path: String, cacheKey: String?, atS: Double): AudioQueue {
        val entry = AudioEntry(
            BrowseId.episode(e.id), path, e.title, e.podcastTitle, e.podcastTitle, AudioEntry.Type.Episode,
            art = ArtRef(ArtRef.EPISODE, e.id), cacheKey = cacheKey, episodeId = e.id,
        )
        return AudioQueue(listOf(entry), 0, (atS * 1000).toLong(), episode = e)
    }

    /**
     * A Live Music Archive recording as the queue, from track [n]: its MP3
     * copies streamed through VCRX. The entries carry no track id, so no listen
     * opens in Activity (the web and the TV count the server's own library
     * only), and no artwork, which would need the server's sign-in to load.
     */
    private fun archiveShow(show: LmaShow, n: Int): AudioQueue {
        val tracks = show.tracks.filter { it.streamUrl.isNotEmpty() }
        if (tracks.isEmpty()) {
            say("This recording has no tracks to stream.")
            return AudioQueue()
        }
        val night = listOf(show.date, show.venue).filter { it.isNotBlank() }.joinToString(" · ")
        val entries = tracks.map { t -> AudioEntry(BrowseId.lmaTrack(show.id, t.n), t.streamUrl, t.title.ifEmpty { "Track ${t.n}" }, show.artist, night) }
        return AudioQueue(entries, tracks.indexOfFirst { it.n == n }.coerceAtLeast(0))
    }
}
