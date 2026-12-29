package io.github.pete_builds.vcrx.update

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import io.github.pete_builds.vcrx.net.ServerApi
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope

/** The [AppUpdater] of an app that is [version], for [platform]. */
fun appUpdater(context: Context, api: ServerApi, platform: String, version: String, scope: CoroutineScope): AppUpdater {
    val app = context.applicationContext
    return AppUpdater(
        api, platform, version, AndroidInstaller(app), PrefsUpdateMemory(app),
        UpdateDownload(api, platform, File(app.noBackupFilesDir, "update")), scope,
    )
}

/**
 * Android's PackageInstaller, through a session. Unlike opening the file with
 * an intent it needs no provider that shares files, no other app can answer
 * in the installer's place, and it says how the install ended.
 */
class AndroidInstaller(private val context: Context) : Installer {
    private val packages = context.packageManager

    override fun running(): PackageFacts =
        checkNotNull(facts { flags -> packages.getPackageInfo(context.packageName, flags) })

    override fun read(file: File): PackageFacts? = facts { flags -> packages.getPackageArchiveInfo(file.path, flags) }

    private fun facts(read: (flags: Int) -> PackageInfo?): PackageFacts? {
        val info = read(PackageManager.GET_META_DATA) ?: return null
        return PackageFacts(
            info.packageName,
            PackageInfoCompat.getLongVersionCode(info),
            signers(read).map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHex() }.toSet(),
            info.applicationInfo?.metaData?.getInt(NEEDS_SERVER_API) ?: 0,
        )
    }

    @Suppress("DEPRECATION", "PackageManagerGetSignatures") // Every certificate is compared, not only one.
    private fun signers(read: (flags: Int) -> PackageInfo?): List<Signature> {
        if (Build.VERSION.SDK_INT >= 28) {
            read(PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() }?.let { return it.toList() }
        }
        // Before Android 9, and where a later one leaves signingInfo out for a file.
        return read(PackageManager.GET_SIGNATURES)?.signatures.orEmpty().toList()
    }

    override fun allowed(): Boolean = packages.canRequestPackageInstalls()

    override fun playing(): Boolean = context.getSystemService(AudioManager::class.java).isMusicActive

    override fun open(size: Long): InstallSession {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(size)
            // Never silent, also where Android would let an app update itself without asking.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        return Session(packages.packageInstaller.createSession(params))
    }

    private inner class Session(private val id: Int) : InstallSession {
        private val installer = packages.packageInstaller
        private var receiver: BroadcastReceiver? = null

        override fun copy(file: File) = installer.openSession(id).use { session ->
            session.openWrite("app.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
        }

        override fun commit(reply: (InstallReply) -> Unit) {
            val action = "${context.packageName}.UPDATE_RESULT"
            val listener = object : BroadcastReceiver() {
                override fun onReceive(received: Context, intent: Intent) {
                    if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) == id) reply(read(intent))
                }
            }
            ContextCompat.registerReceiver(context, listener, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            receiver = listener
            val result = PendingIntent.getBroadcast(
                context, id, Intent(action).setPackage(context.packageName),
                // Android fills in the result, so it must be able to change the intent.
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
            )
            installer.openSession(id).use { it.commit(result.intentSender) }
        }

        private fun read(intent: Intent): InstallReply {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
                return InstallReply.Ended(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            }
            val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            return InstallReply.Question(question?.let { { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } })
        }

        override fun close() {
            receiver?.let { runCatching { context.unregisterReceiver(it) } }
            // Throws for one that Android has already ended.
            runCatching { installer.abandonSession(id) }
        }
    }

    companion object {
        /** The manifest entry that says the oldest server API the app works with. */
        const val NEEDS_SERVER_API = "io.github.pete_builds.vcrx.needs_server_api"

        /** Opens Android's page that lets this app install apps. False when the device has none to open. */
        fun openPermission(context: Context): Boolean = try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

private class PrefsUpdateMemory(context: Context) : UpdateMemory {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    override var choices: UpdateChoices
        get() = UpdateChoices(prefs.getString("skipped", null), prefs.getLong("remind_at", 0), prefs.getString("tried", null))
        set(value) = prefs.edit {
            putString("skipped", value.skipped)
            putLong("remind_at", value.remindAt)
            putString("tried", value.tried)
        }
}
