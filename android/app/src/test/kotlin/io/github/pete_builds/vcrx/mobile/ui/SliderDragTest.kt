package io.github.pete_builds.vcrx.mobile.ui

import io.github.pete_builds.vcrx.mobile.auto.AudioKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SliderDragTest {
    private val drag = SliderDrag()

    @Test
    fun lettingGoSeeksInTheSongThatPlays() {
        drag.move("one", 0.2f)
        drag.move("one", 0.5f)
        assertEquals(0.5f, drag.at("one"))
        assertEquals(0.5f, drag.end("one"))
        assertNull(drag.at("one"))
    }

    @Test
    fun aDragDoesNotReachIntoTheNextSong() {
        drag.move("one", 0.5f)
        assertNull("the slider follows the next song", drag.at("two"))
        drag.move("two", 0.6f)
        assertNull("the same finger, still down", drag.at("two"))
        assertNull(drag.end("two"))
        drag.move("two", 0.1f)
        assertEquals("a new touch", 0.1f, drag.end("two"))
    }

    /** A slider says nothing until the finger moves, and the next song may have begun by then. */
    @Test
    fun aFingerThatOnlyRestedBelongsToTheSongItCameDownIn() {
        drag.touch("one")
        drag.move("two", 0.6f)
        assertNull(drag.at("two"))
        assertNull(drag.end("two"))
        drag.touch("two")
        drag.move("two", 0.1f)
        assertEquals("a new touch", 0.1f, drag.end("two"))
        drag.move("three", 0.3f)
        assertEquals("a keyboard or a screen reader touches nothing", 0.3f, drag.end("three"))
    }

    @Test
    fun nothingIsSoughtWhenThePlayerIsEmpty() {
        drag.move("one", 0.5f)
        assertNull(drag.end(null))
        assertNull(drag.at("one"))
    }

    /** A book's slider spans all its files, so the next file does not end a drag. */
    @Test
    fun aBookIsOneSpan() {
        fun now(mediaId: String, book: BookNow?) =
            NowPlaying("Tape", "Reader", null, playing = true, mediaId = mediaId, kind = if (book != null) AudioKind.Book else AudioKind.Music, book = book).spanId
        val book = BookNow(7, 10.0, 3600.0, 0, 1, null)
        assertEquals(now("file 1", book), now("file 2", book.copy(positionS = 900.0)))
        assertEquals(listOf("song 1", "song 2"), listOf(now("song 1", null), now("song 2", null)))
    }
}
