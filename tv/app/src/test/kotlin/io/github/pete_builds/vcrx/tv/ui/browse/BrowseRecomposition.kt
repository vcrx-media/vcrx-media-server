package io.github.pete_builds.vcrx.tv.ui.browse

import android.app.Activity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.tv.ui.AppActions
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions

internal val testActions = Activity().let { AppActions(NavController(it), it) }

private object InFront : LifecycleOwner {
    override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
}

/** [CompositionCounter] with what Browse gives its sections: the app's actions, and a screen that is in front. */
@OptIn(ExperimentalFoundationApi::class)
internal fun countInBrowse(content: @Composable () -> Unit, test: CompositionCounter.() -> Unit) = CompositionCounter.of(
    {
        CompositionLocalProvider(
            LocalAppActions provides testActions,
            LocalLifecycleOwner provides InFront,
            LocalBringIntoViewSpec provides RowsSnapThemselves,
            content = content,
        )
    },
    test,
)
