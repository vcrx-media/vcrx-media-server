package io.github.pete_builds.vcrx.mobile.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.SubtitleAnswer
import io.github.pete_builds.vcrx.net.SubtitleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * The text subtitle on screen: its file, asked for with [ask], drawn in file time.
 * When it cannot be loaded, [failed] is called, the subtitle is off again and the
 * film plays on.
 */
internal class TextSubtitles(
    private val scope: CoroutineScope,
    private val ask: suspend (url: String) -> SubtitleAnswer,
    private val failed: () -> Unit,
) {
    var choice by mutableStateOf<SubtitleSource?>(null)
        private set

    private var cues: List<Cue> = emptyList()
    private var loading: Job? = null

    /** Null is Off. The latest choice wins; one still loading is dropped. */
    fun choose(source: SubtitleSource?) {
        loading?.cancel()
        choice = source
        cues = emptyList()
        source ?: return
        loading = scope.launch {
            val answer = try {
                load(source.url)
            } catch (_: ApiException) {
                null
            }
            // A cancelled request can still fail: the read of its body is not interrupted.
            ensureActive()
            if (answer != null) {
                cues = WebVtt.parse(String(answer.bytes, Charsets.UTF_8))
            } else {
                choice = null
                failed()
            }
        }
    }

    /** The line to show at [positionMs] of the file. */
    fun at(positionMs: Long): String? = if (cues.isEmpty()) null else WebVtt.at(cues, positionMs)

    /** Null when the server takes too long to read the track out of the file. */
    private suspend fun load(url: String): SubtitleAnswer.Ready? {
        var waited = 0L
        while (waited <= GIVE_UP_MS) {
            when (val answer = ask(url)) {
                is SubtitleAnswer.Ready -> return answer
                is SubtitleAnswer.Preparing -> {
                    val pause = (answer.retryAfterSeconds ?: 5).coerceIn(2, 15) * 1000L
                    delay(pause)
                    waited += pause
                }
            }
        }
        return null
    }

    private companion object {
        const val GIVE_UP_MS = 20 * 60 * 1000L
    }
}
