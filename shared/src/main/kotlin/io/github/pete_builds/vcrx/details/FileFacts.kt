// Each file's own facts, row for row as the web's Technical details
// (server/web/static/js/views/item.js: techFacts; dom.js: size, bitrate), so
// the web, TV and phone read the same. Pure, so unit tests cover it.
package io.github.pete_builds.vcrx.details

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.net.Version
import java.util.Locale

data class Fact(val label: String, val value: String)

/** File, video, audio, subtitles and size of every version; empty for a title with nothing to play. */
fun fileFacts(item: Item): List<Fact> = buildList {
    item.versions.forEachIndexed { i, v ->
        val prefix = if (item.versions.size > 1) "Version ${i + 1} " else ""
        add(Fact(prefix + "File", v.fileName))
        add(Fact(prefix + "Video", videoLine(v)))
        if (v.audioTracks.isNotEmpty()) add(Fact(prefix + "Audio", v.audioTracks.joinToString("\n") { trackName(it) }))
        if (v.subtitleTracks.isNotEmpty()) add(Fact(prefix + "Subtitles", v.subtitleTracks.joinToString("\n") { trackName(it) }))
        add(Fact(prefix + "Size", listOf(fileSize(v.size), bitrate(v.bitrate), v.container.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")))
    }
}

private fun videoLine(v: Version): String = listOfNotNull(
    v.resolution,
    if (v.width != null && v.height != null) "${v.width}×${v.height}" else null,
    v.videoCodec,
    v.videoProfile,
    v.bitDepth?.let { "$it-bit" },
    v.hdrType?.uppercase(),
).filter { it.isNotEmpty() }.joinToString(" · ")

/** A track as the web names it: title, language, codec, channels, forced, file. */
fun trackName(t: Track): String = listOfNotNull(
    t.title,
    t.language?.uppercase(),
    t.codec,
    t.channels?.takeIf { it > 0 }?.let { "$it ch" },
    if (t.isForced) "forced" else null,
    if (t.isExternal) "file" else null,
).filter { it.isNotEmpty() }.joinToString(" · ")

/** Binary units as the web shows a file size: "7.0 GB", "350 MB". */
fun fileSize(bytes: Long): String {
    if (bytes <= 0) return ""
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var n = bytes.toDouble()
    var i = 0
    while (n >= 1024 && i < units.size - 1) {
        n /= 1024
        i++
    }
    return (if (n >= 10 || i == 0) "%.0f" else "%.1f").format(Locale.US, n) + " " + units[i]
}

/** "12.3 Mbps", or "640 kbps" under a megabit. */
fun bitrate(bps: Long?): String = when {
    bps == null || bps <= 0 -> ""
    bps >= 1_000_000 -> "%.1f Mbps".format(Locale.US, bps / 1_000_000.0)
    else -> "${Math.round(bps / 1000.0)} kbps"
}
