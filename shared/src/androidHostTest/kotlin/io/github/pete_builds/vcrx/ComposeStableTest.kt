package io.github.pete_builds.vcrx

import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Keeps src/compose-stable.conf in step with the shared classes. */
class ComposeStableTest {
    // Unit tests run from the module directory.
    private val root = File("src/commonMain/kotlin")
    private val listed = File("src/compose-stable.conf").readLines().filter { it.isNotBlank() && !it.startsWith("//") }

    private val dataClasses = root.walk().filter { it.extension == "kt" }.flatMap { file ->
        val pkg = file.parentFile.relativeTo(root).path.replace(File.separatorChar, '.')
        Regex("""^data class (\w+)""", RegexOption.MULTILINE).findAll(file.readText()).map { "$pkg.${it.groupValues[1]}" }
    }.toSet()

    /** True when nothing [c] holds can change or is a list: numbers, text and classes that are flat themselves. */
    private fun isFlat(c: Class<*>): Boolean = c.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.all {
        Modifier.isFinal(it.modifiers) &&
            (it.type.isPrimitive || it.type.name.startsWith("java.lang.") || (it.type.name in dataClasses && isFlat(it.type)))
    }

    @Test
    fun everyFlatClassIsListed() {
        assertTrue(dataClasses.size > 50, "found ${dataClasses.size} data classes; the pattern is stale")
        assertEquals(emptyList(), dataClasses.filter { isFlat(Class.forName(it)) } - listed.toSet(), "missing from compose-stable.conf")
    }

    @Test
    fun everyListedClassExists() {
        assertEquals(emptyList(), listed - dataClasses)
    }
}
