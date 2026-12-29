package io.github.pete_builds.vcrx.compose

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

/** How scripts/app-perf.sh finds a row of Home on the screen: the row's cards carry this name, and nothing else in the app does. */
@OptIn(ExperimentalComposeUiApi::class)
val HomeRowMark: Modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("home_row")
