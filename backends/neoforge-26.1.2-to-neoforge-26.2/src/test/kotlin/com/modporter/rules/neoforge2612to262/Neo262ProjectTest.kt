package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo262ProjectTest {
    private val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-26.2"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target))
    private val script = """
        plugins {
            id 'net.neoforged.moddev' version '2.0.141'
        }
        configurations {
            runtimeClasspath.extendsFrom localRuntime
        }
        dependencies {
            compileOnly "mezz.jei:jei-${'$'}{jei_minecraft}-common-api:${'$'}{jei_version}"
            compileOnly "mezz.jei:jei-${'$'}{jei_minecraft}-neoforge-api:${'$'}{jei_version}"
            localRuntime "mezz.jei:jei-${'$'}{jei_minecraft}-neoforge:${'$'}{jei_version}"
        }
    """.trimIndent() + "\n"

    private fun fixture(root: Path): Path {
        val resources = root.resolve("src/main/resources").createDirectories()
        root.resolve("build.gradle").writeText(script)
        root.resolve("gradle.properties").writeText("mc_version=26.1.2\r\njei_minecraft=26.1.2\r\njei_version=29.5.0.26\r\n")
        root.resolve("src/main/java").createDirectories().resolve("Sample.java").writeText(
            "import net.minecraft.core.BlockPos;\nclass Sample { Object center(BlockPos p) { return p.getCenter(); } }\n"
        )
        resources.resolve("data/neoforge/loot_modifiers").createDirectories()
            .resolve("global_loot_modifiers.json").writeText("""{"entries":[]}""")
        root.resolve("unrelated.bin").writeBytes(byteArrayOf(0, 7, -1))
        return resources.resolve("pack.mcmeta").also { it.writeText("""{"pack":{"min_format":[84,0]}}""") }
    }

    private fun tree(root: Path) = Files.walk(root).use { files ->
        files.toList().associate { root.relativize(it) to if (it.isDirectory()) null else it.readBytes().toList() }
    }

    private fun migrate(root: Path, dry: Boolean = false): PipelineResult =
        Pipeline(Neo262RulePackProvider().create(context, PipelineOptions()), dryRun = dry, migrationContext = context).run(root)

    private fun veto(result: PipelineResult, rule: String): RuleRefusal {
        assertEquals(0, result.totalChanges)
        val outcomes = result.passResults.flatMap { it.ruleOutcomes() }
        assertTrue(outcomes.all { it.changes == 0 && it.hiddenChanges == 0 })
        assertTrue(outcomes.single { it.ruleId == rule }.let { it.registered && it.refused == 1 })
        return result.passResults.flatMap { it.refusals }.single { it.ruleId == rule }
    }

    @Test
    fun lateResourceVetoDiscardsJeiJavaAndDeletion(@TempDir root: Path) {
        val pack = fixture(root)
        val before = tree(root)
        val preview = migrate(root, dry = true)
        assertTrue(preview.passResults.all { it.changeCount > 0 }, preview.summary())
        assertEquals(before, tree(root))
        pack.writeText("{\n\"pack\": {")
        val malformed = tree(root)
        val refusal = veto(migrate(root), Neo262ResourcesPass.RULE_PACK_MCMETA_REFUSED)
        assertEquals(root.relativize(pack), refusal.file)
        assertEquals(malformed, tree(root))
    }

    @Test
    fun successfulCommitPreservesRuleOwnershipAndIsIdempotent(@TempDir root: Path) {
        fixture(root)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.summary())
        assertTrue(result.passResults.flatMap { it.notes }.any { it.section == "Cleanup" && "retained" in it.text.lowercase() })
        assertEquals(10, root.listDirectoryEntries(".neo262-*.retired").size)
        assertTrue(result.passResults.all { it.changes.isNotEmpty() })
        assertTrue(result.passResults.all { p -> p.changes.all { it.ruleId in p.registeredRuleIds && !it.file.isAbsolute } })
        assertTrue("jei_version=30.7.0.41" in root.resolve("gradle.properties").readText())
        assertTrue("p.getCenter()" !in root.resolve("src/main/java/Sample.java").readText())
        assertFalse(root.resolve("src/main/resources/data/neoforge/loot_modifiers/global_loot_modifiers.json").exists())
        val committed = tree(root)
        val repeat = migrate(root)
        assertEquals(0, repeat.totalChanges)
        assertEquals(0, repeat.totalErrors)
        assertEquals(committed, tree(root))
    }

    @Test
    fun rollbackAtEveryBoundaryIncludesDeletionAndRestoresInReverse(@TempDir root: Path) {
        fixture(root)
        val before = tree(root)
        val retained = mutableMapOf<Path, List<Byte>>()
        val steps = listOf(Neo262Project.Step.PREPARE, Neo262Project.Step.INSTALL, Neo262Project.Step.INSTALLED)
        for (step in steps) for (index in 1..5) {
            val installed = mutableListOf<Path>()
            val restored = mutableListOf<Path>()
            var seen = 0
            val passes = Neo262Rules.coordinated(context) { event, file ->
                if (event == Neo262Project.Step.INSTALLED) installed.add(file)
                if (event == Neo262Project.Step.RESTORE) restored.add(file)
                if (event == Neo262Project.Step.BEFORE_DELETE) {
                    assertEquals(root, file.parent)
                    assertTrue(file.name.endsWith(".retired"))
                    assertNull(retained.put(root.relativize(file), file.readBytes().toList()))
                }
                if (step == event && ++seen == index) throw IOException("Injected $event")
            }
            val result = Pipeline(passes).run(root)
            assertEquals(1, result.totalErrors, "$step $index")
            assertEquals(0, result.totalChanges)
            assertEquals(installed.reversed(), restored)
            assertEquals(before + retained, tree(root))
        }
    }

    @Test
    fun replacementAfterFinalRetirementVerificationSurvivesCommitAndRollback(@TempDir dir: Path) {
        for (rollback in listOf(false, true)) for (sameBytes in listOf(false, true)) {
            val root = dir.resolve("case-$rollback-$sameBytes").createDirectories()
            fixture(root)
            val live = root.resolve("gradle.properties")
            val original = live.readBytes()
            val witness = root.resolve("witness")
            var replaced: Path? = null
            val result = Pipeline(Neo262Rules.coordinated(context) { step, path ->
                if (rollback && step == Neo262Project.Step.INSTALLED) throw IOException("force rollback")
                if (step == Neo262Project.Step.BEFORE_DELETE && replaced == null) {
                    val foreign = root.resolve("foreign")
                    if (sameBytes) Files.copy(path, foreign) else foreign.writeText("other writer")
                    Files.createLink(witness, foreign)
                    Files.move(foreign, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    replaced = path
                }
            }).run(root)
            assertTrue(Files.isSameFile(witness, requireNotNull(replaced)))
            if (!sameBytes) assertEquals("other writer", witness.readText())
            assertTrue(result.passResults.flatMap { it.notes }.any { it.section == "Cleanup" && "incomplete" in it.text })
            if (rollback) {
                assertEquals(1, result.totalErrors)
                assertEquals(0, result.totalChanges)
                assertContentEquals(original, live.readBytes())
                assertTrue(root.listDirectoryEntries(".neo262-*.retired").none { Files.isSameFile(it, live) })
            } else {
                assertEquals(0, result.totalErrors)
                assertTrue(result.totalChanges > 0)
                assertTrue("mc_version=26.2" in live.readText())
            }
        }
    }

    @Test
    fun recoveryFailureRetainsOriginalAndReportsNoSuccess(@TempDir root: Path) {
        fixture(root)
        val original = root.resolve("gradle.properties").readBytes()
        val passes = Neo262Rules.coordinated(context) { event, _ ->
            if (event == Neo262Project.Step.INSTALLED || event == Neo262Project.Step.RESTORE) throw IOException()
        }
        val result = Pipeline(passes).run(root)
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.errors }.single().contains("rollback incomplete"))
        assertContentEquals(original, root.listDirectoryEntries(".neo262-*.bak").single().readBytes())
    }

    @Test
    fun rollbackKeepsEditedAndSameContentReplacedOutputs(@TempDir dir: Path) {
        for (sameBytes in listOf(false, true)) {
            val root = dir.resolve("case-$sameBytes").createDirectories()
            fixture(root)
            val first = root.resolve("gradle.properties")
            val original = first.readBytes()
            var foreign: Path? = null
            val passes = Neo262Rules.coordinated(context) { step, file ->
                if (step == Neo262Project.Step.INSTALL && file == root.resolve("build.gradle")) {
                    if (sameBytes) {
                        val copy = Files.copy(first, dir.resolve("other"))
                        Files.move(copy, first, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } else first.writeText("concurrent edit")
                    foreign = Files.createLink(dir.resolve("witness-$sameBytes"), first)
                    throw IOException("second install failed")
                }
            }
            val result = Pipeline(passes).run(root)
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.errors }.single().contains("rollback incomplete"))
            assertTrue(Files.isSameFile(first, requireNotNull(foreign)))
            if (!sameBytes) assertEquals("concurrent edit", first.readText())
            assertContentEquals(original, root.listDirectoryEntries(".neo262-*.bak").single().readBytes())
        }
    }

    @Test
    fun occupiedWithdrawalCannotBeReplacedEvenAfterOutputVerification(@TempDir root: Path) {
        fixture(root)
        val first = root.resolve("gradle.properties")
        val original = first.readBytes()
        var slot: Path? = null
        val witness = root.resolve("witness")
        val result = Pipeline(Neo262Rules.coordinated(context) { step, path ->
            if (step == Neo262Project.Step.INSTALLED) throw IOException("force rollback")
            if (step == Neo262Project.Step.WITHDRAW) {
                slot = Files.writeString(path, "other writer", java.nio.file.StandardOpenOption.CREATE_NEW)
                Files.createLink(witness, path)
            }
        }).run(root)
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.errors }.single().contains("rollback incomplete"))
        assertTrue(Files.isSameFile(witness, requireNotNull(slot)))
        assertEquals("other writer", witness.readText())
        assertFalse(first.readBytes().contentEquals(original))
        assertContentEquals(original, root.listDirectoryEntries(".neo262-*.bak").single().readBytes())
    }

    @Test
    fun rollbackNeverReplacesARecreatedDeletion(@TempDir root: Path) {
        fixture(root)
        val removed = root.resolve("src/main/resources/data/neoforge/loot_modifiers/global_loot_modifiers.json")
        val original = removed.readBytes()
        val result = Pipeline(Neo262Rules.coordinated(context) { step, file ->
            if (step == Neo262Project.Step.INSTALLED && file == removed) {
                removed.writeText("new occupant")
                throw IOException("after deletion")
            }
        }).run(root)
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.errors }.single().contains("rollback incomplete"))
        assertEquals("new occupant", removed.readText())
        assertContentEquals(original, removed.parent.listDirectoryEntries(".neo262-*.bak").single().readBytes())
    }

    @Test
    fun changedInputBetweenInstallsIsNotOverwritten(@TempDir root: Path) {
        fixture(root)
        val build = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties").readText()
        val result = Pipeline(Neo262Rules.coordinated(context) { step, file ->
            if (step == Neo262Project.Step.INSTALL && file == build) build.writeText("// external edit\n")
        }).run(root)
        assertEquals(1, result.totalErrors)
        assertEquals(0, result.totalChanges)
        assertEquals("// external edit\n", build.readText())
        assertEquals(props, root.resolve("gradle.properties").readText())
    }

    @Test
    fun hiddenReadsAndOpaqueWritesVetoAllCounts(@TempDir root: Path) {
        fixture(root)
        val build = root.resolve("build.gradle")
        for (access in listOf(
            """version = project.property("jei_" + "version")""",
            """version = providers.gradleProperty("jei_" + 'mine' + "craft")""",
            """version = project.findProperty(key)""",
            """project.setProperty("jei_" + key, "other")""",
            """version = project.properties[key]""",
            """version = "${'$'}{System.getenv().get(project.property(key))}" """,
            """version = project["jei_" + "version"]""",
            """version = "${'$'}{project.property('jei_' + 'version')}" """,
        )) {
            build.writeText(script + access)
            val before = tree(root)
            val result = Neo262BuildPass(context).apply(root)
            assertEquals(0, result.changeCount, access)
            veto(migrate(root), Neo262JeiDependencies.REFUSAL)
            assertEquals(before, tree(root))
        }
        build.writeText(script)
        root.resolve("settings.gradle").writeText("def value = property('jei_' + 'version')")
        veto(migrate(root), Neo262JeiDependencies.REFUSAL)
    }

    @Test
    fun unrelatedLiteralReadAndCommentArePreserved(@TempDir root: Path) {
        fixture(root)
        val extra = "// version = project.property('jei_' + 'version')\n" +
            "version = project.property('mod_' + 'version')\n" +
            "def label = \"\${System.getenv().BUILD_LABEL}\"\n"
        root.resolve("build.gradle").writeText(script + extra)
        val result = migrate(root)
        assertEquals(0, result.totalErrors)
        assertTrue(root.resolve("build.gradle").readText().endsWith(extra))
        assertTrue("jei_version=30.7.0.41" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun malformedAndUnsupportedPredicatesBlockWithLocations(@TempDir root: Path) {
        fixture(root)
        val path = root.resolve("src/main/resources/data/example/predicate").createDirectories().resolve("test.json")
        for (malformed in listOf(true, false)) {
            path.writeText("{\n  \"type_specific\": {}" + if (malformed) "" else "\n}")
            val before = tree(root)
            val refusal = veto(migrate(root), Neo262ResourcesPass.RULE_REFUSE_ENTITY_PREDICATE_TYPE_SPECIFIC_JSON)
            assertEquals(root.relativize(path), refusal.file)
            assertEquals(2, refusal.line)
            assertEquals(malformed, "Malformed" in refusal.reason)
            assertEquals(before, tree(root))
        }
        path.writeText("""{"value":"type_specific"}""")
        assertEquals(0, migrate(root).totalErrors)
    }

    @Test
    fun reportsAndChangeExcerptsExcludePathsAndSecrets(@TempDir temp: Path) {
        val root = temp.resolve("host-path-canary").createDirectories()
        val pack = fixture(root)
        val secret = "unrelated-private-canary"
        val props = root.resolve("gradle.properties")
        props.appendText("org.gradle.java.home=/opt/host-path-canary\nprivateValue=$secret\n")
        fun inspect(result: PipelineResult, refused: Boolean) {
            val report = temp.resolve("report.md")
            val rules = temp.resolve("report.json")
            val generator = ReportGenerator()
            generator.generateRuleReport(result, rules)
            // Exercise the Markdown excerpt renderer even for this route's high-confidence changes.
            generator.generate(result.copy(passResults = result.passResults.map { pass ->
                pass.copy(changes = pass.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            }), report)
            for (text in listOf(report.readText(), rules.readText(), result.passResults.toString())) {
                for (unsafe in listOf(temp.toString(), "host-path-canary", "org.gradle.java.home", secret, "privateValue")) {
                    assertFalse(unsafe in text)
                }
            }
            if (refused) {
                for (text in listOf(report.readText(), rules.readText())) {
                    assertTrue("src/main/resources/pack.mcmeta" in text.replace("\\\\", "/").replace("\\", "/"))
                }
            } else assertTrue("gradle.properties:1" in report.readText())
        }
        val good = pack.readText()
        pack.writeText("{\"pack\":\"$secret /opt/host-path-canary\"")
        val refused = migrate(root)
        veto(refused, Neo262ResourcesPass.RULE_PACK_MCMETA_REFUSED)
        inspect(refused, true)
        pack.writeText(good)
        val result = migrate(root)
        assertEquals(0, result.totalErrors)
        inspect(result, false)
        assertTrue(secret in props.readText())
    }

    @Test
    fun dialectAndBlockScopeProtectLookalikes(@TempDir root: Path) {
        for (kotlin in listOf(false, true)) {
            val dir = root.resolve(if (kotlin) "kotlin" else "groovy").createDirectories()
            val build = dir.resolve(if (kotlin) "build.gradle.kts" else "build.gradle")
            val declaration = if (kotlin) """id("net.neoforged.moddev") version ("2.0.141")"""
                else """id 'net.neoforged.moddev' version '2.0.141'"""
            val untouched = "// $declaration\nversion = \"26.1.2.42\"\nother { version = \"26.1.2.42\" }\n"
            val editable = "plugins { $declaration }\nneoForge { version = \"26.1.2.42\" }\n"
            build.writeText(untouched + editable)
            assertEquals(0, migrate(dir).totalErrors)
            assertEquals(untouched + editable.replace("2.0.141", "2.0.151").replace("26.1.2.42", "26.2.0.95"), build.readText())
            build.writeText("plugins { $declaration\n")
            veto(migrate(dir), Neo262BuildPass.RULE_BUILD_SCRIPT)
        }
    }
}
