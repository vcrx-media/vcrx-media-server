package io.github.pete_builds.vcrx.dlna

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class UnseekableTimelineTest {
    @Test
    fun offersNoSeekAndKeepsTheRest() {
        val file = SinglePeriodTimeline(
            /* durationUs = */ 90_000_000, /* isSeekable = */ true, /* isDynamic = */ false,
            /* useLiveConfiguration = */ false, /* manifest = */ null, MediaItem.EMPTY,
        )
        assertTrue(file.getWindow(0, Timeline.Window()).isSeekable)
        val window = UnseekableTimeline(file).getWindow(0, Timeline.Window())
        assertFalse(window.isSeekable)
        assertEquals(90_000_000, window.durationUs)
    }
}
