package com.modporter.rules.forge1192to1182

import com.modporter.core.pipeline.PipelineResult
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1192TransactionTest {
    @TempDir lateinit var temp: Path
    private val context by lazy {
        val route = requireNotNull(MigrationRoutes.get("forge-1.19.2-to-forge-1.18.2"))
        MigrationEngine.context(MigrationRoutes.planner.plan(route.source, route.target), allowExperimental = true)
    }

    // No SDK classes are needed for these source, layout and transaction probes.
    private val options by lazy {
        fun artifact(name: String): String {
            val file = temp.resolve("$name.jar")
            JarOutputStream(Files.newOutputStream(file)).use {
                it.putNextEntry(JarEntry("marker"))
                it.write(name.toByteArray())
                it.closeEntry()
            }
            val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
            return """{"path":"$name.jar","sha256":"$sha"}"""
        }
        val lock = temp.resolve("sdk.json")
        lock.writeText("""{"schema":"modporter.sdk-pair.v1","route":"${context.route.id}",
            "source":${artifact("source")},"target":${artifact("target")},"sourceClasspath":[],"targetClasspath":[]}""")
        PipelineOptions(offline = true, resolveDeps = false, sdkPair = SdkPair.resolve(lock, context))
    }

    private val text = """import net.minecraft.network.chat.Component;
        class Msg { Object message() { return Component.literal("convert"); } }"""
    private val veto = """import net.minecraft.client.resources.model.BakedModel;
        class Model { Object layers(BakedModel base) { return base.getRenderTypes(null, null, null); } }"""
    private val at = "public net.minecraft.data.CachedOutput\n"

    private fun fixture(name: String, declarations: String = "", reverse: Boolean = false, second: String = veto): Path {
        val root = temp.resolve(name).createDirectories()
        root.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft {
                $declarations
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
        """.trimIndent())
        root.resolve("gradle.properties").writeText("minecraft_version=1.19.2\nforge_version=43.5.0\n")
        root.resolve("gradle/wrapper").createDirectories().resolve("gradle-wrapper.jar").writeText("untouched marker")
        root.resolve("src/main/resources/META-INF").createDirectories().resolve("mods.toml")
            .writeText("modLoader=\"javafml\"\nloaderVersion=\"[43,)\"\n[[mods]]\nmodId=\"fixture\"\n")
        root.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":9}}""")
        val java = root.resolve("src/main/java").createDirectories()
        java.resolve("A.java").writeText(if (reverse) second else text)
        java.resolve("Z.java").writeText(if (reverse) text else second)
        root.resolve("empty").createDirectories()
        root.resolve("opaque.bin").also { Files.write(it, byteArrayOf(0, 1, -1, 0)) }
        root.resolve("local.cfg").writeText(at)
        return root
    }

    private fun snapshot(root: Path): Map<String, String> {
        if (!Files.exists(root, NOFOLLOW_LINKS)) return emptyMap()
        return Files.walk(root).use { tree ->
            tree.toList().associate { file ->
                root.relativize(file).toString() to when {
                    Files.isSymbolicLink(file) -> "link:" + Files.readSymbolicLink(file)
                    Files.isDirectory(file, NOFOLLOW_LINKS) -> "directory"
                    else -> HexFormat.of().formatHex(Files.readAllBytes(file))
                }
            }
        }
    }

    private fun assertVeto(result: PipelineResult) {
        assertTrue(result.totalErrors > 0, result.summary())
        assertTrue(result.publicationVetoed)
        assertTrue("0 applied" in result.summary())
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all { it.changes == 0 && it.hiddenChanges == 0 })
    }

    @Test fun externalTransformerCannotEscapePreviewApplyOrLateRefusal() {
        val sentinel = temp.resolve("shared.cfg")
        sentinel.writeText(at)
        val absolute = sentinel.toAbsolutePath().toString().replace('\\', '/')
        val paths = listOf(absolute, "../shared.cfg", "C:shared.cfg", "D:/shared.cfg", "/tmp/shared.cfg",
            "//server/share/shared.cfg", "..\\\\shared.cfg")
        for ((index, external) in paths.withIndex()) {
            for (late in listOf(false, true)) {
                val root = fixture("external-$index-$late",
                    "accessTransformer = file('local.cfg')\naccessTransformer = file('$external')",
                    second = if (late) veto else "class Other {}")
                val before = snapshot(root)
                val out = temp.resolve("absent")
                for ((preview, target) in listOf(true to root, false to root, false to out)) {
                    val result = MigrationEngine.run(root, context, options, dryRun = preview, output = target)
                    assertVeto(result)
                    assertTrue(result.passResults.flatMap { it.errors }.any { "project-relative" in it }, result.toString())
                    assertTrue(result.passResults.none { it.refusals.any { r -> "getRenderTypes" in r.reason } })
                    assertEquals(at, sentinel.readText())
                    assertEquals(before, snapshot(root))
                    assertFalse(Files.exists(out))
                }
            }
        }
    }

    @Test fun symlinkedSourcesAndMetadataAreRejectedBeforeCopy() {
        val outside = temp.resolve("foreign").createDirectories()
        outside.resolve("shared.cfg").writeText(at)
        for ((i, name) in listOf("link.cfg", "src/main/java/Linked.java", "src/main/resources/link", "gradle/linked").withIndex()) {
            val declared = when (i) {
                0 -> name
                1 -> "local.cfg"
                else -> "$name/shared.cfg"
            }
            val root = fixture("links-$i", "accessTransformer = file('$declared')", second = "class Other {}")
            val file = if (i < 2) outside.resolve("shared.cfg") else outside
            Files.createSymbolicLink(root.resolve(name), file)
            val before = snapshot(root)
            for (dry in listOf(true, false)) {
                assertVeto(MigrationEngine.run(root, context, options, dryRun = dry))
                assertEquals(before, snapshot(root))
                assertEquals(at, outside.resolve("shared.cfg").readText())
            }
        }
    }

    @Test fun sourceAndResourcePathEscapesVetoBeforeBuildEdits() {
        for ((i, decl) in listOf("java.srcDir '../foreign'", "resources.srcDirs = ['ok', 'C:bad']",
            "sourceSets.main.java.srcDirs = ['/foreign']").withIndex()) {
            val root = fixture("paths-$i", decl, second = "class Other {}")
            val before = snapshot(root)
            for (dry in listOf(true, false)) {
                assertVeto(MigrationEngine.run(root, context, options, dryRun = dry))
                assertEquals(before, snapshot(root))
            }
        }
    }

    @Test fun lateVetoLeavesBothWholeTreesUnchangedInEitherFileOrder() {
        for (reverse in listOf(false, true)) {
            val root = fixture("mixed-$reverse", "accessTransformer = file('local.cfg')", reverse)
            val empty = temp.resolve("empty-$reverse").createDirectories()
            val missing = temp.resolve("missing-$reverse")
            for (target in listOf(root, empty, missing)) {
                val before = snapshot(root)
                val destination = snapshot(target)
                val result = MigrationEngine.run(root, context, options, output = target)
                assertVeto(result)
                assertTrue(result.passResults.any { "Gradle" in it.passName })
                assertTrue(result.passResults.any { "resource" in it.passName })
                val decision = result.passResults.flatMap { it.refusals }.single { "getRenderTypes" in it.reason }
                assertFalse(decision.file.isAbsolute)
                assertEquals(if (reverse) "A.java" else "Z.java", decision.file.fileName.toString())
                assertEquals(before, snapshot(root))
                assertEquals(destination, snapshot(target))
                val md = temp.resolve("report.md")
                val json = temp.resolve("rules.json")
                ReportGenerator().generate(result, md)
                ReportGenerator().generateRuleReport(result, json)
                assertTrue("VETOED (0 applied)" in md.readText())
                assertTrue("\"applied\": 0" in json.readText())
                for (report in listOf(md, json)) {
                    assertFalse(".modporter-transaction-" in report.readText())
                    assertFalse(temp.fileName.toString() in report.readText())
                }
            }
        }
    }

    @Test fun malformedUnitAndCommentedOrUnrelatedListenerCannotSupplyProof() {
        val keys = """import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
            class Keys {
                static void register(RegisterKeyMappingsEvent e) { e.register(null); }
                // bus.addListener(Keys::register)
                String misleading = "bus.addListener(Keys::register)";
                static class Fake { void addListener(java.util.function.Consumer<RegisterKeyMappingsEvent> c) {} }
                void init(Fake bus) { bus.addListener(Keys::register); }
            }"""
        for ((i, source) in listOf("class Broken { void f(){ int i = ; } }", keys).withIndex()) {
            val root = fixture("syntax-$i", second = source)
            val before = snapshot(root)
            val result = MigrationEngine.run(root, context, options)
            assertVeto(result)
            if (i == 0) assertTrue(result.passResults.flatMap { it.errors }.any { "Failed to parse" in it })
            else assertTrue(result.passResults.flatMap { it.refusals }.any { "addListener" in it.reason })
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun finalMetadataContractCanVetoSuccessfulJavaAndBuildPasses() {
        val root = fixture("final", second = "class Other {}")
        root.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\n")
        val before = snapshot(root)
        for (target in listOf(root, temp.resolve("never-created"))) {
            val result = MigrationEngine.run(root, context, options, output = target)
            assertVeto(result)
            assertTrue(result.passResults.last().errors.any { "loaderVersion" in it })
            assertTrue(result.passResults.any { "typed Java" in it.passName })
            assertEquals(before, snapshot(root))
            if (target != root) assertFalse(Files.exists(target))
        }
    }

    @Test fun successfulPreviewAndPublicationUseOnlyTheOwnedTransformer() {
        val root = fixture("valid", "accessTransformer = file('local.cfg')", second = "class Other {}")
        val before = snapshot(root)
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertTrue(preview.dryRun && preview.totalChanges > 0 && preview.totalErrors == 0, preview.summary())
        assertEquals(before, snapshot(root))
        for (target in listOf(temp.resolve("out"), root)) {
            val result = MigrationEngine.run(root, context, options, output = target)
            assertEquals(0, result.totalErrors, result.toString())
            assertEquals(preview.totalChanges, result.totalChanges)
            assertTrue("new TextComponent" in target.resolve("src/main/java/A.java").readText())
            assertTrue("1.18.2-40.3.0" in target.resolve("build.gradle").readText())
            assertTrue("HashCache" in target.resolve("local.cfg").readText())
            assertTrue(Files.exists(target.resolve("gradle/wrapper/gradle-wrapper.properties")))
            if (target != root) assertEquals(before, snapshot(root))
        }
    }
}
