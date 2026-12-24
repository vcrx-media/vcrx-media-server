package io.github.pete_builds.vcrx.mobile.ui

/**
 * The notifications that open [MainActivity]. Android hands back one PendingIntent
 * for one request code and intent, whatever the extras say, so each notification
 * needs a request code of its own or the last one built decides where both lead.
 */
enum class NotificationOpen(val requestCode: Int) {
    Playback(0),
    Downloads(1),
}
