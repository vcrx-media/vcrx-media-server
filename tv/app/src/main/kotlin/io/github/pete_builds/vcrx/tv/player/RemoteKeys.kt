package io.github.pete_builds.vcrx.tv.player

import android.view.KeyEvent

/**
 * Remote keys before Compose sees them. With the controls hidden: center plays or
 * pauses, left and right seek (hold to go faster), up shows the controls on Play and
 * down on Subtitles (so captions are Down, OK), the captions or menu key toggles subtitles,
 * Back leaves. With the controls up, Compose moves focus and Back hides them.
 */
class RemoteKeys(private val remote: PlaybackRemote, private val controls: ControlsOverlay) {
    /** True when the key was used here. [action] and [repeatCount] are the [KeyEvent]'s; [exit] leaves the player. */
    fun handle(keyCode: Int, action: Int, repeatCount: Int, exit: () -> Unit): Boolean {
        val down = action == KeyEvent.ACTION_DOWN
        val up = action == KeyEvent.ACTION_UP
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (down && repeatCount == 0) remote.togglePlayPause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down) remote.play(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (down) remote.pause(); return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { if (up) exit(); return true }
        }
        if (remote.phase != Phase.Playing) return false
        when (keyCode) {
            // The remote's captions or menu key: one press turns subtitles on or off.
            KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_MENU -> {
                if (down && repeatCount == 0 && controls.dialog == null) remote.toggleSubtitles()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                val direction = if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) 1 else -1
                if (down) controls.scrub(direction, repeatCount) else if (up) controls.commitScrub()
                return true
            }
        }
        if (controls.overlay == Overlay.Controls) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (up) controls.hideControls()
                return true
            }
            controls.touch()
            return false
        }
        // The Skip button has focus while it shows: OK presses it.
        remote.skipAction?.let { skip ->
            if (isSelect(keyCode)) {
                if (up) remote.skipMarker(skip)
                return true
            }
        }
        return when {
            isSelect(keyCode) -> {
                if (up) remote.togglePlayPause()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val direction = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                if (down) controls.scrub(direction, repeatCount) else if (up) controls.commitScrub()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) controls.showControls(ControlsFocus.forKey(keyCode))
                true
            }
            keyCode == KeyEvent.KEYCODE_BACK -> {
                if (up) if (controls.scrubTargetMs != null) controls.cancelScrub() else exit()
                true
            }
            else -> false
        }
    }

    private fun isSelect(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
}
