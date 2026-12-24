package io.github.pete_builds.vcrx.tv.homescreen

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom

/**
 * The pictures behind the home screen's cards. The home screen loads a card's
 * picture itself, so it must be able to open it without this app's session and
 * without a token in any address. Each picture is a copy under a random name,
 * served by [HomePictureProvider], which lists nothing: only something that can
 * read our rows learns a name, and a cleared row deletes its file.
 */
object Pictures {
    private val NAME = Regex("[0-9a-f]{32}")

    fun authority(context: Context) = "${context.packageName}.homeart"

    fun newName(): String = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

    /** The picture name in an address's path, or null for anything else. */
    fun name(segments: List<String>): String? = segments.singleOrNull()?.takeIf(NAME::matches)

    private fun dir(context: Context) = File(context.filesDir, "homeart")

    fun uri(context: Context, name: String): Uri = Uri.parse("content://${authority(context)}/$name")

    fun file(context: Context, name: String) = File(dir(context), name)

    fun save(context: Context, bytes: ByteArray): String {
        dir(context).mkdirs()
        return newName().also { file(context, it).writeBytes(bytes) }
    }

    fun deleteAll(context: Context) {
        dir(context).deleteRecursively()
    }
}

/** Read only, one picture by its exact name. No listing, no writing, no other file. */
class HomePictureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context
        val name = Pictures.name(uri.pathSegments)
        if (context == null || mode != "r" || name == null) throw FileNotFoundException()
        return ParcelFileDescriptor.open(Pictures.file(context, name), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
}
