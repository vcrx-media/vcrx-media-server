package io.github.pete_builds.vcrx.tv.remote

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.tvCode
import io.github.pete_builds.vcrx.net.tvDropCode
import io.github.pete_builds.vcrx.net.tvRemoteOff
import io.github.pete_builds.vcrx.remote.RemotePhone
import io.github.pete_builds.vcrx.remote.RemoteReceiver
import io.github.pete_builds.vcrx.remote.RemoteVolume
import io.github.pete_builds.vcrx.remote.TvCode
import io.github.pete_builds.vcrx.tv.player.PlaybackRemote
import io.github.pete_builds.vcrx.tv.player.PlayerActivity
import io.github.pete_builds.vcrx.tv.ui.MainActivity
import io.github.pete_builds.vcrx.tv.ui.details.playTitle
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where a phone asked the TV to go; Browse takes it from [TvRemote.want]. */
sealed interface RemoteWant {
    data object Home : RemoteWant

    data class Search(val text: String) : RemoteWant
}

/**
 * Phone remote (docs/REMOTE-CONTROL.md): while the app is in front, signed in and
 * remote control is on, paired phones can control this TV. What they can do is in
 * [TvRemoteTarget]; this ties it to the app's screens, keys and volume.
 */
class TvRemote(
    private val app: Application,
    private val api: ServerApi,
    private val signedIn: () -> Boolean,
    playing: StateFlow<PlaybackRemote?>,
) : TvScreen, Application.ActivityLifecycleCallbacks {
    private class Overlay(val view: View, val dismiss: () -> Unit)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("phone_remote", Context.MODE_PRIVATE)
    private val target = TvRemoteTarget(playing, this)
    private val receiver = RemoteReceiver(api, target)
    private val session = MutableStateFlow(0L)
    private val visible = MutableStateFlow(0)
    private val turnedOn = MutableStateFlow(prefs.getBoolean(KEY_ON, true))
    private val overlays = mutableListOf<Overlay>()
    private var front: Activity? = null

    /** Codes are made and dropped one after the other: a drop that came late would take the next page's code. */
    private val codeTurn = Mutex()
    private var codeAsked = false

    /** For this TV, whoever is signed in. On by default: nothing controls it before a phone is paired. */
    val on: StateFlow<Boolean> get() = turnedOn
    val live: StateFlow<Boolean> get() = receiver.live
    val phones: StateFlow<List<RemotePhone>> get() = receiver.phones

    val want = MutableStateFlow<RemoteWant?>(null)

    override var inside = false

    fun start() {
        app.registerActivityLifecycleCallbacks(this)
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = receiver.retryNow()
            },
        )
        scope.launch {
            combine(visible, turnedOn, session) { shown, on, turn -> if (shown > 0 && on && signedIn()) turn else null }
                .distinctUntilChanged()
                .collectLatest { if (it != null) receive() }
        }
    }

    /** Signed in, out, or as another profile: the old stream ends and the new session opens its own. */
    fun sessionChanged() {
        // Words typed for one profile must not be searched for as the next.
        want.value = null
        receiver.forget()
        session.update { it + 1 }
    }

    fun turn(on: Boolean) {
        prefs.edit().putBoolean(KEY_ON, on).apply()
        turnedOn.value = on
        // Closing the stream is enough; this only spares the wait for the server to notice.
        if (!on) scope.launch { try { api.tvRemoteOff() } catch (_: ApiException) { } }
    }

    /** A new pairing code. The page that shows it calls [dropCode] when it goes. */
    suspend fun newCode(): TvCode = codeTurn.withLock {
        codeAsked = true
        api.tvCode()
    }

    /** Also for a code that was asked for and has not come. Outlives the page. */
    fun dropCode() {
        scope.launch {
            codeTurn.withLock {
                if (!codeAsked) return@launch
                codeAsked = false
                try { api.tvDropCode() } catch (_: ApiException) { }
            }
        }
    }

    /** See [TvRemoteTarget.awaits]. */
    fun awaits(ticket: Long): Boolean = target.awaits(ticket)

    /** See [TvRemoteTarget.opened]. */
    fun opened(ticket: Long, player: PlaybackRemote) = target.opened(ticket, player)

    private suspend fun receive() = coroutineScope {
        val watch = launch {
            var last = target.read()
            var at = SystemClock.elapsedRealtime()
            while (true) {
                delay(LOOK_MS)
                if (phones.value.isEmpty()) continue
                val now = target.read()
                val then = SystemClock.elapsedRealtime()
                if (TvRemoteTarget.changed(last, now, then - at)) receiver.changed()
                last = now
                at = then
            }
        }
        receiver.run()
        watch.cancel()
    }

    // The screens.

    override suspend fun titleOf(itemId: Long): String? = try {
        playTitle(api.item(itemId))
    } catch (_: ApiException) {
        null
    }

    override fun play(itemId: Long, title: String, positionMs: Long?, ticket: Long, alone: Boolean) {
        front?.let { it.startActivity(PlayerActivity.sentIntent(it, itemId, title, positionMs, ticket, alone)) }
    }

    override fun home() = go(RemoteWant.Home)

    override fun search(text: String) = go(RemoteWant.Search(text))

    private fun go(where: RemoteWant) {
        want.value = where
        // A single task: this also closes whatever is over it.
        front?.let { if (it !is MainActivity) it.startActivity(Intent(it, MainActivity::class.java)) }
    }

    // The keys.

    /** A dialog is a window of its own, which the activity's keys do not reach. Undo with the result. */
    fun over(view: View, dismiss: () -> Unit): () -> Unit {
        val overlay = Overlay(view.rootView, dismiss)
        overlays += overlay
        return { overlays -= overlay }
    }

    override fun key(key: String) {
        val activity = front ?: return
        val overlay = overlays.lastOrNull { it.view.hasWindowFocus() }
        // Something of the system's is on top: a phone does not reach under it.
        if (overlay == null && !activity.hasWindowFocus()) return
        if (key == "back") {
            if (overlay != null) return overlay.dismiss()
            // Android 16 no longer turns the key into Back for an app that asks for the gesture.
            if (!press(activity, null, KeyEvent.KEYCODE_BACK)) (activity as? ComponentActivity)?.onBackPressedDispatcher?.onBackPressed()
            return
        }
        press(activity, overlay?.view, KEYS[key] ?: return)
    }

    /** True when letting the key go did something. */
    private fun press(activity: Activity, view: View?, code: Int): Boolean {
        val down = SystemClock.uptimeMillis()
        var used = false
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD)
            // As the system does it: first before the keyboard, where a dialog's dark screen hears its keys.
            used = view?.run { dispatchKeyEventPreIme(event) || dispatchKeyEvent(event) } ?: activity.dispatchKeyEvent(event)
        }
        return used
    }

    // The sound.

    private val audio = app.getSystemService(AudioManager::class.java)

    override val volume: RemoteVolume?
        get() {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (audio.isVolumeFixed || max <= 0) return null
            val level = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max).roundToInt().coerceIn(0, 100)
            return RemoteVolume(level, audio.isStreamMute(AudioManager.STREAM_MUSIC))
        }

    override fun setVolume(level: Int?, muted: Boolean?) {
        if (audio.isVolumeFixed) return
        val stream = AudioManager.STREAM_MUSIC
        try {
            if (level != null) audio.setStreamVolume(stream, (level.coerceIn(0, 100) * audio.getStreamMaxVolume(stream) / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI)
            if (muted != null) audio.adjustStreamVolume(stream, if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
        } catch (_: SecurityException) {
            // Do not disturb is on, and only the viewer may change that.
        }
    }

    // In front from the first screen started to the last one stopped.

    override fun onActivityStarted(activity: Activity) = visible.update { it + 1 }

    override fun onActivityStopped(activity: Activity) = visible.update { it - 1 }

    override fun onActivityResumed(activity: Activity) {
        front = activity
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (front === activity) front = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    private companion object {
        const val KEY_ON = "on"
        const val LOOK_MS = 500L
        val KEYS = mapOf(
            "up" to KeyEvent.KEYCODE_DPAD_UP,
            "down" to KeyEvent.KEYCODE_DPAD_DOWN,
            "left" to KeyEvent.KEYCODE_DPAD_LEFT,
            "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "select" to KeyEvent.KEYCODE_DPAD_CENTER,
        )
    }
}
