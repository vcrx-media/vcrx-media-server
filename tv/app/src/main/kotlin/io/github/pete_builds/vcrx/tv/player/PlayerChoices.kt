package io.github.pete_builds.vcrx.tv.player

import android.content.Intent
import io.github.pete_builds.vcrx.tv.settings.QualityCap

/** How the picture fills the screen. */
enum class PictureMode(val label: String) { Fit("Fit"), Stretch("Stretch"), Zoom("Zoom") }

/** When playback stops by itself; [afterMs] is null for the two that are not a length of time. */
enum class SleepTimer(val label: String, val afterMs: Long?) {
    Off("Off", null),
    Minutes15("In 15 minutes", 15 * 60_000L),
    Minutes30("In 30 minutes", 30 * 60_000L),
    Hour1("In 1 hour", 60 * 60_000L),
    Hours2("In 2 hours", 120 * 60_000L),
    AfterThis("After this title", null),
}

/**
 * What the viewer chose in the player's Settings menu. It lasts for this sitting:
 * an episode that follows gets it too ([forNext]), a title opened later does not.
 */
data class PlayerChoices(
    val speed: Float = 1f,
    val picture: PictureMode = PictureMode.Fit,
    /** Null leaves it to Settings > Playback. */
    val quality: QualityCap? = null,
    val sleep: SleepTimer = SleepTimer.Off,
    /** When [sleep] stops playback, on the clock that counts since the TV started. */
    val sleepAtMs: Long? = null,
    val repeat: Boolean = false,
    /** The facts about the stream are on screen. */
    val info: Boolean = false,
    /** The sound track picked on the title's page, by its place in the file; null leaves it to Settings > Audio. */
    val audioIndex: Int? = null,
    /** The subtitle track picked there, by the server's id; null leaves it to what is remembered and Settings. */
    val subtitleId: Long? = null,
    /** The episodes to follow, by id, from Play All or Shuffle; null is the show's own order. At its end the player closes. */
    val queue: List<Long>? = null,
) {
    /** Nothing is to follow this title. */
    val endsHere: Boolean get() = repeat || sleep == SleepTimer.AfterThis

    /** For the next episode, which leaves the [queue]: Repeat, After this title and the tracks picked were about the one that is over. */
    fun forNext(): PlayerChoices = copy(repeat = false, audioIndex = null, subtitleId = null, queue = queue?.drop(1), sleep = if (sleep == SleepTimer.AfterThis) SleepTimer.Off else sleep)

    fun putIn(intent: Intent): Intent = intent
        .putExtra(SPEED, speed)
        .putExtra(PICTURE, picture.name)
        .putExtra(QUALITY, quality?.name)
        .putExtra(SLEEP, sleep.name)
        .putExtra(SLEEP_AT, sleepAtMs ?: -1L)
        .putExtra(REPEAT, repeat)
        .putExtra(INFO, info)
        .putExtra(AUDIO, audioIndex ?: -1)
        .putExtra(SUBTITLE, subtitleId ?: -1L)
        .putExtra(QUEUE, queue?.toLongArray())

    companion object {
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

        private const val SPEED = "choice_speed"
        private const val PICTURE = "choice_picture"
        private const val QUALITY = "choice_quality"
        private const val SLEEP = "choice_sleep"
        private const val SLEEP_AT = "choice_sleep_at"
        private const val REPEAT = "choice_repeat"
        private const val INFO = "choice_info"
        private const val AUDIO = "choice_audio"
        private const val SUBTITLE = "choice_subtitle"
        private const val QUEUE = "choice_queue"

        fun from(intent: Intent) = PlayerChoices(
            speed = intent.getFloatExtra(SPEED, 1f),
            picture = named<PictureMode>(intent.getStringExtra(PICTURE)) ?: PictureMode.Fit,
            quality = named<QualityCap>(intent.getStringExtra(QUALITY)),
            sleep = named<SleepTimer>(intent.getStringExtra(SLEEP)) ?: SleepTimer.Off,
            sleepAtMs = intent.getLongExtra(SLEEP_AT, -1L).takeIf { it >= 0 },
            repeat = intent.getBooleanExtra(REPEAT, false),
            info = intent.getBooleanExtra(INFO, false),
            audioIndex = intent.getIntExtra(AUDIO, -1).takeIf { it >= 0 },
            subtitleId = intent.getLongExtra(SUBTITLE, -1L).takeIf { it >= 0 },
            queue = intent.getLongArrayExtra(QUEUE)?.toList(),
        )

        private inline fun <reified T : Enum<T>> named(name: String?): T? = enumValues<T>().firstOrNull { it.name == name }

        fun speedLabel(speed: Float): String = if (speed == 1f) "Normal" else "${speed.toString().removeSuffix(".0")}x"

        /** The time of day a film playing on from [positionMs] is over; null while its length is not known. */
        fun endsAt(nowMs: Long, positionMs: Long, durationMs: Long, speed: Float): Long? =
            if (durationMs <= 0) null else nowMs + ((durationMs - positionMs).coerceAtLeast(0) / speed).toLong()
    }
}
