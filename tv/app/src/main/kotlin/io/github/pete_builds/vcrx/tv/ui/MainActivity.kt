package io.github.pete_builds.vcrx.tv.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.splash.ColdStartSplash
import io.github.pete_builds.vcrx.tv.R
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.homescreen.CardPress
import io.github.pete_builds.vcrx.tv.homescreen.RoomRules
import io.github.pete_builds.vcrx.tv.homescreen.TvWatchNext
import io.github.pete_builds.vcrx.tv.music.AudioKey
import io.github.pete_builds.vcrx.tv.music.AudiobookPlayer
import io.github.pete_builds.vcrx.tv.music.DarkScreen
import io.github.pete_builds.vcrx.tv.music.MusicPlayer
import io.github.pete_builds.vcrx.tv.remote.RemoteWant
import io.github.pete_builds.vcrx.tv.remote.TvRemote
import io.github.pete_builds.vcrx.tv.ui.browse.BrowseScreen
import io.github.pete_builds.vcrx.tv.ui.components.LocalDarkScreen
import io.github.pete_builds.vcrx.tv.ui.components.darkScreenHears
import io.github.pete_builds.vcrx.tv.ui.connect.ConnectScreen
import io.github.pete_builds.vcrx.tv.ui.connect.LoginScreen
import io.github.pete_builds.vcrx.tv.ui.connect.NearbyDevicesGate
import io.github.pete_builds.vcrx.tv.ui.collection.CollectionScreen
import io.github.pete_builds.vcrx.tv.ui.details.DetailsScreen
import io.github.pete_builds.vcrx.tv.ui.details.playTitle
import io.github.pete_builds.vcrx.tv.ui.friends.FriendScreen
import io.github.pete_builds.vcrx.tv.ui.guide.GuideScreen
import io.github.pete_builds.vcrx.tv.ui.audiobooks.AudiobookNav
import io.github.pete_builds.vcrx.tv.ui.audiobooks.LocalAudiobookNav
import io.github.pete_builds.vcrx.tv.ui.audiobooks.audiobookScreens
import io.github.pete_builds.vcrx.tv.ui.music.DarkScreenView
import io.github.pete_builds.vcrx.tv.ui.music.LocalMusicNav
import io.github.pete_builds.vcrx.tv.ui.music.MusicNav
import io.github.pete_builds.vcrx.tv.ui.music.musicScreens
import io.github.pete_builds.vcrx.tv.ui.pair.PairScreen
import io.github.pete_builds.vcrx.tv.ui.picks.PicksScreen
import io.github.pete_builds.vcrx.tv.ui.profiles.ProfilePickerScreen
import io.github.pete_builds.vcrx.tv.ui.rewind.RewindScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import io.github.pete_builds.vcrx.tv.ui.profiles.StartScreen
import io.github.pete_builds.vcrx.tv.ui.profiles.startScreen
import io.github.pete_builds.vcrx.tv.ui.settings.SettingsScreen
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.BrandTheme

class MainActivity : ComponentActivity() {
    private lateinit var splash: ColdStartSplash

    /** Black over the page and its dialogs while audio plays and the remote rests. */
    private val darkScreen = DarkScreen()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        splash = ColdStartSplash.of(intent, savedInstanceState)
        val graph = graph
        if (savedInstanceState == null) pressed(intent)
        val start: Any = when (
            startScreen(graph.settings.serverUrl != null, graph.tokens.token() != null, graph.profilePrefs.alwaysAsk, graph.tokens.isInvitedDevice)
        ) {
            StartScreen.CONNECT -> ConnectRoute
            StartScreen.LOGIN -> LoginRoute
            StartScreen.PICKER -> ProfilesRoute
            StartScreen.BROWSE -> BrowseRoute
        }
        setContent {
            BrandTheme {
                CompositionLocalProvider(LocalDarkScreen provides darkScreen) { NearbyDevicesGate { App(start) } }
                DarkScreenView(darkScreen, ::dispatchKeyEvent)
                splash.Cover(painterResource(R.drawable.brand_wordmark), stringResource(R.string.app_name), Accent)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pressed(intent)
    }

    /** A card on the home screen: held until the app may open it (see [CardInbox]). */
    private fun pressed(intent: Intent?) {
        graph.cardInbox.press(TvWatchNext.press(intent), graph.tokens.token() != null, graph.profilePrefs.alwaysAsk, graph.tokens.isInvitedDevice)
    }

    /**
     * Opens a pressed card's title and resumes it, only as the person it was
     * published for. It never switches profile; a stale or foreign card leaves
     * the app where it is.
     */
    private suspend fun open(press: CardPress, nav: NavHostController, actions: AppActions) {
        val graph = graph
        try {
            if (!press.opens(RoomRules.tag(graph.settings.serverUrl.orEmpty()), graph.api.me().id)) return
            // Not found for this profile throws, and nothing opens.
            val item = graph.api.item(press.itemId)
            if (!nav.popBackStack(BrowseRoute, false)) actions.toBrowse()
            actions.openDetails(item.id)
            actions.play(item.id, playTitle(item), resume = true)
        } catch (e: ApiException) {
            Log.i("MainActivity", "The home screen's card could not be opened: ${e.message}")
        }
    }

    // The splash takes the key that ends it. Activity.dispatchKeyEvent is public API;
    // androidx.core marks its override restricted, which lint reports.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        splash.takes(event) ||
            darkScreen.key(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, SystemClock.elapsedRealtime()) ||
            AudioKey.route(darkScreen.dark.value, event.keyCode, page = { super.dispatchKeyEvent(event) }, audio = { audioKey(event) })

    /** The remote's media keys, for whatever is playing or paused: music, an episode or a book. */
    private fun audioKey(event: KeyEvent): Boolean {
        val key = AudioKey.of(event.keyCode) ?: return false
        val music = MusicPlayer.get(graph, this)
        val books = AudiobookPlayer.get(graph, this)
        val song = music.state.value
        val book = books.state.value
        val reading = book.book != null
        if (!reading && song.current == null) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
        when (key.resolve(if (reading) books.playWhenReady else music.playWhenReady)) {
            AudioKey.PLAY -> if (reading) books.resume() else music.resume()
            AudioKey.PAUSE -> if (reading) books.pause() else music.pause()
            // Resolved to play or pause above.
            AudioKey.TOGGLE, AudioKey.STOP -> Unit
            AudioKey.NEXT -> if (reading) books.nextChapter() else music.next()
            AudioKey.PREVIOUS -> if (reading) books.previousChapter() else music.previous()
            AudioKey.FORWARD -> if (reading) books.skip(FORWARD_S.toDouble()) else music.seekBy(FORWARD_S * 1000L)
            AudioKey.BACK -> if (reading) books.skip(-BACK_S.toDouble()) else music.seekBy(-BACK_S * 1000L)
        }
        return true
    }

    @Composable
    private fun App(start: Any) {
        val graph = graph
        val nav = rememberNavController()
        val actions = remember(nav) { AppActions(nav, this) }
        // Any 401 anywhere lands here and returns to Login with a clean back stack.
        LaunchedEffect(nav) { graph.signedOut.collect { actions.toLogin() } }
        // A lent tape that came back: "Be kind, rewind." rather than Login.
        LaunchedEffect(nav) { graph.rewind.filterNotNull().collect { actions.toRewind() } }
        // Asked on a running app too: the picker first, when this TV asks every time.
        LaunchedEffect(nav) {
            graph.cardInbox.asking.filterNotNull().collect {
                if (nav.currentDestination?.hasRoute<ProfilesRoute>() != true) actions.toProfiles()
            }
        }
        LaunchedEffect(nav) {
            // The latest press wins: one still waiting for the server is given up.
            graph.cardInbox.ready.filterNotNull().collectLatest { graph.cardInbox.take()?.let { press -> open(press, nav, actions) } }
        }
        PhoneRemoteReaches(nav)
        KeepScreenOnWhileMusicPlays()
        val musicNav = remember(nav) { MusicNav(nav) }
        val bookNav = remember(nav) { AudiobookNav(nav) }
        CompositionLocalProvider(LocalAppActions provides actions, LocalMusicNav provides musicNav, LocalAudiobookNav provides bookNav) {
            NavHost(navController = nav, startDestination = start) {
                composable<ConnectRoute> { ConnectScreen() }
                composable<LoginRoute> { LoginScreen() }
                composable<BrowseRoute> { BrowseScreen() }
                composable<DetailsRoute> { entry ->
                    val route = entry.toRoute<DetailsRoute>()
                    CompositionLocalProvider(LocalAppActions provides if (route.alone) actions.alone() else actions) {
                        DetailsScreen(route.itemId, route.fromContinue, route.episodeId.takeIf { it >= 0 })
                    }
                }
                composable<CollectionRoute> { entry ->
                    val route = entry.toRoute<CollectionRoute>()
                    CollectionScreen(route.collectionId, route.name)
                }
                composable<FriendRoute> { entry ->
                    val route = entry.toRoute<FriendRoute>()
                    FriendScreen(route.peerId, route.itemId, route.peerName)
                }
                composable<GuideRoute> { entry -> GuideScreen(entry.toRoute<GuideRoute>().channelId) }
                composable<PicksRoute> { PicksScreen() }
                composable<ProfilesRoute> { ProfilePickerScreen() }
                composable<PairRoute> { PairScreen() }
                composable<SettingsRoute> { entry -> SettingsScreen(entry.toRoute<SettingsRoute>().page) }
                composable<RewindRoute> {
                    val rewound by graph.rewind.collectAsState()
                    RewindScreen(rewound)
                }
                musicScreens()
                audiobookScreens()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Home, another app, or a video taking the screen: the music stops with
        // its listen rather than playing on with nothing on screen to stop it.
        // The home screen may be what comes next: bring its row up to date.
        if (!isChangingConfigurations) {
            darkScreen.wake(SystemClock.elapsedRealtime())
            graph.updateHomeScreen()
            MusicPlayer.stopIfRunning()
            AudiobookPlayer.stopIfRunning()
        }
    }
}

/** Tells the phone remote whether Browse is open, and takes the app back to it when a phone asks. */
@Composable
internal fun PhoneRemoteReaches(nav: NavHostController, remote: TvRemote = LocalContext.current.graph.phoneRemote) {
    val somebodyIsThere by rememberUpdatedState(darkScreenHears())
    val entry by nav.currentBackStackEntryAsState()
    LaunchedEffect(entry) { remote.inside = entry != null && runCatching { nav.getBackStackEntry<BrowseRoute>() }.isSuccess }
    DisposableEffect(nav) { onDispose { remote.inside = false } }
    LaunchedEffect(nav) {
        remote.want.filterNotNull().collect {
            // What the phone asked for would open under the black.
            somebodyIsThere()
            nav.popBackStack(BrowseRoute, false)
            // Browse has turned to its section by now (BrowseViewModel). The search page takes the words itself.
            if (it == RemoteWant.Home) remote.want.value = null
        }
    }
}

/**
 * Keeps the screen on while music plays, so the screensaver (which stops this
 * activity, and with it the music) does not cut an album off. Only a change
 * between playing and not playing recomposes this, not every position tick.
 */
@Composable
private fun KeepScreenOnWhileMusicPlays() {
    val context = LocalContext.current
    val playing by remember {
        MusicPlayer.get(context.graph, context).state.map { it.playing }.distinctUntilChanged()
    }.collectAsState(initial = false)
    // A book too: a chapter can run longer than the screensaver waits.
    val reading by remember {
        AudiobookPlayer.get(context.graph, context).state.map { it.playing }.distinctUntilChanged()
    }.collectAsState(initial = false)
    val view = LocalView.current
    DisposableEffect(view, playing, reading) {
        view.keepScreenOn = playing || reading
        onDispose { view.keepScreenOn = false }
    }
}

/** The skips of the audiobook and podcast players, used for music's too. */
private const val BACK_S = 15
private const val FORWARD_S = 30
