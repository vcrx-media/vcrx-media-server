package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.keepingRows
import io.github.pete_builds.vcrx.tv.ui.components.LoadState

/**
 * The rows a page shows, on Home and in a library. New ones come in through
 * [show] only, which keeps the objects of the titles that did not change, so a
 * refresh after playback redraws the cards that did and no other.
 */
internal class ShownRows {
    var state by mutableStateOf<LoadState<List<HomeRow>>>(LoadState.Loading)
        private set

    fun loading() {
        state = LoadState.Loading
    }

    fun show(rows: List<HomeRow>) {
        state = LoadState.Ready(rows.keepingRows((state as? LoadState.Ready)?.value.orEmpty()))
    }

    /** A [quiet] load that fails leaves the rows on screen. */
    fun failed(error: Throwable, quiet: Boolean) {
        if (!quiet || state !is LoadState.Ready) state = LoadState.Failed(error)
    }
}
