package io.github.pete_builds.vcrx.tv.ui.music

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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

/** The black screen [DarkScreen] asks for: what is playing, small and slowly moving. */
@Composable
fun DarkScreenView(screen: DarkScreen) {
    val context = LocalContext.current
    val music = remember { MusicPlayer.get(context.graph, context) }
    val books = remember { AudiobookPlayer.get(context.graph, context) }
    val dark by screen.dark.collectAsState()
    val view = LocalView.current
    LaunchedEffect(screen, view) {
        while (true) {
            // A dialog takes the window's focus; the keyboard is a window of its own too.
            val covered = !view.hasWindowFocus() ||
                ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            screen.tick(music.state.value.playing || books.state.value.playing, covered, SystemClock.elapsedRealtime())
            delay(1_000)
        }
    }
    if (!dark) return
    // Added only now, so it is asked before any page's own Back.
    BackHandler { screen.wake(SystemClock.elapsedRealtime()) }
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
