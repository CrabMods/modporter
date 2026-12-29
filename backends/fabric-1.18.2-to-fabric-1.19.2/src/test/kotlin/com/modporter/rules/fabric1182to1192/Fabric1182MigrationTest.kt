package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.Confidence
import com.modporter.report.ReportGenerator
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1182MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeSyntheticProject(
        root: Path,
        javaFiles: Map<String, String>,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
        mcDependsJson: String = "\"~1.18.2\"",
    ) {
        val javaDir = root.resolve("src/main/java/com/synth/demo")
        val resDir = root.resolve("src/main/resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.4.2-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.18.2
            yarn_mappings=1.18.2+build.4
            loader_version=0.14.21
            fabric_version=0.77.0+1.18.2
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
            }
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "synthdemo",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.21", "minecraft": $mcDependsJson, "fabric-api": "*" }
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
        for ((rel, body) in extraResources) {
            val target = resDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    private val migratableJava = mapOf("Demo.java" to """
        import net.minecraft.text.LiteralText;
        class Demo { Object title() { return new LiteralText("keep"); } }
    """.trimIndent())

    private fun snapshot(root: Path): Map<String, List<Byte>?> = Files.walk(root).use { paths ->
        paths.toList().associate { file ->
            root.relativize(file).toString() to if (Files.isDirectory(file)) null else Files.readAllBytes(file).toList()
        }
    }

    @Test
    fun `reject removed filter messages in declarations calls and static imports before writing`() {
        val pipeline = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext()))
        val examples = listOf(
            "import net.minecraft.server.filter.TextStream; class Chat { void accept(TextStream.Message m) {} }",
            "import net.minecraft.server.filter.TextStream; class Chat { Object m = TextStream.Message.permitted(\"ok\"); }",
            "import net.minecraft.server.filter.TextStream.Message; class Chat { Message m; }",
            "import static net.minecraft.server.filter.TextStream.Message.permitted; class Chat { Object m = permitted(\"ok\"); }",
            "class Chat { net.minecraft.server.filter.TextStream.Message m; }",
        )
        for ((i, java) in examples.withIndex()) {
            val root = tempDir.resolve("chat-$i")
            writeSyntheticProject(root, migratableJava + ("Chat.java" to java))
            val before = snapshot(root)
            val result = pipeline.run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == "fabric.1182.refusal.non-lossless" && "TextStream.Message" in it.reason
            }, java)
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun `keep TextStream itself and unrelated nested messages unchanged`() {
        val root = tempDir.resolve("unrelated-chat")
        writeSyntheticProject(root, mapOf("Chat.java" to """
            import net.minecraft.server.filter.TextStream;
            class Chat {
                TextStream stream;
                String name = "TextStream.Message";
                static class Local {
                    static class TextStream {
                        static class Message { static Message permitted(String s) { return new Message(); } }
                    }
                    TextStream.Message message = TextStream.Message.permitted("ok");
                }
            }
        """.trimIndent()))
        val before = snapshot(root)
        val result = Fabric1182TypedApiPass(Fabric1182SdkContext()).apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(before, snapshot(root))
    }

    private fun minecraftDependency(root: Path) =
        Json.parseToJsonElement(root.resolve("src/main/resources/fabric.mod.json").readText())
            .jsonObject.getValue("depends").jsonObject.getValue("minecraft")

    @Test
    fun `preserve patch operators lower bounds and the order of Fabric alternatives`() {
        val ranges = mapOf(
            "1.18.2" to "1.19.2",
            "=1.18.2" to "=1.19.2",
            "~1.18.2" to "~1.19.2",
            ">=1.18.2 <1.19" to ">=1.19.2 <1.20",
            ">=1.18.2    <1.19.0" to ">=1.19.2    <1.20.0",
            ">=1.18 <1.19" to ">=1.19 <1.20",
            "1.18.x" to "~1.19",
        )
        val pass = Fabric1182ResourceAndValidationPass(Fabric1182SdkContext())
        for ((i, pair) in ranges.entries.withIndex()) {
            val root = tempDir.resolve("range-$i")
            writeSyntheticProject(root, emptyMap(), mcDependsJson = JsonPrimitive(pair.key).toString())
            val result = pass.apply(root)
            assertEquals(0, result.errorCount)
            assertEquals(JsonPrimitive(pair.value), minecraftDependency(root))
            assertEquals("fabric.1182.fabric-mod-json", result.changes.single().ruleId)
            assertTrue(pass.apply(root).changes.isEmpty())
        }
        val array = tempDir.resolve("alternatives")
        writeSyntheticProject(array, emptyMap(), mcDependsJson = """["=1.18.2","~1.18.2"]""")
        assertEquals(0, pass.apply(array).errorCount)
        assertEquals(Json.parseToJsonElement("""["=1.19.2","~1.19.2"]"""), minecraftDependency(array))
    }

    @Test
    fun `do not change open requirements placeholders or unrelated version strings`() {
        val pass = Fabric1182ResourceAndValidationPass(Fabric1182SdkContext())
        for ((i, range) in listOf("*", ">=1.18.2", ">=1.17", "\${minecraft_version}", "1.19.2").withIndex()) {
            val root = tempDir.resolve("unrelated-$i")
            writeSyntheticProject(root, emptyMap(), mcDependsJson = JsonPrimitive(range).toString())
            val file = root.resolve("src/main/resources/fabric.mod.json")
            file.writeText(file.readText().replace("\"fabric-api\": \"*\"", "\"fabric-api\": \"*\", \"other\": \"1.18.2\""))
            val before = snapshot(root)
            val result = pass.apply(root)
            // Unexpanded metadata has no proof of the packaged Minecraft version.
            assertEquals(if (range == "\${minecraft_version}") 1 else 0, result.errorCount)
            assertTrue(result.changes.isEmpty())
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun refusesUnprovableTargetIntervals() {
        val passes = Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext())
        val pipeline = Pipeline(passes)
        val invalid = listOf(
            """">=1.17 <1.19"""", """[">=1.16 <1.17",">=1.17 <1.19"]""",
            """"<=1.19.1"""", """">=1.17 <1.19.2"""", """">1.19.2"""", """"~1.17.9"""",
            """"1.17.x"""", """"^2.0"""", """"1.19.20"""", """">=1.17 <1.9"""",
            """["*",">=1.17 ???"]""", """">=1.17\t<1.19"""", """"1.19.2-rc.1"""",
            """">=999999999999.1"""",
        )
        for ((i, range) in invalid.withIndex()) {
            val root = tempDir.resolve("exclude-$i")
            writeSyntheticProject(root, migratableJava, mcDependsJson = range)
            val before = snapshot(root)
            val result = pipeline.run(root)
            assertEquals(1, result.totalErrors, range)
            assertEquals("fabric.1182.fabric-mod-json", result.passResults.flatMap { it.refusals }.single().ruleId)
            assertEquals(0, result.totalChanges)
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun acceptsProvenBoundaryAndAlternativeWithoutRewriting() {
        val pass = Fabric1182ResourceAndValidationPass(Fabric1182SdkContext())
        val valid = listOf(
            """[">=1.17 <1.19",">=1.19.2 <1.20"]""", """["~1.19.1","1.17"]""",
            """">1.9.9 <=1.19.2"""", """">=1.19.2 <1.19.10"""", """"1.19.x"""", """"^1.17.2"""",
        )
        for ((i, range) in valid.withIndex()) {
            val root = tempDir.resolve("include-$i")
            writeSyntheticProject(root, emptyMap(), mcDependsJson = range)
            val before = snapshot(root)
            val result = pass.apply(root)
            assertEquals(0, result.errorCount, range)
            assertEquals(0, result.changeCount)
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun `refuse ambiguous alternatives and invalid ranges without publishing any pass`() {
        val pipeline = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext()))
        val invalid = listOf(
            """["1.18.2", "1.17.1"]""", """["1.18.2", "*"]""", """["1.18.2", false]""",
            "\">=1.18.2 <1.19.4\"", "\"1.18.20\"", "\">1.18.2 <=1.18.2\"",
            "[]", "{}", "null", "\"\"",
        )
        for ((i, range) in invalid.withIndex()) {
            val root = tempDir.resolve("invalid-$i")
            writeSyntheticProject(root, migratableJava, mcDependsJson = range)
            val before = snapshot(root)
            val result = pipeline.run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == "fabric.1182.fabric-mod-json" && "[AMBIGUOUS_TARGET]" in it.reason
            }, range)
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun `malformed metadata refuses after earlier build and Java edits have been planned`() {
        val pipeline = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext()))
        for ((i, text) in listOf("{invalid", """{"id":"example","depends":[]}""").withIndex()) {
            val root = tempDir.resolve("invalid-metadata-$i")
            writeSyntheticProject(root, migratableJava)
            root.resolve("src/main/resources/fabric.mod.json").writeText(text)
            val before = snapshot(root)
            val result = pipeline.run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == "fabric.1182.fabric-mod-json" && "[INVALID_METADATA]" in it.reason
            })
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun `rejected build or Java never publishes changes from any pass and the next project is independent`() {
        val passes = Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext())
        val pipeline = Pipeline(passes)
        val official = tempDir.resolve("official")
        writeSyntheticProject(official, migratableJava, mappingsLine = "mappings loom.officialMojangMappings()")
        val oldBuild = snapshot(official)
        val buildResult = pipeline.run(official)
        assertTrue(buildResult.passResults.flatMap { it.refusals }.any { it.ruleId == "fabric.1182.loom-plugin" })
        assertEquals(oldBuild, snapshot(official))

        val rejected = tempDir.resolve("rejected")
        writeSyntheticProject(rejected, migratableJava + ("Broken.java" to """
            import net.minecraft.tag.Tag;
            class Broken { Tag<?> removed; }
        """.trimIndent()))
        val before = snapshot(rejected)
        val rejectedResult = pipeline.run(rejected)
        assertTrue(rejectedResult.passResults.flatMap { it.refusals }.any { it.ruleId == "fabric.1182.refusal.non-lossless" })
        assertEquals(before, snapshot(rejected))

        val valid = tempDir.resolve("valid")
        writeSyntheticProject(valid, migratableJava)
        val original = snapshot(valid)
        val preview = Pipeline(passes, dryRun = true).run(valid)
        assertEquals(0, preview.totalErrors)
        assertEquals(original, snapshot(valid))
        val result = pipeline.run(valid)
        assertEquals(0, result.totalErrors)
        assertTrue(result.totalChanges > 0)
        assertTrue(valid.resolve("build.gradle").readText().contains("1.8.13"))
        assertTrue(valid.resolve("src/main/java/Demo.java").readText().contains("Text.literal("))
        assertTrue(valid.resolve("src/main/resources/fabric.mod.json").readText().contains("~1.19"))
        assertEquals(before, snapshot(rejected))
        assertEquals(oldBuild, snapshot(official))
    }

    @Test
    fun `late metadata refusal preserves Java wrapper metadata and both sides of worldgen relocation`() {
        val root = tempDir.resolve("late")
        val path = "data/demo/tags/worldgen/configured_structure_feature/a.json"
        val target = path.replace("configured_structure_feature", "structure")
        writeSyntheticProject(root, migratableJava, extraResources = mapOf(
            "pack.mcmeta" to "{invalid",
            path to """{"values":["demo:a"]}""",
        ))
        val pipeline = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext()))
        val before = snapshot(root)
        val rejected = pipeline.run(root)
        assertTrue(rejected.passResults.flatMap { it.refusals }.any { it.ruleId == "fabric.1182.pack-mcmeta" })
        assertEquals(before, snapshot(root))

        val resources = root.resolve("src/main/resources")
        resources.resolve("pack.mcmeta").writeText("""{"pack":{"pack_format":8,"description":"test"}}""")
        val result = pipeline.run(root)
        assertEquals(0, result.totalErrors)
        assertFalse(resources.resolve(path).exists())
        assertEquals("""{"values":["demo:a"]}""", resources.resolve(target).readText())
    }

    @Test
    fun refusesBlockedSecondRelocationParent() {
        val root = tempDir.resolve("second-parent")
        val tags = "data/demo/tags/worldgen"
        writeSyntheticProject(root, migratableJava, extraResources = mapOf(
            "$tags/configured_structure_feature/a.json" to """{"values":["demo:a"]}""",
            "$tags/configured_structure_feature/z/b.json" to """{"values":["demo:b"]}""",
            "$tags/structure/z" to "a regular file",
        ))
        val before = snapshot(root)
        for (preview in listOf(true, false)) {
            val passes = Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext())
            val result = Pipeline(passes, dryRun = preview).run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == "fabric.1182.worldgen-layout" && "[AMBIGUOUS_TARGET]" in it.reason
            })
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun refusesPlannedFileDirectoryConflictsInEitherOrder() {
        val a = Files.createFile(tempDir.resolve("first"))
        val b = Files.createFile(tempDir.resolve("second"))
        val leaf = tempDir.resolve("structure/a.json")
        for (other in listOf(leaf, leaf.resolve("second.json"))) {
            for (targets in listOf(leaf to other, other to leaf)) {
                val edits = Fabric1182Edits()
                edits.relocate(a, targets.first, "a")
                edits.relocate(b, targets.second, "b")
                val before = snapshot(tempDir)
                assertEquals(leaf, edits.conflict())
                assertFailsWith<IllegalStateException> { edits.publish(tempDir) }
                assertEquals(before, snapshot(tempDir))
            }
        }
    }

    @Test
    fun rollsBackEachPublicationFailure() {
        val a = tempDir.resolve("a.json").also { it.writeText("old a") }
        val b = tempDir.resolve("b.json").also { it.writeText("old b") }
        val file = tempDir.resolve("build.gradle").also { it.writeText("old build") }
        val edits = Fabric1182Edits()
        edits.relocate(a, tempDir.resolve("structure/a.json"), "new a")
        edits.relocate(b, tempDir.resolve("structure/z/b.json"), "new b")
        edits.replace(file, "new build")
        val before = snapshot(tempDir)
        // Two installs, backup and install of the replacement, then two source removals.
        for (failAt in 1..6) {
            var step = 0
            val failure = assertFailsWith<java.io.IOException> {
                edits.publish(tempDir) { from, to ->
                    if (++step == failAt) throw java.io.IOException("injected at $step")
                    Files.move(from, to)
                }
            }
            assertEquals("injected at $failAt", failure.message)
            assertTrue(failure.suppressed.isEmpty())
            assertEquals(before, snapshot(tempDir))
        }
    }

    @Test
    fun rollsBackSecondInstallEvenAfterRename() {
        val original = tempDir.resolve("source").also { it.writeText("from") }
        val target = tempDir.resolve("new/nested/destination")
        val build = tempDir.resolve("build.gradle").also { it.writeText("old") }
        val before = snapshot(tempDir)
        val edits = Fabric1182Edits()
        edits.relocate(original, target, "relocated")
        edits.replace(build, "new")
        var installs = 0
        val failure = assertFailsWith<IOException> {
            edits.publish(tempDir) { from, to ->
                Files.move(from, to)
                if (to == target || to == build) {
                    assertEquals(to.parent, from.parent.parent)
                    if (++installs == 2) {
                        assertEquals("relocated", target.readText())
                        assertEquals("new", build.readText())
                        throw IOException("second install")
                    }
                }
            }
        }
        assertEquals("second install", failure.message)
        assertTrue(failure.suppressed.isEmpty())
        assertEquals(before, snapshot(tempDir))
    }

    @Test
    fun rollsBackFinalDeleteWithEarlierBackupsAlreadyRemoved() {
        val source = tempDir.resolve("old.json").also { it.writeText("source bytes") }
        val build = tempDir.resolve("build.gradle").also { it.writeText("old build") }
        val target = tempDir.resolve("generated/nested/data.json")
        val edits = Fabric1182Edits()
        edits.relocate(source, target, "new bytes")
        edits.replace(build, "new build")
        val before = snapshot(tempDir)
        for (afterDelete in listOf(false, true)) {
            var deleted = 0
            val failure = assertFailsWith<IOException> {
                edits.publish(tempDir, delete = { old ->
                    if (++deleted == 2) {
                        assertFalse(source.exists())
                        assertEquals("new build", build.readText())
                        assertEquals("new bytes", target.readText())
                        if (afterDelete) Files.delete(old)
                        throw IOException("final delete")
                    }
                    Files.delete(old)
                })
            }
            assertEquals("final delete", failure.message)
            assertTrue(failure.suppressed.isEmpty())
            assertEquals(before, snapshot(tempDir))
        }
    }

    @Test
    fun retainsRecoveryWhenRestoreIsBlocked() {
        val a = tempDir.resolve("a").also { it.writeText("first") }
        val b = tempDir.resolve("b").also { it.writeText("second") }
        val edits = Fabric1182Edits()
        edits.replace(a, "changed first")
        edits.replace(b, "changed second")
        val failure = assertFailsWith<IOException> {
            edits.publish(tempDir) { from, to ->
                if (to == b) {
                    b.writeText("concurrent writer")
                    throw IOException("blocked install")
                }
                Files.move(from, to)
            }
        }
        assertTrue(failure.suppressed.any { it is java.nio.file.FileAlreadyExistsException })
        assertEquals("first", a.readText())
        assertEquals("concurrent writer", b.readText())
        val recovery = Files.walk(tempDir).use { paths ->
            paths.filter { it.fileName.toString().startsWith("recover-") }.toList().single()
        }
        assertEquals("second", recovery.readText())
    }

    @Test
    fun onlyCommittedChangesReachAppliedCounts() {
        val passes = Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext())
        val pipeline = Pipeline(passes)
        val expected = passes.flatMap { it.registeredRuleIds }.toSet()
        assertTrue(expected.containsAll(setOf("fabric.1182.gradle-wrapper", "fabric.1182.text-component-factory",
            "fabric.1182.pack-mcmeta")))
        val veto = tempDir.resolve("veto")
        writeSyntheticProject(veto, migratableJava, extraResources = mapOf("pack.mcmeta" to "{}"))
        val before = snapshot(veto)
        val result = pipeline.run(veto)
        assertEquals(0, result.totalChanges)
        assertEquals(before, snapshot(veto))
        assertEquals(expected, result.passResults.flatMap { it.registeredRuleIds }.toSet())
        assertEquals("fabric.1182.pack-mcmeta", result.passResults.flatMap { it.refusals }.single().ruleId)
        assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all {
            it.changes == 0 && it.hiddenChanges == 0 && it.accepted == 0
        })
        val ok = tempDir.resolve("commit")
        writeSyntheticProject(ok, migratableJava)
        val preview = Pipeline(passes, dryRun = true).run(ok)
        val committed = pipeline.run(ok)
        assertEquals(0, committed.totalErrors)
        assertTrue(committed.totalChanges > 0)
        assertEquals(preview.passResults.flatMap { it.changes }, committed.passResults.flatMap { it.changes })
        assertTrue(committed.passResults.flatMap { it.changes }.all { it.ruleId in expected && !it.file.isAbsolute })
        assertTrue(committed.passResults.flatMap { it.ruleOutcomes() }.all { it.registered })
    }

    @Test
    fun reportsAreIdenticalAcrossDisjointRoots() {
        val pipeline = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext()))
        val generator = ReportGenerator()
        fun reports(canary: String, veto: Boolean): Pair<String, String> {
            val root = tempDir.resolve(canary).resolve(if (veto) "refuse" else "accept")
            val secret = "secret-$canary"
            val invalid = """{"pack": invalid, "token": "$secret", "home": "$root"}"""
            writeSyntheticProject(root, migratableJava,
                extraResources = if (veto) mapOf("pack.mcmeta" to invalid) else emptyMap())
            Files.writeString(root.resolve("gradle.properties"), "org.gradle.java.home=$root\npassword=$secret\n",
                java.nio.file.StandardOpenOption.APPEND)
            val result = pipeline.run(root)
            assertEquals(if (veto) 1 else 0, result.totalErrors)
            val locations = result.passResults.flatMap { pass ->
                pass.changes.map { it.file } + pass.refusals.map { it.file }
            }
            assertTrue(locations.isNotEmpty() && locations.all {
                !it.isAbsolute && !it.startsWith("..") && '\\' !in it.toString()
            })
            // Exercise Markdown's detailed change section even for these high-confidence rules.
            val visible = result.copy(passResults = result.passResults.map { pass ->
                pass.copy(changes = pass.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            })
            val json = root.resolve("rules.json").also { generator.generateRuleReport(visible, it) }.readText()
            val md = root.resolve("report.md").also { generator.generate(visible, it) }.readText()
            Json.parseToJsonElement(json)
            for (text in listOf(md, json)) {
                assertFalse(canary in text || secret in text || tempDir.toString() in text)
                if (veto) assertTrue("src/main/resources/pack.mcmeta" in text && "fabric.1182.pack-mcmeta" in text)
            }
            if (veto) assertTrue("**Total changes**: 0" in md)
            else assertTrue("src/main/java/Demo.java" in md)
            return json to md
        }
        for (veto in listOf(false, true)) assertEquals(reports("host-alpha", veto), reports("host-beta", veto))
    }

    @Test
    fun `reject conflicting worldgen destinations before modifying either layout`() {
        val root = tempDir.resolve("collision")
        val path = "data/demo/worldgen/configured_structure_feature/a.json"
        writeSyntheticProject(root, migratableJava, extraResources = mapOf(
            path to """{"config":{}}""",
            path.replace("configured_structure_feature", "structure") to """{"type":"demo:mine"}""",
        ))
        val before = snapshot(root)
        val result = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext())).run(root)
        assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == "fabric.1182.worldgen-layout" })
        assertEquals(before, snapshot(root))
    }

    @Test
    fun `migrates LiteralText TranslatableText KeybindText SelectorText ScoreText NbtText shallowCopy EMPTY and pack_mcmeta`() {
        val proj = tempDir.resolve("match-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoText.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.BaseText;
                    import net.minecraft.text.KeybindText;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.NbtText;
                    import net.minecraft.text.ScoreText;
                    import net.minecraft.text.SelectorText;
                    import net.minecraft.text.Text;
                    import net.minecraft.text.TranslatableText;
                    import java.util.Optional;
                    public class DemoText {
                        public Text empty() { return LiteralText.EMPTY; }
                        public BaseText lit(String s) { return new LiteralText(s); }
                        public Text tr(String k, Object... a) { return new TranslatableText(k, a); }
                        public Text kb(String k) { return new KeybindText(k); }
                        public Text sel(String p) { return new SelectorText(p, Optional.empty()); }
                        public Text sc(String n, String o) { return new ScoreText(n, o); }
                        public Text nbt(String p, String s) { return new NbtText.EntityNbtText(p, false, s, Optional.empty()); }
                        public Text copy(Text t) { return t.shallowCopy(); }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":8,"description":"Assets pack"}}""",
                "assets/synthdemo/lang/en_us.json" to """{"k":"v"}""",
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rBuild = Fabric1182GradleBuildPass(ctx).apply(proj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/DemoText.java").readText()
        assertTrue(java.contains("Text.empty()"), java)
        assertTrue(java.contains("Text.literal(s)"), java)
        assertTrue(java.contains("Text.translatable(k, a)"), java)
        assertTrue(java.contains("Text.keybind(k)"), java)
        assertTrue(java.contains("Text.selector(p, Optional.empty())"), java)
        assertTrue(java.contains("Text.score(n, o)"), java)
        assertTrue(java.contains("Text.nbt(p, false, Optional.empty(), new EntityNbtDataSource(s))"), java)
        assertTrue(java.contains("t.copyContentOnly()"), java)
        assertTrue(java.contains("public MutableText lit(String s)"), java)
        assertFalse(java.contains("import net.minecraft.text.LiteralText"), java)
        assertFalse(java.contains("import net.minecraft.text.TranslatableText"), java)
        assertTrue(java.contains("import net.minecraft.text.MutableText"), java)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \"~1.19.2\""), fmj)
        val mcmeta = proj.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 9"), mcmeta)
    }

    @Test
    fun `preserves shadowed user LiteralText ScreenTexts comments and string literals`() {
        val proj = tempDir.resolve("shadow-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/ShadowGuard.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.client.gui.screen.ScreenTexts;
                    public class ShadowGuard {
                        // new LiteralText("comment")
                        static class LiteralText {
                            final String v;
                            LiteralText(String v) { this.v = v; }
                        }
                        static class ScreenTexts {
                            static final String DONE = "local";
                        }
                        public LiteralText userLit() {
                            return new LiteralText("not-mc");
                        }
                        public String userScreenText() {
                            return ScreenTexts.DONE;
                        }
                        public String strLit() {
                            return "new net.minecraft.text.LiteralText(\"x\")";
                        }
                        public net.minecraft.text.Text realMcLit() {
                            return new net.minecraft.text.LiteralText("real");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/ShadowGuard.java").readText()
        assertTrue(java.contains("// new LiteralText(\"comment\")"), java)
        assertTrue(java.contains("return new LiteralText(\"not-mc\");"), java)
        assertTrue(java.contains("return ScreenTexts.DONE;"), java)
        assertTrue(java.contains("return \"new net.minecraft.text.LiteralText(\\\"x\\\")\";"), java)
        assertTrue(java.contains("return net.minecraft.text.Text.literal(\"real\");"), java)
    }

    @Test
    fun `migrates class renames from TSV, DimensionType record accessors, and PlayerEntity public key ctor`() {
        val proj = tempDir.resolve("api-renames-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/WorldAndPlayerDemo.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.client.gui.screen.ScreenTexts;
                    import net.minecraft.entity.passive.HorseBaseEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.structure.StructureManager;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.dynamic.GlobalPos;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.dimension.DimensionType;
                    public class WorldAndPlayerDemo {
                        public Text ok() { return ScreenTexts.DONE; }
                        public GlobalPos pos(GlobalPos p) { return p; }
                        public boolean isHorse(HorseBaseEntity h) { return h != null; }
                        public StructureManager mgr(StructureManager m) { return m; }
                        public int maxY(World world) {
                            DimensionType dt = world.getDimension();
                            int h = dt.getHeight() + dt.getMinimumY() + world.getDimension().getLogicalHeight();
                            return dt.isUltrawarm() && dt.isBedWorking() ? h : 0;
                        }
                        static abstract class MixinPlayer extends PlayerEntity {
                            public MixinPlayer(World w, BlockPos p, float y, GameProfile gp) {
                                super(w, p, y, gp);
                            }
                        }
                        static class UnrelatedHolder {
                            public int getLogicalHeight() { return 42; }
                        }
                        public int unrelated(UnrelatedHolder h) { return h.getLogicalHeight(); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/WorldAndPlayerDemo.java").readText()
        assertTrue(java.contains("import net.minecraft.screen.ScreenTexts;"), java)
        assertTrue(java.contains("import net.minecraft.util.math.GlobalPos;"), java)
        assertTrue(java.contains("import net.minecraft.entity.passive.AbstractHorseEntity;"), java)
        assertTrue(java.contains("import net.minecraft.structure.StructureTemplateManager;"), java)
        assertTrue(java.contains("dt.height()"), java)
        assertTrue(java.contains("dt.minY()"), java)
        assertTrue(java.contains("world.getDimension().logicalHeight()"), java)
        assertTrue(java.contains("dt.ultrawarm()"), java)
        assertTrue(java.contains("dt.bedWorks()"), java)
        assertTrue(java.contains("super(w, p, y, gp, null);"), java)
        // Unrelated class method must remain untouched
        assertTrue(java.contains("return h.getLogicalHeight();"), java)
    }

    @Test
    fun `migrates java util Random to Yarn MC Random cleanly in both pure-MC and mixed files`() {
        val proj = tempDir.resolve("random-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/PureMcBlock.java" to """
                    package com.synth.demo;
                    import java.util.Random;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.MathHelper;
                    public class PureMcBlock extends Block {
                        public PureMcBlock(Settings s) { super(s); }
                        @Override
                        public void randomTick(BlockState state, ServerWorld world, BlockPos pos, Random random) {
                            int n = MathHelper.nextInt(new Random(), 1, 5);
                            Random wr = world.getRandom();
                            float f = wr.nextFloat(2.0f);
                            helper(random, n + (int) f);
                        }
                        private void helper(Random r, int v) {
                            r.nextInt(v);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/MixedRandomBlock.java" to """
                    package com.synth.demo;
                    import java.util.Random;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.BlockPos;
                    public class MixedRandomBlock extends Block {
                        private final Random nonMcRng = new Random(123L);
                        public MixedRandomBlock(Settings s) { super(s); }
                        @Override
                        public void randomTick(BlockState state, ServerWorld world, BlockPos pos, Random random) {
                            random.nextInt(4);
                            nonMcRng.nextInt(4);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedRandomUser.java" to """
                    package com.synth.demo;
                    import java.util.Random;
                    public class UnrelatedRandomUser {
                        public void randomTick(Object a, Object b, Object c, Random random) {
                            random.nextInt(10);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")

        val pure = proj.resolve("src/main/java/com/synth/demo/PureMcBlock.java").readText()
        assertFalse(pure.contains("import java.util.Random;"), pure)
        assertTrue(pure.contains("import net.minecraft.util.math.random.Random;"), pure)
        assertTrue(pure.contains("MathHelper.nextInt(Random.create(), 1, 5)"), pure)
        assertTrue(pure.contains("(wr.nextFloat() * (2.0f))"), pure)
        assertTrue(pure.contains("private void helper(Random r, int v)"), pure)

        val mixed = proj.resolve("src/main/java/com/synth/demo/MixedRandomBlock.java").readText()
        assertTrue(mixed.contains("import java.util.Random;"), mixed)
        assertTrue(mixed.contains("private final Random nonMcRng = new Random(123L);"), mixed)
        assertTrue(mixed.contains("net.minecraft.util.math.random.Random random"), mixed)

        val unrelated = proj.resolve("src/main/java/com/synth/demo/UnrelatedRandomUser.java").readText()
        assertTrue(unrelated.contains("import java.util.Random;"), unrelated)
        assertFalse(unrelated.contains("net.minecraft.util.math.random.Random"), unrelated)
    }

    @Test
    fun `migrates chat, ResourceManager, Fabric Command v2, renderer static, Transfer API, Block and ScreenHandler overrides`() {
        val proj = tempDir.resolve("gameplay-fapi-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/GameplayApiDemo.java" to """
                    package com.synth.demo;
                    import java.io.IOException;
                    import java.io.InputStream;
                    import java.util.Collection;
                    import net.fabricmc.fabric.api.client.rendereregistry.v1.EntityRendererRegistry;
                    import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
                    import net.fabricmc.fabric.api.transfer.v1.storage.StorageUtil;
                    import net.fabricmc.fabric.api.transfer.v1.transaction.TransactionContext;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.gui.hud.ChatHud;
                    import net.minecraft.client.network.ClientPlayerEntity;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.screen.ScreenHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.Util;
                    import net.minecraft.util.math.BlockPos;
                    public class GameplayApiDemo {
                        public void init() {
                            CommandRegistrationCallback.EVENT.register((dispatcher, dedicated) -> {
                                if (dedicated) {
                                    boolean flag = dedicated;
                                    {
                                        boolean dedicated = false;
                                        flag = dedicated;
                                    }
                                }
                            });
                            CommandRegistrationCallback.EVENT.register(GameplayApiDemo::registerCmds);
                            EntityRendererRegistry.INSTANCE.register(null, null);
                        }
                        private static void registerCmds(Object d, boolean dedicated) {}
                        public void chat(ServerPlayerEntity sp, ClientPlayerEntity cp, ChatHud hud) {
                            sp.sendSystemMessage(new LiteralText("hi"), Util.NIL_UUID);
                            sp.sendMessage(new LiteralText("bar"), MessageType.GAME_INFO, Util.NIL_UUID);
                            cp.sendChatMessage("/help");
                            cp.sendChatMessage("hello");
                            hud.getText(1.0, 2.0);
                            hud.queueMessage(new LiteralText("q"));
                        }
                        public InputStream resources(ResourceManager rm, Identifier id) throws IOException {
                            boolean exists = rm.containsResource(id);
                            Resource direct = rm.getResource(id);
                            Collection<Identifier> found = rm.findResources("foo", p -> p.endsWith(".json"));
                            return exists && direct != null && found != null ? rm.getResource(id).getInputStream() : null;
                        }
                        public void entities(Entity e, LivingEntity le, PlayerEntity p, ServerWorld sw, MinecraftClient mc, Storage<?> st, TransactionContext tx) {
                            boolean hit = e.collides();
                            le.getXpToDrop(p);
                            sw.getStructureManager();
                            mc.getHeldItemRenderer();
                            st.iterator(tx);
                            StorageUtil.calculateComparatorOutput(st, tx);
                        }
                        static class MyBlock extends Block {
                            public MyBlock(Settings s) { super(s); }
                            @Override
                            public void onStacksDropped(BlockState state, ServerWorld world, BlockPos pos, ItemStack stack) {
                                super.onStacksDropped(state, world, pos, stack);
                            }
                        }
                        static class MyScreenHandler extends ScreenHandler {
                            protected MyScreenHandler() { super(null, 0); }
                            @Override
                            public boolean canUse(PlayerEntity player) { return true; }
                        }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/synthdemo/tags/worldgen/configured_structure_feature/my_tag.json" to """{"values":[]}""",
                "data/synthdemo/worldgen/configured_structure_feature/my_struct.json" to """{"type":"minecraft:village","adapt_noise":true,"config":{"start_pool":"synthdemo:start"}}""",
            ),
            mcDependsJson = """["1.18.2"]""",
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/GameplayApiDemo.java").readText()
        assertTrue(java.contains("import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;"), java)
        assertTrue(java.contains("(dispatcher, registryAccess, environment) ->"), java)
        assertTrue(java.contains("if (environment.dedicated)"), java)
        // Shadowed inner `dedicated` must NOT become `environment.dedicated`
        assertTrue(java.contains("boolean dedicated = false;"), java)
        assertTrue(java.contains("flag = dedicated;"), java)
        assertTrue(java.contains("GameplayApiDemo.registerCmds(dispatcher, environment.dedicated)"), java)
        assertTrue(java.contains("import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;"), java)
        assertTrue(java.contains("EntityRendererRegistry.register(null, null);"), java)
        assertTrue(java.contains("sp.sendMessage(Text.literal(\"hi\"));"), java)
        assertTrue(java.contains("sp.sendMessage(Text.literal(\"bar\"), true);"), java)
        assertFalse(java.contains("import net.minecraft.network.MessageType;"), java)
        assertTrue(java.contains("cp.sendCommand(\"help\");"), java)
        assertTrue(java.contains("cp.sendChatMessage(\"hello\", null);"), java)
        assertTrue(java.contains("hud.getTextStyleAt(1.0, 2.0);"), java)
        assertTrue(java.contains("hud.addMessage(Text.literal(\"q\"));"), java)
        assertTrue(java.contains("rm.getResource(id).isPresent()"), java)
        assertTrue(java.contains("Resource direct = rm.getResourceOrThrow(id);"), java)
        assertTrue(java.contains("rm.findResources(\"foo\", p -> p.getPath().endsWith(\".json\")).keySet()"), java)
        assertTrue(java.contains("rm.getResourceOrThrow(id).getInputStream()"), java)
        assertTrue(java.contains("e.canHit()"), java)
        assertTrue(java.contains("le.getXpToDrop()"), java)
        assertTrue(java.contains("sw.getStructureTemplateManager()"), java)
        assertTrue(java.contains("mc.getEntityRenderDispatcher().getHeldItemRenderer()"), java)
        assertTrue(java.contains("st.iterator();"), java)
        assertTrue(java.contains("StorageUtil.calculateComparatorOutput(st);"), java)
        assertTrue(java.contains("onStacksDropped(BlockState state, ServerWorld world, BlockPos pos, ItemStack stack, boolean dropExperience)"), java)
        assertTrue(java.contains("super.onStacksDropped(state, world, pos, stack, dropExperience);"), java)
        assertTrue(java.contains("public net.minecraft.item.ItemStack transferSlot("), java)

        // Datapack worldgen structure relocations
        assertFalse(proj.resolve("src/main/resources/data/synthdemo/tags/worldgen/configured_structure_feature/my_tag.json").exists())
        assertTrue(proj.resolve("src/main/resources/data/synthdemo/tags/worldgen/structure/my_tag.json").exists())
        assertFalse(proj.resolve("src/main/resources/data/synthdemo/worldgen/configured_structure_feature/my_struct.json").exists())
        val structJson = proj.resolve("src/main/resources/data/synthdemo/worldgen/structure/my_struct.json").readText()
        assertTrue(structJson.contains("\"terrain_adaptation\": \"beard_thin\""), structJson)
        assertTrue(structJson.contains("\"start_pool\": \"synthdemo:start\""), structJson)

        assertEquals(Json.parseToJsonElement("""["1.19.2"]"""), minecraftDependency(proj))
    }

    @Test
    fun `refuses official and layered Mojang mappings, LiteralText subclassing, instanceof, Biome Category, Tag, legacy Fabric v0, and unsafe arg drops`() {
        val official = tempDir.resolve("official-proj")
        writeSyntheticProject(
            official,
            emptyMap(),
            mappingsLine = """
                mappings loom.layered() {
                    officialMojangMappings()
                }
            """.trimIndent(),
        )
        val ctx = Fabric1182SdkContext(null)
        val rOff = Fabric1182GradleBuildPass(ctx).apply(official)
        assertTrue(rOff.refusals.any { it.ruleId == "fabric.1182.loom-plugin" && it.reason.contains("[UNSUPPORTED_LOADER_API]") }, rOff.refusals.toString())

        val badCode = tempDir.resolve("refusal-code-proj")
        writeSyntheticProject(
            badCode,
            mapOf(
                "com/synth/demo/BadApis.java" to """
                    package com.synth.demo;
                    import java.util.UUID;
                    import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
                    import net.fabricmc.fabric.api.network.ClientSidePacketRegistry;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.tag.Tag;
                    import net.minecraft.text.BaseText;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.NbtText;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Util;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.dimension.DimensionType;
                    public class BadApis {
                        static class MyText extends LiteralText {
                            MyText(String s) { super(s); }
                        }
                        public boolean isBase(Text t) {
                            return t instanceof BaseText;
                        }
                        public boolean isLitPattern(Text t) {
                            return t instanceof LiteralText lt && !lt.getRawString().isEmpty();
                        }
                        public boolean isImpureLit() {
                            return Text.of("x") instanceof LiteralText;
                        }
                        public Object nbt() {
                            return new NbtText.EntityNbtText("raw", false, "sel");
                        }
                        public Object biomeCat(net.minecraft.util.registry.RegistryEntry<Biome> b) {
                            BiomeSelectors.categories();
                            return Biome.getCategory(b);
                        }
                        public boolean dragon(DimensionType dt) {
                            return dt.hasEnderDragonFight();
                        }
                        public void unsafeDrop(PlayerEntity p, ServerPlayerEntity sp) {
                            p.sendSystemMessage(Text.of("x"), computeUuid());
                            sp.sendMessage(Text.of("chat"), MessageType.CHAT, Util.NIL_UUID);
                        }
                        private UUID computeUuid() { return UUID.randomUUID(); }
                        public Tag<?> oldTag() { return null; }
                        public Object oldNet() { return ClientSidePacketRegistry.INSTANCE; }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1182TypedApiPass(ctx).apply(badCode)
        val reasons = rBad.refusals.map { "${it.ruleId}:${it.reason}" }
        assertTrue(reasons.any { "fabric.1182.text-component-type" in it && "extends removed" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.text-component-type" in it && "BaseText" in it && "instanceof" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.text-component-type" in it && "LiteralText" in it && "instanceof" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.text.instanceof-content" in it && "[EVALUATION_ORDER_UNSAFE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.text-component-factory" in it && "NbtText" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "Biome.getCategory" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "BiomeSelectors.categories" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "net.minecraft.tag.Tag" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "hasEnderDragonFight" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.unsupported-loader-api" in it && "ClientSidePacketRegistry" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.chat.send-system-message" in it && "[EVALUATION_ORDER_UNSAFE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.chat.send-system-message" in it && "[NON_LOSSLESS_FEATURE]" in it }, reasons.toString())
    }

    @Test
    fun `migrates data-only pack_mcmeta to format 10 and preserves open-ended minecraft dependency`() {
        val dataOnly = tempDir.resolve("data-only")
        writeSyntheticProject(
            dataOnly,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9,"description":"Data pack"}}""",
                "data/synthdemo/tags/items/test.json" to """{"values":[]}""",
            ),
            mcDependsJson = "\">=1.18.2\"",
        )
        val r = Fabric1182ResourceAndValidationPass(Fabric1182SdkContext(null)).apply(dataOnly)
        assertEquals(0, r.errorCount, "Unexpected refusals: ${r.refusals}")
        val mcmeta = dataOnly.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 10"), mcmeta)
        val fmj = dataOnly.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \">=1.18.2\""), fmj)
    }

    private fun codecIndex(old: Boolean): Fabric1182SdkContext.BytecodeIndex {
        val pool = javassist.ClassPool(true)
        val owner = pool.makeInterface("net.minecraft.util.StringIdentifiable")
        val arg = if (old) ", java.util.function.Function lookup" else ""
        owner.addMethod(javassist.CtNewMethod.make(
            "public static Object createCodec(java.util.function.Supplier values$arg) { return null; }", owner))
        val jar = tempDir.resolve("codec-$old.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
            out.putNextEntry(java.util.jar.JarEntry(owner.name.replace('.', '/') + ".class"))
            out.write(owner.toBytecode())
            out.closeEntry()
        }
        return Fabric1182SdkContext.BytecodeIndex(listOf(jar))
    }

    @Test
    fun acceptsOnlyClosedEnumNameIndexes() {
        val sdk = Fabric1182SdkContext(null, codecIndex(true), codecIndex(false))
        val exact = """
            import java.util.Arrays;
            import java.util.Map;
            import java.util.stream.Collectors;
            import net.minecraft.util.StringIdentifiable;
            enum Mode implements StringIdentifiable {
                FAST("fast"), SLOW("slow");
                static final Object CODEC = StringIdentifiable.createCodec(Mode::values, Mode::byName);
                private static final Map<String, Mode> INDEX = Arrays.stream(values())
                    .collect(Collectors.toMap(Mode::getKey, item -> item));
                private final String key;
                Mode(String key) { this.key = key; }
                public String getKey() { return this.key; }
                public String asString() { return this.key; }
                public static Mode byName(String name) { return INDEX.get(name); }
            }
        """.trimIndent()
        val root = tempDir.resolve("exact")
        writeSyntheticProject(root, mapOf("Mode.java" to exact))
        val result = Fabric1182TypedApiPass(sdk).apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("StringIdentifiable.createCodec(Mode::values)" in root.resolve("src/main/java/Mode.java").readText())
        val altered = listOf(
            exact.replace("INDEX.get(name)", "FAST"),
            exact.replace("INDEX.get(name)", """INDEX.get("quick".equals(name) ? "fast" : name)"""),
            exact.replace("INDEX.get(name)", "INDEX.getOrDefault(name, FAST)"),
            exact.replace("return INDEX", "System.out.println(name); return INDEX"),
            exact.replace("private static final Map", "public static final Map"),
            exact.replace("Mode(String key)", """static { INDEX.put("quick", FAST); } Mode(String key)"""),
            exact.replace("item -> item", "item -> FAST"),
            exact.replace("getKey() { return this.key;", """getKey() { return "quick";"""),
        )
        for ((i, variant) in altered.withIndex()) {
            val bad = tempDir.resolve("map-$i")
            writeSyntheticProject(bad, mapOf("Mode.java" to variant))
            val before = snapshot(bad)
            val refused = Fabric1182TypedApiPass(sdk).apply(bad)
            assertTrue(refused.refusals.any { it.ruleId == "fabric.1182.codec.string-identifiable" }, variant)
            assertEquals(before, snapshot(bad))
        }
    }

    @Test
    fun refusesCustomCodecDecoders() {
        val decoders = listOf(
            "Mode::byName",
            """key -> "quick".equals(key) || "fast".equals(key) ? FAST : null""",
            """key -> "unknown".equals(key) ? FAST : null""",
            """key -> { System.out.println(key); return "fast".equals(key) ? FAST : null; }""",
        )
        for ((index, decoder) in decoders.withIndex()) {
            val root = tempDir.resolve("decoder-$index")
            writeSyntheticProject(root, migratableJava + ("Mode.java" to """
                import net.minecraft.util.StringIdentifiable;
                enum Mode implements StringIdentifiable {
                    FAST;
                    static final Object CODEC = StringIdentifiable.createCodec(Mode::values, $decoder);
                    static Mode byName(String key) { return FAST; }
                    public String asString() { return "fast"; }
                }
            """.trimIndent()))
            val before = snapshot(root)
            val result = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext())).run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == "fabric.1182.codec.string-identifiable" && "[NON_LOSSLESS_FEATURE]" in it.reason
            }, decoder)
            assertEquals(before, snapshot(root))
        }
    }

    @Test
    fun preservesShadowedResourceCloses() {
        for ((index, resource) in listOf("Resource r = input", "r").withIndex()) {
            val root = tempDir.resolve("resource-$index")
            val input = if (resource == "r") "r" else "input"
            writeSyntheticProject(root, mapOf("Loader.java" to """
                import net.minecraft.resource.Resource;
                class Loader {
                    interface Handle { void close(); }
                    void load(Resource $input) throws Exception {
                        try ($resource) {
                            class Local {
                                void finish(Handle r) { r.close(); }
                            }
                            Object other = new Object() {
                                Handle r;
                                void finish() { r.close(); }
                            };
                            r.close();
                        }
                    }
                }
            """.trimIndent()))
            val result = Fabric1182TypedApiPass(Fabric1182SdkContext()).apply(root)
            assertEquals(0, result.errorCount, result.refusals.toString())
            val migrated = root.resolve("src/main/java/Loader.java").readText()
            assertFalse("try (" in migrated, migrated)
            assertEquals(2, Regex("""r[.]close[(][)];""").findAll(migrated).count(), migrated)
            assertTrue(Regex("""finish[(]Handle r[)]\s*\{\s*r[.]close[(][)];""").containsMatchIn(migrated), migrated)
            assertTrue(Regex("""finish[(][)]\s*\{\s*r[.]close[(][)];""").containsMatchIn(migrated), migrated)
        }
    }

    @Test
    fun refusesUnprovenNestedResourceCapture() {
        val root = tempDir.resolve("capture")
        writeSyntheticProject(root, mapOf("Loader.java" to """
            import net.minecraft.resource.Resource;
            class Loader {
                void load(Resource input) throws Exception {
                    try (Resource r = input) {
                        class Local { void finish() throws Exception { r.close(); } }
                    }
                }
            }
        """.trimIndent()))
        val before = snapshot(root)
        val result = Fabric1182TypedApiPass(Fabric1182SdkContext()).apply(root)
        assertTrue(result.refusals.any { it.ruleId == "fabric.1182.resource.non-closeable" })
        assertEquals(before, snapshot(root))
    }

    @Test
    fun `migrates PlayerManager broadcast and strips loom-quiltflower with negative guards`() {
        val proj = tempDir.resolve("m3-rules-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/BroadcastAndCodecDemo.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Util;
                    public class BroadcastAndCodecDemo {
                        static class UnrelatedCodecFactory {
                            static Object createCodec(Object a, Object b) { return a; }
                        }
                        public Object unrelated() { return UnrelatedCodecFactory.createCodec("a", "b"); }
                        public void share(MinecraftServer server, ServerPlayerEntity player) {
                            Text t = new LiteralText("shared");
                            server.getPlayerManager().broadcast(t, MessageType.CHAT, player.getUuid());
                            server.getPlayerManager().broadcast(t, p -> t, MessageType.GAME_INFO, Util.NIL_UUID);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val buildGradle = proj.resolve("build.gradle")
        buildGradle.writeText(
            buildGradle.readText().replace(
                "id 'fabric-loom' version '0.12-SNAPSHOT'",
                "id 'fabric-loom' version '0.11-SNAPSHOT'\n    id 'io.github.juuxel.loom-quiltflower' version '1.6.0'",
            )
        )
        val ctx = Fabric1182SdkContext(null)
        val rBuild = Fabric1182GradleBuildPass(ctx).apply(proj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        assertFalse(buildGradle.readText().contains("loom-quiltflower"), buildGradle.readText())

        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/BroadcastAndCodecDemo.java").readText()
        assertTrue(java.contains("UnrelatedCodecFactory.createCodec(\"a\", \"b\")"), java)
        assertTrue(java.contains("server.getPlayerManager().broadcast(t, false);"), java)
        assertTrue(java.contains("server.getPlayerManager().broadcast(t, p -> t, true);"), java)
        assertFalse(java.contains("import net.minecraft.network.MessageType;"), java)

        // Negative refusal checks for side-effectful broadcast UUID / lookup fn and dynamic MessageType
        val bad = tempDir.resolve("m3-rules-refusal")
        writeSyntheticProject(
            bad,
            mapOf(
                "com/synth/demo/BadBroadcastAndCodec.java" to """
                    package com.synth.demo;
                    import java.util.UUID;
                    import java.util.function.Function;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.StringIdentifiable;
                    import net.minecraft.util.Util;
                    public class BadBroadcastAndCodec {
                        public Object badCodec() {
                            return StringIdentifiable.createCodec(null, buildLookup());
                        }
                        public void badBroadcast(MinecraftServer s, MessageType dyn, Text t) {
                            s.getPlayerManager().broadcast(t, dyn, Util.NIL_UUID);
                            s.getPlayerManager().broadcast(t, MessageType.CHAT, sideEffectUuid());
                        }
                        private Function<String, ?> buildLookup() { return null; }
                        private UUID sideEffectUuid() { return UUID.randomUUID(); }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1182TypedApiPass(ctx).apply(bad)
        val reasons = rBad.refusals.map { "${it.ruleId}:${it.reason}" }
        assertTrue(reasons.any { "fabric.1182.codec.string-identifiable" in it && "[EVALUATION_ORDER_UNSAFE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.chat.player-manager-broadcast" in it && "[NON_LOSSLESS_FEATURE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.chat.player-manager-broadcast" in it && "[EVALUATION_ORDER_UNSAFE]" in it }, reasons.toString())
    }

    @Test
    fun `resolves untyped lambda parameters via SDK Tiny v2 intermediary mappings and SAM bytecode`() {
        val jarPath = tempDir.resolve("synthetic-sdk.jar")
        val pool = javassist.ClassPool(true)
        val ctEntity = pool.makeClass("net.minecraft.entity.Entity")
        val ctPlayer = pool.makeClass("net.minecraft.server.network.ServerPlayerEntity", ctEntity)
        val ctPlayerMgr = pool.makeClass("net.minecraft.server.PlayerManager")
        val ctServer = pool.makeClass("net.minecraft.server.MinecraftServer")
        ctServer.addMethod(javassist.CtNewMethod.abstractMethod(ctPlayerMgr, "getPlayerManager", emptyArray(), emptyArray(), ctServer))
        val ctInterServer = pool.makeClass("net.minecraft.class_3176")
        val ctInterPlayer = pool.makeClass("net.minecraft.class_3222")
        val ctHandler = pool.makeInterface("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking\$PlayChannelHandler")
        ctHandler.addMethod(
            javassist.CtNewMethod.abstractMethod(
                javassist.CtClass.voidType,
                "receive",
                arrayOf(ctInterServer, ctInterPlayer),
                emptyArray(),
                ctHandler,
            )
        )
        val ctNetworking = pool.makeClass("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking")
        val ctId = pool.makeClass("net.minecraft.class_2960")
        val regMethod = javassist.CtNewMethod.abstractMethod(
            javassist.CtClass.booleanType,
            "registerGlobalReceiver",
            arrayOf(ctId, ctHandler),
            emptyArray(),
            ctNetworking,
        )
        regMethod.modifiers = regMethod.modifiers or javassist.Modifier.STATIC
        ctNetworking.addMethod(regMethod)

        java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            fun addClass(ct: javassist.CtClass) {
                jos.putNextEntry(java.util.jar.JarEntry(ct.name.replace('.', '/') + ".class"))
                jos.write(ct.toBytecode())
                jos.closeEntry()
            }
            listOf(ctEntity, ctPlayer, ctPlayerMgr, ctServer, ctHandler, ctNetworking).forEach(::addClass)
            jos.putNextEntry(java.util.jar.JarEntry("mappings/mappings.tiny"))
            jos.write(
                (
                    "tiny\t2\t0\tintermediary\tnamed\n" +
                        "c\tnet/minecraft/class_3176\tnet/minecraft/server/MinecraftServer\n" +
                        "c\tnet/minecraft/class_3222\tnet/minecraft/server/network/ServerPlayerEntity\n" +
                        "c\tnet/minecraft/class_2960\tnet/minecraft/util/Identifier\n"
                    ).toByteArray()
            )
            jos.closeEntry()
        }

        val srcIdx = Fabric1182SdkContext.BytecodeIndex(listOf(jarPath))
        val ctx = Fabric1182SdkContext(sdkPair = null, sourceIndexOverride = srcIdx, targetIndexOverride = null)
        val proj = tempDir.resolve("lambda-sam-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/NetReceiverDemo.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.util.Identifier;
                    public class NetReceiverDemo {
                        public void init(Identifier id) {
                            ServerPlayNetworking.registerGlobalReceiver(id, ((srv, plr) -> {
                                srv.getPlayerManager().broadcast(new LiteralText("hi"), MessageType.CHAT, plr.getUuid());
                            }));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/NetReceiverDemo.java").readText()
        assertTrue(java.contains("srv.getPlayerManager().broadcast(Text.literal(\"hi\"), false);"), java)
        assertFalse(java.contains("import net.minecraft.network.MessageType;"), java)

        // Also verify 5-param Fabric API ServerPlayNetworking.registerGlobalReceiver untyped lambda without submodule bytecode
        val proj5 = tempDir.resolve("lambda-fapi5-proj")
        writeSyntheticProject(
            proj5,
            mapOf(
                "com/synth/demo/FapiNet5Demo.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.util.Identifier;
                    public class FapiNet5Demo {
                        public void init(Identifier id) {
                            ServerPlayNetworking.registerGlobalReceiver(id, ((srv, plr, handler, buf, sender) -> {
                                srv.execute(() -> {
                                    srv.getPlayerManager().broadcast(new LiteralText("hi5"), MessageType.CHAT, plr.getUuid());
                                });
                            }));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rApi5 = Fabric1182TypedApiPass(Fabric1182SdkContext(null)).apply(proj5)
        assertEquals(0, rApi5.errorCount, "Unexpected refusals: ${rApi5.refusals}")
        val java5 = proj5.resolve("src/main/java/com/synth/demo/FapiNet5Demo.java").readText()
        assertTrue(java5.contains("srv.getPlayerManager().broadcast(Text.literal(\"hi5\"), false);"), java5)
        assertFalse(java5.contains("import net.minecraft.network.MessageType;"), java5)
    }

    @Test
    fun `migrates World Mixin ctor, BlockArgumentParser, GameOptions SimpleOption, and non-Closeable Resource try-with-resources with refusals`() {
        val proj = tempDir.resolve("m3-batch2-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/WorldMixinDemo.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.profiler.Profiler;
                    import net.minecraft.util.registry.RegistryEntry;
                    import net.minecraft.util.registry.RegistryKey;
                    import net.minecraft.world.MutableWorldProperties;
                    import net.minecraft.world.World;
                    import net.minecraft.world.dimension.DimensionType;
                    import org.spongepowered.asm.mixin.Mixin;
                    import java.util.function.Supplier;
                    @Mixin(World.class)
                    public abstract class WorldMixinDemo extends World {
                        protected WorldMixinDemo(MutableWorldProperties p, RegistryKey<World> k, RegistryEntry<DimensionType> d, Supplier<Profiler> pr, boolean c, boolean dbg, long s) {
                            super(p, k, d, pr, c, dbg, s);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ApiDemo.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.StringReader;
                    import java.io.IOException;
                    import java.io.InputStream;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.command.argument.BlockArgumentParser;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.util.Identifier;
                    public class ApiDemo {
                        public BlockState parse(String s) throws Exception {
                            return new BlockArgumentParser(new StringReader(s), false).parse(false).getBlockState();
                        }
                        public int dist() {
                            return MinecraftClient.getInstance().options.getViewDistance();
                        }
                        public void load(ResourceManager manager, Identifier id) {
                            try (
                                Resource res = manager.getResource(id);
                                InputStream in = res.getInputStream();
                            ) {
                                in.read();
                                res.close();
                            } catch (IOException ignored) {
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")

        val worldJava = proj.resolve("src/main/java/com/synth/demo/WorldMixinDemo.java").readText()
        assertTrue(worldJava.contains("int maxChainedNeighborUpdates"), worldJava)
        assertTrue(worldJava.contains("super(p, k, d, pr, c, dbg, s, maxChainedNeighborUpdates);"), worldJava)

        val apiJava = proj.resolve("src/main/java/com/synth/demo/ApiDemo.java").readText()
        assertTrue(apiJava.contains("import net.minecraft.util.registry.Registry;"), apiJava)
        assertTrue(apiJava.contains("BlockArgumentParser.block(Registry.BLOCK, new StringReader(s), false).blockState()"), apiJava)
        assertTrue(apiJava.contains("MinecraftClient.getInstance().options.getViewDistance().getValue()"), apiJava)
        assertTrue(apiJava.contains("Resource res = manager.getResourceOrThrow(id);"), apiJava)
        assertTrue(apiJava.contains("try (InputStream in = res.getInputStream())"), apiJava)
        assertFalse(apiJava.contains("res.close();"), apiJava)

        // Negative refusal checks
        val bad = tempDir.resolve("m3-batch2-refusal")
        writeSyntheticProject(
            bad,
            mapOf(
                "com/synth/demo/CustomWorld.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.World;
                    public abstract class CustomWorld extends World {
                        protected CustomWorld(Object a, Object b, Object c, Object d, boolean e, boolean f, long g) {
                            super(null, null, null, null, e, f, g);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BadApis2.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.StringReader;
                    import java.io.IOException;
                    import net.minecraft.command.argument.BlockArgumentParser;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.util.Identifier;
                    public class BadApis2 {
                        public Object allowTag(String s) throws Exception {
                            return new BlockArgumentParser(new StringReader(s), true).parse(false).getBlockState();
                        }
                        public void leakStream(ResourceManager m, Identifier id) throws IOException {
                            try (Resource r = m.getResource(id)) {
                                r.getInputStream().read();
                            }
                        }
                        public void rawClose(Resource r) throws IOException {
                            r.close();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1182TypedApiPass(ctx).apply(bad)
        val reasons = rBad.refusals.map { "${it.ruleId}:${it.reason}" }
        assertTrue(reasons.any { "fabric.1182.world.mixin-super-ctor" in it && "[NON_LOSSLESS_FEATURE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.command.block-argument-parser" in it && "[NON_LOSSLESS_FEATURE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.resource.non-closeable" in it && "getInputStream()" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.resource.non-closeable" in it && "Resource#close()" in it }, reasons.toString())
    }

    @Test
    fun `migrates idea plugin, Mixin Entity this_random, Text asString and pure instanceof, MinecraftServer singleplayer host, cross-file CommandRegistryAccess, and exact Biome Category tags`() {
        val proj = tempDir.resolve("m4-rules-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/OneKeyMain.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;
                    public class OneKeyMain {
                        public void init() {
                            CommandRegistrationCallback.EVENT.register((dispatcher, dedicated) -> {
                                ActionCmd.register(dispatcher);
                            });
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ActionCmd.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.CommandDispatcher;
                    import net.minecraft.command.argument.BlockStateArgumentType;
                    import net.minecraft.server.command.ServerCommandSource;
                    public class ActionCmd {
                        public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
                            Object arg = BlockStateArgumentType.blockState();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/M4Apis.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.Text;
                    import net.minecraft.text.TranslatableText;
                    import net.minecraft.util.math.MathHelper;
                    import net.minecraft.util.registry.RegistryEntry;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.biome.Biome.Category;
                    public abstract class M4Apis extends Entity {
                        public int inheritedRandom() {
                            return MathHelper.nextInt(this.random, 0, 5);
                        }
                        public String host(MinecraftServer server) {
                            return server.getSinglePlayerName();
                        }
                        public String raw(Text t) {
                            return t.asString();
                        }
                        public boolean checks(Text t) {
                            return (t instanceof LiteralText) || (t instanceof TranslatableText);
                        }
                        public boolean isNetherOrNotOcean(RegistryEntry<Biome> entry) {
                            Object sel = BiomeSelectors.categories(Category.THEEND);
                            return Biome.getCategory(entry) == Biome.Category.NETHER || Biome.getCategory(entry) != Category.OCEAN;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val buildGradle = proj.resolve("build.gradle")
        buildGradle.writeText(
            buildGradle.readText() + "\nidea {\n    module { downloadJavadoc = false }\n}\n"
        )
        val ctx = Fabric1182SdkContext(null)
        val rBuild = Fabric1182GradleBuildPass(ctx).apply(proj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        assertTrue(buildGradle.readText().contains("id 'idea'"), buildGradle.readText())

        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")

        val mainJava = proj.resolve("src/main/java/com/synth/demo/OneKeyMain.java").readText()
        assertTrue(mainJava.contains("ActionCmd.register(dispatcher, registryAccess);"), mainJava)
        val cmdJava = proj.resolve("src/main/java/com/synth/demo/ActionCmd.java").readText()
        assertTrue(cmdJava.contains("import net.minecraft.command.CommandRegistryAccess;"), cmdJava)
        assertTrue(cmdJava.contains("register(CommandDispatcher<ServerCommandSource> dispatcher, CommandRegistryAccess registryAccess)"), cmdJava)
        assertTrue(cmdJava.contains("BlockStateArgumentType.blockState(registryAccess)"), cmdJava)

        val apisJava = proj.resolve("src/main/java/com/synth/demo/M4Apis.java").readText()
        assertTrue(apisJava.contains("MathHelper.nextInt(this.random, 0, 5)"), apisJava)
        assertTrue(apisJava.contains("(server.getHostProfile() != null ? server.getHostProfile().getName() : null)"), apisJava)
        assertTrue(apisJava.contains("t.getString()"), apisJava)
        assertTrue(apisJava.contains("t.getContent() instanceof LiteralTextContent || t.getContent() == TextContent.EMPTY"), apisJava)
        assertTrue(apisJava.contains("t.getContent() instanceof TranslatableTextContent"), apisJava)
        assertTrue(apisJava.contains("BiomeSelectors.tag(BiomeTags.IS_END)"), apisJava)
        assertTrue(apisJava.contains("entry.isIn(BiomeTags.IS_NETHER)"), apisJava)
        assertTrue(apisJava.contains("!entry.isIn(BiomeTags.IS_OCEAN)"), apisJava)
        assertFalse(apisJava.contains("import net.minecraft.world.biome.Biome.Category;"), apisJava)

        // Negative refusal checks for M4 rules: non-exact SWAMP category, unthreadable BlockStateArgumentType, impure server receiver, setSinglePlayerName
        val bad = tempDir.resolve("m4-rules-refusal")
        writeSyntheticProject(
            bad,
            mapOf(
                "com/synth/demo/BadM4.java" to """
                    package com.synth.demo;
                    import net.minecraft.command.argument.BlockStateArgumentType;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.util.registry.RegistryEntry;
                    import net.minecraft.world.biome.Biome;
                    public class BadM4 {
                        public Object unthreadable() {
                            return BlockStateArgumentType.blockState();
                        }
                        public boolean swamp(RegistryEntry<Biome> entry) {
                            return Biome.getCategory(entry) == Biome.Category.SWAMP;
                        }
                        public String impureHost() {
                            return fetchServer().getSinglePlayerName();
                        }
                        public void setHost(MinecraftServer s) {
                            s.setSinglePlayerName("alice");
                        }
                        private MinecraftServer fetchServer() { return null; }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1182TypedApiPass(ctx).apply(bad)
        val reasons = rBad.refusals.map { "${it.ruleId}:${it.reason}" }
        assertTrue(reasons.any { "fabric.1182.command.registry-access-arg" in it && "[NON_LOSSLESS_FEATURE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "Biome.getCategory" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.server.singleplayer-host" in it && "[EVALUATION_ORDER_UNSAFE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.server.singleplayer-host" in it && "setSinglePlayerName" in it }, reasons.toString())
    }

    private val oldDescriptor = "(Lnet/minecraft/entity/player/PlayerEntity;ILnet/minecraft/util/math/BlockPos;I)V"
    private val newDescriptor = "(ILnet/minecraft/util/math/BlockPos;I)V"
    private val oldParams = "PlayerEntity source, int eventId, BlockPos pos, int data"
    private val newParams = "int eventId, BlockPos pos, int data"
    private val play = "Lnet/minecraft/client/sound/SoundManager;play(Lnet/minecraft/client/sound/SoundInstance;)V"
    private val prefix = "SoundManager mgr, SoundInstance sound"

    private fun mixinIndex(old: Boolean): Fabric1182SdkContext.BytecodeIndex {
        val jar = tempDir.resolve("mixin-$old.jar")
        val pool = javassist.ClassPool(true)
        val player = pool.makeClass("net.minecraft.entity.player.PlayerEntity")
        val pos = pool.makeClass("net.minecraft.util.math.BlockPos")
        val sound = pool.makeClass("net.minecraft.client.sound.SoundInstance")
        val manager = pool.makeClass("net.minecraft.client.sound.SoundManager")
        val helper = pool.makeClass("demo.Helper")
        val renderer = pool.makeClass("net.minecraft.client.render.WorldRenderer")
        val args = "int id, ${pos.name} pos, int data"
        val original = "${player.name} player, $args"
        manager.addMethod(javassist.CtNewMethod.make("public void play(${sound.name} sound) {}", manager))
        helper.addMethod(javassist.CtNewMethod.make("public static void run($original) {}", helper))
        helper.addMethod(javassist.CtNewMethod.make("public static void absent($original) {}", helper))
        for (name in listOf("processWorldEvent", "f")) {
            renderer.addMethod(javassist.CtNewMethod.make("""
                public void $name(${if (old) original else args}) {
                    ${manager.name} mgr = null;
                    mgr.play((${sound.name})null);
                    demo.Helper.run((${player.name})null, id, pos, data);
                }
            """.trimIndent(), renderer))
        }
        java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
            for (cls in listOf(player, pos, sound, manager, helper, renderer)) {
                out.putNextEntry(java.util.jar.JarEntry(cls.name.replace('.', '/') + ".class"))
                out.write(cls.toBytecode())
                out.closeEntry()
            }
        }
        return Fabric1182SdkContext.BytecodeIndex(listOf(jar))
    }

    private fun pairedMixinSdk() = Fabric1182SdkContext(null, mixinIndex(true), mixinIndex(false))

    private fun checkHandler(
        ctx: Fabric1182SdkContext,
        annotation: String,
        parameters: String,
        body: String = "",
        refusal: String? = null,
    ): String {
        val root = Files.createTempDirectory(tempDir, "mixin")
        writeSyntheticProject(root, mapOf("Handler.java" to """
            import net.minecraft.client.render.WorldRenderer;
            import net.minecraft.client.sound.SoundInstance;
            import net.minecraft.client.sound.SoundManager;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.util.math.BlockPos;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(WorldRenderer.class)
            class Handler {
                $annotation
                public void handle($parameters) { $body }
            }
        """.trimIndent()))
        val before = snapshot(root)
        val result = Fabric1182TypedApiPass(ctx).apply(root)
        if (refusal == null) {
            assertEquals(0, result.errorCount, result.refusals.toString())
        } else {
            assertTrue(result.refusals.any {
                it.ruleId == "fabric.1182.mixin.dropped-target-param" && refusal in it.reason
            }, result.refusals.toString())
            assertEquals(before, snapshot(root))
        }
        return root.resolve("src/main/java/Handler.java").readText()
    }

    private fun redirect(method: String, member: String) =
        """@Redirect(method = "$method", at = @At(value = "INVOKE", target = "$member"))"""

    @Test
    fun dropsOnlyVerifiedRedirectCaptures() {
        val ctx = pairedMixinSdk()
        val annotation = redirect("processWorldEvent", play)
        val java = checkHandler(ctx, annotation, "$prefix, $oldParams", "if (eventId == 1032) mgr.play(sound);")
        assertTrue("handle($prefix, $newParams)" in java, java)
        assertFalse("import net.minecraft.entity.player.PlayerEntity;" in java, java)
        checkHandler(ctx, annotation, "$prefix, $oldParams", "if (source != null) mgr.play(sound);", "uses removed parameter 'source'")
        for (wrong in listOf("Object mgr, SoundInstance sound", "SoundManager mgr, int sound", "SoundInstance sound")) {
            checkHandler(ctx, annotation, "$wrong, $oldParams", refusal = "unproven instruction")
        }
        checkHandler(ctx, redirect("f", "Ldemo/Helper;absent$oldDescriptor"), oldParams, refusal = "unproven instruction")
        checkHandler(ctx, """@Redirect(method = "f", at = @At("HEAD"))""", oldParams, refusal = "unproven instruction")
    }

    @Test
    fun preservesExactSignatureRedirectOperandsWithoutCapture() {
        val ctx = pairedMixinSdk()
        val member = "Ldemo/Helper;run$oldDescriptor"
        for (selector in listOf("f", "f$oldDescriptor")) {
            val java = checkHandler(ctx, redirect(selector, member), oldParams)
            assertTrue("handle($oldParams)" in java, java)
            assertTrue(member in java, java)
            assertTrue(redirect(selector.replace(oldDescriptor, newDescriptor), member) in java, java)
        }
        val both = checkHandler(ctx, redirect("f$oldDescriptor", member),
            "PlayerEntity operand, int a, BlockPos b, int c, $oldParams")
        assertTrue("handle(PlayerEntity operand, int a, BlockPos b, int c, $newParams)" in both, both)
        assertTrue(redirect("f$newDescriptor", member) in both, both)
    }

    @Test
    fun refusesExplicitSelectorWithoutPairedIndexes() {
        val ctx = pairedMixinSdk()
        for (missing in listOf(Fabric1182SdkContext(null, ctx.sourceIndex, null),
            Fabric1182SdkContext(null, null, ctx.targetIndex), Fabric1182SdkContext())) {
            checkHandler(missing, redirect("processWorldEvent$oldDescriptor", play),
                "$prefix, $oldParams", refusal = "paired SDK signatures")
        }
        checkHandler(ctx, redirect("processWorldEvent(I)V", play), "$prefix, $oldParams",
            refusal = "no unique source and destination")
    }

    @Test
    fun rewritesInjectDescriptorAndPreservesCallbackTail() {
        val ctx = pairedMixinSdk()
        val annotation = """@Inject(method = "processWorldEvent$oldDescriptor", at = @At("HEAD"))"""
        val tail = "CallbackInfo ci, String local"
        val java = checkHandler(ctx, annotation, "$oldParams, $tail", "if (local != null) ci.cancel();")
        assertTrue(annotation.replace(oldDescriptor, newDescriptor) in java, java)
        assertTrue("handle($newParams, $tail)" in java, java)
        assertTrue("ci.cancel();" in java, java)
        assertFalse("PlayerEntity" in java, java)
        checkHandler(ctx, annotation, "$oldParams, $tail", "if (source != null) ci.cancel();",
            "uses removed parameter 'source'")
        checkHandler(ctx, annotation, "$oldParams, String ci", refusal = "unproven instruction")
    }

    @Test
    fun `GradleDslParser scopes build rewrites away from comments strings and non-dependency blocks`() {
        val proj = tempDir.resolve("gradle-dsl-scope")
        writeSyntheticProject(proj, migratableJava)
        val buildGradle = proj.resolve("build.gradle")
        buildGradle.writeText(
            """
            // id 'fabric-loom' version '0.10-SNAPSHOT'
            /*
             * id 'io.github.juuxel.loom-quiltflower' version '1.6.0'
             * mappings loom.officialMojangMappings()
             * idea { module { } }
             */
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
                // id 'io.github.juuxel.loom-quiltflower' version '1.6.0'
            }
            def note = "JavaVersion.VERSION_11 com.mojang:minecraft:1.18.2 officialMojangMappings()"
            ext {
                legacyCoord = "com.mojang:minecraft:1.18.2"
            }
            sourceCompatibility = JavaVersion.VERSION_16
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 16
            }
            dependencies {
                minecraft "com.mojang:minecraft:1.18.2"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
            }
            """.trimIndent() + "\n"
        )
        val result = Fabric1182GradleBuildPass(Fabric1182SdkContext(null)).apply(proj)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val updated = buildGradle.readText()
        assertTrue(updated.contains("// id 'fabric-loom' version '0.10-SNAPSHOT'"), updated)
        assertTrue(updated.contains("id 'fabric-loom' version '1.8.13'"), updated)
        assertTrue(updated.contains("// id 'io.github.juuxel.loom-quiltflower' version '1.6.0'"), updated)
        assertFalse(updated.contains("id 'idea'"), updated)
        assertTrue(updated.contains("""def note = "JavaVersion.VERSION_11 com.mojang:minecraft:1.18.2 officialMojangMappings()""""), updated)
        assertTrue(updated.contains("""legacyCoord = "com.mojang:minecraft:1.18.2""""), updated)
        assertTrue(updated.contains("sourceCompatibility = JavaVersion.VERSION_17"), updated)
        assertTrue(updated.contains("it.options.release = 17"), updated)
        assertTrue(updated.contains("""minecraft "com.mojang:minecraft:1.19.2""""), updated)
    }

    @Test
    fun `GradleDslParser migrates Kotlin DSL build and refuses malformed unbalanced build scripts atomically`() {
        val ktsProj = tempDir.resolve("gradle-dsl-kts")
        writeSyntheticProject(ktsProj, migratableJava)
        Files.delete(ktsProj.resolve("build.gradle"))
        val ktsFile = ktsProj.resolve("build.gradle.kts")
        ktsFile.writeText(
            """
            plugins {
                id("fabric-loom") version "0.12-SNAPSHOT"
                id("io.github.juuxel.loom-quiltflower") version "1.6.0"
            }
            idea {
                module { isDownloadJavadoc = false }
            }
            tasks.withType<JavaCompile>().configureEach {
                options.release.set(16)
            }
            dependencies {
                minecraft("com.mojang:minecraft:1.18.2")
                mappings("net.fabricmc:yarn:${'$'}{project.property("yarn_mappings")}:v2")
            }
            """.trimIndent() + "\n"
        )
        val ktsRes = Fabric1182GradleBuildPass(Fabric1182SdkContext(null)).apply(ktsProj)
        assertEquals(0, ktsRes.errorCount, ktsRes.refusals.toString())
        val updatedKts = ktsFile.readText()
        assertTrue(updatedKts.contains("""id("fabric-loom") version "1.8.13""""), updatedKts)
        assertFalse(updatedKts.contains("loom-quiltflower"), updatedKts)
        assertTrue(updatedKts.contains("    idea"), updatedKts)
        assertTrue(updatedKts.contains("options.release.set(17)"), updatedKts)
        assertTrue(updatedKts.contains("""minecraft("com.mojang:minecraft:1.19.2")"""), updatedKts)

        val broken = tempDir.resolve("gradle-dsl-broken")
        writeSyntheticProject(broken, migratableJava)
        broken.resolve("build.gradle").writeText("plugins {\n    id 'fabric-loom' version '0.12-SNAPSHOT'\n")
        val before = snapshot(broken)
        val pipeline = Pipeline(Fabric1182ToFabric1192RulePackProvider().passes(Fabric1182SdkContext(null)))
        val failRes = pipeline.run(broken)
        assertTrue(failRes.passResults.flatMap { it.refusals }.any {
            it.ruleId == "fabric.1182.loom-plugin" && "[INVALID_BUILD_DSL]" in it.reason
        }, failRes.passResults.flatMap { it.refusals }.toString())
        assertEquals(before, snapshot(broken))
    }
}
