package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.AudiobookDetail
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.net.PodcastEpisode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** What Android Auto is given to browse, with a server and without. */
class AudioLibraryTest {
    private val server = FakeServer(
        "/api/v1/audiobooks/continue" to """{"books":[{"id":2,"title":"Salt","progress":{"position_s":10}}]}""",
        "/api/v1/audiobooks/libraries/6/books" to """{"books":[{"id":1,"title":"Ash"},{"id":2,"title":"Salt"}],"total":2}""",
        "/api/v1/podcasts" to """{"podcasts":[{"id":4,"title":"Night Bus"}]}""",
    )
    private val phone = FakePhone().apply {
        tracks = listOf(DownloadedTrack(8, "Kept", "", 1))
        episode = ApiJson.decodeFromString(PodcastEpisode.serializer(), """{"id":5,"title":"Salt and Sand","position_seconds":30}""")
    }
    private var features = Features(music = false, audiobooks = true, podcasts = true)
    private val library = AudioLibrary(server.api, phone, { features }, { listOf(Library(6, "Books", "audiobook")) }, { emptyList() })

    private fun children(id: String) = runBlocking { library.children(id) }.map { it.title }

    private fun search(query: String) = runBlocking { library.search(query) }.map { it.title }

    @Test
    fun booksInProgressComeFirstAndOnce() {
        assertEquals(listOf("Salt", "Ash"), children(BrowseTree.AUDIOBOOKS))
    }

    /** The server gives a long list in pages; a car has no way to ask for the next one. */
    @Test
    fun musicPastTheFirstPageIsListedAndFound() {
        server.answers += mapOf(
            "/api/v1/music/libraries/7/albums?offset=0" to """{"albums":[{"id":1,"title":"Ash"}],"total":2}""",
            "/api/v1/music/libraries/7/albums?offset=1" to """{"albums":[{"id":2,"title":"Tide"}],"total":2}""",
            "/api/v1/music/libraries/7/artists?offset=0" to """{"artists":[{"id":3,"name":"Cedar"}],"total":2}""",
            "/api/v1/music/libraries/7/artists?offset=1" to """{"artists":[{"id":4,"name":"Tidal Band"}],"total":2}""",
        )
        features = Features(music = true)
        val music = AudioLibrary(server.api, phone, { features }, { listOf(Library(7, "Music", "music")) }, { emptyList() })
        fun titles(nodes: List<BrowseNode>) = nodes.map { it.title }
        assertEquals(listOf("Ash", "Tide"), titles(runBlocking { music.children(BrowseTree.ALBUMS) }))
        assertEquals(listOf("Cedar", "Tidal Band"), titles(runBlocking { music.children(BrowseTree.ARTISTS) }))
        assertEquals(setOf("Tide", "Tidal Band"), titles(runBlocking { music.search("tid") }).toSet())
    }

    @Test
    fun withNoServerDownloadsAndTheRootStillOpen() {
        server.down = true
        assertEquals(listOf("Kept"), children(BrowseTree.DOWNLOADS))
        assertEquals(listOf("Continue listening", "Audiobooks", "Podcasts", "Downloads"), children(BrowseTree.ROOT))
        // What the phone knows itself is left; the books need the server.
        assertEquals(listOf("Salt and Sand"), children(BrowseTree.CONTINUE))
        assertThrows(ApiException.Unreachable::class.java) { children(BrowseTree.AUDIOBOOKS) }
    }

    @Test
    fun aDownloadedBooksChaptersOpenWithNoServer() {
        server.down = true
        assertThrows(ApiException.Unreachable::class.java) { children(BrowseId.book(1)) }
        phone.book = ApiJson.decodeFromString(AudiobookDetail.serializer(), """{"id":1,"title":"Ash","chapters":[{"index":0,"title":"One"}]}""")
        assertEquals(listOf("One"), children(BrowseId.book(1)))
    }

    @Test
    fun aSearchLeavesOutWhatFailsAndWhatThisSessionMayNotHave() {
        assertEquals(listOf("Salt", "Salt and Sand"), search("salt"))
        server.answers.remove("/api/v1/audiobooks/libraries/6/books")
        assertEquals(listOf("Salt and Sand"), search("salt"))
        features = Features(music = false, audiobooks = true)
        assertEquals(emptyList<String>(), search("salt"))
    }
}
