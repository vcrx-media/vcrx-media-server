package io.github.pete_builds.vcrx.update

import io.github.pete_builds.vcrx.net.AppFile
import io.github.pete_builds.vcrx.net.AppUpdate

/** The API version this app speaks: `api_version` in GET /api/v1/server. */
const val API_VERSION = 1

/** How long "Remind me later" is quiet. */
const val REMIND_AFTER_MS = 7L * 24 * 60 * 60 * 1000

/** What the person chose about updates on this device. */
data class UpdateChoices(
    /** "Skip this version": quiet until a newer one. */
    val skipped: String? = null,
    /** "Remind me later": quiet until then, in Unix milliseconds. */
    val remindAt: Long = 0,
    /** The version last handed to Android's installer. */
    val tried: String? = null,
)

/** What the update screen says. */
sealed interface UpdateState {
    /** The server is too old to offer app updates. */
    data object ServerCannot : UpdateState

    /** Nothing newer. [checksOn] and [lastChecked] say how much that means. */
    data class Current(val checksOn: Boolean, val lastChecked: Long) : UpdateState

    /** [notify]: also say so outside the update screen, which still never interrupts anything playing. */
    data class Available(val file: AppFile, val notify: Boolean) : UpdateState
}

/** What [answer], from the server, means for an app of version [running]. */
fun updateState(answer: AppUpdate?, running: String, choices: UpdateChoices, now: Long): UpdateState {
    if (answer == null) return UpdateState.ServerCannot
    val file = answer.app?.takeIf { newer(it.version, running) }
        ?: return UpdateState.Current(answer.checksOn, answer.lastChecked)
    // A clock set back must not keep the reminder away for longer than it was asked for.
    val waiting = choices.remindAt - now in 1..REMIND_AFTER_MS
    return UpdateState.Available(file, notify = file.version != choices.skipped && !waiting)
}

/** True when an install of [UpdateChoices.tried] was started and [running] is still an older version. */
fun updateFailed(choices: UpdateChoices, running: String): Boolean = choices.tried?.let { newer(it, running) } ?: false

/** True when the server speaks a later API than this app, so parts of the app may not work until it is updated. */
fun serverTooNew(serverApi: Int): Boolean = serverApi > API_VERSION

/** Whether version [a] is later than [b], by the rules of semver.org. False when either is not a version. */
fun newer(a: String, b: String): Boolean {
    val (x, xPre) = parse(a) ?: return false
    val (y, yPre) = parse(b) ?: return false
    for (i in 0 until 3) if (x[i] != y[i]) return x[i] > y[i]
    if (xPre.isEmpty() || yPre.isEmpty()) return xPre.isEmpty() && yPre.isNotEmpty()
    for ((p, q) in xPre.zip(yPre)) {
        if (p == q) continue
        val m = p.toLongOrNull()
        val n = q.toLongOrNull()
        return if (m != null && n != null) m > n else if (m == null && n == null) p > q else m == null
    }
    return xPre.size > yPre.size
}

private val VERSION = Regex("""v?(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?:-([0-9A-Za-z.-]+))?(?:\+.*)?""")

private fun parse(version: String): Pair<List<Int>, List<String>>? {
    val m = VERSION.matchEntire(version) ?: return null
    val pre = m.groupValues[4]
    return m.groupValues.subList(1, 4).map(String::toInt) to if (pre.isEmpty()) emptyList() else pre.split('.')
}
