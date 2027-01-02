package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.net.Library

/**
 * What the top bar holds and in what order: Home, the films, the shows, any
 * other video library, IPTV, music, More, and Search as an icon at the end
 * (Pete, 2027-01-01: "home > movies > shows > iptv > music > more"). Kept
 * apart from Compose so the rules have unit tests.
 *
 * More holds podcasts, the audiobook libraries, the Live Music Archive, Home
 * network, any library past [MAX_LIBRARIES], Activity and Settings. With only
 * one of them, it stays in the bar itself: a More holding one thing is a
 * wasted press.
 */
object TopBarPlaces {
    const val MORE = "more"

    /** Film, show and music libraries the bar has room for beside the other tabs; the rest go under More. */
    const val MAX_LIBRARIES = 4

    enum class Kind { Home, Movies, Shows, Music, Audiobooks, Live, Podcasts, LiveMusic, HomeNetwork, Activity, Settings, More, Search }

    /** A place in the bar or under More: its Browse section key and its label. */
    data class Place(val key: String, val label: String, val kind: Kind)

    /** The parts of the server this person may use, beside the libraries. */
    data class Access(
        val liveTv: Boolean = false,
        val podcasts: Boolean = false,
        val liveMusic: Boolean = false,
        val homeNetwork: Boolean = false,
        val admin: Boolean = false,
    )

    data class Menu(val bar: List<Place>, val more: List<Place>) {
        /** The tab that reads as selected for [section]: More while one of its places is open. */
        fun tab(section: String): String = if (bar.any { it.key == MORE } && more.any { it.key == section }) MORE else section
    }

    fun menu(libraries: List<Library>, access: Access): Menu {
        val places = libraries.filter { it.kind != "audiobook" }.map { Place(librarySection(it.id), label(it, libraries), kind(it)) }
            .sortedBy { ORDER.indexOf(it.kind) }
        val kept = kept(places)
        val (music, video) = kept.partition { it.kind == Kind.Music }
        val more = buildList {
            addAll(places - kept.toSet())
            if (access.podcasts) add(Place(PODCASTS, "Podcasts", Kind.Podcasts))
            libraries.filter { it.kind == "audiobook" }.forEach { add(Place(librarySection(it.id), it.name, Kind.Audiobooks)) }
            if (access.liveMusic) add(Place(LIVE_MUSIC, "Live Music", Kind.LiveMusic))
            if (access.homeNetwork) add(Place(HOME_NETWORK, "Home network", Kind.HomeNetwork))
            if (access.admin) add(Place(ACTIVITY, "Activity", Kind.Activity))
            add(Place(SETTINGS, "Settings", Kind.Settings))
        }
        val bar = buildList {
            add(Place(HOME, "Home", Kind.Home))
            addAll(video)
            if (access.liveTv) add(Place(LIVE, "IPTV", Kind.Live))
            addAll(music)
            if (more.size > 1) add(Place(MORE, "More", Kind.More)) else addAll(more)
            add(Place(SEARCH, "Search", Kind.Search))
        }
        return Menu(bar, if (more.size > 1) more else emptyList())
    }

    /** The first library of each kind before a second of any, so many film libraries never push music out. */
    private fun kept(places: List<Place>): List<Place> {
        val firsts = places.distinctBy { it.kind }
        val chosen = (firsts + (places - firsts.toSet())).take(MAX_LIBRARIES).toSet()
        return places.filter { it in chosen }
    }

    private val ORDER = listOf(Kind.Movies, Kind.Shows, Kind.Music)

    private fun kind(library: Library): Kind = when (library.kind) {
        "show" -> Kind.Shows
        "music" -> Kind.Music
        else -> Kind.Movies
    }

    /** The library's own name, except that a lone show library with a stock name reads Shows, which is short. Its page has the same name. */
    fun label(library: Library, all: List<Library>): String =
        if (library.kind == "show" && library.name.lowercase() in STOCK_SHOWS && all.count { it.kind == "show" } == 1) "Shows" else library.name

    private val STOCK_SHOWS = setOf("tv", "tv shows", "television", "series")
}
