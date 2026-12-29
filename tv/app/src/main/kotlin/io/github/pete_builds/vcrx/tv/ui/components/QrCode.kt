package io.github.pete_builds.vcrx.tv.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp

/** The PNG the server drew, or null when it is missing or not an image. */
private fun decodeQr(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

/** A QR code the server drew, on white as phones need it. Its place stays empty while [png] is null. */
@Composable
fun QrCode(png: String?, description: String, modifier: Modifier = Modifier) {
    val qr = remember(png) { png?.let { decodeQr(it) } }
    Box(
        modifier.size(280.dp).clip(RoundedCornerShape(12.dp)).background(if (qr != null) Color.White else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (qr != null) {
            // Nearest-neighbour scaling keeps every module of the code sharp.
            Image(qr, contentDescription = description, modifier = Modifier.size(264.dp), filterQuality = FilterQuality.None)
        }
    }
}
