package io.github.pete_builds.vcrx.tv.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.remote.FakeRemoteServer
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.remote.TvRemote
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.text
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/** Settings, Phone remote: the code and the list of phones, against a server. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PhoneRemotePageTest {
    private var codes = 0
    private val dropped = CountDownLatch(1)
    private val server = FakeRemoteServer().apply {
        answer = {
            if (it.method == "POST" && it.path.endsWith("/code")) {
                200 to """{"code":"BCDF-GHJ${++codes}","expires_in":300}"""
            } else {
                dropped.await()
                204 to ""
            }
        }
    }
    private val remote = TvRemote(RuntimeEnvironment.getApplication(), server.api, { true }, MutableStateFlow(null)).apply { start() }
    private var vm by mutableStateOf(PhoneRemoteViewModel(remote, server.api))
    private var open by mutableStateOf(false)
    private val page = PageInWindow({ null }) {
        if (open) PhoneRemoteSettings(vm)
    }

    init {
        // Otherwise the clock stands still while the blinking cursor asks for frame after frame.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(50))
        open = true
    }

    @After
    fun close() {
        dropped.countDown()
        page.close()
    }

    private fun connect() {
        server.stream().event("hello", """{"connection":"c1","now":1,"phones":[{"id":3,"name":"Kitchen phone","user":"sam","paired_at":1}]}""")
        page.settle()
    }

    private fun shows(text: String) = page.nodes().any { text in it.text() }

    /** What the server was asked about codes, in order. */
    private fun asked() = server.calls.filter { it.path.endsWith("/code") }.map { it.method }

    @Test
    fun aCodeEndsWhenThePageIsLeftWithHome() {
        connect()
        assertTrue(shows("BCDF-GHJ1"))
        assertEquals(listOf("POST"), asked())
        page.activity.pause().stop()
        page.settle()
        assertEquals("the code somebody saw still pairs", listOf("POST", "DELETE"), asked())
        page.activity.restart().start().resume()
        connect()
        assertEquals("the drop would take the new one", listOf("POST", "DELETE"), asked())
        dropped.countDown()
        page.settle()
        assertTrue(shows("BCDF-GHJ2"))
        assertEquals(listOf("POST", "DELETE", "POST"), asked())
    }

    /** Another page then, that knows nothing of the first one's code. */
    @Test
    fun aPageOpenedAgainKeepsItsCode() {
        connect()
        vm = PhoneRemoteViewModel(remote, server.api)
        page.settle()
        assertEquals("the drop would take the new one", listOf("POST", "DELETE"), asked())
        dropped.countDown()
        page.settle()
        assertTrue(shows("BCDF-GHJ2"))
        assertEquals(listOf("POST", "DELETE", "POST"), asked())
    }

    /** A title that a phone sent opens over the page: VCRX is still in front, and connected. */
    @Test
    fun aCodeEndsWhenAFilmCoversThePage() {
        connect()
        val film = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        page.activity.pause().stop()
        page.settle()
        assertTrue(remote.live.value)
        assertEquals(listOf("POST", "DELETE"), asked())
        film.pause().stop().destroy()
    }

    @Test
    fun anotherSessionDoesNotSeeTheLastOnesPhones() {
        val phones = """[{"id":3,"name":"Kitchen phone","user":"sam","paired_at":1}]"""
        val old = server.stream()
        old.event("hello", """{"connection":"c1","now":1,"phones":$phones}""")
        page.settle()
        assertTrue(shows("Kitchen phone"))
        // The old connection has just said something more, which the app comes to only after the change.
        old.event("phones", """{"phones":$phones}""")
        Thread.sleep(300)
        remote.sessionChanged()
        assertTrue(remote.phones.value.isEmpty())
        // The next one is open and has said nothing yet.
        page.settle()
        assertFalse(shows("Kitchen phone"))
        assertTrue(remote.phones.value.isEmpty())
    }
}
