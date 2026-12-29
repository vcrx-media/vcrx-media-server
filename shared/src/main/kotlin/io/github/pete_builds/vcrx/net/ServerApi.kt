package io.github.pete_builds.vcrx.net

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The /api/v1 routes the apps use, some of them only one app. Every call throws
 * [ApiException] on failure. [clientName] is the app's name in the client header.
 */
class ServerApi(
    private val client: OkHttpClient,
    private val baseUrl: () -> String?,
    private val json: Json,
    private val currentToken: () -> String?,
    private val clientName: String = "app",
    private val onUnauthorized: (ApiException.Unauthorized) -> Unit,
) {
    /** The server's address now, null before there is one. */
    val server: String? get() = baseUrl()

    /** Whose requests these are now: it changes when someone else signs in. */
    internal val session: String? get() = currentToken()

    /** How long the server may stay silent before a request fails. */
    internal val silenceLimitMs: Long get() = client.readTimeoutMillis.toLong()

    internal val sharingChanges = SharingChanges()

    /** This same API that follows no redirect, for what may come from this server and nowhere else. */
    internal val staying: ServerApi by lazy {
        ServerApi(client.newBuilder().followRedirects(false).followSslRedirects(false).build(), baseUrl, json, currentToken, clientName, onUnauthorized)
    }

    /** Checks that [baseUrl] is a VCRX server, before it is saved. Sends no token. */
    suspend fun serverInfo(baseUrl: String): ServerInfo {
        val url = ServerAddress.resolve(baseUrl, "/api/v1/server")
            ?: throw ApiException.BadResponse("That is not a valid address.")
        return send(Request.Builder().url(url).build(), ServerInfo.serializer(), authRoute = false)
    }

    suspend fun login(request: LoginRequest): LoginResponse =
        send(post("/api/v1/auth/login", request, LoginRequest.serializer()), LoginResponse.serializer(), authRoute = false)

    /** Signs in without a password; the server allows it only from its trusted networks. */
    suspend fun autoLogin(request: AutoLoginRequest): LoginResponse =
        send(post("/api/v1/auth/auto", request, AutoLoginRequest.serializer()), LoginResponse.serializer(), authRoute = false)

    /** The household for "Who's watching?". Needs no token from a trusted network when the server shows the picker. */
    suspend fun profiles(): ProfilesResponse = get("/api/v1/profiles", ProfilesResponse.serializer())

    /**
     * Switches this device to a household profile and returns its new session; the
     * server ends the current one. A 401 here is a missing or wrong PIN or password
     * (its code says which), not a lost session. The client header is required of
     * requests without a token, as the CSRF rule for the picker.
     */
    suspend fun switchProfile(request: SwitchRequest): LoginResponse {
        val call = post("/api/v1/auth/switch", request, SwitchRequest.serializer()).newBuilder().header("X-VCRX-Client", clientName).build()
        return send(call, LoginResponse.serializer(), authRoute = false)
    }

    /** A TV asks to pair with a phone: a code to show, and a device code to poll with. */
    suspend fun pairStart(request: PairStartRequest): PairStartResponse =
        send(post("/api/v1/pair", request, PairStartRequest.serializer()), PairStartResponse.serializer(), authRoute = false)

    /** Whether a phone approved this TV yet; approved, the answer carries its session once. */
    suspend fun pairPoll(request: PairPollRequest): PairPollResponse =
        send(post("/api/v1/pair/poll", request, PairPollRequest.serializer()), PairPollResponse.serializer(), authRoute = false)

    /** Spends an invite and signs in as the invited device. A 401 is an invite that is not valid, not a lost session. */
    suspend fun redeemInvite(request: RedeemRequest): LoginResponse =
        send(post("/api/v1/invites/redeem", request, RedeemRequest.serializer()), LoginResponse.serializer(), authRoute = false)

    suspend fun logout() {
        send<Unit>(Request.Builder().url(url("/api/v1/auth/logout")).post(EMPTY_BODY).build(), null, authRoute = true)
    }

    suspend fun me(): User = get("/api/v1/me", User.serializer())

    suspend fun home(): List<HomeRow> = get("/api/v1/home", HomeResponse.serializer()).rows

    /** A Home row's See all: the same row with up to 100 titles. */
    suspend fun homeRow(rowId: String): HomeRow {
        val url = url("/api/v1/rows").newBuilder().addPathSegment(rowId).build()
        return send(Request.Builder().url(url).build(), HomeRow.serializer())
    }

    suspend fun libraries(): List<Library> = get("/api/v1/libraries", LibrariesResponse.serializer()).libraries

    suspend fun libraryItems(libraryId: Long, sort: String, order: String, limit: Int, offset: Int, genre: String? = null): ItemPage {
        val url = url("/api/v1/libraries/$libraryId/items").newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("order", order)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
            .apply { if (genre != null) addQueryParameter("genre", genre) }
            .build()
        return send(Request.Builder().url(url).build(), ItemPage.serializer())
    }

    /** The library's genres and decades with counts, for genre= on [libraryItems]. */
    suspend fun libraryFilters(libraryId: Long): LibraryFilters =
        get("/api/v1/libraries/$libraryId/filters", LibraryFilters.serializer())

    suspend fun search(query: String, limit: Int = 60): List<Item> {
        val url = url("/api/v1/search").newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", limit.toString())
            .build()
        return send(Request.Builder().url(url).build(), ItemsResponse.serializer()).items
    }

    suspend fun item(itemId: Long): Item = get("/api/v1/items/$itemId", Item.serializer())

    /** What is playing now on every device. Admin only, from the LAN. */
    suspend fun nowPlaying(): NowPlaying = get("/api/v1/admin/activity/now", NowPlaying.serializer())

    /** Stops someone's stream; [message] is shown to the viewer. */
    suspend fun terminate(sessionId: String, message: String) {
        send<Unit>(post("/api/v1/admin/activity/sessions/$sessionId/terminate", TerminateRequest(message), TerminateRequest.serializer()), null)
    }

    /** A library's collections, members not included. */
    suspend fun libraryCollections(libraryId: Long): List<CollectionInfo> =
        get("/api/v1/libraries/$libraryId/collections", CollectionsResponse.serializer()).collections

    /** A collection, such as a film series, and its titles in order: the first [limit] of them when given. */
    suspend fun collection(collectionId: Long, limit: Int? = null): CollectionResponse {
        val url = url("/api/v1/collections/$collectionId").newBuilder()
            .apply { if (limit != null) addQueryParameter("limit", limit.toString()) }
            .build()
        return send(Request.Builder().url(url).build(), CollectionResponse.serializer())
    }

    suspend fun children(itemId: Long): List<Item> = get("/api/v1/items/$itemId/children", ItemsResponse.serializer()).items

    suspend fun setWatched(itemId: Long, played: Boolean) {
        val body = json.encodeToString(SetWatchedRequest.serializer(), SetWatchedRequest(played)).toRequestBody(JSON)
        send<Unit>(Request.Builder().url(url("/api/v1/items/$itemId/watched")).put(body).build(), null)
    }

    /** Forgets the resume point, which takes the title off Continue Watching. */
    suspend fun clearProgress(itemId: Long) {
        send<Unit>(Request.Builder().url(url("/api/v1/items/$itemId/progress")).delete().build(), null)
    }

    /** The user's Skip intro choice, for the Settings screen. */
    suspend fun playbackSettings(): PlaybackSettings = get("/api/v1/me/playback-settings", PlaybackSettings.serializer())

    suspend fun setPlaybackSettings(settings: PlaybackSettings): PlaybackSettings {
        val body = json.encodeToString(PlaybackSettings.serializer(), settings).toRequestBody(JSON)
        return send(Request.Builder().url(url("/api/v1/me/playback-settings")).put(body).build(), PlaybackSettings.serializer())
    }

    /** Saves the Before a movie settings sent and nothing else (Skip intro stays as it is). */
    suspend fun setBeforeMovie(settings: BeforeMovieSettings): PlaybackSettings {
        val body = json.encodeToString(BeforeMovieSettings.serializer(), settings).toRequestBody(JSON)
        return send(Request.Builder().url(url("/api/v1/me/playback-settings")).put(body).build(), PlaybackSettings.serializer())
    }

    /** What the profile's Before a movie settings play ahead of this item; empty for most. */
    suspend fun before(itemId: Long): BeforeResponse = get("/api/v1/items/$itemId/before", BeforeResponse.serializer())

    /** IPTV channels the user may watch, with what is on now and next. */
    suspend fun liveChannels(): List<LiveChannel> = liveLineup().channels

    /** The channels with the providers they come from, for the live player. */
    suspend fun liveLineup(): LiveChannelsResponse = get("/api/v1/live/channels", LiveChannelsResponse.serializer())

    /**
     * The programmes of [channelIds] (at most 100) that overlap [from, to), at
     * most a day, in Unix milliseconds. A server before the channels parameter
     * answers with every channel.
     */
    suspend fun liveGuide(channelIds: List<Long>, from: Long, to: Long): LiveGuideResponse =
        get("/api/v1/live/guide?from=$from&to=$to&channels=${channelIds.joinToString(",")}", LiveGuideResponse.serializer())

    /** Starts the channel's pull on the server, or joins it; the playlist to play. */
    suspend fun liveWatch(channelId: Long, small: Boolean = false): LiveWatch {
        // small: split-screen size (960x540, 30 fps), for a TV's second picture.
        val path = "/api/v1/live/channels/$channelId/watch" + if (small) "?size=small" else ""
        return send(Request.Builder().url(url(path)).post(EMPTY_BODY).build(), LiveWatch.serializer())
    }

    /**
     * Tells the server this viewer has left the channel, so a pull nobody is
     * watching stops at once rather than holding a stream for a minute.
     */
    suspend fun liveLeave(channelId: Long, run: String) {
        send<Unit>(Request.Builder().url(url("/api/v1/live/channels/$channelId/hls/$run/leave")).post(EMPTY_BODY).build(), null)
    }

    fun liveLogoUrl(channelId: Long): String? = absoluteUrl("/api/v1/live/channels/$channelId/logo")

    /** The artwork of the programme starting at [start] on the channel, fetched through the server. */
    fun liveArtUrl(channelId: Long, start: Long): String? = absoluteUrl("/api/v1/live/channels/$channelId/art?start=$start")

    /** The user's favourite channels, in channel order (no now and next). */
    suspend fun liveFavourites(): List<LiveChannel> = get("/api/v1/live/favourites", LiveChannelsResponse.serializer()).channels

    /** The channels the user started watching last, newest first; the server records them as they start. */
    suspend fun liveRecent(): List<LiveChannel> = get("/api/v1/live/recent", LiveChannelsResponse.serializer()).channels

    /** Adds the channel to the user's favourites ([on]) or takes it off. */
    suspend fun setLiveFavourite(channelId: Long, on: Boolean) {
        val request = Request.Builder().url(url("/api/v1/live/channels/$channelId/favourite"))
        send<Unit>((if (on) request.put(EMPTY_BODY) else request.delete()).build(), null)
    }

    /**
     * Opens a playback session; with [peerId], on a friend's server, which this
     * server relays. Its events are sent under that friend from then on.
     */
    suspend fun startPlayback(request: PlaybackRequest, peerId: Long? = null): PlaybackSession {
        val session = send(post("${apiBase(peerId)}/playback/sessions", request, PlaybackRequest.serializer()), PlaybackSession.serializer())
        if (peerId != null) friendSessions[session.sessionId] = peerId
        return session
    }

    /** [peerId]: the friend's server the session is on; the sender keeps it for a stop sent later. */
    suspend fun postEvent(sessionId: String, event: PlaybackEvent, peerId: Long? = friendSessions[sessionId]) {
        val base = apiBase(peerId)
        send<Unit>(post("$base/playback/sessions/$sessionId/events", event, PlaybackEvent.serializer()), null)
    }

    /** The friend's server a session was started on, or null for this server's own. */
    fun peerOf(sessionId: String): Long? = friendSessions[sessionId]

    /** Sessions open on friends' servers, by session id. */
    private val friendSessions = ConcurrentHashMap<String, Long>()

    private fun apiBase(peerId: Long?): String = if (peerId == null) "/api/v1" else "/api/v1/peers/$peerId"

    /** The newest titles friends' servers share with this viewer, and each server's state. */
    suspend fun peersHome(): PeersHome = get("/api/v1/peers/home", PeersHome.serializer())

    /** A friend's title's page, with only what this viewer may see. */
    suspend fun peerItem(peerId: Long, itemId: Long): Item = get("${apiBase(peerId)}/items/$itemId", Item.serializer())

    suspend fun peerChildren(peerId: Long, itemId: Long): List<Item> =
        get("${apiBase(peerId)}/items/$itemId/children", ItemsResponse.serializer()).items

    /** For a converted session: where a stream asked for at [positionMs] starts, and its URL. */
    suspend fun convertedStart(seekPath: String, positionMs: Long): ConvertedStart {
        val url = url(seekPath).newBuilder().setQueryParameter("position_ms", positionMs.coerceAtLeast(0).toString()).build()
        return send(Request.Builder().url(url).build(), ConvertedStart.serializer())
    }

    /**
     * A subtitle file. An embedded track answers 202 while the server reads every text
     * track out of the media file in one pass, which takes minutes on a large file.
     */
    suspend fun subtitle(path: String): SubtitleAnswer {
        val answer = exchange(Request.Builder().url(url(path)).build())
        return when (answer.status) {
            200 -> SubtitleAnswer.Ready(answer.body)
            202 -> SubtitleAnswer.Preparing(answer.retryAfter)
            else -> {
                val error = httpError(answer.status, answer.body.toString(Charsets.UTF_8), json)
                if (error is ApiException.Unauthorized) unauthorized(error, answer.authorization)
                throw error
            }
        }
    }

    /**
     * Downloads [bytes] from the speed test route and discards them. Returns the bytes
     * read and the milliseconds from the request to the last byte.
     */
    suspend fun speedTest(bytes: Long): Pair<Long, Long> {
        val request = Request.Builder().url(url("/api/v1/speedtest").newBuilder().setQueryParameter("bytes", bytes.toString()).build()).build()
        val started = System.nanoTime()
        return stream(request) { source ->
            val buffer = Buffer()
            var total = 0L
            while (true) {
                val read = source.read(buffer, 64 * 1024)
                if (read < 0) break
                total += read
                buffer.clear()
            }
            total to (System.nanoTime() - started) / 1_000_000
        }
    }

    /** Runs [request] and hands the body to [read] on the IO dispatcher as it arrives, for answers too large to hold. */
    internal suspend fun <T> stream(request: Request, read: (BufferedSource) -> T): T = try {
        withContext(Dispatchers.IO) {
            client.newCall(request).read { response ->
                if (!response.isSuccessful) {
                    val error = httpError(response.code, response.body.string(), json)
                    if (error is ApiException.Unauthorized) unauthorized(error, response.request.header("Authorization"))
                    throw error
                }
                read(response.body.source())
            }
        }
    } catch (e: IOException) {
        throw unreachable(e)
    }

    /**
     * Absolute artwork URL; the server answers 404 when there is none and the card draws
     * a placeholder. [peerId]: the title is on that friend's server.
     */
    fun artworkUrl(itemId: Long, kind: String, width: Int, peerId: Long? = null): String? =
        baseUrl()?.let { ServerAddress.resolve(it, "${apiBase(peerId)}/items/$itemId/artwork/$kind?width=$width")?.toString() }

    /** Absolute URL of an actor's headshot on [itemId]'s cast; 404 when there is none. */
    fun castPhotoUrl(itemId: Long, personId: Long): String? =
        baseUrl()?.let { ServerAddress.resolve(it, "/api/v1/items/$itemId/cast/$personId/photo")?.toString() }

    /** Resolves a path from the server, such as stream.url, against the base URL. */
    fun absoluteUrl(path: String): String? =
        baseUrl()?.let { ServerAddress.resolve(it, path)?.toString() }

    internal fun url(path: String): HttpUrl {
        val base = baseUrl() ?: throw ApiException.BadResponse("No server is configured.")
        return ServerAddress.resolve(base, path) ?: throw ApiException.BadResponse("The server address is not valid.")
    }

    internal suspend fun <T> get(path: String, serializer: KSerializer<T>): T =
        send(Request.Builder().url(url(path)).build(), serializer)

    internal fun <B> post(path: String, body: B, serializer: KSerializer<B>): Request =
        Request.Builder().url(url(path)).post(json.encodeToString(serializer, body).toRequestBody(JSON)).build()

    internal fun <B> put(path: String, body: B, serializer: KSerializer<B>): Request =
        Request.Builder().url(url(path)).put(json.encodeToString(serializer, body).toRequestBody(JSON)).build()

    /** Runs [request] and returns the answer's raw bytes, for the routes that are not JSON (an OPML export). */
    internal suspend fun bytes(request: Request): ByteArray {
        val answer = exchange(request)
        if (answer.status !in 200..299) {
            val error = httpError(answer.status, answer.body.toString(Charsets.UTF_8), json)
            if (error is ApiException.Unauthorized) unauthorized(error, answer.authorization)
            throw error
        }
        return answer.body
    }

    /**
     * One of the server's event streams, read until it ends (then the flow completes)
     * or fails. The server sends something every ten seconds, so thirty of silence is a
     * dead connection. Cancelling the collector closes it at once.
     */
    internal fun events(path: String): Flow<ServerEvent> = channelFlow {
        val call = client.newBuilder().readTimeout(30, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(url(path)).header("Accept", "text/event-stream").build())
        // A blocked read hears nothing of a cancelled coroutine; closing the call ends it.
        val closer = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.await().use { response ->
                if (!response.isSuccessful) {
                    val error = httpError(response.code, response.body.string(), json)
                    if (error is ApiException.Unauthorized) unauthorized(error, response.request.header("Authorization"))
                    throw error
                }
                val source = response.body.source()
                var name = ""
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (line.startsWith("event: ")) name = line.substring(7)
                    else if (line.startsWith("data: ")) send(ServerEvent(name, line.substring(6)))
                }
            }
        } catch (e: IOException) {
            throw unreachable(e)
        } finally {
            closer.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private class Exchange(val status: Int, val body: ByteArray, val retryAfter: Int?, val authorization: String?)

    /** Runs the call and returns the raw answer, for the routes that are not JSON. */
    private suspend fun exchange(request: Request): Exchange = try {
        withContext(Dispatchers.IO) {
            client.newCall(request).read { response ->
                Exchange(
                    response.code,
                    response.body.bytes(),
                    response.header("Retry-After")?.trim()?.toIntOrNull(),
                    response.request.header("Authorization"),
                )
            }
        }
    } catch (e: IOException) {
        throw unreachable(e)
    }

    /**
     * Signs out only when the 401 answered the token the app holds now. A request
     * still in flight when the viewer switched profile carries the old session's
     * token, which the server ended with the switch; its 401 must not end the new one.
     */
    private fun unauthorized(error: ApiException.Unauthorized, authorization: String?) {
        if (SessionToken.answersCurrent(authorization, currentToken())) onUnauthorized(error)
    }

    /**
     * Runs the call and decodes the body with [serializer], or ignores it when null.
     * A 401 outside the login routes means the session is gone, so the app returns
     * to the Login screen, or for a lent tape that came back to "Be kind, rewind.",
     * through [onUnauthorized]. The body is read on the IO
     * dispatcher: callers are often on Main, and a body larger than OkHttp's first
     * buffer is still on the socket.
     */
    internal suspend fun <T> send(request: Request, serializer: KSerializer<T>?, authRoute: Boolean = true, only: Int? = null): T {
        val (status, body, authorization) = try {
            withContext(Dispatchers.IO) {
                client.newCall(request).read { response ->
                    Triple(response.code, response.body.string(), response.request.header("Authorization"))
                }
            }
        } catch (e: IOException) {
            throw unreachable(e)
        }
        if (status !in 200..299) {
            val error = httpError(status, body, json)
            if (error is ApiException.Unauthorized && authRoute) unauthorized(error, authorization)
            throw error
        }
        if (only != null && status != only) throw ApiException.BadResponse("The server did not say whether it was done.")
        @Suppress("UNCHECKED_CAST")
        if (serializer == null) return Unit as T
        return try {
            json.decodeFromString(serializer, body)
        } catch (e: SerializationException) {
            throw ApiException.BadResponse("The server sent a response this app cannot read.", e)
        } catch (e: IllegalArgumentException) {
            throw ApiException.BadResponse("The server sent a response this app cannot read.", e)
        }
    }

    internal companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)
    }
}

/** One event of a server event stream; [data] is JSON. */
internal data class ServerEvent(val name: String, val data: String)

/** One answer from a subtitle URL. */
sealed interface SubtitleAnswer {
    class Ready(val bytes: ByteArray) : SubtitleAnswer

    /** 202: still reading the track out of the file; ask again after [retryAfterSeconds]. */
    data class Preparing(val retryAfterSeconds: Int?) : SubtitleAnswer
}

/** Suspends until the call completes, cancelling it if the coroutine is cancelled. */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }

            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }
        },
    )
}

/**
 * Waits for the answer and hands it to [block], which reads the body on this thread.
 * That read blocks and knows nothing of coroutines, so a cancel or a time limit
 * closes the call under it: a server that sends a few bytes at a time holds nobody.
 */
private suspend fun <T> Call.read(block: (Response) -> T): T {
    val response = await()
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        continuation.resumeWith(runCatching { response.use(block) })
    }
}

/** Which session a 401 was about, from the Authorization header the request went out with. */
internal object SessionToken {
    /**
     * True when [authorization] carried [current], or when neither exists (a request
     * sent signed out, answered while still signed out). False for a token that was
     * replaced or cleared after the request left.
     */
    fun answersCurrent(authorization: String?, current: String?): Boolean =
        authorization == current?.let { "Bearer $it" }
}
