package io.github.pete_builds.vcrx.picks

import io.github.pete_builds.vcrx.net.Pick
import io.github.pete_builds.vcrx.net.PicksOptions
import io.github.pete_builds.vcrx.net.PicksRequest

/** One question of "What should we watch?": its answers, and how each changes what is asked. */
class PicksQuestion(val title: String, val answers: List<PicksChoice>)

class PicksChoice(val label: String, private val chosen: (PicksRequest) -> Boolean, val choose: (PicksRequest) -> PicksRequest) {
    fun isIn(want: PicksRequest): Boolean = chosen(want)
}

object PicksChoices {
    private fun <T> question(title: String, get: (PicksRequest) -> T, set: PicksRequest.(T) -> PicksRequest, vararg answers: Pair<T, String>) =
        PicksQuestion(title, answers.map { (value, label) -> PicksChoice(label, { get(it) == value }, { it.set(value) }) })

    private val mood = question(
        "Mood", { if (it.mood == SURPRISE) "" else it.mood }, { copy(mood = it) },
        "" to "Any mood", "funny" to "Funny", "relaxing" to "Relaxing", "exciting" to "Exciting", "emotional" to "Emotional",
        "suspenseful" to "Suspenseful", "thought_provoking" to "Thought-provoking", "nostalgic" to "Nostalgic",
    )
    private val audience = question(
        "Who is it for?", { it.audience }, { copy(audience = it) },
        "" to "Anyone", "solo" to "Just me", "two" to "Two people", "family" to "Family", "friends" to "Friends", "kids" to "Kids",
    )
    private val time = question(
        "Time", { it.maxMinutes }, { copy(maxMinutes = it) },
        0 to "Any length", 30 to "Under 30 min", 60 to "Under 60 min", 90 to "Under 90 min", 120 to "Under 2 hours",
    )
    private val kind = question(
        "Movies or TV", { it.kind }, { copy(kind = it) },
        "" to "Movies and TV", "movie" to "Movies", "episode" to "TV episodes",
    )
    private val seen = question(
        "Watched before", { it.seen }, { copy(seen = it) },
        "" to "Seen or not", "unwatched" to "Not watched by me", "again" to "Watch again",
    )
    private val rating = question(
        "Lowest rating", { it.minRating }, { copy(minRating = it) },
        0.0 to "Any rating", 6.0 to "6 or higher", 7.0 to "7 or higher", 8.0 to "8 or higher",
    )
    private val recent = question(
        "Watched in the last 30 days", { it.hideRecent }, { copy(hideRecent = it) },
        true to "Leave out", false to "Include",
    )
    private val started = question(
        "Series and shows I started", { it.unfinished }, { copy(unfinished = it) },
        false to "Anything", true to "Continue one",
    )

    /** The questions on the page as it opens. */
    val main = listOf(mood, audience, time)

    /** The ones under More choices; genres and decades are the library's own. */
    fun more(options: PicksOptions): List<PicksQuestion> = listOf(
        kind, seen,
        question("Genre", { it.genre }, { copy(genre = it) }, "" to "Any genre", *options.genres.map { it to it }.toTypedArray()),
        question("Decade", { it.decade }, { copy(decade = it) }, 0 to "Any year", *options.decades.map { it to "${it}s" }.toTypedArray()),
        rating, recent, started,
    )

    /** What was asked, in the words of the choices, leaving out what was left as it was. */
    fun summary(want: PicksRequest, options: PicksOptions): String {
        val asked = (main + more(options)).mapNotNull { q -> q.answers.drop(1).firstOrNull { it.isIn(want) }?.label }
        val names = options.people.filter { it.id in want.with }.joinToString(", ") { it.name }
        return (listOfNotNull("Surprise me".takeIf { want.mood == SURPRISE }, "With $names".takeIf { names.isNotEmpty() }) + asked)
            .joinToString(" · ").ifEmpty { "Anything" }
    }

    /** The year, rating, length and genres line of a pick; for a show, its episode's rating and length. */
    fun facts(pick: Pick): List<String> {
        val play = pick.episode ?: pick.item
        return listOfNotNull(
            pick.item.year?.toString(),
            pick.contentRating,
            play.runtimeMs?.let { "${(it + 59_999) / 60_000} min" }, // up, as in the server's reasons
            pick.genres.take(3).joinToString(", "),
        ).filter { it.isNotBlank() }
    }

    const val SURPRISE = "surprise"
}

/** Playing goes on from where this profile stopped. */
val Pick.resumes: Boolean get() = (episode ?: item).watch?.let { it.positionMs > 0 && !it.played } == true
