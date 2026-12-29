package io.github.pete_builds.vcrx.net

import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

// The audiobook routes, as extensions so the audiobook screens live in their
// own files. Same transport, errors and 401 handling as every other call.

/** [facets]: also send the library's author and series lists, which the server counts for each answer. */
suspend fun ServerApi.audiobooks(libraryId: Long, sort: String = "title", limit: Int = 500, offset: Int = 0, facets: Boolean = true): AudiobookPage {
    val without = if (facets) "" else "&facets=0"
    return get("/api/v1/audiobooks/libraries/$libraryId/books?sort=$sort&limit=$limit&offset=$offset$without", AudiobookPage.serializer())
}

/** Every book of the library: the server gives at most 500 at a time. Only the books, so it asks without the author and series lists. */
suspend fun ServerApi.allAudiobooks(libraryId: Long, sort: String = "title", keepRead: Boolean = false): List<AudiobookBook> =
    allPages({ it.id }, keepRead) { offset -> audiobooks(libraryId, sort, offset = offset, facets = false).let { it.books to it.total } }

/**
 * A library's books by one author or in one series, as many as a dashboard row holds.
 * The row has the library's author and series lists already, so it asks without them
 * (facets=0, #180): otherwise each row recounted and resent the whole library's lists.
 */
suspend fun ServerApi.audiobooksBy(libraryId: Long, author: String? = null, series: String? = null, sort: String = "title", limit: Int = 20): AudiobookPage {
    val u = url("/api/v1/audiobooks/libraries/$libraryId/books").newBuilder()
        .addQueryParameter("sort", sort)
        .addQueryParameter("limit", limit.toString())
        .addQueryParameter("facets", "0")
        .apply {
            author?.let { addQueryParameter("author", it) }
            series?.let { addQueryParameter("series", it) }
        }
        .build()
    return send(Request.Builder().url(u).build(), AudiobookPage.serializer())
}

/** Books in progress; empty from a server without audiobooks, which answers 404. */
suspend fun ServerApi.audiobooksInProgress(): List<AudiobookBook> = try {
    get("/api/v1/audiobooks/continue", AudiobookContinue.serializer()).books
} catch (e: ApiException.Http) {
    if (e.status == 404) emptyList() else throw e
}

suspend fun ServerApi.audiobook(bookId: Long): AudiobookDetail =
    get("/api/v1/audiobooks/books/$bookId", AudiobookDetail.serializer())

suspend fun ServerApi.audiobookQueue(bookId: Long, capabilities: Capabilities): AudiobookQueue =
    send(post("/api/v1/audiobooks/books/$bookId/queue", AudiobookQueueRequest(capabilities), AudiobookQueueRequest.serializer()), AudiobookQueue.serializer())

suspend fun ServerApi.audiobookListen(fileId: Long, capabilities: Capabilities): AudiobookListen =
    send(post("/api/v1/audiobooks/files/$fileId/sessions", AudiobookListenRequest(capabilities), AudiobookListenRequest.serializer()), AudiobookListen.serializer())

suspend fun ServerApi.saveAudiobookProgress(bookId: Long, positionS: Double, finished: Boolean? = null): AudiobookProgress =
    send(put("/api/v1/audiobooks/books/$bookId/progress", AudiobookProgressRequest(positionS, finished), AudiobookProgressRequest.serializer()), AudiobookProgress.serializer())

/** Marks a book finished, or not; either way the next listen starts from the beginning. */
suspend fun ServerApi.setAudiobookFinished(bookId: Long, finished: Boolean): AudiobookProgress {
    val b = Request.Builder().url(url("/api/v1/audiobooks/books/$bookId/finished"))
    val request = if (finished) b.post(ByteArray(0).toRequestBody(null)).build() else b.delete().build()
    return send(request, AudiobookProgress.serializer())
}

fun ServerApi.audiobookCoverUrl(bookId: Long, width: Int): String? = absoluteUrl("/api/v1/audiobooks/books/$bookId/cover?width=$width")
