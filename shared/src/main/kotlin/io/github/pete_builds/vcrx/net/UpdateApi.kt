package io.github.pete_builds.vcrx.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Request
import okio.BufferedSource

/** What the server knows about updates for one app. */
@Serializable
data class AppUpdate(
    @SerialName("server_version") val serverVersion: String = "",
    @SerialName("api_version") val apiVersion: Int = 0,
    /** False when the admin has not turned on update checks; an [app] can still come from the server's folder. */
    @SerialName("checks_on") val checksOn: Boolean = false,
    /** Unix milliseconds, 0 for never. */
    @SerialName("last_checked") val lastChecked: Long = 0,
    val app: AppFile? = null,
)

/** The newest app file the server has. It may be older than the app that asks. */
@Serializable
data class AppFile(
    val version: String,
    val size: Long,
    val sha256: String,
    /** The release notes: text from the internet, shown as plain text only. */
    val notes: String = "",
    val url: String,
)

/** The update for [platform], "tv" or "phone". Null from a server too old to offer any. */
suspend fun ServerApi.appUpdate(platform: String): AppUpdate? = try {
    get("/api/v1/app-update?platform=$platform", AppUpdate.serializer())
} catch (e: ApiException.Http) {
    if (e.status == 404) null else throw e
}

/** Hands [file]'s bytes to [read] as they arrive. */
internal suspend fun <T> ServerApi.appFile(file: AppFile, read: suspend (BufferedSource) -> T): T =
    stream(Request.Builder().url(url(file.url)).build(), read)
