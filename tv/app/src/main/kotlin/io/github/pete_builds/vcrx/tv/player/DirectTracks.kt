package io.github.pete_builds.vcrx.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

/** The audio and subtitle tracks the player found in the file itself, and choosing one. */
@OptIn(UnstableApi::class)
class DirectTracks(private val player: Player) {
    /** The audio track the viewer picked, to find it again in a converted stream; null until then. */
    var audioPicked: Format? = null
        private set

    private class Found(val group: Tracks.Group, val index: Int)

    private fun text(tracks: Tracks): List<Found> =
        tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { group -> (0 until group.length).map { Found(group, it) } }

    /** The file's text and picture subtitle tracks as the picker sees them. */
    fun subtitles(tracks: Tracks = player.currentTracks): List<SubtitleCandidate> =
        text(tracks).mapIndexed { i, track ->
            val format = track.group.getTrackFormat(track.index)
            SubtitleCandidate(
                id = "direct:$i",
                language = format.language,
                forced = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0,
                isDefault = (format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0,
                label = format.label,
                supported = track.group.isTrackSupported(track.index),
            )
        }

    fun subtitleOptions(choose: (SubtitleCandidate) -> Unit): List<TrackOption> {
        val tracks = player.currentTracks
        return subtitles(tracks).zip(text(tracks)).map { (candidate, track) ->
            TrackOption(
                label = TrackLabels.label(track.group.getTrackFormat(track.index), track.index),
                selected = track.group.isTrackSelected(track.index),
                supported = candidate.supported,
            ) { choose(candidate) }
        }
    }

    /** The menu's words for [candidate]; null when the file no longer has it. */
    fun label(candidate: SubtitleCandidate): String? {
        val tracks = player.currentTracks
        return text(tracks).getOrNull(subtitles(tracks).indexOf(candidate))
            ?.let { TrackLabels.label(it.group.getTrackFormat(it.index), it.index) }
    }

    /** Shows [candidate], or no subtitles for null. True when one shows. */
    fun selectSubtitle(candidate: SubtitleCandidate?): Boolean {
        val tracks = player.currentTracks
        val track = candidate?.let { text(tracks).getOrNull(subtitles(tracks).indexOfFirst { c -> c.id == it.id }) }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
            if (track == null) {
                clearOverridesOfType(C.TRACK_TYPE_TEXT)
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index))
            }
        }.build()
        return track != null
    }

    fun audioOptions(): List<TrackOption> =
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group ->
            (0 until group.length).map { index ->
                TrackOption(
                    label = TrackLabels.label(group.getTrackFormat(index), index),
                    selected = group.isTrackSelected(index),
                    supported = group.isTrackSupported(index),
                    apply = { selectAudio(group, index) },
                )
            }
        }

    /** The language of the audio playing, or of the first audio track while none is selected yet. */
    fun audioLanguage(tracks: Tracks): String? {
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        audio.forEach { group -> (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let { return group.getTrackFormat(it).language } }
        return audio.firstOrNull()?.takeIf { it.length > 0 }?.getTrackFormat(0)?.language
    }

    /**
     * Plays the sound track at [place] among the file's [count]. Left as it is when the player
     * found another number of them, or cannot play that one.
     */
    fun chooseAudio(place: Int, count: Int) {
        val found = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group -> (0 until group.length).map { Found(group, it) } }
        if (found.size != count) return
        found.getOrNull(place)?.takeIf { it.group.isTrackSupported(it.index) }?.let { selectAudio(it.group, it.index) }
    }

    private fun selectAudio(group: Tracks.Group, index: Int) {
        audioPicked = group.getTrackFormat(index)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
    }
}
