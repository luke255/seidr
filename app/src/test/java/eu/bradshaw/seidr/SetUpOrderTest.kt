package eu.bradshaw.seidr

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * What a class's `init` launches may run on another thread before the class is finished, and a
 * property further down is still null then. (Connect crashed that way whenever something in the
 * background was the first to need it.) So such an `init` goes last.
 */
class SetUpOrderTest {
    private val property = Regex("""^    (@\S+ )?((private|internal|override|protected|lateinit) )*va[lr] .*""")

    /** Each class in [lines] whose launching `init` has a property below it that it wouldn't find. */
    private fun early(lines: List<String>): List<String> = lines.indices.filter { lines[it].startsWith("    init {") }.mapNotNull { start ->
        val end = if (lines[start].endsWith("}")) start else (start until lines.size).first { lines[it] == "    }" }
        if (lines.subList(start, end + 1).none { "launch" in it }) return@mapNotNull null
        val rest = lines.drop(end + 1).takeWhile { it != "}" }
        rest.firstOrNull { property.matches(it) && "=" in it && " by lazy" !in it && "get()" !in it }?.trim()
    }

    @Test fun nothingIsLaunchedBeforeItsClassIsSetUp() {
        val root = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        val found = root.walk().filter { it.extension == "kt" }
            // Screens' view models are made on the main thread, where what they launch also runs.
            // Graph's own init is written to need only what's above it.
            .filter { !it.path.contains("/ui/screens/") && it.name != "Graph.kt" }
            .flatMap { f -> early(f.readLines()).map { "${f.name}: $it" } }.toList()
        assertEquals(emptyList<String>(), found)
    }

    @Test fun itNoticesOne() {
        val bad = listOf("class A(scope: CoroutineScope) {", "    init {", "        scope.launch { later.clear() }", "    }", "    private val later = mutableListOf<Int>()", "}")
        assertEquals(1, early(bad).size)
        assertEquals(0, early(listOf(bad[0], bad[4], bad[1], bad[2], bad[3], bad[5])).size)
    }
}
