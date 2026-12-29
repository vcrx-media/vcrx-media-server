package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.lifecycle.viewModelScope
import io.github.pete_builds.vcrx.net.FilmLibraryServer
import io.github.pete_builds.vcrx.net.LIBRARY_GONE
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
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
import org.junit.Before
import org.junit.Test

/** The poster grid of a long film library. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPagesTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val server = FilmLibraryServer(1_234)

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    private lateinit var vm: LibraryViewModel

    /** Runs [step] where the screen would and waits for what it loads. */
    private fun run(step: () -> Unit) = runBlocking {
        withContext(main) { step() }
        vm.viewModelScope.coroutineContext.job.children.toList().joinAll()
    }

    private fun ids() = vm.items.map { it.id }

    @Test
    fun everyTitleInTheOrderChosen() {
        run { vm = LibraryViewModel(server.api, 7) }
        assertEquals(100, vm.items.size)
        run { vm.chooseSort(SortField.Year) }
        repeat(20) { run(vm::loadMore) }
        assertEquals(server.films, ids())
        assertEquals(setOf("year desc"), server.asked.drop(1).map { it.substringBeforeLast(' ') }.toSet())
    }

    /** Two cards with one id would crash the grid. */
    @Test
    fun aTitleAddedByAScanIsShownAndNoneTwice() {
        run { vm = LibraryViewModel(server.api, 7) }
        server.films = listOf(9_999L) + server.films
        repeat(20) { run(vm::loadMore) }
        assertEquals(server.films, ids())
    }

    @Test
    fun aPageThatFailsKeepsTheCardsAndIsAskedForAgain() {
        run { vm = LibraryViewModel(server.api, 7) }
        server.down = true
        run(vm::loadMore)
        assertEquals(100, vm.items.size)
        server.down = false
        run(vm::loadMore)
        assertEquals(199, vm.items.size)
    }

    @Test
    fun aLibraryTakenAwayLeavesTheScreen() {
        run { vm = LibraryViewModel(server.api, 7) }
        server.taken = true
        run(vm::loadMore)
        assertEquals(LIBRARY_GONE, (vm.state as LoadState.Failed).error.message)
        assertEquals(0, vm.items.size)
    }
}
