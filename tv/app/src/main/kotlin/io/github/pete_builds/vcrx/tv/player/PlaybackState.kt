package io.github.pete_builds.vcrx.tv.player

import android.view.KeyEvent
import io.github.pete_builds.vcrx.net.Item

/** What the player screen is showing. */
sealed interface Phase {
    data object Starting : Phase
    data object Playing : Phase
    /** 403 or 422 from the server: policy or a file this device cannot play yet. */
    data class Refused(val message: String) : Phase
    /** [busy]: the server is converting as many streams as it allows (503 busy); Retry may work shortly. */
    data class Failed(val message: String, val unreachable: Boolean, val busy: Boolean = false) : Phase
    /**
     * An episode ended; the next one starts when [secondsLeft] of [ofSeconds] reaches
     * zero, or waits for Play when both are null.
     */
    data class UpNext(val next: Item, val secondsLeft: Int?, val ofSeconds: Int?) : Phase
    /** Settings say ask: resume from [positionMs] or start over. */
    data class AskResume(val positionMs: Long) : Phase
}

enum class Overlay { Hidden, Info, Controls }

enum class TrackKind { Audio, Subtitles }

/** Which button has focus when the controls open. */
enum class ControlsFocus {
    Play,
    Subtitles,
    ;

    companion object {
        /**
         * Down opens the controls on the Subtitles button, so captions are two
         * presses (Down, OK) on a remote with no captions key; Up opens on Play.
         */
        fun forKey(keyCode: Int): ControlsFocus =
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) Subtitles else Play
    }
}

data class TrackOption(val label: String, val selected: Boolean, val supported: Boolean, val apply: () -> Unit)

/** A video file on another media server on the home network: its address and, when the server said, its type. */
data class DlnaVideo(val url: String, val mimeType: String?)
