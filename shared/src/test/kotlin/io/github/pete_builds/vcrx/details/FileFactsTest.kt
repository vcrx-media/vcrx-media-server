package io.github.pete_builds.vcrx.details

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.net.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class FileFactsTest {
    private val version = Version(
        id = 1, fileName = "x.mkv", container = "mkv", size = 7_505_064_572, bitrate = 12_300_000,
        videoCodec = "hevc", videoProfile = "Main 10", bitDepth = 10, width = 3840, height = 2160, resolution = "4K", hdrType = "hdr10",
        audioTracks = listOf(Track(id = 2, kind = "audio", codec = "eac3", language = "eng", channels = 6)),
        subtitleTracks = listOf(
            Track(id = 3, kind = "subtitle", codec = "subrip", language = "eng", title = "SDH", isForced = true),
            Track(id = 4, kind = "subtitle", language = "fre", isExternal = true),
        ),
    )
    private val movie = Item(id = 1, kind = "movie", title = "Sample", versions = listOf(version))

    @Test
    fun aFilesFactsReadLikeTheWebPage() {
        assertEquals(
            listOf(
                Fact("File", "x.mkv"),
                Fact("Video", "4K · 3840×2160 · hevc · Main 10 · 10-bit · HDR10"),
                Fact("Audio", "ENG · eac3 · 6 ch"),
                Fact("Subtitles", "SDH · ENG · subrip · forced\nFRE · file"),
                Fact("Size", "7.0 GB · 12.3 Mbps · mkv"),
            ),
            fileFacts(movie),
        )
    }

    @Test
    fun unknownFactsAreLeftOutAndVersionsAreNumbered() {
        val bare = Version(id = 2, fileName = "y.mp4", bitrate = 640_000)
        val facts = fileFacts(movie.copy(versions = listOf(version, bare)))
        assertEquals(Fact("Version 2 Size", "640 kbps"), facts.last())
        assertEquals(listOf("Version 2 File", "Version 2 Video", "Version 2 Size"), facts.takeLast(3).map { it.label })
    }

    @Test
    fun sizesAndBitratesReadAsOnTheWeb() {
        assertEquals("7.0 GB", fileSize(7_505_064_572))
        // No decimal from ten up, and a point whatever the device's language.
        assertEquals("12 GB", fileSize(13_207_024_435))
        assertEquals("350 MB", fileSize(367_001_600))
        assertEquals("", fileSize(0))
        assertEquals("12.3 Mbps", bitrate(12_300_000))
        assertEquals("640 kbps", bitrate(640_000))
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("7.0 GB", fileSize(7_505_064_572))
            assertEquals("12.3 Mbps", bitrate(12_300_000))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun nothingToPlayHasNoFileFacts() {
        assertTrue(fileFacts(Item(id = 2, kind = "show", title = "S")).isEmpty())
    }
}
