package io.github.pete_builds.vcrx.tv.screensaver

import android.animation.Animator
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.graphics.Color
import android.os.SystemClock
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.tv.AppGraph
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.homescreen.RoomRules
import io.github.pete_builds.vcrx.tv.motion.Motion
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The TV's screensaver from the library's own artwork: slow pictures on black
 * with their titles. It takes no input, so any key ends it. With nothing it may
 * show (signed out, a PIN profile, the server off) the screen stays black: no
 * message and nothing turning.
 */
class LibraryDreamService : DreamService() {
    private var scope: CoroutineScope? = null
    private var titleMotion: Animator? = null
    private var views: List<View> = emptyList()
    private val moves = mutableMapOf<View, Animator>()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val pictures = List(2) { ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f } }
        val title = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = TITLE_SP
            setShadowLayer(8f, 0f, 1f, Color.BLACK)
            maxLines = 1
            alpha = 0f
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            pictures.forEach { addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
            addView(title, FrameLayout.LayoutParams(WRAP, WRAP))
        }
        setContentView(root)
        views = pictures + title
        val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = main
        main.launch { show(graph, pictures, title) }
    }

    override fun onDreamingStopped() {
        scope?.cancel()
        scope = null
        still()
        super.onDreamingStopped()
    }

    /** Ends every animation, so none runs on after the pictures have gone. */
    private fun still() {
        titleMotion?.cancel()
        moves.values.forEach { it.cancel() }
        moves.clear()
        views.forEach { it.animate().cancel() }
    }

    private suspend fun show(graph: AppGraph, pictures: List<ImageView>, title: TextView) {
        val deck = Motion.Deck(emptyList<Slide>(), Random.Default)
        var n = 0
        var misses = 0
        var shown: Slide? = null
        var loadedAt: Long? = null
        var loadedFor: String? = null
        var kept = emptyList<Long>()

        fun black() {
            still()
            views.forEach { it.alpha = 0f }
            pictures.forEach { it.setImageDrawable(null) }
            shown = null
        }

        while (true) {
            val session = session(graph)
            val since = loadedAt
            if (since == null || session != loadedFor ||
                ScreensaverRules.due(SystemClock.elapsedRealtime(), since, missed = misses > 0)
            ) {
                if (session != loadedFor) kept = emptyList()
                loadedAt = SystemClock.elapsedRealtime()
                loadedFor = session
                val got = if (session == null) NOTHING else load(graph, kept)
                kept = got.libraries
                val slides = got.slides
                deck.replace(slides)
                if (!ScreensaverRules.stays(shown, slides)) black()
            }
            val slide = deck.next()
            if (slide == null || misses >= MISSES) {
                // Nothing to show: black, and ask again later.
                black()
                misses = 0
                loadedAt = null
                delay(RETRY_MS)
            } else if (present(graph, slide, n, pictures[n % 2], pictures[(n + 1) % 2], title)) {
                shown = slide
                n++
                misses = 0
                delay(SLIDE_MS)
            } else {
                misses++
            }
        }
    }

    private fun session(graph: AppGraph): String? {
        val token = graph.tokens.token() ?: return null
        return graph.settings.serverUrl?.let { RoomRules.tag("$it\u0000$token") }
    }

    /** What may be shown now. Empty when the server gives no answer or refuses any part of it. */
    private suspend fun load(graph: AppGraph, kept: List<Long>): ScreensaverRules.Gathered = try {
        val me = graph.api.me()
        if (!ScreensaverRules.allowed(me, RoomRules.household(me) { graph.api.profiles().profiles })) {
            NOTHING
        } else {
            ScreensaverRules.gather(graph.api.libraries(), kept, Random.Default) {
                graph.api.libraryItems(it, "added", "desc", PER_LIBRARY, 0).items
            }
        }
    } catch (e: ApiException) {
        NOTHING
    }

    private suspend fun present(graph: AppGraph, slide: Slide, n: Int, next: ImageView, last: ImageView, title: TextView): Boolean {
        val screen = resources.displayMetrics
        val url = graph.api.artworkUrl(slide.itemId, "backdrop", ScreensaverRules.pictureWidth(screen.widthPixels)) ?: return false
        val request = ImageRequest.Builder(this).data(url).size(screen.widthPixels, screen.heightPixels).build()
        val result = SingletonImageLoader.get(this).execute(request) as? SuccessResult ?: return false
        next.setImageDrawable(result.image.asDrawable(resources))
        val drift = Motion.drift(n)
        next.animate().cancel()
        next.scaleX = drift.fromScale
        next.scaleY = drift.fromScale
        next.translationX = drift.fromX * screen.widthPixels
        next.translationY = drift.fromY * screen.heightPixels
        next.animate().alpha(PICTURE_ALPHA).setDuration(FADE_MS).start()
        // Beside the fade, the slow move, which lasts until the next picture has taken over.
        moves.remove(next)?.cancel()
        moves[next] = move(next, drift, screen.widthPixels, screen.heightPixels)
        last.animate().alpha(0f).setDuration(FADE_MS).start()
        place(title, slide.title, Motion.corner(n), screen.widthPixels, screen.heightPixels)
        return true
    }

    private fun move(view: View, drift: Motion.Drift, width: Int, height: Int): Animator =
        ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat(View.SCALE_X, drift.fromScale, drift.toScale),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, drift.fromScale, drift.toScale),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_X, drift.fromX * width, drift.toX * width),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, drift.fromY * height, drift.toY * height),
        ).apply {
            duration = SLIDE_MS + FADE_MS
            interpolator = LinearInterpolator()
            start()
        }

    private fun place(title: TextView, text: String, corner: Motion.Corner, width: Int, height: Int) {
        val left = corner == Motion.Corner.TOP_LEFT || corner == Motion.Corner.BOTTOM_LEFT
        val top = corner == Motion.Corner.TOP_LEFT || corner == Motion.Corner.TOP_RIGHT
        titleMotion?.cancel()
        title.alpha = 0f
        title.text = text
        title.translationX = 0f
        title.translationY = 0f
        title.layoutParams = FrameLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = (if (left) Gravity.START else Gravity.END) or (if (top) Gravity.TOP else Gravity.BOTTOM)
            val across = (width * MARGIN).toInt()
            val down = (height * MARGIN).toInt()
            setMargins(across, down, across, down)
        }
        // It keeps creeping towards the middle while it is up, fading in and out.
        val fade = ScreensaverRules.titleFade(SLIDE_MS, FADE_MS, TITLE_ALPHA).map { Keyframe.ofFloat(it.at, it.alpha) }
        // With the TV's animations off an animator jumps to its end, where the
        // title is clear: show it as it is. The corner still changes each time.
        if (!ValueAnimator.areAnimatorsEnabled()) {
            title.alpha = TITLE_ALPHA
            return
        }
        titleMotion = ObjectAnimator.ofPropertyValuesHolder(
            title,
            PropertyValuesHolder.ofKeyframe(View.ALPHA, *fade.toTypedArray()),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, width * SLIP * if (left) 1 else -1),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, height * SLIP * if (top) 1 else -1),
        ).apply {
            duration = SLIDE_MS
            interpolator = LinearInterpolator()
            start()
        }
    }

    private companion object {
        val NOTHING = ScreensaverRules.Gathered(emptyList(), emptyList())
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
        const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
        const val SLIDE_MS = 20_000L
        const val FADE_MS = 2_000L
        const val RETRY_MS = 5 * 60_000L
        const val MISSES = 3
        const val PER_LIBRARY = 200
        const val PICTURE_ALPHA = 0.85f
        const val TITLE_ALPHA = 0.7f
        const val TITLE_SP = 22f
        const val MARGIN = 0.06f
        const val SLIP = 0.015f
    }
}
