package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.tv.ui.browse.TopBarPlaces.Access
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopBarPlacesTest {
    private val libs = listOf(Library(1, "Music", "music"), Library(2, "Books", "audiobook"), Library(3, "TV Shows", "show"), Library(4, "Movies", "movie"))
    private val all = Access(liveTv = true, podcasts = true, liveMusic = true, homeNetwork = true, admin = true)

    @Test
    fun theBarReadsInPetesOrder() {
        val menu = TopBarPlaces.menu(libs, all)
        assertEquals(listOf("Home", "Movies", "Shows", "IPTV", "Music", "More", "Search"), menu.bar.map { it.label })
        assertEquals(listOf("Podcasts", "Books", "Live Music", "Home network", "Activity", "Settings"), menu.more.map { it.label })
    }

    @Test
    fun moreIsLitWhileOneOfItsPlacesIsOpen() {
        val menu = TopBarPlaces.menu(libs, all)
        for (key in listOf(LIVE_MUSIC, librarySection(2), SETTINGS, TopBarPlaces.MORE)) assertEquals(TopBarPlaces.MORE, menu.tab(key))
        for (key in listOf(HOME, librarySection(4), LIVE, SEARCH)) assertEquals(key, menu.tab(key))
    }

    @Test
    fun aLonePlaceStaysInTheBar() {
        val menu = TopBarPlaces.menu(libs.filter { it.kind != "audiobook" }, Access())
        assertEquals(listOf("Home", "Movies", "Shows", "Music", "Settings", "Search"), menu.bar.map { it.label })
        assertTrue(menu.more.isEmpty())
        assertEquals(SETTINGS, menu.tab(SETTINGS))
    }

    @Test
    fun librariesPastTheRoomGoUnderMoreAndNoneIsLost() {
        val many = (1L..6L).map { Library(it, "Films $it", "movie") } + Library(7, "Anime", "show") + Library(8, "Music", "music")
        val menu = TopBarPlaces.menu(many, Access())
        assertEquals(listOf("Home", "Films 1", "Films 2", "Anime", "Music", "More", "Search"), menu.bar.map { it.label })
        assertEquals(many.map { librarySection(it.id) }.toSet(), (menu.bar + menu.more).map { it.key }.filter { it.startsWith("library:") }.toSet())
        assertEquals(TopBarPlaces.MORE, menu.tab(librarySection(6)))
    }

    /** Only a lone library with a stock name is shortened: a name someone chose is theirs. */
    @Test
    fun showLibrariesKeepNamesPeopleChose() {
        fun labels(vararg names: String) = TopBarPlaces.menu(names.mapIndexed { i, n -> Library(i + 1L, n, "show") }, Access()).bar.map { it.label }.drop(1).take(names.size)
        assertEquals(listOf("Shows"), labels("TV"))
        assertEquals(listOf("Cartoons"), labels("Cartoons"))
        assertEquals(listOf("TV", "Cartoons"), labels("TV", "Cartoons"))
    }
}
