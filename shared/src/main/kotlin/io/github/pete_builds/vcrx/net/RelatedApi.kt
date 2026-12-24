package io.github.pete_builds.vcrx.net

/**
 * The Related row of a movie's or a show's page: titles in the library like
 * this one. The page never depends on it, so any failure, an older server
 * without the route included, is no row.
 */
suspend fun ServerApi.relatedItems(itemId: Long): List<Item> = try {
    get("/api/v1/items/$itemId/related", ItemsResponse.serializer()).items
} catch (_: ApiException) {
    emptyList()
}
