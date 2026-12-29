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
