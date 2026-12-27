package com.modporter.core.transforms.build

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class DataRunInputsTest {
    @TempDir lateinit var root: Path

    private fun script(args: String) = """
        plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
        minecraft {
            runs {
                client { args '--existing-mod', 'client_only' }
                /* data { args '--existing', file('fake') } */
                data {
                    // args '--existing-mod', 'ignored'
                    $args
                }
                server { args '--existing', file('server_only') }
            }
        }
        dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
    """.trimIndent()

    @Test fun rendersOnlyActiveInputsInArgumentOrder() {
        val build = root.resolve("build.gradle")
        root.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        build.writeText(script("""
            args '--mod', mod_id, '--all', '--output', file('src/generated/resources/'),
                '--existing', file('src/generated/resources/'), /* repeatable */ '--existing-mod', 'first_addon'
            args("--existing", project.file("src/main/resources/").absolutePath, "--existing-mod", "other_addon")
        """.trimIndent()))
        val result = BuildSystemPass().apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = build.readText()
        assertContains(output, "programArguments.addAll '--mod', project.mod_id, '--all', '--output', " +
            "file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/generated/resources/').getAbsolutePath(), " +
            "'--existing-mod', 'first_addon', '--existing', file('src/main/resources/').getAbsolutePath(), '--existing-mod', 'other_addon'")
        for (ignored in listOf("fake", "client_only", "ignored", "server_only")) assertFalse(ignored in output, output)
    }

    @Test fun preservesRepeatedRootsAndIds() {
        val pair = "'--existing', file('pack'), '--existing-mod', 'addon'"
        assertEquals(", '--existing', file('pack').getAbsolutePath(), '--existing-mod', 'addon'".repeat(2),
            DataRunInputs.render("{ runs { data { args $pair, $pair } } }"))
        assertNull(DataRunInputs.render("{ runs { client { args $pair } } }"))
    }

    @Test fun refusesUnknownSourcesAndConflictingRuns() {
        for (content in listOf(
            "data { args '--existing-mod', someProvider.get() }",
            "data { args '--existing', file(dynamicPath) }",
            "data { args '--existing-mod', 'a' + suffix }",
            "data { args '--existing-mod' }",
            "data { args '--existing', file('../secret') }",
            "data { args '--existing-mod', 'ok' } data { args '--existing-mod', 'other' }",
            "data { if (dev) { args '--existing-mod', 'maybe' } }",
            "data { args values }",
            "configureEach { args '--existing-mod', 'maybe' } data {}"
        )) {
            val failure = assertFailsWith<IllegalStateException>(content) {
                DataRunInputs.render("{ runs { $content } }")
            }
            assertContains(failure.message.orEmpty(), "Cannot prove data run inputs")
        }
    }

    @Test fun dynamicRunFailsBeforeReplacingBuildScript() {
        val file = root.resolve("build.gradle")
        val input = script("args '--existing-mod', modProvider.get()")
        file.writeText(input)
        val result = BuildSystemPass().apply(root)
        assertTrue(result.errors.any { "Cannot prove data run inputs" in it }, result.errors.joinToString())
        assertEquals(input, file.readText())
    }
}
