package io.github.pete_builds.vcrx.net

/**
 * The server's new list, with the objects already on screen in [shown] kept for
 * every title that did not change. Each answer is decoded into new objects, and
 * Compose draws a card again when it is handed another [Item], however equal: it
 * compares a class that holds lists by identity. So without this, one film's
 * progress would redraw every card.
 */
fun List<Item>.keeping(shown: List<Item>): List<Item> {
    val old = shown.associateBy { it.id }
    return map { item -> old[item.id]?.takeIf { it == item } ?: item }
}

/** As [keeping], for each row of a page. */
fun List<HomeRow>.keepingRows(shown: List<HomeRow>): List<HomeRow> {
    val old = shown.associateBy { it.id }
    return map { row ->
        val was = old[row.id] ?: return@map row
        if (was == row) was else row.copy(items = row.items.keeping(was.items))
    }
}
