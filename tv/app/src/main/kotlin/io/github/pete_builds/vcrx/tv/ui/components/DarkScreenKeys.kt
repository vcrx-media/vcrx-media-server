package io.github.pete_builds.vcrx.tv.ui.components

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import io.github.pete_builds.vcrx.tv.music.DarkScreen

/** The [DarkScreen] of the activity this is in; none where a video plays. */
val LocalDarkScreen = staticCompositionLocalOf<DarkScreen?> { null }

/** Tells the [DarkScreen] that somebody is there, for what comes without a key. */
@Composable
fun darkScreenHears(): () -> Unit {
    val screen = LocalDarkScreen.current
    return { screen?.wake(SystemClock.elapsedRealtime()) }
}

/**
 * Tells the [DarkScreen] of keys the activity does not see: a dialog has a window
 * of its own, and the keyboard takes keys before the activity gets them. A dialog
 * that opens by itself lies over a black screen, so opening ends the black, and it
 * comes back over the dialog after its own five minutes.
 */
@Composable
fun Modifier.heardByDarkScreen(): Modifier {
    val screen = LocalDarkScreen.current ?: return this
    LaunchedEffect(screen) { screen.wake(SystemClock.elapsedRealtime()) }
    return onPreInterceptKeyBeforeSoftKeyboard {
        val key = it.nativeKeyEvent
        screen.key(key.keyCode, key.action == KeyEvent.ACTION_DOWN, key.repeatCount, SystemClock.elapsedRealtime())
    }
}
