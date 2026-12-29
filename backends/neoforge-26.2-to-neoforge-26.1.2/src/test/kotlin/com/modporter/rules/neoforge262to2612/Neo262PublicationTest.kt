package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.Pipeline
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge262to2612.Neo262Transaction.Step
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Neo262PublicationTest {
    private val route = requireNotNull(MigrationRoutes.get("neoforge-26.2-to-neoforge-26.1.2"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target))
    private fun pipeline() = Pipeline(Neo262To2612Rules.create(context, PipelineOptions()), migrationContext = context)

    @Test
    fun secondInstallAndFinalDeleteRestoreTreeInReverse(@TempDir root: Path) {
        val first = root.resolve("first").apply { writeText("before\r\n") }
        val added = root.resolve("new/deep/second")
        val last = root.resolve("last").apply { writeText("original") }
        val edits = linkedMapOf(first to "after", added to "new", last to null)
        for ((step, target, expected) in listOf(
            Triple(Step.PREPARED, last, emptyList()),
            Triple(Step.INSTALL, added, listOf(first)),
            Triple(Step.DELETE, last, listOf(added, first)),
            Triple(Step.INSTALLED, last, listOf(last, added, first)),
            Triple(Step.CLEANUP, last, listOf(last, added, first)),
        )) {
            val restored = mutableListOf<Path>()
            val tx = Neo262Transaction { event, path ->
                if (event == Step.RESTORE) restored.add(path)
                if (event == step && target == path) {
                    if (event != Step.PREPARED) assertEquals("after", first.readText())
                    throw IOException("injected $step")
                }
            }
            val failure = assertFailsWith<IOException> { tx.publish(root, edits) }
            assertTrue(failure.suppressed.isEmpty())
            assertEquals(expected, restored)
            assertEquals("before\r\n", first.readText())
            assertEquals("original", last.readText())
            assertEquals(setOf(first, last), root.listDirectoryEntries().toSet())
        }
        assertFailsWith<IllegalStateException> {
            Neo262Transaction { event, path ->
                if (event == Step.INSTALL && path == added) {
                    added.parent.listDirectoryEntries(".modporter-stage-*").single().writeText("tampered")
                }
            }.publish(root, edits)
        }
        assertEquals("before\r\n", first.readText())
        assertEquals(setOf(first, last), root.listDirectoryEntries().toSet())
        Neo262Transaction().publish(root, edits)
        assertEquals("after", first.readText())
        assertEquals("new", added.readText())
        assertFalse(last.exists())
    }

    @Test
    fun failedRestoreRetainsVerifiedCopyAndOriginalFailure(@TempDir root: Path) {
        val file = root.resolve("file").apply { writeText("original") }
        val failure = assertFailsWith<IOException> {
            Neo262Transaction { event, _ ->
                if (event == Step.INSTALLED || event == Step.RESTORE) throw IOException(event.name)
            }.publish(root, mapOf(file to "new"))
        }
        assertEquals("INSTALLED", failure.message)
        assertEquals("RESTORE", failure.suppressed.single().message)
        assertEquals("original", root.listDirectoryEntries(".modporter-recovery-*").single().readText())
    }

    @Test
    fun refusesUnboundPackTokensAndDiscardsEarlierEdits(@TempDir root: Path) {
        val build = root.resolve("build.gradle").apply { writeText("neoForge { version = '26.2.0.95' }") }
        val props = root.resolve("gradle.properties").apply { writeText("minecraft_version=26.2\n") }
        val pack = root.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
        val pipe = pipeline()
        for (bounds in listOf(
            """"min_format":${'$'}{unbound},"max_format":107.1""",
            """"min_format":107.1,"max_format":${'$'}{unbound}""",
            """"pack_format":${'$'}{pack_format_number}""",
        )) {
            val before = """{"pack":{$bounds}}"""
            pack.writeText(before)
            val result = pipe.run(root)
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all { it.changes == 0 && it.hiddenChanges == 0 })
            assertEquals(Neo262To2612ResourcesPass.RULE_PACK_MCMETA_REFUSED,
                result.passResults.flatMap { it.refusals }.single().ruleId)
            assertEquals(before, pack.readText())
            assertEquals("minecraft_version=26.2\n", props.readText())
            assertEquals("neoForge { version = '26.2.0.95' }", build.readText())
        }
        pack.writeText("""{"pack":{"min_format":107.1,"max_format":107.1}}""")
        val applied = pipe.run(root)
        assertEquals(0, applied.totalErrors)
        assertTrue(applied.passResults.first().changes.any { it.ruleId == Neo262To2612BuildPass.RULE_PROPERTIES })
        assertEquals(1, applied.passResults.last().changeCount)
        assertEquals("minecraft_version=26.1.2\n", props.readText())
    }

    @Test
    fun disjointRootsProducePortableReportsWithoutSourceOrExceptionSecrets(@TempDir temp: Path) {
        val output = temp.resolve("reports").createDirectories()
        val generator = ReportGenerator()
        fun render(key: String, invalid: Boolean): List<String> {
            val root = temp.resolve("private-$key").createDirectories()
            root.resolve("build.gradle").writeText("neoForge { version = '26.2.0.95' }")
            root.resolve("gradle.properties").writeText("org.gradle.java.home=$root\npassword=PRIVATE_CANARY\nminecraft_version=26.2\n")
            val pack = root.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
            pack.writeText(if (invalid) """{"pack":{"min_format":$root/PRIVATE_CANARY}}""" else """{"pack":{"pack_format":88}}""")
            val result = pipeline().run(root)
            val md = output.resolve("$key.md")
            val json = output.resolve("$key.json")
            generator.generate(result, md)
            generator.generateRuleReport(result, json)
            if (invalid) {
                assertEquals(0, result.totalChanges)
                for (text in listOf(md.readText(), json.readText())) {
                    assertTrue("src/main/resources/pack.mcmeta" in text)
                    assertTrue(Neo262To2612ResourcesPass.RULE_PACK_MCMETA_REFUSED in text)
                }
            } else {
                assertTrue(result.totalChanges >= 2)
                assertTrue(result.passResults.flatMap { it.changes }.all { !it.file.isAbsolute && it.before.isEmpty() })
            }
            return listOf(md.readText(), json.readText()).onEach {
                assertFalse("PRIVATE_CANARY" in it || "private-$key" in it || temp.toString() in it)
            }
        }
        assertEquals(render("alpha", true), render("beta", true))
        assertEquals(render("gamma", false), render("delta", false))
    }
}
