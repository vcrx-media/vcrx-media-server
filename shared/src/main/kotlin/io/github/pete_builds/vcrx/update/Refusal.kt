package io.github.pete_builds.vcrx.update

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
