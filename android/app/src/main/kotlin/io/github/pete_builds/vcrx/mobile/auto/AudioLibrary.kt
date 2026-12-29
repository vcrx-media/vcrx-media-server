package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.net.MusicAlbum
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.allAudiobooks
import io.github.pete_builds.vcrx.net.allMusicAlbums
import io.github.pete_builds.vcrx.net.allMusicArtists
import io.github.pete_builds.vcrx.net.audiobook
import io.github.pete_builds.vcrx.net.audiobooksInProgress
import io.github.pete_builds.vcrx.net.musicAlbum
import io.github.pete_builds.vcrx.net.musicAlbums
import io.github.pete_builds.vcrx.net.musicArtist
import io.github.pete_builds.vcrx.net.podcastNewEpisodes
import io.github.pete_builds.vcrx.net.podcasts
import io.github.pete_builds.vcrx.net.wholePodcastShow

/** Fetches what Android Auto browses and searches; [BrowseTree] and [VoiceSearch] decide its shape. */
class AudioLibrary(
    private val api: ServerApi,
    private val phone: PhoneAudio,
    private val features: () -> Features,
    private val libraries: () -> List<Library>,
    private val recentAlbums: () -> List<MusicAlbum>,
) {
    private fun musicLibrary(): Long? = libraries().firstOrNull { it.kind == Features.KIND_MUSIC }?.id

    private fun bookLibraries(): List<Library> = libraries().filter { it.kind == Features.KIND_AUDIOBOOK }

    suspend fun children(parentId: String): List<BrowseNode> {
        val f = features()
        return when (val id = BrowseId.parse(parentId)) {
            is BrowseId.Folder -> when (id.id) {
                BrowseTree.ROOT -> BrowseTree.root(f)
                BrowseTree.CONTINUE -> BrowseTree.continueListening(
                    f,
                    books = if (f.audiobooks) runCatching { api.audiobooksInProgress() }.getOrDefault(emptyList()) else emptyList(),
                    episodes = phone.recentEpisodes(),
                    albums = recentAlbums(),
                )
                BrowseTree.MUSIC -> BrowseTree.music()
                BrowseTree.RECENT_ALBUMS -> musicLibrary()?.let { BrowseTree.albums(api.musicAlbums(it, "added", null, limit = 50).albums) }.orEmpty()
                BrowseTree.ALBUMS -> musicLibrary()?.let { BrowseTree.albums(api.allMusicAlbums(it, keepRead = true)) }.orEmpty()
                BrowseTree.ARTISTS -> musicLibrary()?.let { BrowseTree.artists(api.allMusicArtists(it, keepRead = true)) }.orEmpty()
                BrowseTree.AUDIOBOOKS -> {
                    val all = bookLibraries().flatMap { api.allAudiobooks(it.id, keepRead = true) }
                    BrowseTree.books(api.audiobooksInProgress(), all)
                }
                BrowseTree.PODCASTS -> if (f.podcasts) BrowseTree.podcasts(api.podcasts()) else emptyList()
                BrowseTree.NEW_EPISODES -> if (f.podcasts) BrowseTree.episodes(api.podcastNewEpisodes()) else emptyList()
                BrowseTree.DOWNLOADS -> BrowseTree.downloads(phone.books(), phone.episodes(), phone.tracks())
                else -> emptyList()
            }
            is BrowseId.Album -> api.musicAlbum(id.albumId).let { BrowseTree.tracks(it.id, it.tracks) }
            is BrowseId.Artist -> api.musicArtist(id.artistId).let { BrowseTree.albums(it.albums + it.live, withArtist = false) }
            is BrowseId.Book -> {
                val detail = try {
                    api.audiobook(id.bookId)
                } catch (e: ApiException) {
                    phone.book(id.bookId) ?: throw e
                }
                BrowseTree.chapters(detail.id, detail.chapters, detail.hasCover)
            }
            is BrowseId.Show -> BrowseTree.episodes(api.wholePodcastShow(id.podcastId, keepRead = true).episodes, withShow = false)
            else -> emptyList()
        }
    }

    /**
     * Search and voice requests: music as before, plus books, shows and episodes
     * when this session has them ([VoiceSearch]). Each part that fails (offline,
     * an older server) is left out rather than failing the rest.
     */
    suspend fun search(query: String): List<BrowseNode> {
        val f = features()
        val music = musicLibrary()?.let { lib ->
            runCatching {
                BrowseTree.search(query, api.allMusicAlbums(lib, keepRead = true), api.allMusicArtists(lib, keepRead = true))
            }.getOrDefault(emptyList())
        }.orEmpty()
        val books = if (f.audiobooks) {
            bookLibraries().flatMap { lib -> runCatching { api.allAudiobooks(lib.id, keepRead = true) }.getOrDefault(emptyList()) }
        } else {
            emptyList()
        }
        val shows = if (f.podcasts) runCatching { api.podcasts() }.getOrDefault(emptyList()) else emptyList()
        val episodes = if (f.podcasts) runCatching { api.podcastNewEpisodes(100) }.getOrDefault(emptyList()) + phone.recentEpisodes() else emptyList()
        return VoiceSearch.rank(query, f, music, books, shows, episodes)
    }
}
