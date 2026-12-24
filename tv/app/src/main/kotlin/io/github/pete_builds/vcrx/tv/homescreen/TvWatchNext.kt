package io.github.pete_builds.vcrx.tv.homescreen

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import android.util.Log
import io.github.pete_builds.vcrx.tv.ui.MainActivity
import org.json.JSONObject

/**
 * [WatchNextScreen] over the platform's TV provider, which shows an app only its
 * own rows. A device without that provider has no such row, so every call is
 * allowed to fail.
 */
class TvWatchNext(context: Context) : WatchNextScreen {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("home_screen", Context.MODE_PRIVATE)
    private val resolver = app.contentResolver

    override fun rows(): List<Published>? = attempt(null) {
        val columns = arrayOf(
            TvContract.BaseTvColumns._ID,
            WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
            BROWSABLE,
            WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_DATA,
            WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
            WatchNextPrograms.COLUMN_POSTER_ART_URI,
        )
        resolver.query(WatchNextPrograms.CONTENT_URI, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val data = cursor.getBlob(3)?.toString(Charsets.UTF_8).orEmpty()
                    add(
                        Published(
                            rowId = cursor.getLong(0),
                            key = cursor.getString(1).orEmpty(),
                            shown = cursor.getInt(2) != 0,
                            print = data.substringBefore('|'),
                            engagedAt = cursor.getLong(4),
                            picture = cursor.getString(5)?.let { Pictures.name(Uri.parse(it).pathSegments) }
                                ?.takeIf { Pictures.file(app, it).exists() },
                            art = data.substringAfter('|', "").ifEmpty { null },
                        ),
                    )
                }
            }
        }
    }

    override fun insert(card: Card, picture: ByteArray?) = attempt(Unit) {
        val name = picture?.let { Pictures.save(app, it) }
        resolver.insert(WatchNextPrograms.CONTENT_URI, values(card, name, WatchNextRules.heldArt(null, card, name != null)))
        Unit
    }

    override fun update(row: Published, card: Card, picture: ByteArray?) = attempt(Unit) {
        val fresh = picture?.let { Pictures.save(app, it) }
        val art = WatchNextRules.heldArt(row, card, fresh != null)
        val name = fresh ?: row.picture.takeIf { art != null }
        resolver.update(uri(row), values(card, name, art), null, null)
        if (name != row.picture) row.picture?.let { Pictures.file(app, it).delete() }
        Unit
    }

    override fun delete(row: Published) = attempt(Unit) {
        resolver.delete(uri(row), null, null)
        row.picture?.let { Pictures.file(app, it).delete() }
        Unit
    }

    override fun deleteAll() {
        // The pictures first: whatever happens to the rows, nothing can be opened.
        Pictures.deleteAll(app)
        attempt(Unit) {
            resolver.delete(WatchNextPrograms.CONTENT_URI, null, null)
            Unit
        }
    }

    override var dismissed: Map<String, Long>
        get() {
            val saved = JSONObject(prefs.getString(KEY_DISMISSED, null) ?: "{}")
            return saved.keys().asSequence().associateWith { saved.getLong(it) }
        }
        set(value) = prefs.edit().putString(KEY_DISMISSED, JSONObject(value).toString()).apply()

    override var publishedFor: String?
        get() = prefs.getString(KEY_SESSION, null)
        set(value) {
            prefs.edit().putString(KEY_SESSION, value).commit()
        }

    private fun uri(row: Published) = ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, row.rowId)

    private fun values(card: Card, picture: String?, art: String?) = ContentValues().apply {
        put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, card.key)
        put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_DATA, "${card.print}|${art.orEmpty()}".toByteArray())
        put(WatchNextPrograms.COLUMN_TYPE, if (card.episode) WatchNextPrograms.TYPE_TV_EPISODE else WatchNextPrograms.TYPE_MOVIE)
        put(
            WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
            if (card.positionMs > 0) WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else WatchNextPrograms.WATCH_NEXT_TYPE_NEXT,
        )
        put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, card.engagedAt)
        put(WatchNextPrograms.COLUMN_TITLE, card.title)
        put(WatchNextPrograms.COLUMN_EPISODE_TITLE, card.episodeTitle)
        put(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, card.season?.toString())
        put(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, card.number?.toString())
        put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, card.positionMs.toInt())
        put(WatchNextPrograms.COLUMN_DURATION_MILLIS, card.durationMs?.toInt())
        put(WatchNextPrograms.COLUMN_POSTER_ART_URI, picture?.let { Pictures.uri(app, it).toString() })
        put(
            WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            if (art == "poster") WatchNextPrograms.ASPECT_RATIO_2_3 else WatchNextPrograms.ASPECT_RATIO_16_9,
        )
        put(WatchNextPrograms.COLUMN_INTENT_URI, pressIntent(card).toUri(Intent.URI_INTENT_SCHEME))
    }

    private fun pressIntent(card: Card) = Intent(app, MainActivity::class.java)
        .setAction(ACTION_PRESS)
        .putExtra(EXTRA_SERVER, card.key.substringBefore(':'))
        .putExtra(EXTRA_USER, card.userId)
        .putExtra(EXTRA_ITEM, card.itemId)

    private fun <T> attempt(otherwise: T, call: () -> T): T = try {
        call()
    } catch (e: Exception) {
        Log.w("WatchNext", "The home screen's row could not be changed", e)
        otherwise
    }

    companion object {
        private const val BROWSABLE = "browsable"
        private const val KEY_DISMISSED = "dismissed"
        private const val KEY_SESSION = "published_for"
        private const val ACTION_PRESS = "io.github.pete_builds.vcrx.tv.OPEN_CARD"
        private const val EXTRA_SERVER = "card_server"
        private const val EXTRA_USER = "card_user"
        private const val EXTRA_ITEM = "card_item"

        /** The card that started the app, or null for any other start. */
        fun press(intent: Intent?): CardPress? {
            if (intent?.action != ACTION_PRESS || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            val server = intent.getStringExtra(EXTRA_SERVER) ?: return null
            val user = intent.getLongExtra(EXTRA_USER, 0)
            val item = intent.getLongExtra(EXTRA_ITEM, 0)
            return if (user > 0 && item > 0) CardPress(server, user, item) else null
        }
    }
}
