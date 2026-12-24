// Each file's own facts, row for row as the web's Technical details
// (server/web/static/js/views/item.js: techFacts). Pure, for unit tests.
package io.github.pete_builds.vcrx.mobile.ui

import io.github.pete_builds.vcrx.mobile.net.Item
import io.github.pete_builds.vcrx.mobile.net.Track
import io.github.pete_builds.vcrx.mobile.net.Version
import java.util.Locale

data class Fact(val label: String, val value: String)

/** File, video, audio, subtitles and size of every version; empty for a title with nothing to play. */
fun fileFacts(item: Item): List<Fact> = buildList {
    item.versions.forEachIndexed { i, v ->
        val prefix = if (item.versions.size > 1) "Version ${i + 1} " else ""
        add(Fact(prefix + "File", v.fileName))
        add(Fact(prefix + "Video", videoLine(v)))
        if (v.audioTracks.isNotEmpty()) add(Fact(prefix + "Audio", v.audioTracks.joinToString("\n") { trackLine(it) }))
        if (v.subtitleTracks.isNotEmpty()) add(Fact(prefix + "Subtitles", v.subtitleTracks.joinToString("\n") { trackLine(it) }))
        add(Fact(prefix + "Size", joined(if (v.size > 0) formatBytes(v.size) else null, bitrateText(v.bitrate), v.container)))
    }
}

private fun joined(vararg parts: String?): String = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")

private fun videoLine(v: Version): String = joined(
    v.resolution,
    if (v.width != null && v.height != null) "${v.width}×${v.height}" else null,
    v.videoCodec,
    v.videoProfile,
    v.bitDepth?.let { "$it-bit" },
    v.hdrType?.uppercase(),
)

private fun trackLine(t: Track): String = joined(
    t.title,
    t.language?.uppercase(),
    t.codec,
    t.channels?.takeIf { it > 0 }?.let { "$it ch" },
    if (t.isForced) "forced" else null,
    if (t.isExternal) "file" else null,
)

private fun bitrateText(bps: Long?): String? = when {
    bps == null || bps <= 0 -> null
    bps >= 1_000_000 -> "%.1f Mbps".format(Locale.US, bps / 1_000_000.0)
    else -> "${Math.round(bps / 1000.0)} kbps"
}
