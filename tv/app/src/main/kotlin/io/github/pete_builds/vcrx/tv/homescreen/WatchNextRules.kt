package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.Item

/** One Continue Watching title as the home screen's Watch Next row holds it. */
data class Card(
    /** Server, user and item: see [WatchNextRules.key]. */
    val key: String,
    val userId: Long,
    val itemId: Long,
    val episode: Boolean,
    val title: String,
    val episodeTitle: String?,
    val season: Int?,
    val number: Int?,
    val positionMs: Long,
    val durationMs: Long?,
    /** When this person last played it; 0 for a next episode or film not started. */
    val lastPlayedAt: Long,
    /** Orders the row on the home screen, newest first. */
    val engagedAt: Long,
    /** The server artwork to show: thumb, backdrop or poster; null when it has none. */
    val art: String?,
) {
    /** Changes when anything the row shows changes, so an unchanged title is not written again. */
    val print: String
        get() = RoomRules.tag(listOf(title, episodeTitle, season, number, positionMs, durationMs, engagedAt, art).joinToString("\u0000"))
}

/** A row of ours already on the home screen. */
data class Published(
    val rowId: Long,
    val key: String,
    /** False once the person removed the card on the home screen. */
    val shown: Boolean,
    val print: String,
    val engagedAt: Long,
    /** The name of the picture file behind it, if it has one. */
    val picture: String?,
    /** Which server artwork that picture is, as [Card.art]. */
    val art: String?,
)

/** What to write to the home screen. [dismissed] is the new memory of removed cards. */
data class Plan(
    val insert: List<Card>,
    val update: List<Pair<Published, Card>>,
    val delete: List<Published>,
    val dismissed: Map<String, Long>,
)

/** What goes on the home screen and what comes off it. Pure, so it is unit tested. */
object WatchNextRules {
    fun key(server: String, userId: Long, itemId: Long) = "$server:$userId:$itemId"

    /**
     * The cards for Home's Continue Watching [row], in its order. A title with no
     * time of its own (the next episode of a show) sits just under the one
     * before it, and keeps the time it was first published with ([published]).
     */
    fun cards(row: List<Item>, server: String, userId: Long, published: List<Published>, now: Long): List<Card> {
        val before = published.associate { it.key to it.engagedAt }
        var above = Long.MAX_VALUE
        return row.filter { it.kind == "movie" || it.kind == "episode" }.distinctBy { it.id }.map { item ->
            val key = key(server, userId, item.id)
            val played = item.watch?.lastPlayedAt ?: 0
            // A title not started is placed by the row's order, not by an old play.
            val started = (item.watch?.positionMs ?: 0) > 0
            val engaged = when {
                started && played > 0 -> played
                above == Long.MAX_VALUE -> before[key] ?: now
                else -> minOf(before[key] ?: Long.MAX_VALUE, above - 1)
            }
            above = engaged
            val episode = item.kind == "episode"
            Card(
                key = key,
                userId = userId,
                itemId = item.id,
                episode = episode,
                title = if (episode) item.showTitle ?: item.title else item.title,
                episodeTitle = if (episode) item.title else null,
                season = item.seasonNumber,
                number = item.episodeNumber,
                positionMs = item.watch?.positionMs ?: 0,
                durationMs = item.watch?.durationMs ?: item.runtimeMs,
                lastPlayedAt = played,
                engagedAt = engaged,
                art = art(item),
            )
        }
    }

    private fun art(item: Item): String? = when {
        item.kind == "episode" && item.hasThumb -> "thumb"
        item.hasBackdrop -> "backdrop"
        item.hasPoster -> "poster"
        else -> null
    }

    /**
     * Makes the rows [published] match [cards]. A card the person removed on the
     * home screen stays away until they play that title again, which shows as a
     * play newer than the card they removed.
     */
    fun plan(cards: List<Card>, published: List<Published>, dismissed: Map<String, Long>): Plan {
        val wanted = cards.associateBy { it.key }
        val memory = HashMap(dismissed)
        val delete = ArrayList<Published>()
        val rows = HashMap<String, Published>()
        for (row in published) {
            if (!row.shown) memory[row.key] = maxOf(row.engagedAt, memory[row.key] ?: 0)
            if (row.key !in wanted || row.key in rows) delete += row else rows[row.key] = row
        }
        val insert = ArrayList<Card>()
        val update = ArrayList<Pair<Published, Card>>()
        for (card in cards) {
            val row = rows[card.key]
            val removedAt = memory[card.key]
            if (removedAt != null) {
                if (card.lastPlayedAt <= removedAt) continue
                memory.remove(card.key)
                // The hidden row cannot be shown again, only replaced.
                if (row != null && !row.shown) {
                    delete += row
                    insert += card
                    continue
                }
            }
            when {
                row == null -> insert += card
                row.print != card.print || needsPicture(row, card) -> update += row to card
            }
        }
        return Plan(insert, update, delete, memory)
    }

    /** Whether the picture behind [row] has to be fetched: none yet, or another artwork now. */
    fun needsPicture(row: Published, card: Card): Boolean = card.art != null && (row.picture == null || row.art != card.art)

    /**
     * Which artwork is behind the row after it is written: the card's when its
     * picture was [fetched], else what the row already holds, so a fetch that
     * failed is tried again.
     */
    fun heldArt(row: Published?, card: Card, fetched: Boolean): String? = when {
        card.art == null -> null
        fetched -> card.art
        else -> row?.picture?.let { row.art }
    }

    /** What is remembered about removed cards when the whole row is taken down. */
    fun keepDismissals(published: List<Published>, dismissed: Map<String, Long>): Map<String, Long> =
        plan(emptyList(), published, dismissed).dismissed
}
