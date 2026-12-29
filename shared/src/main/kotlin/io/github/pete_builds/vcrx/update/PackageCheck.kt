package io.github.pete_builds.vcrx.update

/** What Android reads out of an installed app or an app file. */
data class PackageFacts(
    val packageName: String,
    val versionCode: Long,
    /** SHA-256 of each signing certificate. */
    val signers: Set<String>,
    /** The API version of the oldest server the app works with, 0 when it does not say. */
    val needsServerApi: Int = 0,
)

/**
 * Whether the [downloaded] file may go to Android's installer to replace the
 * [running] app; null is yes. The server is not trusted with this: a file from
 * it counts only when it is this app, signed with the same certificates, and
 * newer. [downloaded] is null when Android could not read the file.
 */
fun refusal(running: PackageFacts, downloaded: PackageFacts?, serverApi: Int): Refusal? = when {
    downloaded == null -> Refusal.UNREADABLE
    downloaded.packageName != running.packageName -> Refusal.WRONG_PACKAGE
    // No certificate on either side proves nothing, so it is a refusal too.
    downloaded.signers.isEmpty() || downloaded.signers != running.signers -> Refusal.WRONG_SIGNER
    downloaded.versionCode <= running.versionCode -> Refusal.NOT_NEWER
    downloaded.needsServerApi > serverApi -> Refusal.SERVER_TOO_OLD
    else -> null
}
