// Wire types for "What should we watch?" in server/api/openapi.yaml.
package io.github.pete_builds.vcrx.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What to ask for; an empty string or 0 is no choice. */
@Serializable
data class PicksRequest(
    val mood: String = "",
    val audience: String = "",
    @SerialName("max_minutes") val maxMinutes: Int = 0,
    val kind: String = "",
    val genre: String = "",
    @SerialName("min_rating") val minRating: Double = 0.0,
    val decade: Int = 0,
    val seen: String = "",
    @SerialName("hide_recent") val hideRecent: Boolean = true,
    val unfinished: Boolean = false,
    /** Other household profiles watching, from [PicksOptions.people]. */
    val with: List<Long> = emptyList(),
    /** Null for a new shuffle; the answer says which seed it used. */
    val seed: Long? = null,
    /** Titles already shown. */
    val exclude: List<Long> = emptyList(),
    /** Set, it asks only which of these picks from before may still show, as they are now; empty asks about none. */
    val only: List<Long>? = null,
)

@Serializable
data class PicksAnswer(
    val seed: Long = 0,
    val picks: List<Pick> = emptyList(),
    /** Choices dropped because nothing fitted them all. */
    val relaxed: List<DroppedChoice> = emptyList(),
    /** Asking again without these would find others. */
    val more: Boolean = false,
    /**
     * Picked by stricter rules than those of the person signed in, such as for
     * kids: nothing may start by itself before or after one of these.
     */
    val restricted: Boolean = true,
    /** Why there are no picks. */
    val empty: String? = null,
    val message: String? = null,
) {
    companion object {
        /** [empty] when every title that fits was shown already. */
        const val RAN_OUT = "ran_out"

        /** [empty] when none of the picks asked about again may show. */
        const val GONE = "gone"
    }
}

@Serializable
data class Pick(
    val item: Item,
    /** For a show, the episode to play. */
    val episode: Item? = null,
    val overview: String = "",
    /** Of the episode, or else of the title. */
    @SerialName("content_rating") val contentRating: String? = null,
    val genres: List<String> = emptyList(),
    val reasons: List<PickReason> = emptyList(),
)

@Serializable
data class PickReason(val text: String)

@Serializable
data class DroppedChoice(val text: String)

@Serializable
data class PicksOptions(
    val genres: List<String> = emptyList(),
    /** First years, newest first. */
    val decades: List<Int> = emptyList(),
    val people: List<PicksPerson> = emptyList(),
    /** Null for a session with no household. */
    val sharing: PicksSharing? = null,
)

@Serializable
data class PicksPerson(val id: Long, val name: String)

/** Whether others may include this profile, and whether it may change that itself. */
@Serializable
data class PicksSharing(val on: Boolean = false, @SerialName("can_change") val canChange: Boolean = false)

@Serializable
data class SharedPicksRequest(val shared: Boolean)
