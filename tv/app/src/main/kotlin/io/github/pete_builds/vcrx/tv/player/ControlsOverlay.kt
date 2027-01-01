package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.player.SeekSteps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The bars over the picture: which are up, when they leave, the open track menu,
 * and the seek a held key is choosing. It knows the player only by what it is
 * given, so its rules are unit tested.
 *
 * [position] is where the film is in the file, and [seekTo] moves it there.
 */
class ControlsOverlay(
    private val scope: CoroutineScope,
    private val skipBackMs: Long,
    private val skipForwardMs: Long,
    private val playWhenReady: () -> Boolean,
    private val position: () -> Long,
    private val duration: () -> Long?,
    private val seekTo: (Long) -> Unit,
) {
    var overlay by mutableStateOf(Overlay.Hidden)
        private set
    var focus by mutableStateOf(ControlsFocus.Play)
        private set
    var dialog by mutableStateOf<TrackKind?>(null)

    /** The open page of the Settings menu. */
    var menu by mutableStateOf<MenuPage?>(null)
        private set

    /** A list is open over the controls, which stay up behind it. */
    val listOpen: Boolean get() = dialog != null || menu != null

    /** Where held left or right keys have moved the playhead to; committed on release. */
    var scrubTargetMs by mutableStateOf<Long?>(null)
        private set

    private var autoHide: Job? = null

    fun showControls(on: ControlsFocus = ControlsFocus.Play) {
        focus = on
        overlay = Overlay.Controls
        scheduleHide(CONTROLS_MS)
    }

    fun hideControls() {
        overlay = if (!playWhenReady()) Overlay.Info else Overlay.Hidden
        autoHide?.cancel()
    }

    /** Opens [page] of the Settings menu; null closes it. */
    fun openMenu(page: MenuPage?) {
        menu = page
        touch()
    }

    /** The film left the screen, or starts over: an open list or a seek being chosen was about what is gone. */
    fun filmLeft() {
        dialog = null
        menu = null
        scrubTargetMs = null
    }

    /** Any key while the controls are up keeps them up a while longer. */
    fun touch() {
        if (overlay == Overlay.Controls) scheduleHide(CONTROLS_MS)
    }

    /** Shows the bar with the position; [persist] keeps it there, for a pause. */
    fun showInfo(persist: Boolean = false) {
        if (overlay != Overlay.Controls) overlay = Overlay.Info
        if (persist) autoHide?.cancel() else scheduleHide(if (overlay == Overlay.Controls) CONTROLS_MS else INFO_MS)
    }

    /** The film started to move: a bar left up by a pause may go. */
    fun onPlaying() {
        if (overlay == Overlay.Info) scheduleHide(INFO_MS)
    }

    /** A left or right key is held: moves the target, faster the longer it is held. */
    fun scrub(direction: Int, repeatCount: Int) {
        val at = position()
        val from = scrubTargetMs ?: at
        val first = if (direction > 0) skipForwardMs else skipBackMs
        scrubTargetMs = SeekSteps.clamp(from + direction * SeekSteps.stepMs(repeatCount, first), duration())
        if (overlay == Overlay.Hidden) overlay = Overlay.Info
        autoHide?.cancel()
    }

    fun commitScrub() {
        val target = scrubTargetMs ?: return
        scrubTargetMs = null
        seekTo(target)
        showInfo()
    }

    /** Back while a seek is being chosen: the film stays where it is. */
    fun cancelScrub() {
        scrubTargetMs = null
        showInfo()
    }

    fun close() {
        autoHide?.cancel()
    }

    private fun scheduleHide(afterMs: Long) {
        autoHide?.cancel()
        autoHide = scope.launch {
            delay(afterMs)
            // Paused: keep the position on screen; playing: clear the picture.
            if (!listOpen && scrubTargetMs == null) overlay = if (playWhenReady()) Overlay.Hidden else Overlay.Info
        }
    }

    companion object {
        const val INFO_MS = 3_000L
        const val CONTROLS_MS = 6_000L
    }
}
