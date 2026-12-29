package io.github.pete_builds.vcrx.mobile.auto

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.pete_builds.vcrx.mobile.AppGraph
import io.github.pete_builds.vcrx.dlna.DlnaMediaSourceFactory
import io.github.pete_builds.vcrx.dlna.HomeNetworkAccess
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.mobile.music.BookSeek
import io.github.pete_builds.vcrx.mobile.music.BookTimeline
import io.github.pete_builds.vcrx.mobile.music.SleepTimer
import io.github.pete_builds.vcrx.music.ListenSessions
import io.github.pete_builds.vcrx.music.PodcastPlayback
import io.github.pete_builds.vcrx.music.ProgressClock
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.PodcastEpisode
import io.github.pete_builds.vcrx.net.musicCapabilities
import io.github.pete_builds.vcrx.mobile.offline.ListenPlace
import io.github.pete_builds.vcrx.mobile.offline.OfflineAudioStore
import io.github.pete_builds.vcrx.mobile.offline.OfflineProgressQueue
import io.github.pete_builds.vcrx.mobile.ui.MainActivity
import io.github.pete_builds.vcrx.mobile.ui.NotificationOpen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The one audio player: music, audiobooks and podcast episodes on the phone
 * with notification and lock screen controls, and the media app Android Auto
 * browses. Auto sees only audio. Every playable id ([BrowseId]) is resolved by
 * [AudioQueues], so the phone's own screens and Auto start playback the same
 * way: by media id, through a MediaController. [AudioLibrary] answers what Auto
 * browses and searches, and [AudioListens] keeps the listens in Activity.
 *
 * A book is its files as one playlist ([BookTimeline]); a place in it is
 * seconds across the whole book. Books and episodes save their place every
 * [PodcastPlayback.SAVE_EVERY_MS] while playing, on pause, on a new queue and
 * at the end; a save the server does not take is kept on the phone
 * ([OfflineAudioStore]) and sent when it is back. Each kind keeps its own
 * speed (music always 1), and the screens send the book commands ([Commands]):
 * skips, chapters, a seek in the whole book, and the sleep timer.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private val scope = MainScope()
    private var session: MediaLibrarySession? = null
    private lateinit var app: AppGraph
    private lateinit var player: ExoPlayer
    private val searches = HashMap<String, List<BrowseNode>>()

    /** What the queue is: decides the speed kept, the notification's buttons, and whether a place is saved. */
    private var queueKind = AudioKind.Music

    /** The book playing, if one is: its files and chapters. */
    private var book: BookTimeline? = null

    /** The episode playing, if one is. */
    private var episode: PodcastEpisode? = null
    private val clock = ProgressClock()
    private var ticker: Job? = null

    private val sleep = SleepClock()
    private val phone by lazy { DownloadedAudio(app.downloads, app.offlineAudio) }
    private val items by lazy { AudioItems(this, app.api) }
    private val queues by lazy { AudioQueues(app.api, phone, ::capabilities, ::say, app.prefs::notePlayed) }
    private val library by lazy { AudioLibrary(app.api, phone, app::features, { app.libraries.value }, app.prefs::recentAlbums) }
    private val listens by lazy { AudioListens(scope, app.api, ::capabilities, app.events::send) }

    private fun capabilities() = musicCapabilities(app.capabilities)

    override fun onCreate() {
        super.onCreate()
        app = graph
        refreshStreamOnly()
        player = ExoPlayer.Builder(this)
            // Files from other media servers on the home network play as single files
            // through the DLNA client only (no VCRX sign-in or headers, no playlists);
            // everything else as before.
            .setMediaSourceFactory(
                DlnaMediaSourceFactory(
                    DefaultMediaSourceFactory(app.downloads.readingFactory(listens::dataSource)),
                    app.dlnaHttp,
                ),
            )
            .setAudioAttributes(attributes(AudioKind.Music), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(PodcastPlayback.SKIP_BACK_MS)
            .setSeekForwardIncrementMs(PodcastPlayback.SKIP_FORWARD_MS)
            .build()
        player.addListener(listenTracker)
        // A profile switch or sign-out stops a Home network queue: the next person
        // may be a kid, and Android Auto could otherwise drive it on.
        scope.launch { app.sessionGeneration.drop(1).collect { stopHomeNetwork() } }
        // So does the server saying a rating cap or an allow list now limits this session (#187).
        scope.launch { app.me.map { it?.contentLimited == true }.distinctUntilChanged().filter { it }.collect { stopHomeNetwork() } }
        // And that this profile is a kid's now.
        scope.launch { app.profileKid.filter { it == true }.collect { stopHomeNetwork() } }
        val open = PendingIntent.getActivity(this, NotificationOpen.Playback.requestCode, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, player, Callback()).setSessionActivity(open).build()
        startTicker()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        savePlace(force = true)
        endListen()
        listens.closeUnplayed()
        ticker?.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private fun stopHomeNetwork() {
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (!HomeNetworkAccess.holdsHomeNetwork(ids)) return
        player.stop()
        player.clearMediaItems()
    }

    private fun kindOf(item: MediaItem?): AudioKind = item?.mediaId?.let { BrowseId.audioKind(it) } ?: AudioKind.Music

    private fun attributes(kind: AudioKind): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(if (kind == AudioKind.Music) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_SPEECH)
        .build()

    // Each track or book file that starts opens a listen in Activity ([AudioListens]).
    private val listenTracker = object : Player.Listener {
        /** Media3 calls this before [onMediaItemTransition], which opens the next listen. */
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
            listens.moved(oldPosition, newPosition, reason, convertedStartMs(oldPosition.mediaItem))

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            endListen()
            val extras = mediaItem?.mediaMetadata?.extras ?: return
            val kind = kindOf(mediaItem)
            if (!app.online.value) return
            when (kind) {
                AudioKind.Music -> listens.start(kind, extras.getLong(EXTRA_TRACK_ID))
                AudioKind.Book -> listens.start(kind, extras.getLong(EXTRA_FILE_ID))
                AudioKind.Episode -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) savePlace(force = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED) return
            // The end: a book is finished, an episode played.
            val now = System.currentTimeMillis()
            book?.let { b -> recordPlace(ListenPlace(ListenPlace.BOOK, b.bookId, b.durationS, finished = true, recordedAt = now)) }
            episode?.let { e ->
                val d = player.duration.takeIf { it > 0 }?.let { it / 1000.0 }
                recordPlace(ListenPlace(ListenPlace.EPISODE, e.id, d ?: (e.durationSeconds ?: 0L).toDouble(), d, finished = true, recordedAt = now))
            }
            clearSleep()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            when (queueKind) {
                AudioKind.Book -> app.prefs.bookSpeed = playbackParameters.speed
                AudioKind.Episode -> app.prefs.podcastSpeed = playbackParameters.speed
                AudioKind.Music -> Unit
            }
        }
    }

    private fun refreshStreamOnly() = listens.streamOnly(ListenSessions.streamOnly(app.me.value, app.tokens.isInvitedDevice))

    private fun convertedStartMs(item: MediaItem?): Long = item?.mediaMetadata?.extras?.getLong(EXTRA_CONVERTED_START_MS) ?: 0L

    private fun endListen() = listens.end(player.currentPosition, convertedStartMs(player.currentMediaItem))

    // ---- the place in a book or an episode ----

    /** Where the listener is now in the book or episode playing; null for music. */
    private fun currentPlace(): ListenPlace? {
        val item = player.currentMediaItem ?: return null
        val now = System.currentTimeMillis()
        return when (kindOf(item)) {
            AudioKind.Book -> book?.let { b ->
                ListenPlace(ListenPlace.BOOK, b.bookId, b.positionS(player.currentMediaItemIndex, convertedStartMs(item), player.currentPosition), recordedAt = now)
            }
            AudioKind.Episode -> episode?.let { e ->
                val d = player.duration.takeIf { it > 0 }?.let { it / 1000.0 }
                ListenPlace(ListenPlace.EPISODE, e.id, player.currentPosition.coerceAtLeast(0) / 1000.0, d, recordedAt = now)
            }
            AudioKind.Music -> null
        }
    }

    /** Saves the place now ([force]), or when [ProgressClock] says one is due. At the end, the end's own save stands. */
    private fun savePlace(force: Boolean) {
        if (player.playbackState == Player.STATE_ENDED) return
        val place = currentPlace() ?: return
        if (clock.shouldSend(place.recordedAt, (place.positionS * 1000).toLong(), player.isPlaying, force)) recordPlace(place)
    }

    /**
     * Sends [place] to the server and keeps it on the phone either way, as not yet
     * sent when the server did not take it. Runs on the app's scope, so a save on
     * the way out still finishes.
     */
    private fun recordPlace(place: ListenPlace) {
        app.appScope.launch(Dispatchers.IO) {
            val sent = try {
                OfflineAudioStore.send(app.api, place)
                true
            } catch (e: ApiException) {
                // Refused for good (the book is gone): nothing to retry.
                OfflineProgressQueue.permanent(e)
            }
            app.offlineAudio.record(place, sent)
        }
    }

    private fun startTicker() {
        ticker = scope.launch {
            while (isActive) {
                delay(1_000)
                if (player.isPlaying) {
                    if (queueKind != AudioKind.Music) savePlace(force = false)
                    listens.playing(player.currentPosition, convertedStartMs(player.currentMediaItem))
                }
                checkSleep()
            }
        }
    }

    // ---- the sleep timer ----

    private fun setSleep(choice: Int) {
        val pos = currentPlace()?.positionS
        sleep.set(choice, System.currentTimeMillis(), book?.let { b -> pos?.let { b.chapterEnd(it) } })
        publishExtras()
    }

    private fun clearSleep() {
        if (sleep.clear()) publishExtras()
    }

    private fun checkSleep() {
        if (!sleep.due(System.currentTimeMillis()) { currentPlace()?.positionS }) return
        player.pause()
        clearSleep()
    }

    // ---- what the screens read: the book's files and chapters, and the timer ----

    private fun publishExtras() {
        val s = session ?: return
        val extras = Bundle()
        book?.let { b ->
            extras.putLong(KEY_BOOK_ID, b.bookId)
            extras.putDouble(KEY_BOOK_DURATION_S, b.durationS)
            extras.putDoubleArray(KEY_FILE_STARTS, b.files.map { it.startS }.toDoubleArray())
            extras.putDoubleArray(KEY_CHAPTER_STARTS, b.chapters.map { it.startS }.toDoubleArray())
            extras.putStringArray(KEY_CHAPTER_TITLES, b.chapters.map { it.title }.toTypedArray())
        }
        extras.putLong(KEY_SLEEP_AT, sleep.at)
        s.setSessionExtras(extras)
    }

    /** Back 15 s and forward 30 s in the notification and on the lock screen, for books and episodes. */
    private fun skipButtons(kind: AudioKind): List<CommandButton> = if (kind == AudioKind.Music) {
        emptyList()
    } else {
        listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15)
                .setDisplayName("Back 15 seconds")
                .setSessionCommand(SessionCommand(Commands.SKIP_BACK, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_BACK)
                .build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
                .setDisplayName("Forward 30 seconds")
                .setSessionCommand(SessionCommand(Commands.SKIP_FORWARD, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_FORWARD)
                .build(),
        )
    }

    // ---- the book and episode commands ----

    /** Moves [deltaS] in a book (across its files) or an episode. */
    private fun skip(deltaS: Double) {
        val b = book
        if (queueKind == AudioKind.Book && b != null) {
            val pos = currentPlace()?.positionS ?: return
            seekBook(b.skipTarget(pos, deltaS))
        } else {
            player.seekTo(PodcastPlayback.skipTarget(player.currentPosition, (deltaS * 1000).toLong(), player.duration.coerceAtLeast(0L)))
        }
    }

    private fun chapter(direction: Int) {
        val b = book ?: return
        val pos = currentPlace()?.positionS ?: return
        val target = if (direction > 0) b.nextChapter(pos) ?: return else b.previousChapter(pos)
        seekBook(target)
    }

    /** Moves to [targetS] in the book: in place where Media3 can seek, else by loading it again from there. */
    private fun seekBook(targetS: Double) {
        val b = book ?: return
        when (val s = b.seek(targetS)) {
            is BookSeek.InPlace -> {
                player.seekTo(s.index, s.offsetMs)
                savePlace(force = true)
            }
            is BookSeek.Reload -> scope.launch {
                val r = runCatching { queues.book(b.bookId, s.positionS) }.getOrNull() ?: return@launch
                if (r.entries.isEmpty()) return@launch
                val playing = player.playWhenReady
                endListen()
                apply(r)
                player.setMediaItems(r.entries.map(items::playable), r.index, r.positionMs ?: 0L)
                player.prepare()
                player.playWhenReady = playing
            }
        }
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .apply { Commands.ALL.forEach { add(SessionCommand(it, Bundle.EMPTY)) } }
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setMediaButtonPreferences(skipButtons(queueKind))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                Commands.SKIP_BACK -> skip(-PodcastPlayback.SKIP_BACK_MS / 1000.0)
                Commands.SKIP_FORWARD -> skip(PodcastPlayback.SKIP_FORWARD_MS / 1000.0)
                Commands.NEXT_CHAPTER -> chapter(1)
                Commands.PREVIOUS_CHAPTER -> chapter(-1)
                Commands.SEEK_BOOK -> seekBook(args.getDouble(Commands.ARG_SECONDS))
                Commands.SLEEP -> setSleep(args.getInt(Commands.ARG_MINUTES))
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                putBoolean(AutoExtras.CONTENT_STYLE_SUPPORTED, true)
                putBoolean(AutoExtras.SEARCH_SUPPORTED, true)
                putInt(AutoExtras.BROWSABLE_HINT, AutoExtras.LIST)
                putInt(AutoExtras.PLAYABLE_HINT, AutoExtras.LIST)
            }
            val root = items.folder(BrowseTree.ROOT, "VCRX")
            return Futures.immediateFuture(LibraryResult.ofItem(root, LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val nodes = try {
                library.children(parentId)
            } catch (e: ApiException) {
                // Offline: the server's nodes are empty and Downloads still plays.
                emptyList()
            }
            val all = nodes.map { items.node(it, browser.packageName) }
            val from = (page * pageSize).coerceAtMost(all.size)
            val to = if (pageSize <= 0) all.size else (from + pageSize).coerceAtMost(all.size)
            LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(MediaItem.Builder().setMediaId(mediaId).build(), null))

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            scope.launch {
                val hits = runCatching { library.search(query) }.getOrDefault(emptyList())
                searches[query] = hits
                session.notifySearchResultChanged(browser, query, hits.size, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val hits = searches[query].orEmpty().map { items.node(it, browser.packageName) }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(hits), params))
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // A new queue: save the place in what played, end its listen and close
            // those opened ahead, as the TV does.
            savePlace(force = true)
            endListen()
            listens.closeUnplayed()
            refreshStreamOnly()
            val r = homeNetworkQueue(controller, mediaItems, startIndex) ?: queues.resolve(idsFor(mediaItems), startIndex)
            apply(r)
            val position = r.positionMs ?: if (r.index == startIndex) startPositionMs else C.TIME_UNSET
            MediaSession.MediaItemsWithStartPosition(r.entries.map(items::playable), r.index.coerceAtLeast(0), position)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            (homeNetworkQueue(controller, mediaItems, 0) ?: queues.resolve(idsFor(mediaItems), 0)).entries.map(items::playable).toMutableList()
        }
    }

    /** Makes [r] the player's: the book or episode, its speed and audio type, the notification's buttons. */
    private fun apply(r: AudioQueue) {
        book = r.book
        episode = r.episode
        clock.reset()
        queueKind = r.kind
        player.setAudioAttributes(attributes(queueKind), true)
        player.setPlaybackSpeed(
            when (queueKind) {
                AudioKind.Music -> 1f
                AudioKind.Book -> PodcastPlayback.clampSpeed(app.prefs.bookSpeed)
                AudioKind.Episode -> PodcastPlayback.clampSpeed(app.prefs.podcastSpeed)
            },
        )
        if (book == null) sleep.noBook()
        session?.setMediaButtonPreferences(skipButtons(queueKind))
        publishExtras()
        r.episode?.let { app.offlineAudio.notePlayed(it) }
    }

    /**
     * The ids to play. A voice request ("play ... on VCRX") comes with no id and a
     * search query: the best match plays ([VoiceSearch]: an album or artist, or a
     * book, a show's newest episode or an episode when they match better), and
     * with no query (just "play VCRX") the album played last does.
     */
    private suspend fun idsFor(items: List<MediaItem>): List<String> = items.mapNotNull { item ->
        if (item.mediaId.isNotEmpty()) return@mapNotNull item.mediaId
        val query = item.requestMetadata.searchQuery?.trim().orEmpty()
        if (query.isEmpty()) {
            app.prefs.recentAlbums().firstOrNull()?.let { BrowseId.album(it.id) }
        } else {
            runCatching { library.search(query) }.getOrDefault(emptyList()).firstOrNull()?.id
        }
    }

    /** A message for the person holding the phone: a book or episode that cannot play. */
    private fun say(message: String?) {
        Toast.makeText(this, message ?: "This cannot play right now.", Toast.LENGTH_LONG).show()
    }

    /**
     * The home network files [asked] for ([AudioItems.homeNetworkQueue]). Only the
     * app's own screens may ask, and only while this session may have Home
     * network ([HomeNetworkAccess.mayPlay]); Android Auto, another app, a kid
     * profile or an invited device gets nothing.
     */
    private fun homeNetworkQueue(controller: MediaSession.ControllerInfo, asked: List<MediaItem>, startIndex: Int): AudioQueue? {
        val any = asked.any { BrowseId.parse(it.mediaId) is BrowseId.DlnaTrack || it.mediaId.startsWith("dlna:") }
        if (any && !HomeNetworkAccess.mayPlay(controller.packageName, packageName, app.homeNetworkAllowed())) return AudioQueue()
        return items.homeNetworkQueue(asked, startIndex)
    }

    companion object {
        /** The most home network files one queue holds: a folder's audio, from where the press was. */
        const val MAX_DLNA_QUEUE = 1_000

        const val EXTRA_TRACK_ID = "vcrx.track_id"
        const val EXTRA_BOOK_ID = "vcrx.book_id"
        const val EXTRA_FILE_ID = "vcrx.file_id"
        const val EXTRA_EPISODE_ID = "vcrx.episode_id"

        /** Where a converted book file's stream began (start_ms), which the player's position does not include. */
        const val EXTRA_CONVERTED_START_MS = "vcrx.converted_start_ms"

        // Session extras the screens read while a book plays.
        const val KEY_BOOK_ID = "vcrx.book.id"
        const val KEY_BOOK_DURATION_S = "vcrx.book.duration_s"
        const val KEY_FILE_STARTS = "vcrx.book.file_starts"
        const val KEY_CHAPTER_STARTS = "vcrx.book.chapter_starts"
        const val KEY_CHAPTER_TITLES = "vcrx.book.chapter_titles"

        /** When the sleep timer pauses: wall clock ms, [SLEEP_END_OF_CHAPTER], or 0 for off. */
        const val KEY_SLEEP_AT = "vcrx.sleep_at"
        const val SLEEP_END_OF_CHAPTER = -1L
    }
}

/** The custom commands the screens send for books and episodes. */
object Commands {
    const val SKIP_BACK = "vcrx.skip_back"
    const val SKIP_FORWARD = "vcrx.skip_forward"
    const val NEXT_CHAPTER = "vcrx.next_chapter"
    const val PREVIOUS_CHAPTER = "vcrx.previous_chapter"

    /** Seek to [ARG_SECONDS] from the start of the whole book. */
    const val SEEK_BOOK = "vcrx.seek_book"

    /** Set the sleep timer to [ARG_MINUTES], [SleepTimer.END_OF_CHAPTER] or [SleepTimer.OFF]. */
    const val SLEEP = "vcrx.sleep"
    const val ARG_SECONDS = "seconds"
    const val ARG_MINUTES = "minutes"
    val ALL = listOf(SKIP_BACK, SKIP_FORWARD, NEXT_CHAPTER, PREVIOUS_CHAPTER, SEEK_BOOK, SLEEP)
}

/** Android Auto's content style keys, as its media documentation names them. */
object AutoExtras {
    const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
    const val SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
    const val BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
    const val PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    const val LIST = 1
    const val GRID = 2
}
