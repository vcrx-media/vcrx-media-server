package io.github.pete_builds.vcrx.tv.ui.friends

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Friends' pictures go through their own client, so a slow friend holds up only
 * its own pictures. There is no device here, so this reads the source of every
 * place that draws one.
 */
class FriendPicturesTest {
    private val ui = File("src/main/kotlin/io/github/pete_builds/vcrx/tv/ui")

    private fun calls(file: File, name: String) = file.readLines().withIndex()
        .filter { (_, line) -> Regex("""(?<!fun )\b$name\(""").containsMatchIn(line) }
        // A call may run over a few lines.
        .map { (i, _) -> "${file.name}:${i + 1}" to file.readLines().drop(i).take(4).joinToString(" ") }

    @Test
    fun everyPictureOnAFriendsScreenUsesTheFriendsClient() {
        val files = File(ui, "friends").listFiles().orEmpty().filter { it.extension == "kt" }
        val images = files.flatMap { calls(it, "AsyncImage") }
        assertTrue("no picture found from ${File(".").absolutePath}", images.isNotEmpty())
        assertEquals(emptyList<String>(), images.filterNot { "friendImages" in it.second }.map { it.first })
        assertEquals(emptyList<String>(), files.flatMap { calls(it, "Artwork") }.filterNot { "peerId" in it.second }.map { it.first })
    }

    @Test
    fun aCardOfAFriendsTitleUsesTheFriendsClient() {
        val images = calls(File(ui, "components/PosterCard.kt"), "AsyncImage")
        assertTrue(images.isNotEmpty())
        assertTrue(images.all { "if (peerId != null) context.graph.friendImages" in it.second })
    }
}
