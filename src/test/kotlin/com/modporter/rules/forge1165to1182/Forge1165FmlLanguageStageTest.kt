package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165FmlLanguageStageTest {
    @TempDir lateinit var tmp: Path
    private val root get() = tmp.resolve("src-tree")
    private val pack get() = root.resolve("src/main/resources/pack.mcmeta")
    private val dict get() = pack.parent.resolve("assets/sample/lang/zh_cn.json")
    private val source get() = root.resolve("src/main/java/guard/Gate.java")
    private val old = "net.minecraftforge.fml.common.thread.EffectiveSide"
    private val target = "net.minecraftforge.fml.util.thread.EffectiveSide"
    private val profile = Forge1165EffectiveSidePass.profile
    private val before = "package guard; public final class Gate { boolean open(){return $old.get().isServer();} }\n"
    private val metadata = """{"note":true,"pack":{"pack_format":6,"description":{"text":"原文"}}}"""
    private val originalLang = """{"tip":"很重要"}"""
    private val externalLang = """{"tip":"请保留手工修改"}"""
    private val route get() = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
    private val context get() = MigrationEngine.context(route, allowExperimental = true)

    private fun prepare() {
        Files.createDirectories(source.parent)
        Files.createDirectories(dict.parent)
        Files.writeString(source, before)
        Files.writeString(pack, metadata)
        Files.writeString(dict, originalLang)
        Files.writeString(dict.resolveSibling("en_us.json"), """{"tip":"Message"}""")
    }
    private fun migrate(dry: Boolean = false) = run {
        val paths = listOf("old", "target").map { System.getProperty("modporter.effectiveSide.$it") }
        assumeTrue(paths.all { it != null }, "Supply pinned Forge universal and FMLCore")
        val marker = Files.writeString(tmp.resolve("roles"), (listOf(profile) + paths + "").joinToString("\n"))
        MigrationEngine.run(root, context, PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = dry)
    }
    private fun staging(): List<Path> = Files.walk(root).use { paths ->
        paths.filter { it.fileName.toString().startsWith(".modporter-namespace-") }.toList()
    }
    private fun expectClean() {
        assertEquals(before, Files.readString(source))
        assertEquals(metadata, Files.readString(pack))
        assertTrue(staging().isEmpty())
    }

    @Test fun previewAndApplyAgreeAboutBothRolesAndSecondRunIsEmpty() {
        prepare()
        val preview = migrate(true)
        assertEquals(2, preview.totalChanges)
        expectClean()
        val applied = migrate()
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        val expected = setOf(profile, "forge-language-pack-format")
        assertEquals(expected, applied.passResults.flatMap { it.changes }.map { it.ruleId }.toSet())
        assertEquals(preview.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        assertEquals(before.replace(old, target), Files.readString(source))
        assertTrue(Files.readString(pack).contains("\"pack_format\": 8"))
        assertTrue(Files.readString(pack).contains("原文"))
        assertEquals(originalLang, Files.readString(dict))
        assertTrue(staging().isEmpty())
        val second = migrate()
        assertEquals(0, second.totalChanges + second.totalErrors + second.totalSkipped)
    }

    @Test fun rejectedJavaDoesNotLeaveAnAdvancedPack() {
        prepare()
        val other = source.resolveSibling("Other.java")
        val unsafe = "package guard; class Other { Object stored = $old.get(); }"
        Files.writeString(other, unsafe)
        for (dry in listOf(true, false)) {
            val result = migrate(dry)
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile })
            assertEquals(unsafe, Files.readString(other))
            expectClean()
        }
    }

    @Test fun unrelatedResourceRefusalStopsJavaToo() {
        prepare()
        Files.writeString(pack.resolveSibling("other.json"), "{}")
        val result = migrate()
        assertTrue(result.totalSkipped > 0)
        assertEquals(0, result.totalChanges)
        expectClean()
    }

    // Use the provider's actual language planner and the normal dry-run Java result. Inject
    // only the physical move so failures can be observed while rollback is still possible.
    private fun publish(move: (Path, Path) -> Unit): PassResult {
        val delegate = RulePacks.create("forge1165-forge1182", context, PipelineOptions(offline = true))
            .single { it.name == "Forge translation-only pack metadata" }
        val stage = Forge1165FmlLanguageStage(delegate)
        val preview = migrate(true).passResults.single { it.acceptedMatches.contains(profile) }
        val java = preview.copy(changes = preview.changes.filter { it.ruleId == profile })
        assertEquals(1, java.changes.size)
        assertTrue(stage.apply(root).changes.isEmpty())
        val result = requireNotNull(stage.pending).finish(root, java, true, Forge1165NamespaceWriteback(move)) { installed ->
            require(Files.readString(source) == if (installed) before.replace(old, target) else before)
        }
        stage.finishProject(root)
        assertNull(stage.pending)
        assertEquals(0, result.changeCount)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.acceptedMatches.isEmpty())
        return result
    }
    @Test fun metadataMoveFailureRollsBackJava() {
        prepare()
        var calls = 0
        publish { from, to ->
            if (++calls == 2) {
                require(to == pack)
                throw IOException("cannot install metadata")
            }
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        assertEquals(3, calls)
        expectClean()
    }
    @Test fun lateTranslationEditSurvivesWhileBothOwnedOutputsRollBack() {
        prepare()
        var calls = 0
        val result = publish { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++calls == 2) Files.writeString(dict, externalLang)
        }
        assertTrue(result.errors.any { "Language inventory changed" in it })
        assertEquals(4, calls)
        assertEquals(externalLang, Files.readString(dict))
        expectClean()
    }
    @Test fun sameInodeJavaEditIsNotOverwrittenOnRollback() {
        prepare()
        var calls = 0
        val external = "package guard; public final class Gate { /* third-party edit */ }\n"
        val result = publish { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++calls == 2) Files.writeString(source, external)
        }
        assertEquals(3, calls)
        assertEquals(external, Files.readString(source))
        assertEquals(metadata, Files.readString(pack))
        val retained = staging().single()
        assertEquals(before, Files.readString(retained))
        assertTrue(result.errors.any { retained.toString() in it })
    }
}
