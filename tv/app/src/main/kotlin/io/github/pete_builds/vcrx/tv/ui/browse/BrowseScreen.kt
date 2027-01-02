package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewModelScope
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.tv.remote.RemoteWant
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadingView
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Motion
import io.github.pete_builds.vcrx.tv.ui.audiobooks.AudiobookSection
import io.github.pete_builds.vcrx.tv.ui.dlna.DlnaSection
import io.github.pete_builds.vcrx.dlna.HomeNetworkAccess
import io.github.pete_builds.vcrx.tv.ui.music.MusicSection
import io.github.pete_builds.vcrx.tv.ui.lma.LmaSection
import io.github.pete_builds.vcrx.tv.ui.podcasts.PodcastsSection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

const val HOME = "home"
const val SEARCH = "search"
const val SETTINGS = "settings"
const val ACTIVITY = "activity"
const val LIVE = "live"
const val PODCASTS = "podcasts"
const val LIVE_MUSIC = "lma"
const val HOME_NETWORK = "dlna"
fun librarySection(id: Long) = "library:$id"

/**
 * Where focus should go next inside Browse. Lives in the ViewModel, so it survives
 * a trip to Details and back.
 */
class BrowseFocus {
    /** The bar handed over: the section's first item takes focus once it has loaded. */
    var toContent by mutableStateOf(true)

    /** The item whose card opened Details; that card takes focus again on return. */
    var restoreItemId by mutableStateOf<Long?>(null)

    /** The Home row that card was in, since one title can be in several rows. */
    var restoreRowId by mutableStateOf<String?>(null)
}

class BrowseViewModel(private val graph: AppGraph) : ViewModel() {
    var section by mutableStateOf(HOME)
    private val focuses = HashMap<String, BrowseFocus>()

    /**
     * The open section's own. One shared by all of them also told the page being left to
     * take the focus, which it did as it went, and the focus fell back to the top bar.
     */
    val focus: BrowseFocus get() = focuses.getOrPut(section) { BrowseFocus() }
    var libraries by mutableStateOf<LoadState<List<Library>>>(LoadState.Loading)
        private set

    /** Admins get Activity under More; the server enforces it either way. */
    var isAdmin by mutableStateOf(false)
        private set

    /** IPTV in the menu: the user may watch it and there are channels. */
    var liveTv by mutableStateOf(false)
        private set

    /** Podcasts in the menu: on for this server and this user (never an invited device). */
    var podcasts by mutableStateOf(false)
        private set

    /** Live Music in the menu: the archive is on for this server and this is an account or profile. */
    var liveMusic by mutableStateOf(false)
        private set

    /**
     * Home network (other DLNA media servers) in the menu: for an account or an
     * adult profile once the server has said who this is; never a kid profile
     * or an invited device ([HomeNetworkAccess]).
     */
    var homeNetwork by mutableStateOf(false)
        private set

    /** Phone remote in Settings: the server has it and this session may use it. */
    var phoneRemote by mutableStateOf(false)
        private set

    init {
        loadLibraries()
        // Here and not on the screen: the section must change before Browse is drawn
        // again, or the one it left takes the focus.
        viewModelScope.launch {
            graph.phoneRemote.want.filterNotNull().collect { want ->
                // The page being left was not coming back to its card: kept, the card would hold up the
                // first one when that page is next chosen.
                focus.restoreItemId = null
                focus.restoreRowId = null
                section = if (want is RemoteWant.Search) SEARCH else HOME
                focus.restoreItemId = null
                focus.restoreRowId = null
                focus.toContent = true
            }
        }
        viewModelScope.launch { graph.homeNetworkRefused.collect { homeNetwork = false } }
        viewModelScope.launch {
            val me = try {
                graph.api.me()
            } catch (_: ApiException) {
                null
            }
            isAdmin = me?.isAdmin ?: false
            liveTv = me?.liveTv ?: false
            podcasts = me?.podcasts ?: false
            phoneRemote = me?.remote ?: false
            liveMusic = me?.liveMusicArchive ?: false
            // Unknown (no answer, or the profile list unreadable) is no: see HomeNetworkAccess.
            homeNetwork = me != null && graph.confirmHomeNetwork(me) == true
        }
    }

    fun loadLibraries() {
        viewModelScope.launch {
            libraries = try {
                LoadState.Ready(graph.api.libraries())
            } catch (e: ApiException) {
                LoadState.Failed(e)
            }
        }
    }
}

/**
 * Whether Browse is the page in front (its back stack entry is resumed). It
 * is not while Details fades in over it or out of it, for 700ms each way, and
 * focus must not move then (HomeRows.cardTakesFocus). This is the state, for
 * keying effects so they run again when Browse is back in front; it can lag
 * a frame behind a click that navigates away, so each effect checks
 * [inFrontNow] again when it runs.
 */
@Composable
fun browseInFront(): Boolean {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return state.isAtLeast(Lifecycle.State.RESUMED)
}

/** Whether Browse is in front at this moment. For effects only: never read it during composition. */
fun Lifecycle.inFrontNow(): Boolean = currentState.isAtLeast(Lifecycle.State.RESUMED)

/** How dark the page goes while the remote is in the top bar: the eye goes to the bar, the picture stays. */
private const val PAGE_DIM = 0.45f

@Composable
fun BrowseScreen() {
    val vm = graphViewModel { BrowseViewModel(it) }
    val requesters = remember { HashMap<String, FocusRequester>() }
    val requester = { key: String -> requesters.getOrPut(key) { FocusRequester() } }
    val page = remember { FocusRequester() }
    var barHasFocus by remember { mutableStateOf(false) }
    var anyFocus by remember { mutableStateOf(false) }

    val libraries = (vm.libraries as? LoadState.Ready)?.value.orEmpty()
    val access = TopBarPlaces.Access(vm.liveTv, vm.podcasts, vm.liveMusic, vm.homeNetwork, vm.isAdmin)
    val menu = remember(libraries, access) { TopBarPlaces.menu(libraries, access) }
    val tab = menu.tab(vm.section)

    // Back walks outward: content to the bar, the bar to Home, Home's bar out of the app.
    BackHandler(enabled = !barHasFocus) { runCatching { requester(tab).requestFocus() } }
    BackHandler(enabled = barHasFocus && vm.section != HOME) {
        vm.section = HOME
        runCatching { requester(HOME).requestFocus() }
    }

    val dim by animateFloatAsState(if (barHasFocus) PAGE_DIM else 0f, tween(Motion.NORMAL, easing = Motion.Ease), label = "page dim")
    Box(Modifier.fillMaxSize().onFocusChanged { anyFocus = it.hasFocus }) {
        // Home and IPTV open on a picture that runs up behind the bar; every other page starts below it.
        val top = if (vm.section == HOME || vm.section == LIVE) 0.dp else TOP_BAR_CLEAR
        Box(
            Modifier.fillMaxSize().padding(top = top)
                // The bar is above the page, never beside it: Right from a page's last button went up into the menu.
                .focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange()
                    }
                }
                .focusGroup()
                .focusRequester(page).focusRestorer().focusGroup(),
        ) {
            val section = vm.section
            when {
                section == HOME -> HomeSection(vm.focus, onRetry = vm::loadLibraries)
                section == SEARCH -> SearchSection(vm.focus)
                section == SETTINGS -> SettingsSection(vm.focus, vm.phoneRemote)
                section == ACTIVITY -> ActivitySection(vm.focus)
                section == LIVE -> LiveSection(vm.focus)
                section == PODCASTS -> PodcastsSection(vm.focus)
                section == LIVE_MUSIC -> LmaSection(vm.focus)
                // Refused since the bar was drawn: its entry is gone, so Home takes over, and the focus.
                section == HOME_NETWORK && !vm.homeNetwork -> LaunchedEffect(section) {
                    vm.section = HOME
                    vm.focus.toContent = true
                }
                section == HOME_NETWORK -> DlnaSection(vm.focus)
                // More with fewer than two places left (a setting changed): its one
                // place is back in the bar, so the page has nothing to offer.
                section == TopBarPlaces.MORE && menu.more.isEmpty() -> LaunchedEffect(section) { vm.section = HOME }
                section == TopBarPlaces.MORE -> MoreSection(vm.focus, menu.more) { key ->
                    vm.section = key
                    vm.focus.toContent = true
                }
                section.startsWith("library:") -> {
                    val library = libraries.firstOrNull { librarySection(it.id) == section }
                    when {
                        library != null && library.kind == "music" -> MusicSection(library, vm.focus)
                        library != null && library.kind == "audiobook" -> AudiobookSection(library, vm.focus)
                        library != null && (library.kind == "show" || library.kind == "movie") ->
                            LibraryRowsSection(library, TopBarPlaces.label(library, libraries), vm.focus)
                        library != null -> LibrarySection(library, vm.focus)
                        vm.libraries is LoadState.Loading -> LoadingView()
                        else -> LaunchedEffect(section) { vm.section = HOME }
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().drawBehind { if (dim > 0f) drawRect(Black.copy(alpha = dim)) })
        TopBar(
            menu.bar,
            selected = tab,
            requester = requester,
            page = page,
            onFocus = { barHasFocus = it },
            onChoose = { key ->
                vm.section = key
                vm.focus.toContent = true
            },
        )
    }

    // If nothing took focus (a section failed silently, or Browse came back with its
    // card gone), give it to the bar so the D-pad always has somewhere to start.
    // Counted from when Browse is back in front, after the card has had its turn.
    val inFront = browseInFront()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm.section, inFront) {
        if (!inFront) return@LaunchedEffect
        delay(600)
        if (!anyFocus && lifecycle.inFrontNow()) runCatching { requester(tab).requestFocus() }
    }
}
