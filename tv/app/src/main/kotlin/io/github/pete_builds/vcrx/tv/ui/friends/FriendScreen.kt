package io.github.pete_builds.vcrx.tv.ui.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.player.Friend
import io.github.pete_builds.vcrx.tv.player.friendError
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.components.Artwork
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.BrandChip
import io.github.pete_builds.vcrx.tv.ui.components.CardShape
import io.github.pete_builds.vcrx.tv.ui.components.FrameCard
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.components.LoadStateContent
import io.github.pete_builds.vcrx.tv.ui.components.SectionTitle
import io.github.pete_builds.vcrx.tv.ui.components.episodeCode
import io.github.pete_builds.vcrx.tv.ui.details.formatRuntime
import io.github.pete_builds.vcrx.tv.ui.graphViewModel
import io.github.pete_builds.vcrx.tv.ui.theme.Accent
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White
import kotlinx.coroutines.launch

private class FriendPage(val item: Item, val children: List<Item>)

private class FriendViewModel(
    private val graph: AppGraph,
    private val peerId: Long,
    private val itemId: Long,
    private val peerName: String,
) : ViewModel() {
    var state by mutableStateOf<LoadState<FriendPage>>(LoadState.Loading)
        private set

    /** The season or episode opened from here, whose card takes focus again. */
    var opened: Long? = null

    /** The version picked with a chip; null for the best one. */
    var versionId by mutableStateOf<Long?>(null)

    init {
        load()
    }

    fun load() {
        state = LoadState.Loading
        viewModelScope.launch {
            state = try {
                val item = graph.api.peerItem(peerId, itemId)
                val children = if (item.kind == "show" || item.kind == "season") Friends.tidy(graph.api.peerChildren(peerId, itemId)) else emptyList()
                LoadState.Ready(FriendPage(item, children))
            } catch (e: ApiException) {
                LoadState.Failed(friendError(e, peerName))
            }
        }
    }
}

/**
 * A friend's title: what it is, whose server it is on, and Play; a show's
 * seasons and a season's episodes. It streams from their server through this
 * one, under this viewer's own limits; nothing is copied.
 */
@Composable
fun FriendScreen(peerId: Long, itemId: Long, peerName: String) {
    val vm = graphViewModel(key = "friend:$peerId:$itemId") { FriendViewModel(it, peerId, itemId, peerName) }
    Box(Modifier.fillMaxSize().background(Black)) {
        LoadStateContent(vm.state, onRetry = vm::load) { page -> Page(vm, page, peerId, peerName) }
    }
}

@Composable
private fun Page(vm: FriendViewModel, page: FriendPage, peerId: Long, peerName: String) {
    val item = page.item
    val actions = LocalAppActions.current
    val api = LocalContext.current.graph.api
    val playable = item.kind == "movie" || item.kind == "episode"
    val best = Friends.best(item.versions)
    val version = item.versions.firstOrNull { it.id == vm.versionId } ?: best
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize()) {
        val url = if (item.hasBackdrop) api.artworkUrl(item.id, "backdrop", 1280, peerId) else null
        if (url != null) {
            AsyncImage(model = url, imageLoader = LocalContext.current.graph.friendImages, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Black, 0.6f to Black.copy(alpha = 0.82f), 1f to Black.copy(alpha = 0.4f))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Black)))
        }
        Column(Modifier.fillMaxSize().padding(vertical = 27.dp), verticalArrangement = Arrangement.Center) {
            Column(Modifier.padding(horizontal = 48.dp).width(560.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(Friends.source(peerName, version?.resolution ?: item.resolution), style = MaterialTheme.typography.labelLarge, color = Accent)
                if (item.kind == "episode" || item.kind == "season") {
                    listOfNotNull(item.showTitle, episodeCode(item)).joinToString("  ").takeIf { it.isNotEmpty() }?.let {
                        Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
                    }
                }
                Text(item.title, style = MaterialTheme.typography.headlineMedium, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                listOfNotNull(item.year?.toString(), item.contentRating, item.runtimeMs?.takeIf { playable }?.let(::formatRuntime), item.genres.take(3).joinToString(", "))
                    .filter { it.isNotBlank() }.joinToString("   ").takeIf { it.isNotEmpty() }?.let {
                        Label(it, style = MaterialTheme.typography.labelMedium, color = Gray)
                    }
                (item.overview ?: item.tagline)?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = White, maxLines = if (playable) 5 else 2, overflow = TextOverflow.Ellipsis)
                }
                Label("Streams from $peerName. Nothing is copied to this server.", style = MaterialTheme.typography.labelSmall, color = Gray)
            }
            if (playable) {
                Row(Modifier.padding(start = 48.dp, top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandButton(
                        "Play",
                        onClick = { actions.playFriend(Friend(peerId, peerName), item.id, Friends.asked(item.versions, vm.versionId), item.title) },
                        modifier = Modifier.focusRequester(first),
                        primary = true,
                    )
                    if (item.versions.size > 1) {
                        item.versions.forEach { v ->
                            BrandChip(
                                listOfNotNull(v.resolution, v.label).joinToString(" ").ifEmpty { "Version ${item.versions.indexOf(v) + 1}" },
                                selected = v.id == version?.id,
                                onClick = { vm.versionId = v.id },
                            )
                        }
                    }
                }
            } else if (page.children.isEmpty()) {
                Label("Nothing here that you can see.", Modifier.padding(start = 48.dp, top = 24.dp), style = MaterialTheme.typography.labelLarge, color = Gray)
            } else {
                Spacer(Modifier.padding(top = 16.dp))
                SectionTitle(if (item.kind == "show") "Seasons" else "Episodes", Modifier.padding(start = 48.dp), style = MaterialTheme.typography.titleMedium)
                val shape = if (item.kind == "season") CardShape.Wide else CardShape.Poster
                LazyRow(
                    modifier = Modifier.padding(top = 10.dp).focusRestorer(),
                    contentPadding = PaddingValues(horizontal = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(page.children, key = { it.id }) { child ->
                        val target = child.id == (vm.opened ?: page.children.first().id)
                        Column(Modifier.width(if (shape == CardShape.Wide) 200.dp else 100.dp)) {
                            FrameCard(
                                onClick = {
                                    vm.opened = child.id
                                    if (child.kind == "episode") {
                                        actions.playFriend(Friend(peerId, peerName), child.id, null, listOfNotNull(child.showTitle, episodeCode(child), child.title).joinToString("  "))
                                    } else {
                                        actions.openFriend(peerId, child.id, peerName)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().then(if (target) Modifier.focusRequester(first) else Modifier),
                            ) {
                                Box(Modifier.fillMaxWidth().aspectRatio(shape.aspect)) {
                                    val wide = shape == CardShape.Wide
                                    Artwork(child.id, if (wide) "thumb" else "poster", if (wide) child.hasThumb else child.hasPoster, child.title,
                                        shape.requestWidth, peerId = peerId)
                                }
                            }
                            Label(child.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                            episodeCode(child)?.takeIf { child.kind == "episode" }?.let { Label(it, style = MaterialTheme.typography.labelSmall, color = Gray) }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(item.id) { runCatching { first.requestFocus() } }
}
