package io.github.pete_builds.vcrx.mobile.auto

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import io.github.pete_builds.vcrx.dlna.DlnaMediaSourceFactory
import io.github.pete_builds.vcrx.dlna.DlnaUri
import io.github.pete_builds.vcrx.net.ServerApi

/** Media3's items for what [AudioQueues] and [AudioLibrary] answer with. */
@OptIn(UnstableApi::class)
class AudioItems(private val context: Context, private val api: ServerApi) {
    /** The absolute URL for [e]; offline with no server address left, a placeholder the cache key alone resolves. */
    internal fun urlFor(e: AudioEntry): String =
        DlnaUri.address(e.path, e.homeNetwork, api::absoluteUrl) ?: "http://offline.invalid${e.path}"

    fun playable(e: AudioEntry): MediaItem = MediaItem.Builder()
        .setMediaId(e.mediaId)
        .setUri(Uri.parse(urlFor(e)))
        .apply { if (e.cacheKey != null) setCustomCacheKey(e.cacheKey) }
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(e.title)
                .setArtist(e.artist)
                .setAlbumTitle(e.album)
                .setArtworkUri(e.art?.let { ArtworkProvider.uri(context, it) })
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(
                    when (e.type) {
                        AudioEntry.Type.Track -> MediaMetadata.MEDIA_TYPE_MUSIC
                        AudioEntry.Type.BookFile -> MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER
                        AudioEntry.Type.Episode -> MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
                    },
                )
                .setExtras(extras(e))
                .build(),
        )
        .build()

    /** The entry's own ids; null when it has none. */
    private fun extras(e: AudioEntry): Bundle? = Bundle().apply {
        if (e.trackId != 0L) putLong(PlaybackService.EXTRA_TRACK_ID, e.trackId)
        if (e.fileId != 0L) {
            putLong(PlaybackService.EXTRA_BOOK_ID, e.bookId)
            putLong(PlaybackService.EXTRA_FILE_ID, e.fileId)
            putLong(PlaybackService.EXTRA_CONVERTED_START_MS, e.convertedStartMs)
        }
        if (e.episodeId != 0L) putLong(PlaybackService.EXTRA_EPISODE_ID, e.episodeId)
        if (e.noSeek) putBoolean(DlnaMediaSourceFactory.NO_SEEK, true)
    }.takeUnless { it.isEmpty }

    /**
     * Files from a media server on the home network, as the Home network
     * screens queue them: each id carries the file's address, which must
     * still be a LAN address ([BrowseId.parse]), and the title, artist and
     * album come from the request. No listen opens in Activity and no place
     * is saved (they are not VCRX items), and no artwork is fetched for the
     * notification. Null when [asked] are not all such files.
     */
    fun homeNetworkQueue(asked: List<MediaItem>, startIndex: Int): AudioQueue? {
        if (asked.isEmpty()) return null
        val urls = asked.map { (BrowseId.parse(it.mediaId) as? BrowseId.DlnaTrack)?.url ?: return null }
        val entries = asked.zip(urls).take(PlaybackService.MAX_DLNA_QUEUE).map { (item, url) ->
            val m = item.mediaMetadata
            AudioEntry(
                BrowseId.dlnaTrack(url),
                DlnaUri.wrap(url) ?: return null,
                m.title?.toString()?.take(200) ?: "Untitled",
                m.artist?.toString()?.take(120),
                m.albumTitle?.toString()?.take(120),
                homeNetwork = true,
                // Only this one extra of the caller's is carried over.
                noSeek = m.extras?.getBoolean(DlnaMediaSourceFactory.NO_SEEK) == true,
            )
        }
        return AudioQueue(entries, startIndex.coerceIn(0, entries.lastIndex))
    }

    fun folder(id: String, title: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build(),
        )
        .build()

    /** [node] for the app [browserPackage], which may read its artwork. */
    fun node(node: BrowseNode, browserPackage: String): MediaItem {
        val art = node.art?.let { ArtworkProvider.uri(context, it) }
        if (art != null) runCatching { context.grantUriPermission(browserPackage, art, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val style = if (node.childStyle == Style.Grid) AutoExtras.GRID else AutoExtras.LIST
        val type = when (node.type) {
            BrowseNode.TYPE_ALBUM -> MediaMetadata.MEDIA_TYPE_ALBUM
            BrowseNode.TYPE_ARTIST -> MediaMetadata.MEDIA_TYPE_ARTIST
            BrowseNode.TYPE_TRACK -> MediaMetadata.MEDIA_TYPE_MUSIC
            BrowseNode.TYPE_BOOK -> MediaMetadata.MEDIA_TYPE_AUDIO_BOOK
            BrowseNode.TYPE_CHAPTER -> MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER
            BrowseNode.TYPE_PODCAST -> MediaMetadata.MEDIA_TYPE_PODCAST
            BrowseNode.TYPE_EPISODE -> MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
            else -> MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
        }
        return MediaItem.Builder()
            .setMediaId(node.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(node.title)
                    .setSubtitle(node.subtitle)
                    .setArtist(node.subtitle)
                    .setIsBrowsable(node.browsable)
                    .setIsPlayable(node.playable)
                    .setMediaType(type)
                    .setArtworkUri(art)
                    .setExtras(
                        Bundle().apply {
                            putInt(AutoExtras.BROWSABLE_HINT, style)
                            putInt(AutoExtras.PLAYABLE_HINT, style)
                        },
                    )
                    .build(),
            )
            .build()
    }
}
