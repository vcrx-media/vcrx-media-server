package io.github.pete_builds.vcrx.tv.ui

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.github.pete_builds.vcrx.dlna.Answer
import io.github.pete_builds.vcrx.dlna.FakeHttp
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.browse.testActions
import io.github.pete_builds.vcrx.tv.ui.theme.BrandTheme
import java.io.Closeable
import java.time.Duration
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/**
 * One of the app's pages in a window, with the app's own requests, for a test that
 * presses keys. [answers] gives the server's JSON by path, without the query; null is a 404.
 * The test runs on Robolectric with [TvApplication].
 */
class PageInWindow(answers: (path: String) -> String?, page: @Composable () -> Unit) : Closeable {
    private val server = FakeHttp { request -> answers(request.path.substringBefore('?'))?.let { Answer(200, it) } ?: Answer(404, "{}") }
    val activity = Robolectric.buildActivity(ComponentActivity::class.java)

    init {
        (RuntimeEnvironment.getApplication() as TvApplication).graph.settings.serverUrl = server.url("")
        activity.get().setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        activity.setup()
        activity.get().setContent { BrandTheme { CompositionLocalProvider(LocalAppActions provides testActions, content = page) } }
        settle()
    }

    fun asked(path: String) = server.seen.count { it.path.substringBefore('?') == path }

    /** Lets the requests, which run on threads of their own, come in and the page draw. */
    fun settle() = repeat(20) {
        frame()
        Thread.sleep(20)
    }

    fun press(key: Int, times: Int = 1) = repeat(times) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window().decorView.dispatchKeyEvent(KeyEvent(action, key))
        repeat(5) { frame() }
    }

    /** 200 ms. Nothing is drawn here, so what a device does as it draws is asked for: pass on changed state, and lay out. */
    private fun frame() {
        Snapshot.sendApplyNotifications()
        root().measureAndLayoutForTest()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
    }

    /** The dialog that is open over the page, else the page. */
    fun window(): Window = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window ?: activity.get().window

    private fun root() = views(window().decorView).filterIsInstance<RootForTest>().single()

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    fun nodes(): List<SemanticsNode> = root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    /** What the focused button or card says. */
    fun focused(): String? = nodes().firstOrNull { it.hasFocus() }?.text()

    override fun close() {
        activity.pause().stop().destroy()
        // Compose has one frame clock for the process. A frame it still waits for when the
        // looper is emptied after this test would leave the next window without any.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        server.close()
    }
}

fun SemanticsNode.hasFocus() = config.getOrNull(SemanticsProperties.Focused) == true

fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
    ?: config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ")
