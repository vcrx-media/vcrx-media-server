package io.github.pete_builds.vcrx.tv.ui

import android.app.Activity
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavController
import io.github.pete_builds.vcrx.tv.player.BeforeMovie
import io.github.pete_builds.vcrx.tv.player.BeforeMovieActivity
import io.github.pete_builds.vcrx.tv.player.Friend
import io.github.pete_builds.vcrx.tv.player.PlayerActivity
import io.github.pete_builds.vcrx.tv.player.PlayerChoices
import io.github.pete_builds.vcrx.tv.player.StartRequest
import kotlinx.serialization.Serializable

@Serializable
object ConnectRoute

@Serializable
object LoginRoute

@Serializable
object BrowseRoute

/** [fromContinue]: opened from Continue Watching, so Details offers Remove even for a film not started yet (#198). [alone]: see [AppActions.alone]. [episodeId]: the episode of a show that was picked, -1 for none. */
@Serializable
data class DetailsRoute(val itemId: Long, val fromContinue: Boolean = false, val alone: Boolean = false, val episodeId: Long = -1)

@Serializable
data class CollectionRoute(val collectionId: Long, val name: String)

/** "Who's watching?", the household profile picker. */
@Serializable
object ProfilesRoute

/** Pair with a phone, or type an invite: signs in as an invited device. */
@Serializable
object PairRoute
/** One page of Settings; [page] is a [io.github.pete_builds.vcrx.tv.ui.settings.SettingsPage] name. */
@Serializable
data class SettingsRoute(val page: String)

/** "Be kind, rewind.": a lent tape's loan is over. */
@Serializable
object RewindRoute

/** A title on a friend's server, by its id there. */
@Serializable
data class FriendRoute(val peerId: Long, val itemId: Long, val peerName: String)

/** "What should we watch?" */
@Serializable
object PicksRoute

/** The IPTV guide grid, opening on [channelId]'s row; -1 for the first. */
@Serializable
data class GuideRoute(val channelId: Long = -1)

/** Navigation any screen may need, without threading callbacks through every layer. */
class AppActions(private val nav: NavController, private val activity: Activity, private val alone: Boolean = false) {
    /**
     * For a title picked by stricter rules than those of the person signed in,
     * such as one for kids: what plays, from here or from the title's own page,
     * plays alone. No clip comes before it, and at its end the player closes: no next episode.
     */
    fun alone() = AppActions(nav, activity, alone = true)

    /** Connect on top of the current screen; Back returns to it. */
    fun openConnect() = nav.navigate(ConnectRoute) { launchSingleTop = true }

    /** Connect as the only screen, so Back from it leaves the app. */
    fun toConnect() = nav.navigate(ConnectRoute) {
        popUpTo(nav.graph.id) { inclusive = true }
        launchSingleTop = true
    }

    fun openDetails(itemId: Long, fromContinue: Boolean = false, episodeId: Long? = null) =
        nav.navigate(DetailsRoute(itemId, fromContinue, alone, episodeId ?: -1))

    fun openCollection(collectionId: Long, name: String) = nav.navigate(CollectionRoute(collectionId, name))

    fun openFriend(peerId: Long, itemId: Long, peerName: String) = nav.navigate(FriendRoute(peerId, itemId, peerName))

    /** Plays a friend's title, from their server through this one. */
    fun playFriend(friend: Friend, itemId: Long, versionId: Long?, title: String) {
        activity.startActivity(PlayerActivity.friendIntent(activity, friend, itemId, versionId, title))
    }

    fun openPicks() = nav.navigate(PicksRoute) { launchSingleTop = true }

    fun openGuide(channelId: Long) = nav.navigate(GuideRoute(channelId)) { launchSingleTop = true }

    fun openSettings(page: String) = nav.navigate(SettingsRoute(page)) { launchSingleTop = true }

    /**
     * Starts playback. [fromStart] ignores the saved position and [resume] uses it (the
     * explicit buttons); a plain Play leaves it to Settings > Playback > Resume. [choices] are
     * those made on the title's page.
     */
    fun play(itemId: Long, title: String, versionId: Long? = null, fromStart: Boolean = false, resume: Boolean = false, choices: PlayerChoices = PlayerChoices()) {
        val start = when {
            fromStart -> StartRequest.Beginning
            resume -> StartRequest.Resume
            else -> StartRequest.Default
        }
        val player = choices.putIn(PlayerActivity.intent(activity, itemId, versionId, start, title, alone))
        // From the beginning: the profile's Before a movie clips first, if any.
        activity.startActivity(if (BeforeMovie.asks(start, null, alone)) BeforeMovieActivity.wrap(activity, player) else player)
    }

    /** The profile picker on top of the current screen; Back returns to it. */
    fun openProfiles() = nav.navigate(ProfilesRoute) { launchSingleTop = true }

    /** The profile picker as the only screen: after connecting, before anyone is signed in. */
    fun toProfiles() = nav.navigate(ProfilesRoute) {
        popUpTo(nav.graph.id) { inclusive = true }
        launchSingleTop = true
    }

    /** Back out of the picker: to the screen under it, or out of the app when it is the only one. */
    fun leaveProfiles() {
        if (!nav.popBackStack()) activity.finish()
    }

    /** Pairing on top of Connect or Login; Back returns to it. */
    fun openPair() = nav.navigate(PairRoute) { launchSingleTop = true }

    /** Plays one of an item's extras, such as its trailer, in the app's player. */
    fun playExtra(itemId: Long, extraId: Long, title: String) {
        activity.startActivity(PlayerActivity.extraIntent(activity, itemId, extraId, title))
    }

    fun toLogin() = nav.navigate(LoginRoute) {
        popUpTo(nav.graph.id) { inclusive = true }
        launchSingleTop = true
    }

    /** "Be kind, rewind." as the only screen. */
    fun toRewind() = nav.navigate(RewindRoute) {
        popUpTo(nav.graph.id) { inclusive = true }
        launchSingleTop = true
    }

    fun toBrowse() = nav.navigate(BrowseRoute) {
        popUpTo(nav.graph.id) { inclusive = true }
        launchSingleTop = true
    }
}

val LocalAppActions = staticCompositionLocalOf<AppActions> { error("AppActions not provided") }
