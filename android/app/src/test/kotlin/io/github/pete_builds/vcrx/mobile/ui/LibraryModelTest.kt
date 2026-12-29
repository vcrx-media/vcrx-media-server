package io.github.pete_builds.vcrx.mobile.ui

import androidx.lifecycle.viewModelScope
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.FilmLibraryServer
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.LIBRARY_GONE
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A film library longer than one answer of the server. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryModelTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val server = FilmLibraryServer(1_234)

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    private fun open(place: Int = 0): LibraryModel {
        lateinit var model: LibraryModel
        runBlocking { withContext(main) { model = LibraryModel(server.api, 7, place) } }
        return model.apply { settle() }
    }

    private fun LibraryModel.settle() = runBlocking { viewModelScope.coroutineContext.job.children.toList().joinAll() }

    /** Runs [step] where the screen would and waits for what it loads. */
    private fun LibraryModel.run(step: LibraryModel.() -> Unit) {
        runBlocking { withContext(main) { step() } }
        settle()
    }

    private fun LibraryModel.titles(): List<Item> = (state as Load.Ready).value

    private fun LibraryModel.ids() = titles().map { it.id }

    @Test
    fun everyTitleOfALongLibraryAToZ() {
        val model = open()
        assertEquals("opens on one page", 500, model.titles().size)
        repeat(5) { model.run { loadMore() } }
        assertEquals(server.films, model.ids())
        assertTrue(model.complete)
        assertEquals(listOf("title asc 0", "title asc 499", "title asc 998"), server.asked)
    }

    @Test
    fun aFailedSecondPageSaysSoAndIsNotTheEnd() {
        val model = open()
        server.down = true
        model.run { loadMore() }
        assertNotNull(model.error)
        assertFalse(model.complete)
        assertEquals(500, model.titles().size)
        server.down = false
        model.run { loadMore() }
        assertNull(model.error)
        assertEquals(server.films.take(999), model.ids())
    }

    @Test
    fun aFailedFirstPageCanBeTriedAgain() {
        server.down = true
        val model = open()
        assertTrue(model.state is Load.Failed)
        server.down = false
        model.run { load() }
        assertEquals(500, model.titles().size)
    }

    @Test
    fun backKeepsThePlaceBeyondTitle500AndShowsWhatWasWatched() {
        val model = open()
        model.run { loadMore() }
        val before = model.titles()
        server.watched = setOf(700)
        model.run { refresh() }
        val after = model.titles()
        assertEquals(before.map { it.id }, after.take(before.size).map { it.id })
        assertEquals(true, after[699].watch?.played)
        assertSame("a title that did not change keeps its card", before[698], after[698])
    }

    @Test
    fun backWithoutTheServerKeepsTheTitles() {
        val model = open()
        model.run { loadMore() }
        server.down = true
        model.run { refresh() }
        assertEquals(server.films.take(999), model.ids())
    }

    /** Android closed the app in the background: the model is new, the grid remembers its place. */
    @Test
    fun aNewStartReadsAsFarAsThePlaceItComesBackTo() {
        val model = open(place = 1_100)
        assertTrue(model.titles().size > 1_100)
        assertEquals(server.films, model.ids())
    }

    /** The end of the list can come near while Back still reads it again. */
    @Test
    fun aPageAskedForDuringARefreshStillComes() {
        val model = open()
        model.run {
            refresh()
            loadMore()
        }
        assertEquals(server.films.take(999), model.ids())
    }

    private fun LibraryModel.message() = (state as? Load.Failed)?.message

    @Test
    fun aLibraryTakenAwayLeavesTheScreen() {
        val back = open()
        val scrolling = open()
        server.taken = true
        back.run { refresh() }
        assertEquals("on return", LIBRARY_GONE, back.message())
        scrolling.run { loadMore() }
        assertEquals("on a later page", LIBRARY_GONE, scrolling.message())
        server.taken = false
        back.run { load() }
        assertEquals("given back", 500, back.titles().size)
    }

    @Test
    fun aTitleRemovedWhileBackReadsAgainHidesNoOther() {
        val model = open()
        model.run { loadMore() }
        val answers = server.asked.size
        server.before = { if (it == answers + 1) server.films = (2L..1_234L).toList() }
        model.run { refresh() }
        assertEquals((2L..1_000L).toList(), model.ids())
    }

    /** With 500 titles the grid would move up to fill the screen below title 498. */
    @Test
    fun aPlaceAtTheEndOfAPageComesBackWithAScreenfulBelowIt() {
        val held = open(place = 498).titles().size
        assertTrue("$held titles", held >= 498 + 100)
    }

    @Test
    fun aCompleteListThatGrewAsksForItsNextPage() {
        server.films = (1L..500L).toList()
        val model = open()
        assertTrue(model.complete)
        CompositionCounter.of({ LoadNearEnd(true, model.titles().size, model.complete, model::loadMore) }) {
            server.films = (1L..501L).toList()
            during { model.run { refresh() } }
            model.settle()
        }
        assertEquals(server.films, model.ids())
        assertTrue(model.complete)
    }
}
