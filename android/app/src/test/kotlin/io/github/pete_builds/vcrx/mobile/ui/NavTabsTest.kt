package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavTabsTest {
    @Test
    fun sixFitAsBefore() {
        val six = listOf("home", "search", "libraries", "music", "iptv", "downloads")
        assertEquals(six to emptyList<String>(), NavTabs.split(six))
    }

    @Test
    fun moreTakesTheMiddleAndDownloadsStays() {
        val all = listOf("home", "search", "libraries", "music", "audiobooks", "podcasts", "iptv", "downloads")
        val (bar, more) = NavTabs.split(all)
        assertEquals(listOf("home", "search", "libraries", "music", NavTabs.MORE, "downloads"), bar)
        assertEquals(listOf("audiobooks", "podcasts", "iptv"), more)
        assertEquals(NavTabs.MAX_BAR, bar.size)
        // Every destination is reachable, once.
        assertEquals(all.toSet(), (bar - NavTabs.MORE + more).toSet())
    }

    private val routes = listOf("home", "search", "libraries", "music", "podcasts", "iptv", "downloads")

    /** Each label's letters and its width in dp at 12 sp, from the app's inter_medium.ttf. */
    private val labels = mapOf(
        "home" to (4 to 33.9), "search" to (6 to 40.4), "libraries" to (7 to 40.2), "music" to (5 to 34.6),
        "podcasts" to (8 to 53.1), "iptv" to (4 to 27.3), NavTabs.MORE to (4 to 29.9), "downloads" to (9 to 64.0),
    )
    private val style = TextStyle(fontSize = 12.sp, letterSpacing = 0.5.sp)

    private fun room(phone: Int, count: Int) = (phone - 8 * (count - 1)) / count

    private fun widest(bar: List<String>, label: TextStyle, font: Double) = bar.maxOf {
        val (letters, width) = labels.getValue(it)
        ceil((width * label.fontSize.value / 12 + letters * label.letterSpacing.value) * font).toInt()
    }

    /** The bar on a phone [phone] dp wide, with the system font at [font] times its size. */
    private fun fitted(phone: Int, font: Double = 1.0) = NavTabs.fit(routes, style, { room(phone, it) }) { bar, label -> widest(bar, label, font) }

    /** The control: the plain style is what broke "Downloads" into two lines on these phones. */
    @Test
    fun thePlainStyleIsTooWideForSix() {
        val six = NavTabs.split(routes).first
        for (phone in listOf(320, 360, 411)) assertTrue("$phone dp", widest(six, style, 1.0) > room(phone, six.size))
    }

    @Test
    fun everyLabelIsWholeOnEveryPhoneAndFontSize() {
        for (phone in 320..599) for (font in listOf(0.85, 1.0, 1.15, 1.3, 1.5, 1.8, 2.0)) {
            val f = fitted(phone, font)
            assertTrue("$phone dp, font $font: $f", widest(f.bar, f.label, font) <= room(phone, f.bar.size))
            assertEquals(routes.toSet(), (f.bar - NavTabs.MORE + f.more).toSet())
            assertEquals("downloads", f.bar.last())
            // Readable, except where the viewer asked for smaller text.
            assertTrue("$phone dp, font $font: ${f.label.fontSize}", f.label.fontSize.value * font >= 9 * minOf(font, 1.0))
        }
    }

    @Test
    fun aCommonPhoneKeepsItsSix() {
        assertEquals(listOf(6, 6), listOf(360, 411).map { fitted(it).bar.size })
        assertEquals(listOf(9.5f, 11f), listOf(360, 411).map { fitted(it).label.fontSize.value })
    }

    @Test
    fun aLargeFontTradesATabForLargerLabels() {
        assertEquals(listOf(5, 5, 4), listOf(1.15, 1.3, 2.0).map { fitted(360, it).bar.size })
    }

    /** Measuring text takes time while the screen draws, so no size is measured that could not be picked, and none twice. */
    @Test
    fun onlySizesThatCouldBePickedAreMeasured() {
        for (count in 3..routes.size) for (phone in listOf(320, 360, 411)) for (font in listOf(1.0, 2.0)) {
            val measured = mutableListOf<Pair<Int, TextStyle>>()
            val some = routes.take(count - 1) + "downloads"
            NavTabs.fit(some, style, { room(phone, it) }) { bar, label -> measured += bar.size to label; widest(bar, label, font) }
            val name = "$count tabs, $phone dp, font $font"
            assertEquals("$name: too small to pick", emptyList<Any>(), measured.filter { (bar, label) -> bar > 4 && label.fontSize.value < 9 })
            assertEquals("$name: measured twice", measured.distinct(), measured)
        }
    }

    @Test
    fun withRoomTheStyleIsLeftAlone() {
        assertEquals(style, fitted(599).label)
    }
}
