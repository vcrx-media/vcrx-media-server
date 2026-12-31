package io.github.pete_builds.vcrx.tv.ui.friends

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.pete_builds.vcrx.net.PeerTitle
import io.github.pete_builds.vcrx.net.PeersHome
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.browse.BrowseFocus
import io.github.pete_builds.vcrx.tv.ui.browse.HERO_ART_ALIGNMENT
import io.github.pete_builds.vcrx.tv.ui.browse.HERO_HEIGHT
import io.github.pete_builds.vcrx.tv.ui.browse.StartsOver
import io.github.pete_builds.vcrx.tv.ui.browse.itemFocus
import io.github.pete_builds.vcrx.tv.ui.components.Artwork
import io.github.pete_builds.vcrx.tv.ui.components.CardShape
import io.github.pete_builds.vcrx.tv.ui.components.FrameCard
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.delay

/** The row's id in [BrowseFocus], and in Home's list. */
const val FRIENDS_ROW = "friends"

private val CARD_WIDTH = 132.dp
private const val FRIEND_ART_DELAY_MS = 400L

/**
 * Home's row from friends' servers: their newest titles, each saying whose
 * server it is on, and a line for any server that is not answering.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FriendsRow(
    home: PeersHome,
    focus: BrowseFocus,
    firstRow: Boolean,
    onFocused: (PeerTitle) -> Unit,
    rowScroll: BringIntoViewSpec,
    modifier: Modifier = Modifier,
) {
    val actions = LocalAppActions.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("From friends' servers", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 24.dp))
        Friends.problems(home.peers).forEach {
            Label(it, Modifier.padding(start = 24.dp), style = MaterialTheme.typography.labelMedium, color = Gray)
        }
        if (home.items.isEmpty()) {
            Label("Nothing from friends' servers right now.", Modifier.padding(start = 24.dp), style = MaterialTheme.typography.labelMedium, color = Gray)
        } else {
            CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll) {
                val state = rememberLazyListState()
                if (firstRow) StartsOver(state, focus)
                LazyRow(
                    modifier = Modifier.focusRestorer(),
                    state = state,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(home.items, key = { Friends.key(it) }) { t ->
                        val id = Friends.focusId(t)
                        Column(Modifier.width(CARD_WIDTH)) {
                            FrameCard(
                                onClick = {
                                    focus.restoreItemId = id
                                    focus.restoreRowId = FRIENDS_ROW
                                    actions.openFriend(t.peerId, t.id, t.peerName)
                                },
                                modifier = Modifier.fillMaxWidth()
                                    .then(itemFocus(focus, id, first = firstRow && t == home.items.first(), rowId = FRIENDS_ROW))
                                    .onFocusChanged { if (it.isFocused) onFocused(t) },
                            ) {
                                Box(Modifier.fillMaxWidth().aspectRatio(CardShape.Poster.aspect)) {
                                    Artwork(t.id, "poster", t.hasPoster, t.title, CardShape.Poster.requestWidth, peerId = t.peerId)
                                }
                            }
                            Label(t.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                            Label(Friends.source(t.peerName, t.resolution), style = MaterialTheme.typography.labelSmall, color = Accent)
                        }
                    }
                }
            }
        }
    }
}

/** Home's hero while a friend's card has focus: its backdrop, name and whose server it is on. */
@Composable
fun FriendHero(t: PeerTitle) {
    val graph = LocalContext.current.graph
    // The picture is asked for only once focus has rested, so a run along the row asks for few.
    val url by produceState<String?>(null, t) {
        value = null
        delay(FRIEND_ART_DELAY_MS)
        value = if (t.hasBackdrop) graph.api.artworkUrl(t.id, "backdrop", 1280, t.peerId) else null
    }
    Box(Modifier.fillMaxWidth().height(HERO_HEIGHT)) {
        if (url != null) {
            AsyncImage(model = url, imageLoader = graph.friendImages, contentDescription = null, contentScale = ContentScale.Crop, alignment = HERO_ART_ALIGNMENT, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Black, 0.45f to Black.copy(alpha = 0.75f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Black)))
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 24.dp, top = 16.dp).width(440.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(Friends.source(t.peerName, t.resolution), style = MaterialTheme.typography.labelMedium, color = Accent)
            Text(t.title, style = MaterialTheme.typography.headlineMedium, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            listOfNotNull(t.year?.toString(), t.contentRating?.takeIf { it.isNotBlank() }).joinToString("   ").takeIf { it.isNotEmpty() }?.let {
                Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
            }
        }
    }
}
