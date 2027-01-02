// What the Details page says, as the web's details page says it
// (server/web/static/js/views/item.js: chips, resumeBar, techFacts), so the two
// clients read the same. Pure, so unit tests cover it without a TV.
package io.github.pete_builds.vcrx.tv.ui.details

import io.github.pete_builds.vcrx.details.Fact
import io.github.pete_builds.vcrx.details.fileFacts
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.net.Version
import io.github.pete_builds.vcrx.tv.settings.Languages
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** How a hero chip is drawn: plain text, text in a thin box, or a star score with its source. */
enum class ChipStyle { Plain, Boxed, Score }

/** One of the hero's facts in a line; [source] names a score's site, such as "IMDb". */
data class HeroChip(val text: String, val style: ChipStyle, val source: String? = null)

private val HDR = mapOf("hdr10" to "HDR10", "hdr10plus" to "HDR10+", "hlg" to "HLG", "dolby_vision" to "Dolby Vision")
private val AUDIO = mapOf(
    "ac3" to "Dolby Digital", "eac3" to "Dolby Digital+", "truehd" to "TrueHD", "dts" to "DTS", "aac" to "AAC",
    "flac" to "FLAC", "opus" to "Opus", "mp3" to "MP3", "vorbis" to "Vorbis",
)

/**
 * The hero's facts in one line, as the web's chips: year, length, seasons or
 * episodes, then rating, resolution, HDR and audio in boxes, then the IMDb and
 * TMDb scores.
 */
fun heroChips(item: Item): List<HeroChip> = buildList {
    item.year?.let { add(HeroChip(it.toString(), ChipStyle.Plain)) }
    item.runtimeMs?.takeIf { it > 0 }?.let { add(HeroChip(webRuntime(it), ChipStyle.Plain)) }
    val n = item.childCount ?: 0
    if (item.kind == "show" && n > 0) add(HeroChip("$n season${if (n == 1) "" else "s"}", ChipStyle.Plain))
    if (item.kind == "season" && n > 0) add(HeroChip("$n episode${if (n == 1) "" else "s"}", ChipStyle.Plain))
    item.contentRating?.takeIf { it.isNotBlank() }?.let { add(HeroChip(it, ChipStyle.Boxed)) }
    val v = item.versions.firstOrNull()
    (v?.resolution ?: item.resolution)?.takeIf { it.isNotBlank() }?.let { add(HeroChip(it, ChipStyle.Boxed)) }
    v?.hdrType?.takeIf { it.isNotBlank() }?.let { add(HeroChip(HDR[it] ?: it.uppercase(), ChipStyle.Boxed)) }
    val audio = v?.audioTracks?.let { tracks -> tracks.firstOrNull { it.isDefault } ?: tracks.firstOrNull() }
    audio?.let(::soundName)?.let { add(HeroChip(it, ChipStyle.Boxed)) }
    item.ratings["imdb"]?.let { add(HeroChip(oneDecimal(it), ChipStyle.Score, "IMDb")) }
    item.ratings["tmdb"]?.let { add(HeroChip(oneDecimal(it), ChipStyle.Score, "TMDb")) }
}

/** "Dolby Digital+ 5.1"; null for a track whose codec is not known. */
private fun soundName(t: Track, names: Map<String, String> = AUDIO): String? = t.codec?.takeIf { it.isNotBlank() }?.let { codec ->
    val ch = when (t.channels) {
        8 -> "7.1"
        6 -> "5.1"
        2 -> "Stereo"
        1 -> "Mono"
        else -> null
    }
    listOfNotNull(names[codec] ?: codec.uppercase(), ch).joinToString(" ")
}

private val VIDEO = mapOf("h264" to "H.264", "hevc" to "HEVC", "av1" to "AV1", "mpeg2video" to "MPEG-2", "vc1" to "VC-1", "mpeg4" to "MPEG-4", "vp9" to "VP9")
private val SUBTITLES = mapOf(
    "hdmv_pgs_subtitle" to "PGS", "pgs" to "PGS", "dvd_subtitle" to "VobSub", "vobsub" to "VobSub", "subrip" to "SRT", "mov_text" to "Text", "webvtt" to "VTT",
)

private fun withFormat(name: String, format: String?) = if (format.isNullOrBlank()) name else "$name ($format)"

private fun languageOf(t: Track) = t.language?.takeIf { Languages.base(it) != null }?.let(Languages::name) ?: "Unknown"

/** "1080p (H.264)", or "4K (HEVC HDR10)"; null for a file that is not read yet. */
internal fun videoName(v: Version): String? = v.resolution?.takeIf { it.isNotBlank() }?.let { size ->
    val codec = v.videoCodec?.takeIf { it.isNotBlank() }?.let { VIDEO[it] ?: it.uppercase() }
    val hdr = v.hdrType?.takeIf { it.isNotBlank() }?.let { HDR[it] ?: it.uppercase() }
    withFormat(size, listOfNotNull(codec, hdr).joinToString(" "))
}

/** "English (AC3 5.1)": the short names, as the line beside the buttons has little room. */
internal fun audioName(t: Track): String = withFormat(languageOf(t), soundName(t, AUDIO - setOf("ac3", "eac3")))

/** "English Forced (PGS)". */
internal fun subtitleName(t: Track): String =
    withFormat(languageOf(t) + if (t.isForced) " Forced" else "", t.codec?.takeIf { it.isNotBlank() }?.let { SUBTITLES[it] ?: it.uppercase() })

/** A movie's facts as Plex's line has them: year, length, up to three genres, then the rating in a box. */
internal fun movieFacts(item: Item): List<HeroChip> = buildList {
    item.year?.let { add(HeroChip(it.toString(), ChipStyle.Plain)) }
    item.runtimeMs?.takeIf { it > 0 }?.let { add(HeroChip(shortLength(it), ChipStyle.Plain)) }
    if (item.genres.isNotEmpty()) add(HeroChip(item.genres.take(3).joinToString(", "), ChipStyle.Plain))
    item.contentRating?.takeIf { it.isNotBlank() }?.let { add(HeroChip(it, ChipStyle.Boxed)) }
}

/** "2h 29m", "2h" or "45m", to the nearest minute. */
internal fun shortLength(ms: Long): String {
    val minutes = Math.round(ms / 60_000.0)
    return listOfNotNull("${minutes / 60}h".takeIf { minutes >= 60 }, "${minutes % 60}m".takeIf { minutes < 60 || minutes % 60 > 0 }).joinToString(" ")
}

/** How far in a movie or episode someone is: the part watched and "1h 2m left"; null when not started or finished. */
data class ResumeBar(val fraction: Float, val left: String)

fun resumeBar(item: Item): ResumeBar? {
    val w = item.watch ?: return null
    if ((item.kind != "movie" && item.kind != "episode") || w.positionMs <= 0 || w.played) return null
    val total = w.durationMs ?: item.versions.firstOrNull()?.durationMs ?: return null
    if (total <= 0) return null
    val fraction = (w.positionMs.toFloat() / total).coerceIn(0f, 1f)
    // Whole minutes, and Ending in the last one, as on Home's cards: rounded, the same film had a minute more here.
    val minutes = (total - w.positionMs) / 60_000
    return ResumeBar(fraction, if (minutes < 1) "Ending" else "${shortLength(minutes * 60_000)} left")
}

/**
 * What the Technical details button opens, row for row as the web's: credits,
 * release and ratings, most of which the top of the page says already, then
 * each version's file, video, audio, subtitles and size.
 * Empty for a title with nothing to play (a show or season), as on the web.
 */
fun webFacts(item: Item): List<Fact> {
    if (item.versions.isEmpty()) return emptyList()
    val episode = item.kind == "episode"
    return buildList {
        if (item.directors.isNotEmpty()) add(Fact("Directed by", item.directors.joinToString(", ")))
        if (item.writers.isNotEmpty()) add(Fact("Written by", item.writers.joinToString(", ")))
        if (item.studios.isNotEmpty()) add(Fact(if (episode) "Network" else "Studio", item.studios.joinToString(", ")))
        if (item.countries.isNotEmpty()) add(Fact("Country", item.countries.joinToString(", ")))
        releaseDate(item.premiereDate)?.let { add(Fact(if (episode) "Aired" else "Released", it)) }
        ratingLines(item).takeIf { it.isNotEmpty() }?.let { add(Fact("Ratings", it)) }
        addAll(fileFacts(item))
    }
}

/** One line per rating, with the votes behind it when known: "IMDb 9.0 · 1M votes". */
private fun ratingLines(item: Item): String = listOf("imdb" to "IMDb", "tmdb" to "TMDb").mapNotNull { (key, name) ->
    item.ratings[key]?.let { score ->
        val votes = item.ratingVotes[key]?.takeIf { it > 0 }?.let { "${compactVotes(it)} vote${if (it == 1L) "" else "s"}" }
        listOfNotNull("$name ${oneDecimal(score)}", votes).joinToString(" · ")
    }
}.joinToString("\n")

/** "1 h 49 min", or "45 min" under an hour, as the web writes a runtime. */
fun webRuntime(ms: Long): String {
    val m = Math.round(ms / 60_000.0)
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

/** "1:02:03", or "4:05" under an hour. */
fun webClock(ms: Long): String {
    val t = Math.round(ms.coerceAtLeast(0) / 1000.0)
    val hh = t / 3600
    val mm = (t % 3600) / 60
    val ss = t % 60
    return if (hh > 0) "%d:%02d:%02d".format(Locale.US, hh, mm, ss) else "%d:%02d".format(Locale.US, mm, ss)
}

private fun oneDecimal(v: Double): String = "%.1f".format(Locale.US, v)

/** "April 10, 1957" for "1957-04-10"; null for anything else. */
fun releaseDate(ymd: String?): String? = try {
    ymd?.let { LocalDate.parse(it).format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)) }
} catch (_: DateTimeParseException) {
    null
}

/** "1M" for 1,010,165, "10.5K" for 10,538, "950" for 950. */
fun compactVotes(n: Long): String {
    fun one(v: Double, unit: String) = "%.1f".format(Locale.US, v).removeSuffix(".0") + unit
    return when {
        n >= 999_950 -> one(n / 1_000_000.0, "M")
        n >= 1_000 -> one(n / 1_000.0, "K")
        else -> n.toString()
    }
}
