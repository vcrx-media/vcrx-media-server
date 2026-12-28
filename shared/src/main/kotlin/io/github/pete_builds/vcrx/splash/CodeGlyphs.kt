package io.github.pete_builds.vcrx.splash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * The characters of the splash's code in one white strip, drawn once with the
 * device's own font: half-width katakana, digits and signs. A device without
 * the katakana gets the rest.
 */
internal class CodeGlyphs {
    val count: Int
    val image: ImageBitmap

    init {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
        }
        val set = (('\uFF66'..'\uFF9D') + ('0'..'9') + "Z:=*+<>".toList()).map { it.toString() }.filter(paint::hasGlyph)
        count = set.size
        val bitmap = Bitmap.createBitmap(WIDTH * count, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val baseline = (HEIGHT - paint.ascent() - paint.descent()) / 2f
        set.forEachIndexed { i, text -> canvas.drawText(text, WIDTH * (i + 0.5f), baseline, paint) }
        image = bitmap.asImageBitmap()
    }

    companion object {
        const val WIDTH = 24
        const val HEIGHT = 36
    }
}

/** One moment of the code over the whole of the name's box. */
internal fun DrawScope.drawCode(glyphs: CodeGlyphs, ms: Long, alpha: Float, bright: ColorFilter, pale: ColorFilter) {
    val source = IntSize(CodeGlyphs.WIDTH, CodeGlyphs.HEIGHT)
    val high = size.height * SplashPlan.ROW
    for (col in 0 until SplashPlan.COLS) {
        val left = (size.width * col / SplashPlan.COLS).roundToInt()
        val right = (size.width * (col + 1) / SplashPlan.COLS).roundToInt()
        for (row in 0 until SplashPlan.ROWS) {
            val code = SplashPlan.codeAlpha(col, row, ms) * alpha
            if (code <= 0f) continue
            val at = IntOffset(SplashPlan.character(col, row, ms) % glyphs.count * CodeGlyphs.WIDTH, 0)
            val to = IntOffset(left, (high * row).roundToInt())
            val cell = IntSize(right - left, (high * (row + 1)).roundToInt() - to.y)
            drawImage(glyphs.image, at, source, to, cell, alpha = code, colorFilter = bright)
            val head = SplashPlan.headAlpha(col, row, ms) * alpha
            if (head > 0.02f) drawImage(glyphs.image, at, source, to, cell, alpha = head, colorFilter = pale)
        }
    }
}

/** The same hue, light enough for thin characters on black. */
internal fun Color.brighter(): Color =
    Color((red * 1.65f).coerceAtMost(1f), (green * 1.65f).coerceAtMost(1f), (blue * 1.65f).coerceAtMost(1f))
