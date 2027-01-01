package io.github.pete_builds.vcrx.tv.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.ui.theme.BrandTheme
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Full-screen playback. Its own activity so leaving it, by Back, by the end of the
 * file or by the Home button, always passes through [onStop], where the final stop
 * event is sent with the last position.
 */
class PlayerActivity : ComponentActivity() {
    private lateinit var controller: PlaybackController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ticket = intent.getLongExtra(EXTRA_TICKET, 0)
        if (ticket != 0L && !graph.phoneRemote.awaits(ticket)) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller = PlaybackController(
            activity = this,
            itemId = intent.getLongExtra(EXTRA_ITEM_ID, -1),
            versionId = intent.getLongExtra(EXTRA_VERSION_ID, -1).takeIf { it > 0 },
            request = intent.getStringExtra(EXTRA_START)?.let { runCatching { StartRequest.valueOf(it) }.getOrNull() } ?: StartRequest.Default,
            title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            extraId = intent.getLongExtra(EXTRA_EXTRA_ID, -1).takeIf { it > 0 },
            dlna = intent.getStringExtra(EXTRA_DLNA_URL)?.let { DlnaVideo(it, intent.getStringExtra(EXTRA_DLNA_MIME)) },
            friend = intent.getLongExtra(EXTRA_PEER_ID, -1).takeIf { it > 0 }
                ?.let { Friend(it, intent.getStringExtra(EXTRA_PEER_NAME) ?: "The friend's server") },
            alone = intent.getBooleanExtra(EXTRA_ALONE, false),
            choices = PlayerChoices.from(intent),
        )
        graph.playback.value = controller
        if (ticket != 0L) graph.phoneRemote.opened(ticket, controller)
        onBackPressedDispatcher.addCallback(this) { controller.stop() }
        setContent {
            BrandTheme {
                PlayerScreen(controller, onExit = controller::stop)
            }
        }
        controller.start(intent.getLongExtra(EXTRA_POSITION, -1).takeIf { it >= 0 })
        // A lent tape that came back mid-film: close the player, and the main
        // screen says "Be kind, rewind."
        lifecycleScope.launch {
            graph.rewind.filterNotNull().first()
            controller.stop()
        }
    }

    // Activity.dispatchKeyEvent is public framework API. androidx.core's ComponentActivity
    // overrides it with a restricted annotation, which lint reports on any override.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (::controller.isInitialized && controller.handleKey(event)) || super.dispatchKeyEvent(event)

    override fun onStop() {
        super.onStop()
        // Home, the input button or the TV sleeping: report the position and end the session.
        if (::controller.isInitialized) controller.finishPlayback()
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        if (::controller.isInitialized) controller.finishPlayback()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ITEM_ID = "item_id"
        private const val EXTRA_VERSION_ID = "version_id"
        private const val EXTRA_START = "start"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_EXTRA_ID = "extra_id"
        private const val EXTRA_DLNA_URL = "dlna_url"
        private const val EXTRA_DLNA_MIME = "dlna_mime"
        private const val EXTRA_PEER_ID = "peer_id"
        private const val EXTRA_PEER_NAME = "peer_name"
        private const val EXTRA_POSITION = "position_ms"
        private const val EXTRA_TICKET = "ticket"
        private const val EXTRA_ALONE = "alone"

        /** [alone]: see [io.github.pete_builds.vcrx.tv.ui.AppActions.alone]. */
        fun intent(context: Context, itemId: Long, versionId: Long?, start: StartRequest, title: String, alone: Boolean = false): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_ITEM_ID, itemId)
                .putExtra(EXTRA_VERSION_ID, versionId ?: -1L)
                .putExtra(EXTRA_START, start.name)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_ALONE, alone)

        /**
         * Plays a title a phone sent, from [positionMs], or from where this profile left it.
         * It asks nothing first, and does not open once the phone has given up on [ticket].
         */
        fun sentIntent(context: Context, itemId: Long, title: String, positionMs: Long?, ticket: Long, alone: Boolean): Intent =
            intent(context, itemId, null, StartRequest.Resume, title, alone)
                .putExtra(EXTRA_POSITION, positionMs ?: -1L)
                .putExtra(EXTRA_TICKET, ticket)

        /** Plays a friend's title, streamed from their server through this one. */
        fun friendIntent(context: Context, friend: Friend, itemId: Long, versionId: Long?, title: String): Intent =
            intent(context, itemId, versionId, StartRequest.Default, title)
                .putExtra(EXTRA_PEER_ID, friend.peerId)
                .putExtra(EXTRA_PEER_NAME, friend.name)

        /** Plays what [activity] plays again, from [atMs]; null keeps the place it was opened with. */
        fun again(activity: Activity, atMs: Long?): Intent = Intent(activity.intent).apply {
            // The phone that sent it has had its answer.
            removeExtra(EXTRA_TICKET)
            atMs?.let { putExtra(EXTRA_POSITION, it) }
        }

        /** Plays the Up Next episode. */
        fun intent(context: Context, next: NextPlay): Intent =
            next.friend?.let { friendIntent(context, it, next.itemId, null, next.title) }
                ?: intent(context, next.itemId, null, StartRequest.Default, next.title)

        /** Plays a video file from a media server on the home network, by its address, from the start. */
        fun dlnaIntent(context: Context, url: String, mimeType: String?, title: String): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_DLNA_URL, url)
                .putExtra(EXTRA_DLNA_MIME, mimeType)
                .putExtra(EXTRA_TITLE, title)

        /** Plays one of the item's extras, such as its trailer, from the start. */
        fun extraIntent(context: Context, itemId: Long, extraId: Long, title: String): Intent =
            intent(context, itemId, null, StartRequest.Beginning, title).putExtra(EXTRA_EXTRA_ID, extraId)
    }
}
