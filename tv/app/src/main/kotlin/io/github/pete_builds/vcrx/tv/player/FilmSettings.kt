package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.tv.settings.Describe
import io.github.pete_builds.vcrx.tv.settings.QualityCap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The player's Settings menu and the lists it opens. */
enum class MenuPage(val title: String) { Main("Settings"), Quality("Quality"), Speed("Speed"), Picture("Picture"), Sleep("Sleep timer") }

/** A line of the menu. [opens] is the list it leads to; null is a choice, which closes the menu. */
data class MenuRow(
    val label: String,
    val value: String? = null,
    val selected: Boolean = false,
    val opens: MenuPage? = null,
    val choose: () -> Unit = {},
)

/**
 * What the player's Settings menu shows and does, and the sleep timer. It knows the
 * player only by what it is given, so its rules are unit tested.
 *
 * [savedQuality] is the one in Settings > Playback; null when the quality of this title
 * cannot be chosen. [now] is the clock that counts since the TV started. A change of
 * quality is a new stream, so [reopen] plays the title again from where it is.
 */
class FilmSettings(
    private val scope: CoroutineScope,
    start: PlayerChoices,
    private val savedQuality: QualityCap?,
    private val now: () -> Long,
    private val setSpeed: (Float) -> Unit,
    private val reopen: (PlayerChoices) -> Unit,
    private val stop: () -> Unit,
) {
    var choices by mutableStateOf(start)
        private set

    /** The facts about the stream are on screen. */
    var showsInfo by mutableStateOf(false)
        private set

    private var timer: Job? = null

    init {
        if (start.speed != 1f) setSpeed(start.speed)
        startTimer()
    }

    fun rows(page: MenuPage): List<MenuRow> = when (page) {
        MenuPage.Main -> listOfNotNull(
            savedQuality?.let { MenuRow("Quality", Describe.quality(choices.quality ?: it), opens = MenuPage.Quality) },
            MenuRow("Speed", PlayerChoices.speedLabel(choices.speed), opens = MenuPage.Speed),
            MenuRow("Picture", choices.picture.label, opens = MenuPage.Picture),
            MenuRow("Sleep timer", choices.sleep.label, opens = MenuPage.Sleep),
            MenuRow("Repeat", Describe.onOff(choices.repeat)) { choices = choices.copy(repeat = !choices.repeat) },
            MenuRow("Playback info", Describe.onOff(showsInfo)) { showsInfo = !showsInfo },
        )
        MenuPage.Quality -> QualityCap.entries.map { cap ->
            val current = choices.quality ?: savedQuality
            MenuRow(Describe.quality(cap), selected = cap == current) { if (cap != current) reopen(choices.copy(quality = cap)) }
        }
        MenuPage.Speed -> PlayerChoices.SPEEDS.map { speed ->
            MenuRow(PlayerChoices.speedLabel(speed), selected = speed == choices.speed) {
                if (speed != choices.speed) {
                    choices = choices.copy(speed = speed)
                    setSpeed(speed)
                }
            }
        }
        MenuPage.Picture -> PictureMode.entries.map { MenuRow(it.label, selected = it == choices.picture) { choices = choices.copy(picture = it) } }
        MenuPage.Sleep -> SleepTimer.entries.map { MenuRow(it.label, selected = it == choices.sleep) { sleep(it) } }
    }

    /** Plays the title with no limit, for when the server would not send the quality asked for; null when none was. */
    val originalQuality: (() -> Unit)?
        get() = choices.quality?.takeIf { it != QualityCap.Original }?.let { { reopen(choices.copy(quality = QualityCap.Original)) } }

    private fun sleep(chosen: SleepTimer) {
        choices = choices.copy(sleep = chosen, sleepAtMs = chosen.afterMs?.let { now() + it })
        startTimer()
    }

    private fun startTimer() {
        timer?.cancel()
        val at = choices.sleepAtMs ?: return
        timer = scope.launch {
            delay((at - now()).coerceAtLeast(0))
            stop()
        }
    }

    fun close() {
        timer?.cancel()
    }
}
