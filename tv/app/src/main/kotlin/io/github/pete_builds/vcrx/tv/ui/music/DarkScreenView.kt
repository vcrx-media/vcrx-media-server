package io.github.pete_builds.vcrx.tv.ui.music

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.widthIn
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.motion.Motion
import io.github.pete_builds.vcrx.tv.music.AudiobookPlayer
import io.github.pete_builds.vcrx.tv.music.DarkScreen
import io.github.pete_builds.vcrx.tv.music.MusicPlayer
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import kotlinx.coroutines.delay

/**
 * The black screen [DarkScreen] asks for: what is playing, small and slowly moving.
 * [onKey] is the activity's own way with a key.
 */
@Composable
fun DarkScreenView(screen: DarkScreen, onKey: (KeyEvent) -> Boolean) {
    val context = LocalContext.current
    val music = remember { MusicPlayer.get(context.graph, context) }
    val books = remember { AudiobookPlayer.get(context.graph, context) }
    val dark by screen.dark.collectAsState()
    LaunchedEffect(screen) {
        while (true) {
            screen.tick(music.state.value.playing || books.state.value.playing, SystemClock.elapsedRealtime())
            delay(1_000)
        }
    }
    if (!dark) return
    val parent = rememberCompositionContext()
    DisposableEffect(Unit) {
        // A window, as a dialog left open has one and would lie over a black page. The newest
        // is on top and has the keys; the keyboard goes. Below it all stays as it was. It is
        // see-through to the system, or the page's hold on the screen would end under it.
        val window = ComponentDialog(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        window.setOnKeyListener { _, _, event ->
            screen.keyOnBlack(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, SystemClock.elapsedRealtime()) { onKey(event) }
        }
        // Back, where the system does not send it as a key.
        window.setOnCancelListener { screen.wake(SystemClock.elapsedRealtime()) }
        window.setContentView(ComposeView(context).apply {
            setParentCompositionContext(parent)
            setContent { DarkPicture(music, books) }
        })
        window.show()
        // A phone's keys come here too: with the black on top, the page has none.
        val undo = window.window?.let { context.graph.phoneRemote.over(it.decorView) { screen.wake(SystemClock.elapsedRealtime()) } }
        onDispose {
            undo?.invoke()
            window.dismiss()
        }
    }
}

@Composable
private fun DarkPicture(music: MusicPlayer, books: AudiobookPlayer) {
    val song by music.state.collectAsState()
    val book by books.state.collectAsState()
    val line = if (book.playing) {
        listOfNotNull(book.book?.title, book.chapterTitle)
    } else {
        listOfNotNull(song.current?.title, song.current?.artistName)
    }.filter { it.isNotBlank() }.joinToString("  ")
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val from = SystemClock.elapsedRealtime()
        while (true) {
            elapsed = SystemClock.elapsedRealtime() - from
            delay(100)
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current.density
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        Box(
            Modifier
                .offset {
                    IntOffset(
                        Motion.wander(elapsed, width, size.width.toFloat(), ACROSS * density, width / 3).toInt(),
                        Motion.wander(elapsed, height, size.height.toFloat(), DOWN * density, height / 2).toInt(),
                    )
                }
                .onSizeChanged { size = it },
        ) {
            Text(line, style = MaterialTheme.typography.titleMedium, color = Gray, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 420.dp))
        }
    }
}

/** How fast the title moves, in dp a second. Unequal, so its path does not repeat soon. */
private const val ACROSS = 7f
private const val DOWN = 4.6f
