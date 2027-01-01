package io.github.pete_builds.vcrx.tv

import android.app.Application
import android.content.Context
import io.github.pete_builds.vcrx.discovery.ServerDiscovery
import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.github.pete_builds.vcrx.data.PlaybackEventSender
import io.github.pete_builds.vcrx.data.PreferencesStore
import io.github.pete_builds.vcrx.data.ProfilePrefs
import io.github.pete_builds.vcrx.data.SettingsStore
import io.github.pete_builds.vcrx.data.TokenStore
import io.github.pete_builds.vcrx.dlna.DlnaClient
import io.github.pete_builds.vcrx.dlna.DlnaHome
import io.github.pete_builds.vcrx.dlna.HomeNetworkAccess
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.User
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.homescreen.CardInbox
import io.github.pete_builds.vcrx.tv.homescreen.HomeScreenJob
import io.github.pete_builds.vcrx.tv.homescreen.RoomRules
import io.github.pete_builds.vcrx.tv.homescreen.TvWatchNext
import io.github.pete_builds.vcrx.tv.homescreen.WatchNextSource
import io.github.pete_builds.vcrx.tv.homescreen.WatchNextSync
import io.github.pete_builds.vcrx.tv.ui.browse.ShowRows
import java.io.IOException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import io.github.pete_builds.vcrx.tv.live.LiveRequests
import io.github.pete_builds.vcrx.tv.music.AudiobookPlayer
import io.github.pete_builds.vcrx.tv.music.MusicPlayer
import io.github.pete_builds.vcrx.tv.player.PlaybackRemote
import io.github.pete_builds.vcrx.tv.remote.TvRemote
import io.github.pete_builds.vcrx.net.AuthInterceptor
import io.github.pete_builds.vcrx.update.AppUpdater
import io.github.pete_builds.vcrx.update.appUpdater
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.friendImageClient
import io.github.pete_builds.vcrx.net.friendSessions
import io.github.pete_builds.vcrx.net.ApiJson
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.github.pete_builds.vcrx.tv.ui.rewind.RewindLogic
import io.github.pete_builds.vcrx.tv.ui.rewind.RewindState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/** The app's singletons, built once by [TvApplication]. No DI framework: there are few of them. */
class AppGraph(context: Context) {
    /** Outlives activities; used for event delivery and other work that must finish. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** For the few messages built outside Compose; Compose code uses stringResource. */
    val resources: Resources = context.resources

    private val app = context.applicationContext

    /** Android 17 has not been allowed to reach the home network (Nearby devices, #191). */
    fun localNetworkMissing(): Boolean = ServerDiscovery.needsPermission(app)

    val settings = SettingsStore(context)
    // Music outlives screens, not sessions: a sign-out, a 401, or a switch of
    // profile stops whatever the previous session was playing.
    val tokens: TokenStore = TokenStore(context).apply {
        onSessionChange = {
            MusicPlayer.stopIfRunning()
            AudiobookPlayer.stopIfRunning()
            // Sign-out, another server, another profile, a refused session: the
            // home screen is emptied at once, then filled if the new one may.
            watchNext.clear()
            updateHomeScreen()
            phoneRemote.sessionChanged()
        }
    }
    val profilePrefs = ProfilePrefs(context)

    /** Updates of this app, from this server only. Used on the main thread. */
    val updater: AppUpdater by lazy { appUpdater(context, api, "tv", BuildConfig.VERSION_NAME, MainScope()) }

    /** Settings and remembered subtitle choices, kept per server and user. */
    val preferences = PreferencesStore(context, settings)

    val json: Json = ApiJson

    /** One client for API calls, artwork, streams and subtitles, so all share the auth header and the pool. */
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            AuthInterceptor(
                settings,
                tokens,
                "${context.getString(R.string.user_agent_product)}/${BuildConfig.VERSION_NAME} " +
                    "(Android ${Build.VERSION.RELEASE}; ${Build.MANUFACTURER} ${Build.MODEL})",
            ),
        )
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * For media servers on the home network (DLNA): a client of its own, so
     * nothing of VCRX's (the sign-in, the app's User-Agent) reaches them, and
     * its address checks and limits apply to every request (see [DlnaClient]).
     */
    val dlnaHttp: OkHttpClient = DlnaClient.httpClient()

    /** The media servers found on the home network, VCRX itself left out. */
    val dlna = DlnaHome({ settings.serverUrl }, DlnaClient(dlnaHttp))

    private val homeNetworkRefusals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the server says this session may not have Home network, so the top bar drops it. */
    val homeNetworkRefused: SharedFlow<Unit> = homeNetworkRefusals.asSharedFlow()

    /**
     * Whether this session may have Home network, asked of the server now, so
     * a rating cap added since Browse opened counts at once (#187). [me] is
     * GET /me when the caller has just asked. A cap in it is a no by itself;
     * only a yes needs the profile list too. Null when the server did not say.
     */
    suspend fun confirmHomeNetwork(me: User? = null): Boolean? = try {
        val user = me ?: api.me()
        val allowed = !user.contentLimited && api.profiles().let { r ->
            val kid = HomeNetworkAccess.kidOf(r.profiles.associate { it.id to it.kid }, r.currentId, user.id)
            HomeNetworkAccess.allowed(known = true, invited = user.isInvitedDevice, kid = kid, limited = false)
        }
        if (!allowed) {
            MusicPlayer.stopHomeNetwork()
            homeNetworkRefusals.tryEmit(Unit)
        }
        allowed
    } catch (_: ApiException) {
        null
    }

    private val appContext: Context = context.applicationContext

    /** Icons and artwork from those servers: through [dlnaHttp], size capped, kept in memory only. */
    val dlnaImages: ImageLoader by lazy {
        val client = DlnaClient.imageClient(dlnaHttp)
        ImageLoader.Builder(appContext)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .diskCache(null)
            .crossfade(true)
            .build()
    }

    /** Pictures from friends' servers, in a queue of their own ([friendImageClient]). */
    val friendImages: ImageLoader by lazy {
        val client = friendImageClient(httpClient)
        ImageLoader.Builder(appContext)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            // The app's one memory cache: a second would take a second share of a small TV's memory.
            .memoryCache { SingletonImageLoader.get(appContext).memoryCache }
            .diskCache(null)
            .crossfade(true)
            .build()
    }

    private val signedOutEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when any request gets a 401; the UI returns to the Login screen. */
    val signedOut: SharedFlow<Unit> = signedOutEvents.asSharedFlow()

    private val rewindState = MutableStateFlow<RewindState?>(null)

    /**
     * Set when a lent tape's loan is over (401 loan_ended): the UI shows "Be kind,
     * rewind." instead of Login, and the player closes. Cleared by the next sign-in.
     */
    val rewind: StateFlow<RewindState?> = rewindState.asStateFlow()

    fun clearRewind() {
        rewindState.value = null
    }

    val api = ServerApi(httpClient, { settings.serverUrl }, json, tokens::token, clientName = "tv") { error ->
        tokens.clear()
        val rewound = RewindLogic.from(error)
        if (rewound != null) rewindState.value = rewound else signedOutEvents.tryEmit(Unit)
    }

    val playbackEvents = PlaybackEventSender(context, api, json, appScope, friends = friendSessions(api)).apply {
        // The server has the new place by now.
        onStopSent = { updateHomeScreen() }
    }

    /** The film on screen, for what controls it without a key; null when the player is closed. */
    val playback = MutableStateFlow<PlaybackRemote?>(null)

    /** Paired phones controlling this TV. */
    val phoneRemote = TvRemote(app as Application, api, { tokens.token() != null }, playback)

    /** A card pressed on the home screen, waiting for the app to open it. */
    val cardInbox = CardInbox(SystemClock::elapsedRealtime)

    /** Continue Watching on the TV's own home screen. */
    val watchNext: WatchNextSync = WatchNextSync(
        session = {
            val server = settings.serverUrl
            val token = tokens.token()
            if (server == null || token == null) null else RoomRules.tag("$server\u0000$token")
        },
        server = { RoomRules.tag(settings.serverUrl.orEmpty()) },
        source = object : WatchNextSource {
            override suspend fun me() = api.me()

            override suspend fun profiles() = api.profiles().profiles

            override suspend fun continueWatching(): List<Item> =
                if (ShowRows.CONTINUE in preferences.flow.value.home.hidden) {
                    emptyList()
                } else {
                    api.home().firstOrNull { it.id == ShowRows.CONTINUE }?.items.orEmpty()
                }

            override suspend fun picture(itemId: Long, kind: String): ByteArray? {
                val url = api.artworkUrl(itemId, kind, if (kind == "poster") POSTER_WIDTH else WIDE_WIDTH) ?: return null
                return try {
                    withContext(Dispatchers.IO) {
                        httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                            if (response.isSuccessful) response.body.bytes() else null
                        }
                    }
                } catch (e: IOException) {
                    null
                }
            }
        },
        screen = TvWatchNext(app),
        now = System::currentTimeMillis,
    )

    /** Brings the home screen's row up to date, and keeps looking while signed in. */
    fun updateHomeScreen() {
        HomeScreenJob.keep(app, tokens.token() != null)
        appScope.launch { watchNext.sync() }
    }

    /** IPTV watch and leave requests, in order across every player screen (see [LiveRequests]). */
    val liveRequests = LiveRequests(appScope, { id, small -> api.liveWatch(id, small) }, { id, run -> api.liveLeave(id, run) })
}

/** Pictures for the home screen's cards: no larger than a card is drawn. */
private const val WIDE_WIDTH = 640
private const val POSTER_WIDTH = 400
