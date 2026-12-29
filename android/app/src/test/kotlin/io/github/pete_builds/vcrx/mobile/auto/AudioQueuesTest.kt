package io.github.pete_builds.vcrx.mobile.auto

import android.content.ContextWrapper
import androidx.media3.common.MediaItem
import io.github.pete_builds.vcrx.dlna.DlnaUri
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.AudiobookDetail
import io.github.pete_builds.vcrx.net.MusicAlbum
import io.github.pete_builds.vcrx.net.PodcastEpisode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What each id plays: from the server, from the phone, and with no server. */
class AudioQueuesTest {
    private val said = mutableListOf<String?>()
    private val played = mutableListOf<MusicAlbum>()

    private fun play(server: FakeServer, phone: PhoneAudio, vararg ids: String, at: Int = 0): AudioQueue = runBlocking {
        AudioQueues(server.api, phone, { NOTHING_SPECIAL }, { said += it }, { played += it }).resolve(ids.toList(), at)
    }

    private fun track(id: Int, stream: Boolean = true) =
        """{"id":$id,"title":"Song $id","album_id":4,"artist_name":"The Rivers"${if (stream) ""","stream":{"url":"/api/v1/music/tracks/$id/file"}""" else ""}}"""

    private val music = FakeServer(
        "/api/v1/music/queue" to """{"tracks":[${track(1)},${track(2, stream = false)},${track(3)}]}""",
        "/api/v1/music/albums/4" to """{"id":4,"title":"Low Water"}""",
    )

    @Test
    fun aTrackPlaysItsAlbumFromThatTrack() {
        val q = play(music, FakePhone(), BrowseId.albumTrack(4, 3))
        // Track 2 cannot play here and is left out, so track 3 is the second entry.
        assertEquals(listOf(1L, 3L), q.entries.map { it.trackId })
        assertEquals(1, q.index)
        assertNull(q.positionMs)
        assertEquals(AudioKind.Music, q.kind)
        assertEquals(listOf("Low Water"), played.map { it.title })
    }

    @Test
    fun aDownloadedTrackPlaysFromThePhone() {
        val q = play(music, FakePhone(setOf("track:2")), BrowseId.album(4))
        assertEquals(listOf(null, "track:2", null), q.entries.map { it.cacheKey })
    }

    /** Song 2 has no stream, so the queue holds it only as a download. */
    @Test
    fun aDownloadThatFinishesWhileTheAlbumIsAskedForPlaysFromThePhone() {
        val phone = object : PhoneAudio by FakePhone() {
            override fun has(key: String) = key == "track:2" && "/api/v1/music/albums/4" in music.asked
        }
        assertEquals(listOf(null, "track:2", null), play(music, phone, BrowseId.album(4)).entries.map { it.cacheKey })
    }

    /** Home network is checked before its files are queued; nobody checked an address the server names. */
    @Test
    fun onlyAHomeNetworkQueueKeepsAMarkedAddress() {
        val lan = "http://192.168.1.50:8200/1.mp3"
        val marked = "dlna+$lan"
        val stream = """"stream":{"url":"$marked","protocol":"converted"}"""
        val server = FakeServer(
            "/api/v1/music/queue" to """{"tracks":[{"id":1,"title":"Song","album_id":4,$stream}]}""",
            "/api/v1/audiobooks/books/9/queue" to
                """{"book_id":9,"title":"The Long Road","duration_s":100,"files":[{"id":1,"duration_s":100,$stream}],"progress":{"position_s":30}}""",
            "/api/v1/podcasts/episodes/5" to """{"episode":{"id":5,"title":"Part Two","stream_url":"$marked"}}""",
            "/api/v1/lma/shows/rivers2024" to """{"id":"rivers2024","artist":"The Rivers","tracks":[{"n":1,"stream_url":"$marked"}]}""",
        )
        val items = AudioItems(ContextWrapper(null), server.api)
        for (id in listOf(BrowseId.album(4), BrowseId.book(9), BrowseId.episode(5), BrowseId.lmaTrack("rivers2024", 1))) {
            val url = items.urlFor(play(server, FakePhone(), id).entries.single())
            assertEquals("$id opens $url", DlnaUri.Route.Normal, DlnaUri.route(url))
        }
        val allowed = items.homeNetworkQueue(listOf(MediaItem.Builder().setMediaId(BrowseId.dlnaTrack(lan)).build()), 0)
        assertEquals(listOf(marked), allowed?.entries?.map(items::urlFor))
    }

    @Test
    fun withNoServerTheDownloadsPlayFromTheTrackAsked() {
        val phone = FakePhone().apply { tracks = listOf(DownloadedTrack(8, "A", "", 1), DownloadedTrack(3, "Song 3", "", 4)) }
        music.down = true
        val q = play(music, phone, BrowseId.albumTrack(4, 3))
        assertEquals(listOf(8L, 3L) to 1, q.entries.map { it.trackId } to q.index)
        assertEquals(emptyList<String?>(), said)
    }

    @Test
    fun withNoServerAndNothingKeptThePersonIsTold() {
        music.down = true
        assertEquals(emptyList<AudioEntry>(), play(music, FakePhone(), BrowseId.album(4)).entries)
        assertEquals(1, said.size)
    }

    private fun bookFile(id: Int, start: Int, seekable: Boolean) =
        """{"id":$id,"index":${id - 1},"start_s":$start,"duration_s":100,"stream":{"url":"/api/v1/audiobooks/files/$id/stream","protocol":"${if (seekable) "progressive" else "converted"}"}}"""

    private fun books(seekable: Boolean, position: Int = 130) = FakeServer(
        "/api/v1/audiobooks/books/9/queue" to
            """{"book_id":9,"title":"The Long Road","duration_s":200,"files":[${bookFile(1, 0, seekable)},${bookFile(2, 100, seekable)}],"progress":{"position_s":$position}}""",
    )

    @Test
    fun aBookResumesInTheRightFile() {
        val q = play(books(seekable = true), FakePhone(), BrowseId.book(9))
        assertEquals(1 to 30_000L, q.index to q.positionMs)
        assertEquals("/api/v1/audiobooks/files/2/stream", q.entries[1].path)
        assertEquals(9L, q.book?.bookId)
        assertEquals(AudioKind.Book, q.kind)
    }

    /** Its stream takes no seeks, so the server starts it at the place and the player begins at zero. */
    @Test
    fun aConvertedBookFileAsksItsStreamToBeginAtThePlace() {
        val q = play(books(seekable = false), FakePhone(), BrowseId.book(9))
        assertEquals(1 to 0L, q.index to q.positionMs)
        assertEquals("/api/v1/audiobooks/files/2/stream?start_ms=30000", q.entries[1].path)
        assertEquals(listOf(0L, 30_000L), q.entries.map { it.convertedStartMs })
    }

    @Test
    fun aPlaceTheServerHasNotTakenYetWins() {
        val q = play(books(seekable = true), FakePhone().apply { place = 20.0 }, BrowseId.book(9))
        assertEquals(0 to 20_000L, q.index to q.positionMs)
        // A chapter asked for by name wins over both.
        assertEquals(1 to 10_000L, play(books(seekable = true), FakePhone().apply { place = 20.0 }, BrowseId.bookAt(9, 110_000)).let { it.index to it.positionMs })
    }

    @Test
    fun aDownloadedBookPlaysWithNoServer() {
        val detail = """{"id":9,"title":"The Long Road","duration_s":200,"files":[{"id":1,"start_s":0,"duration_s":100},{"id":2,"start_s":100,"duration_s":100}]}"""
        val phone = FakePhone().apply {
            book = ApiJson.decodeFromString(AudiobookDetail.serializer(), detail)
            place = 130.0
        }
        val q = play(books(seekable = false).apply { down = true }, phone, BrowseId.book(9))
        assertEquals(1 to 30_000L, q.index to q.positionMs)
        assertEquals(listOf("bookfile:1", "bookfile:2"), q.entries.map { it.cacheKey })
    }

    @Test
    fun anEpisodeStartsAtItsPlaceOnlineAndOffline() {
        val json = """{"id":5,"title":"Part Two","stream_url":"/api/v1/podcasts/episodes/5/stream","position_seconds":61.5}"""
        val server = FakeServer("/api/v1/podcasts/episodes/5" to """{"episode":$json}""")
        assertEquals(61_500L, play(server, FakePhone(), BrowseId.episode(5)).positionMs)
        val phone = FakePhone(setOf("episode:5")).apply {
            episode = ApiJson.decodeFromString(PodcastEpisode.serializer(), json)
            place = 90.0
        }
        server.down = true
        val q = play(server, phone, BrowseId.episode(5))
        assertEquals(90_000L to "episode:5", q.positionMs to q.entries.single().cacheKey)
        assertEquals(5L, q.episode?.id)
    }

    /** No track id: such a listen is not the server's own library and does not count in Activity. */
    @Test
    fun anArchiveShowCarriesNoTrackIds() {
        val server = FakeServer(
            "/api/v1/lma/shows/rivers2024" to
                """{"id":"rivers2024","artist":"The Rivers","tracks":[{"n":1},{"n":2,"stream_url":"/a/2"},{"n":3,"title":"Bridge","stream_url":"/a/3"}]}""",
        )
        val q = play(server, FakePhone(), BrowseId.lmaTrack("rivers2024", 3))
        assertEquals(listOf("Track 2", "Bridge") to 1, q.entries.map { it.title } to q.index)
        assertEquals(listOf(0L, 0L), q.entries.map { it.trackId })
        assertNull(q.entries[0].art)
    }
}
