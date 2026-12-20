package io.github.pete_builds.vcrx.tv.live

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.net.LiveChannel
import io.github.pete_builds.vcrx.tv.net.LiveProvider
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadingCursor
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.BrandTheme
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White
import java.util.Date
import kotlinx.coroutines.launch

/**
 * IPTV: a channel playing from the server's own live HLS playlist. Up and
 * Down (or the remote's channel keys) change channel in the guide's order,
 * showing the next channel at once and tuning it once the presses stop; OK
 * shows what is on; Back leaves. Right opens split screen: the next channel
 * beside the first, half the screen each. There Left and Right move focus,
 * the focused half has the sound and a green outline, Up and Down change only
 * its channel, and OK or Back keeps it full screen. Leaving a channel tells the
 * server, so a pull nobody watches stops at once. Nothing here writes watch state.
 */
@OptIn(UnstableApi::class)
class LivePlayerActivity : ComponentActivity() {
    private val panes = mutableStateListOf<LivePane>()
    private var focus by mutableIntStateOf(0)
    private var channels: List<LiveChannel> = emptyList()
    private var providers: List<LiveProvider> = emptyList()

    /** Back in split screen keeps the focused half; with one channel it leaves as usual. */
    private val backToOne = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeSplit()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, backToOne)
        val first = intent.getLongExtra(EXTRA_CHANNEL_ID, -1)
        val pane = LivePane(this, lifecycleScope, graph.liveRequests, ::providerName) { panes.size > 1 }
        panes.add(pane)
        setContent { BrandTheme { LiveScreen() } }
        lifecycleScope.launch {
            val lineup = runCatching { graph.api.liveLineup() }.getOrNull()
            channels = lineup?.channels.orEmpty()
            providers = lineup?.providers.orEmpty()
            val start = channels.firstOrNull { it.id == first } ?: channels.firstOrNull()
            if (start == null) {
                pane.tuning = false
                pane.problem = "No channels to watch."
                return@launch
            }
            pane.start(start)
        }
    }

    // Nothing on this screen takes focus, so every key reaches the activity.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val pane = panes.getOrNull(focus) ?: return super.onKeyDown(keyCode, event)
        when (val k = LiveTv.key(keyCode)) {
            LiveTv.Key.ChannelUp -> surf(pane, 1)
            LiveTv.Key.ChannelDown -> surf(pane, -1)
            LiveTv.Key.Info -> pane.show(pane.shown ?: return true)
            LiveTv.Key.Ok, LiveTv.Key.Left, LiveTv.Key.Right -> when (val s = LiveTv.split(k, panes.size, focus)) {
                LiveTv.Split.Open -> openSplit(pane)
                is LiveTv.Split.Focus -> focusOn(s.pane)
                LiveTv.Split.Full -> closeSplit()
                // OK on one channel shows what is on; Left and Right go on to the system.
                LiveTv.Split.Pass -> if (k == LiveTv.Key.Ok) pane.show(pane.shown ?: return true) else return super.onKeyDown(keyCode, event)
            }
            LiveTv.Key.Other -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    /**
     * The channels the other half shows or holds on the server. Both halves
     * are one viewer to the server, so they never share a channel: leaving it
     * from one half would stop the other's picture.
     */
    private fun takenBesides(pane: LivePane): Set<Long> =
        panes.filter { it !== pane }.flatMap { listOfNotNull(it.shown?.id) + it.holding }.toSet()

    /** What this half may not tune: the other half's channels, and its provider's if that is full. */
    private fun blockedFor(pane: LivePane): Set<Long> = LiveTv.blocked(channels, providers, takenBesides(pane))

    /** The provider's name, shown only when there are two or more to tell apart. */
    private fun providerName(c: LiveChannel): String? =
        if (providers.size > 1) providers.firstOrNull { it.id == c.providerId }?.name else null

    private fun surf(pane: LivePane, delta: Int) {
        val from = pane.shown ?: return
        // Nothing on a provider with a stream free: step as before, and the half says which is busy.
        val next = LiveTv.step(channels, from.id, delta, blockedFor(pane))
            ?: LiveTv.step(channels, from.id, delta, takenBesides(pane)) ?: return
        // In split screen the only way left can be this half's own channel: tune it
        // again only to retry one that failed.
        if (next.id != from.id || panes.size == 1 || pane.problem != null) pane.surf(next)
    }

    /** The next channel opens in a new right half, which takes focus and the sound. */
    private fun openSplit(first: LivePane) {
        val from = first.shown ?: return
        // Both what the first half shows and what it still holds while a surf settles,
        // and, when that uses up its provider's streams, that provider's other channels.
        val own = setOf(from.id) + first.holding
        // Nothing on a provider with a stream free: open the next channel anyway, and it says which is busy.
        val next = LiveTv.step(channels, from.id, 1, LiveTv.blocked(channels, providers, own))
            ?: LiveTv.step(channels, from.id, 1, own) ?: return
        val second = LivePane(this, lifecycleScope, graph.liveRequests, ::providerName) { panes.size > 1 }
        panes.add(second)
        focusOn(1)
        backToOne.isEnabled = true
        // The second picture at split-screen size: a TCL G08's decoder fails on two 1080p streams.
        second.small = true
        second.start(next)
    }

    private fun focusOn(i: Int) {
        focus = i
        panes.forEachIndexed { j, p -> p.audible = j == i }
    }

    private fun closeSplit() {
        val keep = panes.getOrNull(focus) ?: return
        panes.filter { it !== keep }.forEach { it.release() }
        panes.retainAll { it === keep }
        focusOn(0)
        backToOne.isEnabled = false
        // Ask for the kept channel again, behind the other half's leave: a half that
        // failed or is still waiting (say every stream was in use) gets it now, a
        // split-size one comes back at full size, and one already playing it is left alone.
        keep.small = false
        keep.shown?.let(keep::start)
    }

    override fun onStop() {
        super.onStop()
        // Home or the TV sleeping: leave every channel and stop.
        panes.forEach { it.release() }
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        panes.forEach { it.release() }
        super.onDestroy()
    }

    @Composable
    private fun LiveScreen() {
        val split = panes.size > 1
        // The first half sits on the left whatever the language, so Left and Right
        // on the remote always point at the half on that side.
        val direction = LocalLayoutDirection.current
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxSize().background(Black)) {
                panes.forEachIndexed { i, pane ->
                    key(pane) {
                        val edge = if (split) Modifier.padding(4.dp) else Modifier
                        CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            Box(Modifier.weight(1f).fillMaxHeight().then(edge), contentAlignment = Alignment.Center) {
                                // In split screen each channel sits in its own 16:9 frame, centred
                                // in its half; the focused one has a thin outline round that frame.
                                val frame = if (split) Modifier.fillMaxWidth().aspectRatio(16f / 9f) else Modifier.fillMaxSize()
                                val ring = if (split && i == focus) Modifier.border(FOCUS_RING, Accent.copy(alpha = 0.7f)) else Modifier
                                Pane(pane, split, frame.then(ring))
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Pane(pane: LivePane, split: Boolean, modifier: Modifier) {
        Box(modifier) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    PlayerView(context).apply {
                        useController = false
                        isFocusable = false
                        setShutterBackgroundColor(Black.toArgb())
                        player = pane.player
                    }
                },
            )
            if (pane.tuning) LoadingCursor(Modifier.align(Alignment.TopStart), description = "Tuning")
            val c = pane.shown
            if (c != null && (pane.info || pane.problem != null)) {
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Black.copy(alpha = 0.9f)))
                        .padding(horizontal = if (split) 24.dp else 48.dp, vertical = if (split) 20.dp else 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Label(LiveTv.label(c, providerName(c)), style = MaterialTheme.typography.labelLarge, color = Accent)
                    Text(LiveTv.nowLine(c), style = MaterialTheme.typography.headlineSmall, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val next = LiveTv.nextLine(c) { DateFormat.getTimeFormat(this@LivePlayerActivity).format(Date(it)) }
                    if (next.isNotEmpty()) Text(next, style = MaterialTheme.typography.bodyLarge, color = Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    pane.problem?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = White) }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_CHANNEL_ID = "channel_id"

        /** The focused half's outline: enough to see which has the sound, no more. */
        private val FOCUS_RING = 1.5.dp

        fun intent(context: Context, channelId: Long): Intent =
            Intent(context, LivePlayerActivity::class.java).putExtra(EXTRA_CHANNEL_ID, channelId)
    }
}
