package io.github.pete_builds.vcrx.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Shapes
import io.github.pete_builds.vcrx.tv.ui.theme.Surfaces

/**
 * A picker panel: a raised dark surface with panel corners and a faint edge. The
 * platform dim is off, so a track picker opened during playback leaves the
 * picture visible around it. [atSide] puts it at the right edge, top to bottom, and
 * darkens what is behind, as Plex does for a title's options.
 */
@Composable
fun BrandDialog(title: String, onDismiss: () -> Unit, atSide: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    // The system may not send Back as a key.
    val used = darkScreenHears()
    Dialog(
        onDismissRequest = {
            used()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(if (atSide) 0.6f else 0f) }
        val view = LocalView.current
        val remote = LocalContext.current.graph.phoneRemote
        val dismiss by rememberUpdatedState(onDismiss)
        DisposableEffect(view) {
            val undo = remote.over(view) { dismiss() }
            onDispose { undo() }
        }
        Column(
            Modifier
                .heardByDarkScreen()
                .then(if (atSide) Modifier.fillMaxSize().wrapContentWidth(Alignment.End).padding(16.dp).width(336.dp) else Modifier.width(560.dp).heightIn(max = 520.dp))
                .background(if (atSide) Black else Surfaces.Raised, Shapes.Panel)
                .border(1.dp, Surfaces.Wash, Shapes.Panel)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SectionTitle(title, modifier = Modifier.padding(start = 9.dp, bottom = 12.dp))
            content()
        }
    }
}
