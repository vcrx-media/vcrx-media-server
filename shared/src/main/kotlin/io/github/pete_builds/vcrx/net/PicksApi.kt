package io.github.pete_builds.vcrx.net

import kotlinx.coroutines.Job
import okhttp3.Request

/** What can be chosen. A 404 is an older server, which has no picks. */
suspend fun ServerApi.picksOptions(): PicksOptions = get("/api/v1/picks/options", PicksOptions.serializer())

suspend fun ServerApi.picks(request: PicksRequest): PicksAnswer =
    send(post("/api/v1/picks", request, PicksRequest.serializer()), PicksAnswer.serializer())

suspend fun ServerApi.dismissedPicks(): List<Item> = get("/api/v1/picks/dismissed", ItemsResponse.serializer()).items

/** Keeps a title out of this profile's picks, or takes that back. */
suspend fun ServerApi.setPickDismissed(itemId: Long, on: Boolean) {
    val request = Request.Builder().url(url("/api/v1/picks/dismissed/$itemId"))
    send<Unit>((if (on) request.put(ServerApi.EMPTY_BODY) else request.delete()).build(), null)
}

/** Changes of sharing on their way. They outlive the page they were made on, so every page shares them. */
internal class SharingChanges {
    var last: Job? = null
    var presses = 0
}

/** Lets others in the household include this profile in their picks, or stops it. */
suspend fun ServerApi.setSharedPicks(shared: Boolean) {
    send<Unit>(put("/api/v1/me/shared-picks", SharedPicksRequest(shared), SharedPicksRequest.serializer()), null)
}
