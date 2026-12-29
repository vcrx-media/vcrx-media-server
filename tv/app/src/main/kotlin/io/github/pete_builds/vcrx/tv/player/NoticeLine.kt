package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A short line on screen: what a subtitle press did, or that subtitles are being prepared. */
class NoticeLine(private val scope: CoroutineScope) {
    var text by mutableStateOf<String?>(null)
        private set

    private var job: Job? = null

    fun say(message: String, forMs: Long = SHOW_MS) {
        text = message
        job?.cancel()
        job = scope.launch {
            delay(forMs)
            text = null
        }
    }

    /** Takes the line away when it starts with [prefix]: what it said is over. */
    fun clear(prefix: String) {
        if (text?.startsWith(prefix) == true) text = null
    }

    fun close() {
        job?.cancel()
    }

    companion object {
        const val SHOW_MS = 3_000L
    }
}
