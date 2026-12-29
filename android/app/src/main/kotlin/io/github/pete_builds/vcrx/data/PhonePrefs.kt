package io.github.pete_builds.vcrx.data

import android.content.Context
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.net.MusicAlbum
import io.github.pete_builds.vcrx.net.User
import io.github.pete_builds.vcrx.player.NextEpisode
import kotlinx.serialization.builtins.ListSerializer

/** The phone's own choices and the little it keeps for offline starts. Never the token. */
class PhonePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("phone", Context.MODE_PRIVATE)

    /** Downloads wait for Wi-Fi (an unmetered network). On by default. */
    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    /** The speed books play at, kept between books as the TV does. */
    var bookSpeed: Float
        get() = prefs.getFloat(KEY_BOOK_SPEED, 1f)
        set(value) = prefs.edit().putFloat(KEY_BOOK_SPEED, value).apply()

    /** The speed podcast episodes play at, apart from books'. Music always plays at 1. */
    var podcastSpeed: Float
        get() = prefs.getFloat(KEY_PODCAST_SPEED, 1f)
        set(value) = prefs.edit().putFloat(KEY_PODCAST_SPEED, value).apply()

    /** When casting: whether the next episode starts by itself, and after how many seconds. As on the TV. */
    var autoPlayNext: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PLAY_NEXT, NextEpisode.AUTO_PLAY)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PLAY_NEXT, value).apply()

    var countdownSeconds: Int
        get() = prefs.getInt(KEY_COUNTDOWN_SECONDS, NextEpisode.COUNTDOWN)
        set(value) = prefs.edit().putInt(KEY_COUNTDOWN_SECONDS, value).apply()

    fun cachedMe(): User? = prefs.getString(KEY_ME, null)?.let { runCatching { ApiJson.decodeFromString(User.serializer(), it) }.getOrNull() }

    fun saveMe(user: User?) {
        prefs.edit().apply { if (user == null) remove(KEY_ME) else putString(KEY_ME, ApiJson.encodeToString(User.serializer(), user)) }.apply()
    }

    fun cachedLibraries(): List<Library> = prefs.getString(KEY_LIBRARIES, null)
        ?.let { runCatching { ApiJson.decodeFromString(ListSerializer(Library.serializer()), it) }.getOrNull() }
        ?: emptyList()

    fun saveLibraries(list: List<Library>) {
        prefs.edit().putString(KEY_LIBRARIES, ApiJson.encodeToString(ListSerializer(Library.serializer()), list)).apply()
    }

    /** Albums played lately, newest first, for Android Auto's Continue listening. */
    fun recentAlbums(): List<MusicAlbum> = prefs.getString(KEY_RECENT_ALBUMS, null)
        ?.let { runCatching { ApiJson.decodeFromString(ListSerializer(MusicAlbum.serializer()), it) }.getOrNull() }
        ?: emptyList()

    fun notePlayed(album: MusicAlbum) {
        val list = (listOf(album) + recentAlbums().filter { it.id != album.id }).take(12)
        prefs.edit().putString(KEY_RECENT_ALBUMS, ApiJson.encodeToString(ListSerializer(MusicAlbum.serializer()), list)).apply()
    }

    fun clearAccountData() {
        prefs.edit().remove(KEY_ME).remove(KEY_LIBRARIES).remove(KEY_RECENT_ALBUMS).apply()
    }

    private companion object {
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_AUTO_PLAY_NEXT = "auto_play_next"
        const val KEY_COUNTDOWN_SECONDS = "countdown_seconds"
        const val KEY_ME = "me"
        const val KEY_LIBRARIES = "libraries"
        const val KEY_RECENT_ALBUMS = "recent_albums"
        const val KEY_BOOK_SPEED = "book_speed"
        const val KEY_PODCAST_SPEED = "podcast_speed"
    }
}
