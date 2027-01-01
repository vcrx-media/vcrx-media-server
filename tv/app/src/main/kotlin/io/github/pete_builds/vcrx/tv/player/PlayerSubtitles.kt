package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.player.BurnSwitch
import io.github.pete_builds.vcrx.tv.settings.SubtitlePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The subtitles of the film on screen: which track shows, the menu, the toggle, and
 * the opening choice from Settings and remembered choices. A track shows in one of
 * three ways: the player draws a direct file's own track ([DirectTracks]), the app
 * draws a converted stream's WebVTT copy ([ConvertedSubtitles]), or the server draws
 * a picture track into a new stream ([burn]).
 */
class PlayerSubtitles(
    private val scope: CoroutineScope,
    private val direct: DirectTracks,
    private val prefs: SubtitlePrefs,
    private val deviceLanguage: String,
    private val memory: Memory,
    private val notice: NoticeLine,
    /** The friend whose server the film is on, for what a failure says. */
    private val friendName: String?,
    private val speed: () -> Float = { 1f },
    /** Where to draw a converted stream's cues for; null while there is no picture to draw them on. */
    private val cuePosition: () -> Long?,
) {
    /** What the viewer chose before for this title or its show. */
    interface Memory {
        fun recall(): StickyChoice?

        fun remember(choice: StickyChoice)
    }

    /** A subtitle track is showing. */
    var on by mutableStateOf(false)
        private set

    /** For a converted stream, the cues to draw now; direct play draws through the player's own view. */
    var cues by mutableStateOf<List<Cue>>(emptyList())
        private set

    /** True for a converted stream whose file has picture subtitles, which only direct play can show. */
    var pictureUnavailable by mutableStateOf(false)
        private set

    /** Changes of the picture subtitle drawn in by the server, for the playback on screen. */
    var burn: BurnSwitch<PlaybackSession>? = null

    /** The text track to show (null: none) once a session without a drawn subtitle arrives. */
    var textAfterSwitch: SubtitleCandidate? = null
        private set

    /** Converted: the file's picture subtitle tracks, when the server can draw them in. */
    private var pictureTracks: List<Track> = emptyList()

    /** The title's subtitles as the server lists them, and the one picked on its page until the viewer picks here. */
    private var all: List<Track> = emptyList()
    private var picked: Track? = null
    private var pickedHere = false
    private var drawn = false

    /** Direct play: the opening subtitle choice has been made for the current file. */
    private var decided = false

    /** Converted: the WebVTT tracks, and the one chosen. */
    private var converted: ConvertedSubtitles? = null
    private var convertedChoice: SubtitleSource? = null
    private var loadJob: Job? = null
    private var cueTicker: Job? = null

    /** Clears everything for a new file; the opening choice is made again. */
    fun reset() {
        decided = false
        close()
        converted = null
        convertedChoice = null
        cues = emptyList()
        pictureUnavailable = false
        pictureTracks = emptyList()
        on = direct.selectSubtitle(null)
    }

    /** What the file about to play has, the track picked on the title's page, and whether the server can draw in a picture one. */
    fun offer(tracks: List<Track>, pickedId: Long?, draws: Boolean = false) {
        all = tracks
        drawn = draws
        picked = tracks.firstOrNull { it.id == pickedId }.takeUnless { pickedHere }
    }

    fun close() {
        loadJob?.cancel()
        cueTicker?.cancel()
    }

    /** Direct play: the player read the file's tracks. The first time, the opening choice is made. */
    fun onTracks(tracks: Tracks, audioLanguage: String? = direct.audioLanguage(tracks)) {
        if (!decided) {
            decided = true
            val asked = picked?.let { direct.subtitle(it, all, tracks) }
            val picture = picked?.takeIf { asked == null && drawn && it.isImageBased }
            if (picture != null) {
                // A picture track beside the file: the player does not get those.
                askPicture(picture.id)
                return
            }
            direct.selectSubtitle(asked ?: SubtitlePicker.choose(prefs, direct.subtitles(tracks), audioLanguage, memory.recall(), deviceLanguage))
        }
        on = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
    }

    /**
     * A converted stream starts: [subs] are its WebVTT copies. [replaces] says it takes the
     * place of the session on screen, and shows [textAfterSwitch] rather than the opening choice.
     */
    fun startConverted(created: PlaybackSession, subs: ConvertedSubtitles, audioLanguage: String?, replaces: Boolean) {
        converted = subs
        val pictures = created.version.subtitleTracks.filter { it.isImageBased }
        pictureTracks = if (created.subtitleBurn) pictures else emptyList()
        pictureUnavailable = pictures.isNotEmpty() && !created.subtitleBurn
        val asked = picked
        if (!replaces && asked != null && asked in pictureTracks) {
            selectConverted(null)
            askPicture(asked.id)
            return
        }
        val exact = subs.candidates.firstOrNull { it.id == asked?.id.toString() }
        val show = if (replaces) textAfterSwitch else exact ?: SubtitlePicker.choose(prefs, subs.candidates, audioLanguage, memory.recall(), deviceLanguage)
        // Nothing over a drawn-in subtitle.
        val drawnIn = created.burnedSubtitleId != null
        selectConverted(if (drawnIn) null else show?.let { subs.source(it) })
        if (drawnIn) on = true
    }

    /** Off, then every subtitle track; picking one is remembered for this title and its show. */
    fun options(): List<TrackOption> {
        val subs = converted
        val options = if (subs != null) {
            subs.sources.map { source ->
                val candidate = subs.candidates.first { it.id == source.trackId.toString() }
                TrackOption(subs.label(source), selected = convertedChoice?.trackId == source.trackId, supported = true) { choose(candidate) }
            }
        } else {
            direct.subtitleOptions(::choose)
        }
        val drawn = burn?.selected
        val pictures = pictureTracks.map { track ->
            TrackOption(pictureLabel(track), selected = drawn == track.id, supported = true) { choosePicture(track.id) }
        }
        // While a drawn-in subtitle is leaving, the menu marks what will replace it.
        val leaving = drawn == null && burn?.shown != null
        val off = TrackOption("Off", selected = drawn == null && if (leaving) textAfterSwitch == null else !on, supported = true) { choose(null) }
        val text = options.map { option ->
            when {
                drawn != null -> option.copy(selected = false)
                leaving -> option.copy(selected = textAfterSwitch?.let { label(it) } == option.label)
                else -> option
            }
        }
        return listOf(off) + text + pictures
    }

    /**
     * One press of the subtitle toggle: off when a track shows, otherwise the best
     * track for the viewer's languages. Remembered like a pick from the list.
     */
    fun toggle() {
        if (if (burn?.asking == true) burn?.selected != null else on || convertedChoice != null) {
            choose(null)
            notice.say("Subtitles off")
            return
        }
        val chosen = SubtitlePicker.forToggleOn(prefs, converted?.candidates ?: direct.subtitles(), deviceLanguage)
        if (chosen == null && pictureTracks.isNotEmpty()) {
            val pictures = pictureTracks.map { SubtitleCandidate(it.id.toString(), it.language, forced = it.isForced, isDefault = it.isDefault, label = it.title, supported = true) }
            choosePicture(SubtitlePicker.forToggleOn(prefs, pictures, deviceLanguage)?.id?.toLong() ?: pictureTracks.first().id)
            return
        }
        if (chosen == null) {
            notice.say(if (pictureUnavailable) PICTURE_SUBTITLES_NOTE else "This title has no subtitles")
            return
        }
        choose(chosen)
        notice.say("Subtitles on: ${label(chosen)}")
    }

    /** The viewer chose [candidate] (null: off). Applies it and remembers it for this title and its show. */
    private fun choose(candidate: SubtitleCandidate?) {
        pickedHere = true
        memory.remember(SubtitlePicker.sticky(candidate))
        val switch = burn
        if (switch != null && (switch.shown != null || switch.asking)) {
            textAfterSwitch = candidate
            val drawn = switch.shown != null
            switch.pick(null)
            // With a subtitle drawn in, the text track waits for the session without it.
            if (drawn) return
        }
        val subs = converted
        if (subs != null) selectConverted(candidate?.let { subs.source(it) }) else on = direct.selectSubtitle(candidate)
    }

    /** Asks for the picture track [trackId] to be drawn in. Not remembered: it costs a conversion, so each playback picks it. */
    private fun choosePicture(trackId: Long) {
        pickedHere = true
        askPicture(trackId)
    }

    private fun askPicture(trackId: Long) {
        val switch = burn ?: return
        if (switch.selected == trackId) return
        textAfterSwitch = null
        notice.say("Loading picture subtitles")
        switch.pick(trackId)
    }

    private fun pictureLabel(track: Track): String = listOfNotNull(
        track.title ?: track.language?.let { TrackLabels.language(it) } ?: "Track ${track.id}",
        "forced".takeIf { track.isForced },
        "picture",
    ).joinToString(", ")

    private fun label(candidate: SubtitleCandidate): String {
        converted?.let { subs -> subs.source(candidate)?.let { return subs.label(it) } }
        return direct.label(candidate) ?: "on"
    }

    /** Converted: loads [source]'s cues (or clears them) and draws them in file time. */
    private fun selectConverted(source: SubtitleSource?) {
        val subs = converted ?: return
        close()
        convertedChoice = source
        cues = emptyList()
        on = source != null
        if (source == null) return
        loadJob = scope.launch {
            try {
                val timeline = subs.load(source) { status -> notice.say(status, NoticeLine.SHOW_MS * 4) }
                if (convertedChoice != source) return@launch
                notice.clear("Preparing subtitles")
                startCueTicker(timeline)
            } catch (e: ApiException) {
                if (convertedChoice != source) return@launch
                convertedChoice = null
                on = false
                notice.say(friendName?.let { "Subtitles could not be loaded from $it." } ?: "Subtitles could not be loaded: ${e.message.orEmpty()}")
            }
        }
    }

    /**
     * Draws the cues showing at the file position: start plus player time, so they
     * are right after every seek. Wakes at the next cue change, at most every 250 ms
     * so a seek or pause is picked up promptly.
     */
    private fun startCueTicker(timeline: CueTimeline<Cue>) {
        cueTicker?.cancel()
        cueTicker = scope.launch {
            while (isActive) {
                val at = cuePosition()
                if (at == null) {
                    if (cues.isNotEmpty()) cues = emptyList()
                    delay(100)
                    continue
                }
                val showing = timeline.at(at)
                if (showing != cues) cues = showing
                delay(CueTimeline.waitMs(at, timeline.nextChangeAfter(at), speed()))
            }
        }
    }

    private companion object {
        const val PICTURE_SUBTITLES_NOTE = "Picture subtitles (PGS, VobSub) show only when the file plays directly"
    }
}
