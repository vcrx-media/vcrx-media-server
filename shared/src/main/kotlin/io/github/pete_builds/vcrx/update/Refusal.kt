package io.github.pete_builds.vcrx.update

import android.content.pm.PackageInstaller

/** Why an update was not handed to Android's installer, in the words the person sees. */
enum class Refusal(val message: String) {
    CUT_OFF("The download stopped before the end. Check the connection to the server and try again."),
    WRONG_FILE("The file that arrived is not the one the server announced, so it was deleted. Try again."),
    NO_SPACE("There is not enough free space for the update. Free some space and try again."),
    CANNOT_SAVE("This device could not save the update. Restart it and try again."),
    UNREADABLE("The file is not an app Android can read, so it was deleted."),
    WRONG_PACKAGE("The file is a different app, not this one, so it was deleted."),
    WRONG_SIGNER("The update was not signed by whoever signed this app, so it was deleted. Ask the person who runs the server where the file came from."),
    NOT_NEWER("The update is not newer than this app, so it was deleted."),
    SERVER_TOO_OLD("The new app needs a newer server. Ask the person who runs the server to update it first."),
}

class UpdateRefused(val why: Refusal, cause: Throwable? = null) : Exception(why.message, cause)

/** What the person is told when Android ended an install with [status]; null when it worked. */
fun installFailure(status: Int, detail: String?): String? = when (status) {
    PackageInstaller.STATUS_SUCCESS -> null
    PackageInstaller.STATUS_FAILURE_ABORTED -> "Nothing was installed. The app you have still works."
    PackageInstaller.STATUS_FAILURE_STORAGE -> Refusal.NO_SPACE.message
    PackageInstaller.STATUS_FAILURE_BLOCKED -> "This device blocked the update. The app you have still works."
    PackageInstaller.STATUS_FAILURE_CONFLICT -> "Android says the update does not match the app you have, so nothing was installed."
    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "The update does not run on this device, so nothing was installed."
    else -> "Android could not install the update" + (if (detail.isNullOrBlank()) "" else " ($detail)") + ". The app you have still works."
}

/** Android has no screen here to ask the person on, or would not open it. */
const val NO_QUESTION = "This device could not show Android's question, so nothing was installed. The app you have still works."

/** What to do after an install that did not go through. */
const val RECOVERY = "The last update did not finish. The app you have still works. Try Install again. " +
    "If it fails again, restart this device and check its free space. " +
    "Do not uninstall the app first: that signs this device out and deletes what it downloaded."
