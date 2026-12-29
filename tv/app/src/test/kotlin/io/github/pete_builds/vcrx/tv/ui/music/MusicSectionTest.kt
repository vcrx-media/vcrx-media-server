package io.github.pete_builds.vcrx.tv.ui.music

import androidx.lifecycle.viewModelScope
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A music library longer than one answer of the server: each tab goes on to its end. */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicSectionTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var down = false

    /** How many cards at the top of the list are new since the first page. */
    private var added = 0
    private val asked = mutableListOf<String>()

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        if (down) throw IOException("no route")
        val from = url.queryParameter("offset")!!.toInt()
        val kind = url.pathSegments.last()
        asked += "$kind ${url.queryParameter("live")} $from"
        val rows = (from until minOf(from + url.queryParameter("limit")!!.toInt(), TOTAL)).joinToString(",") {
            """{"id":${it + 1 - added},"name":"Band","title":"Record"}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("")
            .body("""{"$kind":[$rows],"total":$TOTAL}""".toResponseBody("application/json".toMediaType())).build()
    }.build()

    private lateinit var vm: MusicSectionViewModel

    @Before
    fun open() {
        Dispatchers.setMain(main)
        run { vm = MusicSectionViewModel(ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}, 7) }
    }

    @After
    fun close() {
        Dispatchers.resetMain()
        main.close()
    }

    /** Runs [step] where the screen would and waits for what it loads. */
    private fun run(step: () -> Unit) = runBlocking {
        withContext(main) { step() }
        vm.viewModelScope.coroutineContext.job.children.toList().joinAll()
    }

    private fun shelf() = (vm.state as LoadState.Ready).value

    private fun ids() = shelf().let { s -> s.artists.map { it.id } + s.albums.map { it.id } }

    @Test
    fun everyTabGoesOnToItsEnd() {
        for (tab in MusicTab.entries) {
            run { vm.choose(tab) }
            assertEquals("$tab opens on one page", 200, shelf().size)
            repeat(5) { run(vm::loadMore) }
            assertEquals("$tab", (1L..TOTAL).toList(), ids())
        }
        val pages = listOf(0, 200, 400)
        assertEquals(pages.map { "artists null $it" } + pages.map { "albums false $it" } + pages.map { "albums true $it" }, asked)
    }

    @Test
    fun aPageThatFailsKeepsTheCardsAndIsAskedForAgain() {
        down = true
        run(vm::loadMore)
        assertEquals(200, shelf().size)
        down = false
        run(vm::loadMore)
        assertEquals(400, shelf().size)
    }

    /** Two cards with one id would crash the grid. */
    @Test
    fun aLibraryThatGrewShowsEachCardOnce() {
        added = 3
        run(vm::loadMore)
        assertEquals(ids().distinct(), ids())
        assertTrue(ids().containsAll((1L..397L).toList()))
    }

    private companion object {
        const val TOTAL = 501
    }
}
