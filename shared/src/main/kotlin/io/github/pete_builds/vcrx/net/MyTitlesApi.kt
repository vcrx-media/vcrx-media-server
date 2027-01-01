package io.github.pete_builds.vcrx.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Request

// What a person keeps about titles: a watchlist, their own ratings and the lists they
// name; and finding subtitles online for a file.

/** One of the person's lists. [hasItem]: the title asked about is in it. */
@Serializable
data class UserList(
    val id: Long,
    val name: String,
    @SerialName("item_count") val itemCount: Int = 0,
    @SerialName("has_item") val hasItem: Boolean = false,
)

@Serializable
internal data class UserListsResponse(val lists: List<UserList> = emptyList())

@Serializable
internal data class CreateListRequest(val name: String, @SerialName("item_id") val itemId: Long)

@Serializable
internal data class RatingRequest(val rating: Int)

/** A subtitle file OpenSubtitles has. */
@Serializable
data class SubtitleHit(
    @SerialName("file_id") val fileId: Long,
    val language: String? = null,
    @SerialName("language_code") val languageCode: String = "",
    val release: String = "",
    @SerialName("file_name") val fileName: String = "",
    @SerialName("hearing_impaired") val hearingImpaired: Boolean = false,
    @SerialName("hash_match") val hashMatch: Boolean = false,
)

@Serializable
data class SubtitleSearch(val results: List<SubtitleHit> = emptyList(), @SerialName("can_download") val canDownload: Boolean = false)

@Serializable
internal data class SubtitleDownload(val subtitle: DownloadedSubtitle)

@Serializable
internal data class DownloadedSubtitle(@SerialName("stream_id") val trackId: Long)

@Serializable
internal data class DownloadSubtitleRequest(@SerialName("file_id") val fileId: Long)

private suspend fun ServerApi.putOrDelete(path: String, on: Boolean) {
    val request = Request.Builder().url(url(path))
    send<Unit>((if (on) request.put(ServerApi.EMPTY_BODY) else request.delete()).build(), null)
}

suspend fun ServerApi.setWatchlisted(itemId: Long, on: Boolean) = putOrDelete("/api/v1/watchlist/$itemId", on)

/** Saves the person's own rating, out of ten; null clears it. */
suspend fun ServerApi.setRating(itemId: Long, rating: Int?) {
    val path = "/api/v1/items/$itemId/rating"
    if (rating == null) putOrDelete(path, false) else send<Unit>(put(path, RatingRequest(rating), RatingRequest.serializer()), null)
}

/** The person's lists by name, each saying whether [itemId] is in it. */
suspend fun ServerApi.userLists(itemId: Long): List<UserList> = get("/api/v1/lists?item_id=$itemId", UserListsResponse.serializer()).lists

/** Makes a list with [itemId] in it. */
suspend fun ServerApi.createList(name: String, itemId: Long): UserList =
    send(post("/api/v1/lists", CreateListRequest(name, itemId), CreateListRequest.serializer()), UserList.serializer())

suspend fun ServerApi.setInList(listId: Long, itemId: Long, on: Boolean) = putOrDelete("/api/v1/lists/$listId/items/$itemId", on)

suspend fun ServerApi.deleteList(listId: Long) = putOrDelete("/api/v1/lists/$listId", false)

suspend fun ServerApi.searchSubtitles(versionId: Long): SubtitleSearch =
    get("/api/v1/versions/$versionId/subtitles/search", SubtitleSearch.serializer())

/** Downloads a subtitle the search found. Answers with the id of the track the title then has. */
suspend fun ServerApi.downloadSubtitle(versionId: Long, hit: SubtitleHit): Long = send(
    post("/api/v1/versions/$versionId/subtitles/download", DownloadSubtitleRequest(hit.fileId), DownloadSubtitleRequest.serializer()),
    SubtitleDownload.serializer(),
).subtitle.trackId
