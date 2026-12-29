package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.Item
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Up next: counts [seconds] down through [show], one a second, then calls [play].
 * With auto-play off [seconds] is null, and the next episode waits for Play now.
 * It ends when something else takes the screen ([showing] turns false), such as a
 * stream that failed: it neither covers that nor plays on from it.
 */
class UpNextCountdown(
    private val scope: CoroutineScope,
    private val seconds: Int?,
    private val show: (Phase.UpNext) -> Unit,
    private val showing: () -> Boolean,
    private val play: () -> Unit,
) {
    private var job: Job? = null

    fun start(next: Item) {
        job?.cancel()
        if (seconds == null) {
            show(Phase.UpNext(next, null, null))
            return
        }
        job = scope.launch {
            for (left in seconds downTo 1) {
                show(Phase.UpNext(next, left, seconds))
                delay(1_000)
                if (!showing()) return@launch
            }
            play()
        }
    }

    fun cancel() {
        job?.cancel()
    }
}
