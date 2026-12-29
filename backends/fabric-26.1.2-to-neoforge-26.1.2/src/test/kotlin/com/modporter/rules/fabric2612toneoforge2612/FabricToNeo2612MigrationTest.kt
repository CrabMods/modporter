package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FabricToNeo2612MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeFabric2612Project(
        root: Path,
        modId: String = "demo_mod",
        kotlinDsl: Boolean = false,
        extraFabricModFields: String = "",
        dependsJson: String = """{"fabricloader": ">=0.19.0", "fabric-api": "*", "minecraft": "26.1.2", "java": ">=25"}""",
        entrypointsJson: String = """{"main": ["com.synth.demo.DemoMod"], "client": ["com.synth.demo.DemoClient"]}""",
        extraBuildDeps: String = "",
        splitClient: Boolean = false,
        accessWidenerContent: String? = null,
        mixinConfigs: Map<String, String> = emptyMap(),
        javaFiles: Map<String, String>,
        clientJavaFiles: Map<String, String> = emptyMap(),
    ) {
        Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n" +
                "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
        )
        root.resolve("settings.gradle" + if (kotlinDsl) ".kts" else "").writeText(
            """
            pluginManagement {
                repositories {
                    mavenCentral()
                    gradlePluginPortal()
                    maven { url = ${if (kotlinDsl) """uri("https://maven.fabricmc.net/")""" else "'https://maven.fabricmc.net/'"} }
                }
            }
            rootProject.name = "$modId"
            """.trimIndent() + "\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=26.1.2
            loader_version=0.19.5
            fabric_version=0.155.5+26.1.2
            maven_group=com.synth.demo
            mod_version=1.2.3
            """.trimIndent() + "\n"
        )
        val loomBlock = buildString {
            if (splitClient || accessWidenerContent != null) {
                appendLine("loom {")
                if (splitClient) appendLine("    splitEnvironmentSourceSets()")
                if (accessWidenerContent != null) {
                    appendLine("    accessWidenerPath = file(\"src/main/resources/$modId.accesswidener\")")
                }
                appendLine("}")
            }
        }
        val buildContent = if (kotlinDsl) {
            """
            plugins {
                id("net.fabricmc.fabric-loom") version "1.17.21"
            }
            $loomBlock
            dependencies {
                minecraft("com.mojang:minecraft:26.1.2")
                implementation("net.fabricmc:fabric-loader:0.19.5")
                implementation("net.fabricmc.fabric-api:fabric-api:0.155.5+26.1.2")
                $extraBuildDeps
            }
            """.trimIndent() + "\n"
        } else {
            """
            plugins {
                id 'net.fabricmc.fabric-loom' version '1.17.21'
            }
            $loomBlock
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                $extraBuildDeps
            }
            """.trimIndent() + "\n"
        }
        root.resolve("build.gradle" + if (kotlinDsl) ".kts" else "").writeText(buildContent)

        val awField = if (accessWidenerContent != null) {
            root.resolve("src/main/resources/$modId.accesswidener").writeText(accessWidenerContent)
            """"accessWidener": "$modId.accesswidener","""
        } else ""
        val mixinsField = if (mixinConfigs.isNotEmpty()) {
            for ((name, body) in mixinConfigs) {
                root.resolve("src/main/resources/$name").writeText(body)
            }
            """"mixins": [${mixinConfigs.keys.joinToString(",") { "\"$it\"" }}],"""
        } else ""
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "$modId",
              "version": "${'$'}{mod_version}",
              "name": "Demo Mod",
              "description": "Demo Fabric 26.1.2 mod",
              "authors": ["Alice", "Bob"],
              "license": "MIT",
              "contact": {
                "homepage": "https://example.org/demo",
                "issues": "https://example.org/demo/issues"
              },
              $awField
              $mixinsField
              $extraFabricModFields
              "entrypoints": $entrypointsJson,
              "depends": $dependsJson
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val f = root.resolve("src/main/java/$rel")
            Files.createDirectories(f.parent)
            f.writeText(body)
        }
        for ((rel, body) in clientJavaFiles) {
            val f = root.resolve("src/client/java/$rel")
            Files.createDirectories(f.parent)
            f.writeText(body)
        }
    }

    private fun runPipeline(projectDir: Path, write: Boolean = true): List<PassResult> {
        val passes = FabricToNeo2612RulePackProvider().stagedPasses(FabricToNeo2612SdkContext())
        return if (write) Pipeline(passes).run(projectDir).passResults else passes.map { it.analyze(projectDir) }
    }

    private fun stagedPipeline() = Pipeline(
        FabricToNeo2612RulePackProvider().stagedPasses(FabricToNeo2612SdkContext()),
    )

    private fun assertVeto(result: PipelineResult) {
        assertTrue(result.totalErrors > 0)
        assertEquals(0, result.totalChanges)
        for (pass in result.passResults) {
            assertTrue(pass.acceptedMatches.isEmpty())
            assertTrue(pass.ruleOutcomes().all { it.changes == 0 && it.hiddenChanges == 0 && it.accepted == 0 })
        }
    }

    private fun faultPipeline(inject: (Path, Boolean) -> Unit) = Pipeline(
        FabricToNeo2612RulePackProvider().stagedPasses(FabricToNeo2612SdkContext(), inject),
    )

    private fun widenerProject(root: Path) {
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap(),
            accessWidenerContent = "accessWidener v2 official\naccessible class demo/Owner\n")
    }

    @Test
    fun inactiveLoomWidenersRefuseInsideAndOutsideTheBlock() {
        val assign = """accessWidenerPath = file("src/main/resources/a.aw")"""
        for (kts in listOf(false, true)) {
            for ((i, body) in listOf(
                "loom {\nif (false)\n$assign\n}",
                "if (false)\n// still conditional\nloom {\n$assign\n}",
                "if (false)\nloom {\naccessWidenerPath.set(file(\"src/main/resources/a.aw\"))\n}",
                "loom {\n$assign\nother()\n}", "loom {\nother()\n$assign\n}",
                "loom {\n$assign\n$assign\n}", "configure {\nloom {\n$assign\n}\n}",
                "loom {\n$assign\n.orElse(other)\n}", "loom {\n$assign\n}\nloom { other() }",
                "loom {\n->\n$assign\n}",
            ).withIndex()) {
                val root = tempDir.resolve("inactive-$kts-$i")
                writeFabric2612Project(root, kotlinDsl = kts, entrypointsJson = "{}", javaFiles = emptyMap())
                val build = root.resolve(if (kts) "build.gradle.kts" else "build.gradle")
                build.writeText(build.readText() + body)
                root.resolve("src/main/resources/a.aw").writeText("accessWidener v2 official\naccessible class demo/Owner\n")
                val before = tree(root)
                val result = stagedPipeline().run(root)
                assertVeto(result)
                assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.ACCESS_WIDENER }, body)
                assertEquals(before, tree(root))
            }
        }
    }

    @Test
    fun sharedParserPreservesScopedExamplesAndRejectsMalformedScripts() {
        for (kts in listOf(false, true)) {
            val root = tempDir.resolve("scopes-$kts")
            writeFabric2612Project(root, kotlinDsl = kts, entrypointsJson = "{}", javaFiles = emptyMap())
            val suffix = if (kts) ".kts" else ""
            val build = root.resolve("build.gradle$suffix")
            val examples = "tasks.register(\"example\") {\n    loom { keep() }\n}\n" +
                "/*\nloom { keep() }\n*/\nprintln(\"id 'fabric-loom' version 'example'\")\n" +
                "println(\"net.fabricmc:fabric-loader:keep\")\n"
            build.writeText(build.readText() + examples)
            val settings = root.resolve("settings.gradle$suffix")
            for (file in listOf(settings, build)) {
                val valid = file.readText()
                file.writeText(valid + "\nrepositories { broken( ] }\n")
                val before = tree(root)
                val result = stagedPipeline().run(root)
                assertVeto(result)
                assertTrue(result.passResults.flatMap { it.refusals }.any { it.file == file.fileName })
                assertEquals(before, tree(root))
                file.writeText(valid)
            }
            val result = stagedPipeline().run(root)
            assertEquals(0, result.totalErrors, result.passResults.toString())
            assertTrue(examples in build.readText())
            for (file in listOf(settings, build)) FabricToNeo2612Gradle.document(file, file.readText())
        }
    }

    @Test
    fun stagingChecksAllDeclaredAndReportedRuleIds() {
        val sdk = FabricToNeo2612SdkContext()
        val passes = FabricToNeo2612RulePackProvider().stagedPasses(sdk)
        val ids = passes.flatMap { it.registeredRuleIds }
        assertEquals(34, ids.size)
        assertEquals(ids.size, ids.distinct().size)
        val staging = FabricToNeo2612Staging(sdk)
        fun probe(declared: Set<String>) = object : Pass by passes.first() {
            override val registeredRuleIds = declared
            override fun analyze(projectDir: Path) = PassResult(name, emptyList(),
                registeredRuleIds = declared, acceptedMatches = listOf("fabric2612-neo2612.api.unknown"))
        }
        for (bad in listOf(emptySet(), setOf(""), setOf("unresolved"))) {
            assertFailsWith<IllegalArgumentException> { staging.wrap(probe(bad)) }
        }
        val rejected = staging.wrap(probe(setOf(ids.first()))).analyze(tempDir)
        assertTrue(rejected.errors.single().contains("Unregistered Fabric rule outcome"))
        assertTrue(rejected.acceptedMatches.isEmpty())
    }

    @Test
    fun journalLeavesSingleLinkOutputsAndRefusesExternalAliases() {
        val root = tempDir.resolve("journal")
        widenerProject(root)
        val build = root.resolve("build.gradle")
        val alias = Files.createLink(tempDir.resolve("outside"), build)
        val before = tree(root)
        assertVeto(stagedPipeline().run(root))
        assertEquals(before, tree(root))
        assertTrue(Files.isSameFile(alias, build))
        Files.delete(alias)
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors)
        assertTrue(result.totalChanges > 0)
        PhysicalFileIdentity.requireRegularFile(build)
        assertEquals(34, result.passResults.last().registeredRuleIds.size)
        assertTrue(result.passResults.last().ruleOutcomes().all { it.registered })
    }

    @Test
    fun secondWriteFailureRestoresOriginalEntries() {
        val root = tempDir.resolve("second-write")
        widenerProject(root)
        val before = tree(root)
        val first = root.resolve("build.gradle")
        val key = PhysicalFileIdentity.requireRegularFile(first).key
        var writes = 0
        val result = faultPipeline { _, deleting ->
            if (!deleting && ++writes == 2) {
                assertTrue("net.neoforged.moddev" in first.readText())
                throw IOException("fault in $root")
            }
        }.run(root)
        assertEquals(2, writes)
        assertVeto(result)
        assertEquals(key, PhysicalFileIdentity.requireRegularFile(first).key)
        assertEquals(before, tree(root))
    }

    @Test
    fun finalDeleteFailureReversesWritesDirectoriesAndEarlierDelete() {
        val root = tempDir.resolve("final-delete")
        widenerProject(root)
        val before = tree(root)
        var deletes = 0
        val result = faultPipeline { path, deleting ->
            if (deleting && ++deletes == 2) {
                assertEquals("fabric.mod.json", path.fileName.toString())
                assertFalse(root.resolve("src/main/resources/demo_mod.accesswidener").exists())
                assertTrue(root.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
                throw IOException("delete fault")
            }
        }.run(root)
        assertEquals(2, deletes)
        assertVeto(result)
        assertEquals(before, tree(root))
    }

    @Test
    fun concurrentEditsReplacementsAndNewDestinationsSurvive() {
        for (mode in listOf("bytes", "identity", "new", "inventory")) {
            val root = tempDir.resolve(mode)
            widenerProject(root)
            val original = tree(root)
            val descriptor = root.resolve("src/main/resources/fabric.mod.json")
            val extra = root.resolve("added.txt")
            val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml")
            var triggered = false
            var key: Any? = null
            val result = faultPipeline { path, deleting ->
                if (!triggered && (mode == "new" && root.resolve(path) == toml ||
                        mode != "new" && deleting && root.resolve(path) == descriptor)) {
                    triggered = true
                    when (mode) {
                        "bytes" -> descriptor.writeText("edited during publication")
                        "identity" -> {
                            val replacement = tempDir.resolve("new-descriptor")
                            Files.copy(descriptor, replacement, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
                            Files.move(replacement, descriptor, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                            key = PhysicalFileIdentity.requireRegularFile(descriptor).key
                        }
                        "new" -> {
                            Files.createDirectories(toml.parent)
                            toml.writeText("external")
                        }
                        "inventory" -> extra.writeText("new input")
                        else -> error("unexpected mode")
                    }
                }
            }.run(root)
            assertTrue(triggered, mode)
            assertVeto(result)
            when (mode) {
                "identity" -> assertEquals(key, PhysicalFileIdentity.requireRegularFile(descriptor).key)
                "bytes" -> assertEquals("edited during publication", descriptor.readText())
                "new" -> assertEquals("external", toml.readText())
                "inventory" -> assertEquals("new input", extra.readText())
            }
            val actual = tree(root)
            for ((path, bytes) in original) {
                if (mode != "bytes" || root.resolve(path) != descriptor) assertEquals(bytes, actual[path], "$mode $path")
            }
        }
    }

    @Test
    fun fullInventoryIsRecheckedBeforeTheFirstWrite() {
        for (mode in listOf("add", "edit", "remove")) {
            val root = tempDir.resolve("drift-$mode")
            widenerProject(root)
            val untouched = root.resolve("README.txt")
            untouched.writeText("initial")
            var writes = 0
            val passes = FabricToNeo2612RulePackProvider().stagedPasses(FabricToNeo2612SdkContext()) { _, _ -> writes++ }
            try {
                for (pass in passes.dropLast(1)) {
                    val pending = pass.apply(root)
                    assertEquals(0, pending.errorCount)
                    assertEquals(0, pending.changeCount)
                }
                when (mode) {
                    "add" -> root.resolve("src/main/resources/added.json").writeText("{}")
                    "edit" -> untouched.writeText("edited by another writer")
                    "remove" -> Files.delete(untouched)
                }
                val external = tree(root)
                val result = passes.last().apply(root)
                assertTrue(result.errors.any { "Publication failed" in it })
                assertEquals(0, writes)
                assertEquals(external, tree(root))
            } finally {
                passes.filterIsInstance<com.modporter.core.pipeline.ProjectScopedPass>().forEach { it.finishProject(root) }
            }
        }
    }

    @Test
    fun lateVetoClearsAllCountsAndPreservesRegisteredRules() {
        val root = tempDir.resolve("counts")
        eventProject(root, "Decision.HOOK.register(v -> true);")
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "\nloom { accessWidenerPath = file(\"missing.aw\") }")
        val before = tree(root)
        val passes = FabricToNeo2612RulePackProvider().stagedPasses(FabricToNeo2612SdkContext())
        val result = Pipeline(passes, com.modporter.core.pipeline.Confidence.HIGH).run(root)
        assertVeto(result)
        assertEquals(4, result.passResults.size)
        assertTrue(passes.all { it.registeredRuleIds.isNotEmpty() })
        assertEquals(passes.map { it.registeredRuleIds }, result.passResults.map { it.registeredRuleIds })
        assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.ACCESS_WIDENER })
        assertEquals(before, tree(root))
    }

    @Test
    fun markdownAndRuleReportsArePortableAcrossDisjointRoots() {
        for (mode in listOf("apply", "refusal", "exception", "analyze")) {
            val reports = listOf("private-alpha", "private-beta").map { host ->
                val root = tempDir.resolve("$host/$mode")
                eventProject(root, if (mode == "refusal") "Decision.HOOK.addPhaseOrdering(a,b);" else "Decision.HOOK.register(v -> true);")
                val props = root.resolve("gradle.properties")
                props.writeText(props.readText() + "org.gradle.java.home=$root/private-sdk\n")
                val result = when (mode) {
                    "exception" -> faultPipeline { _, _ -> throw IOException("$root/private-io C:\\Users\\hidden\\files") }.run(root)
                    "analyze" -> Pipeline(FabricToNeo2612RulePackProvider().stagedPasses(FabricToNeo2612SdkContext()), dryRun = true).run(root)
                    else -> stagedPipeline().run(root)
                }
                val changes = result.passResults.flatMap { it.changes }
                val refusals = result.passResults.flatMap { it.refusals }
                if (mode == "apply" || mode == "analyze") assertTrue(changes.isNotEmpty())
                if (mode == "apply") assertEquals(0, result.totalErrors)
                if (mode == "refusal") assertTrue(refusals.any { it.file == Path.of("src/main/java/demo/Decision.java") })
                if (mode == "exception") assertVeto(result)
                assertTrue((changes.map { it.file } + refusals.map { it.file }).all { !it.isAbsolute && !it.startsWith("..") })
                val md = tempDir.resolve("out.md")
                val json = tempDir.resolve("rules.json")
                ReportGenerator().generate(result, md)
                ReportGenerator().generateRuleReport(result, json)
                val markdown = md.readText()
                val encoded = json.readText()
                val text = markdown + encoded
                val expectedPath = Path.of("src/main/java/demo/Decision.java").toString()
                if (mode == "refusal") {
                    assertTrue(expectedPath in markdown)
                    val refusalsJson = Json.parseToJsonElement(encoded).jsonObject
                        .getValue("passes").jsonArray
                        .flatMap { it.jsonObject.getValue("refusals").jsonArray }
                    assertTrue(refusalsJson.any { it.jsonObject.getValue("file").jsonPrimitive.content == expectedPath })
                }
                for (marker in listOf(host, tempDir.toString(), tempDir.toString().replace("\\", "\\\\"),
                    "private-io", "hidden\\", "modporter-fabric2612-", "modporter-preview-")) {
                    assertFalse(marker in text || marker in result.toString(), marker)
                }
                text
            }
            assertEquals(reports.first(), reports.last(), mode)
        }
    }

    @Test
    fun missingAndMalformedMixinDeclarationsVetoPublication() {
        val malformed = listOf(null, "{", "[]", "null", "{}", """{"package":"demo","mixins":[1]}""",
            """{"package":"demo","client":"bad"}""", """{"package":"demo","required":"true"}""",
            """{"package":"demo","compatibilityLevel":false}""", """{"package":"demo","injectors":[]}""")
        val declarations = listOf("null", "{}", "[false]", """[{"config":[]} ]""", """["../x.json"]""")
        val cases = malformed.map { """["demo.mixins.json"]""" to it } + declarations.map { it to null }
        for ((i, case) in cases.withIndex()) {
            val root = tempDir.resolve("mixin-$i")
            widenerProject(root)
            val fmj = root.resolve("src/main/resources/fabric.mod.json")
            fmj.writeText(fmj.readText().replaceFirst("{", """{"mixins":${case.first},"""))
            case.second?.let { root.resolve("src/main/resources/demo.mixins.json").writeText(it) }
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertVeto(result)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG })
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun finalValidationReopensRewrittenMixinAfterDescriptorRetirement() {
        val root = tempDir.resolve("reopen")
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap(),
            mixinConfigs = mapOf("a.json" to """{"package":"demo","mixins":[],"refmap":"old"}"""))
        val sdk = FabricToNeo2612SdkContext()
        val scratch = FabricPrivateTree.create(tempDir, "mixin-stage-")
        val project = FabricToNeo2612Publication(root, scratch) { _, _ -> }.project
        val config = project.resolve("src/main/resources/a.json")
        sdk.withScratch(scratch) {
            assertEquals(0, FabricToNeo2612BuildAndMetadataPass(sdk).apply(project).errorCount)
        }
        assertTrue("JAVA_25" in config.readText() && "refmap" !in config.readText())
        assertEquals(0, FabricToNeo2612ValidationPass(sdk).apply(project).errorCount)
        config.writeText("""{"package":"other","mixins":[],"compatibilityLevel":"JAVA_25"}""")
        assertTrue(FabricToNeo2612ValidationPass(sdk).apply(project).refusals.any {
            it.ruleId == FabricToNeo2612RuleIds.VALIDATE_PORTABLE_MIXINS && it.file == config
        })
    }

    private fun journalIn(parent: Path): Path = Files.list(parent).use { paths ->
        paths.filter { it.fileName.toString().startsWith(".modporter-publication-") }.toList().single()
    }

    @Test
    fun swappedJournalOrIntermediateDirectoryCannotRedirectMutationOrCleanup() {
        for (part in listOf("", "replacement", "replacement/nested", "original")) {
            val parent = Files.createTempDirectory(tempDir, "swap-")
            val root = Files.createDirectories(parent.resolve("source/nested")).parent
            root.resolve("nested/a").writeText("a")
            root.resolve("nested/b").writeText("b")
            val scratch = FabricPrivateTree.create(parent, "stage-")
            lateinit var foreign: Path
            val publication = FabricToNeo2612Publication(root, scratch) { path, _ ->
                if (part != "original" || path.fileName.toString() == "b") {
                    val victim = journalIn(parent).resolve(part)
                    Files.move(victim, parent.resolve("saved"))
                    foreign = Files.createDirectory(victim).resolve("sentinel")
                    foreign.writeText("foreign")
                }
            }
            for (name in listOf("a", "b")) scratch.write(publication.project.resolve("nested/$name"), "updated")
            assertFailsWith<Exception> { publication.publish() }
            assertEquals("foreign", foreign.readText())
            assertEquals("b", root.resolve("nested/b").readText())
            if (part == "original") {
                assertTrue(publication.recoveryRequired)
                assertEquals("a", parent.resolve("saved/nested/a").readText())
            } else assertEquals("a", root.resolve("nested/a").readText())
        }
    }

    @Test
    fun scratchReplacementAndUntrackedChildrenSurviveCleanup() {
        val tree = FabricPrivateTree.create(tempDir, "private-")
        tree.write(tree.base.resolve("data/file"), "ours")
        Files.move(tree.base, tempDir.resolve("saved"))
        val foreign = Files.createDirectories(tree.base.resolve("data")).resolve("file")
        foreign.writeText("external")
        assertFailsWith<Exception> { tree.write(foreign, "overwrite") }
        assertFailsWith<Exception> { tree.retire() }
        assertEquals("external", foreign.readText())
        val other = FabricPrivateTree.create(tempDir, "private-")
        val unknown = other.base.resolve("untracked")
        unknown.writeText("keep")
        assertFailsWith<Exception> { other.retire() }
        assertEquals("keep", unknown.readText())
    }

    @Test
    fun uncheckedCleanupFailurePreservesTheCommit() {
        val root = Files.createDirectory(tempDir.resolve("cleanup"))
        root.resolve("file").writeText("old")
        val scratch = FabricPrivateTree.create(tempDir, "stage-")
        val publication = FabricToNeo2612Publication(root, scratch, beforeCleanup = {
            throw java.io.UncheckedIOException(IOException("injected"))
        }) { _, _ -> }
        scratch.write(publication.project.resolve("file"), "new")
        publication.publish()
        assertEquals("new", root.resolve("file").readText())
        assertTrue(publication.cleanupPending)
        assertFalse(publication.recoveryRequired)
    }

    private fun eventProject(root: Path, use: String, literal: String = "Decision.class") {
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = mapOf(
            "demo/Decision.java" to """
                package demo;
                import net.fabricmc.fabric.api.event.Event;
                import net.fabricmc.fabric.api.event.EventFactory;
                public interface Decision {
                    Event<Decision> HOOK = EventFactory.createArrayBacked($literal, listeners -> value -> {
                        for (Decision listener : listeners) if (!listener.allow(value)) return false;
                        return true;
                    });
                    boolean allow(int value);
                }
            """.trimIndent(),
            "demo/Caller.java" to "package demo; class Caller { void call() { $use } }",
        ))
    }

    /** Compile the migrated callback and bridge together against observable test doubles. */
    private fun runProbe(root: Path, doubles: Map<String, String>, includeBootstrap: Boolean = false): Any? {
        val src = root.resolve("src/main/java")
        for ((name, body) in doubles) {
            val file = src.resolve(name.replace('.', '/') + ".java")
            Files.createDirectories(file.parent)
            file.writeText("package ${name.substringBeforeLast('.')};\n$body")
        }
        val files = Files.walk(src).use { paths ->
            paths.filter { it.toString().endsWith(".java") && (includeBootstrap || it.fileName.toString() != "ModporterNeoForgeBootstrap.java") }
                .map { it.toString() }.toList()
        }
        val classes = Files.createDirectories(root.resolve("classes"))
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-proc:none", "-d", classes.toString(), *files.toTypedArray(),
        ))
        return java.net.URLClassLoader(arrayOf(classes.toUri().toURL())).use {
            it.loadClass("demo.Probe").getMethod("run").invoke(null)
        }
    }

    @Test
    fun intrusiveRegistrationStatementsRequireDirectConstruction() {
        for ((i, value) in listOf("new Item()", "TOKEN", "Demo.TOKEN", "(TOKEN)", "lookup()").withIndex()) {
            val root = tempDir.resolve("intrusive-$i")
            val source = """
                package demo;
                import net.minecraft.core.Registry;
                import net.minecraft.core.registries.BuiltInRegistries;
                import net.minecraft.world.item.Item;
                class Demo {
                    ${if (i == 0) "" else "static final Item TOKEN = new Item(); static Item lookup() { return TOKEN; }"}
                    void init() { Registry.register(BuiltInRegistries.ITEM, "token", $value); }
                }
            """.trimIndent()
            writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = mapOf("demo/Demo.java" to source))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (i == 0) {
                assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
                assertTrue("() -> new Item()" in root.resolve("src/main/java/demo/Demo.java").readText())
            } else {
                assertVeto(result)
                assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.API_REGISTRY })
                assertEquals(before, tree(root))
            }
        }
    }

    @Test
    fun physicalSideRestrictsCommonAndClientInitialization() {
        for ((side, expected) in mapOf("client" to "mc", "server" to "m", "*" to "mmc")) {
            val root = tempDir.resolve("side-" + side.replace("*", "both"))
            writeFabric2612Project(root,
                extraFabricModFields = """"environment": "$side",""",
                entrypointsJson = """{"main":["demo.Probe"],"client":["demo.Probe"]}""",
                javaFiles = mapOf("demo/Probe.java" to """
                    package demo;
                    public class Probe {
                        static String calls = "";
                        public void onInitialize() { calls += "m"; }
                        public void onInitializeClient() { calls += "c"; }
                        public static String run() {
                            for (boolean client : new boolean[]{false, true}) {
                                net.neoforged.fml.loading.FMLEnvironment.client = client;
                                new demo.modporter_neoforge.ModporterNeoForgeBootstrap(null, null);
                            }
                            return calls;
                        }
                    }
                """.trimIndent()),
            )
            val result = stagedPipeline().run(root)
            assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
            assertEquals(expected, runProbe(root, mapOf(
                "net.neoforged.bus.api.IEventBus" to "public interface IEventBus {}",
                "net.neoforged.fml.ModContainer" to "public class ModContainer {}",
                "net.neoforged.fml.common.Mod" to "public @interface Mod { String value(); }",
                "net.neoforged.fml.loading.FMLEnvironment" to """
                    public class FMLEnvironment {
                        public static boolean client;
                        public static FMLEnvironment getDist() { return new FMLEnvironment(); }
                        public boolean isClient() { return client; }
                        public boolean isDedicatedServer() { return !client; }
                    }
                """.trimIndent(),
            ), includeBootstrap = true), side)
        }
    }

    @Test
    fun invalidEnvironmentAndUnscopedMixinsVetoPublication() {
        for ((i, environment) in listOf("null", "{}", "false", "\"unknown\"", "\"\"").withIndex()) {
            val root = tempDir.resolve("invalid-side-$i")
            writeFabric2612Project(root, extraFabricModFields = """"environment": $environment,""",
                entrypointsJson = "{}", javaFiles = emptyMap())
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertVeto(result)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP })
            assertEquals(before, tree(root))
        }
        for ((i, restriction) in listOf(
            """"mixins":["Common"]""", """"server":["WrongSide"]""",
            """"plugin":"demo.Plugin"""", """"parent":"base.json"""", """"target":"@env(DEFAULT)"""",
        ).withIndex()) {
            val root = tempDir.resolve("unsafe-config-$i")
            writeFabric2612Project(root, extraFabricModFields = """"environment":"client",""",
                entrypointsJson = "{}", javaFiles = emptyMap(),
                mixinConfigs = mapOf("a.json" to """{"package":"demo",$restriction}"""))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertVeto(result)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG })
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun boundInteractionsCaptureOnceAndRejectNullAtRegistration() {
        val root = tempDir.resolve("bound")
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = mapOf(
            "demo/Probe.java" to """
                package demo;
                import net.fabricmc.fabric.api.event.player.UseItemCallback;
                import net.fabricmc.fabric.api.event.player.UseBlockCallback;
                import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
                import net.minecraft.world.InteractionResult;
                import net.neoforged.neoforge.common.NeoForge;
                import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
                public class Probe {
                    static int selections;
                    static StringBuilder calls = new StringBuilder();
                    final int id = ++selections;
                    static Probe selectHandler() { return new Probe(); }
                    static Probe missing() { return null; }
                    InteractionResult use(Object... args) {
                        calls.append(id).append(args.length);
                        return InteractionResult.PASS;
                    }
                    public static String run() {
                        UseItemCallback.EVENT.register(selectHandler()::use);
                        UseBlockCallback.EVENT.register(selectHandler()::use);
                        AttackBlockCallback.EVENT.register(selectHandler()::use);
                        if (selections != 3 || calls.length() != 0) throw new AssertionError();
                        try {
                            UseItemCallback.EVENT.register(missing()::use);
                            throw new AssertionError("null receiver was not rejected immediately");
                        } catch (NullPointerException expected) {}
                        if (NeoForge.EVENT_BUS.listeners.size() != 3) throw new AssertionError();
                        for (int i = 0; i < 2; i++) {
                            NeoForge.EVENT_BUS.fire(0, new PlayerInteractEvent.RightClickItem());
                            NeoForge.EVENT_BUS.fire(1, new PlayerInteractEvent.RightClickBlock());
                            NeoForge.EVENT_BUS.fire(2, new PlayerInteractEvent.LeftClickBlock());
                        }
                        return selections + ":" + calls;
                    }
                }
            """.trimIndent(),
        ))
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
        val doubles = listOf("core.BlockPos", "core.Direction", "world.InteractionHand", "world.entity.player.Player",
            "world.level.Level", "world.phys.BlockHitResult").associate {
            "net.minecraft.$it" to "public class ${it.substringAfterLast('.')} {}"
        } + mapOf(
            "net.minecraft.world.InteractionResult" to "public enum InteractionResult { PASS }",
            "net.neoforged.neoforge.common.NeoForge" to """
                import java.util.*;
                import java.util.function.Consumer;
                public class NeoForge {
                    public static final NeoForge EVENT_BUS = new NeoForge();
                    public final List<Consumer<?>> listeners = new ArrayList<>();
                    public <T> void addListener(Consumer<T> listener) { listeners.add(listener); }
                    @SuppressWarnings("unchecked")
                    public <T> void fire(int i, T event) { ((Consumer<T>) listeners.get(i)).accept(event); }
                }
            """,
            "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent" to """
                public class PlayerInteractEvent {
                    public net.minecraft.world.entity.player.Player getEntity() { return null; }
                    public net.minecraft.world.level.Level getLevel() { return null; }
                    public net.minecraft.world.InteractionHand getHand() { return null; }
                    public void setCanceled(boolean canceled) {}
                    public void setCancellationResult(net.minecraft.world.InteractionResult result) {}
                    public static class RightClickItem extends PlayerInteractEvent {}
                    public static class RightClickBlock extends PlayerInteractEvent {
                        public net.minecraft.world.phys.BlockHitResult getHitVec() { return null; }
                    }
                    public static class LeftClickBlock extends PlayerInteractEvent {
                        public net.minecraft.core.BlockPos getPos() { return null; }
                        public net.minecraft.core.Direction getFace() { return null; }
                    }
                }
            """,
        )
        assertEquals("3:132435132435", runProbe(root, doubles))
    }

    @Test
    fun overlappingBiomeSpawnsKeepCategoriesAndDuplicates() {
        val root = tempDir.resolve("overlap")
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = mapOf(
            "demo/Probe.java" to """
                package demo;
                import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
                import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.MobCategory;
                public class Probe {
                    public static void register(EntityType<?> type) {
                        BiomeModifications.addSpawn(BiomeSelectors.all(), MobCategory.MONSTER, type, 7, 1, 2);
                        BiomeModifications.addSpawn(BiomeSelectors.foundInOverworld(), MobCategory.CREATURE, type, 7, 1, 2);
                        BiomeModifications.addSpawn(BiomeSelectors.all(), MobCategory.MONSTER, type, 7, 1, 2);
                    }
                }
            """.trimIndent(),
        ))
        assertEquals(0, stagedPipeline().run(root).totalErrors)
        val probe = root.resolve("src/main/java/demo/Probe.java")
        probe.writeText(probe.readText().substringBeforeLast("}") + """
                public static String run() {
                    register(new EntityType<>());
                    var builder = new net.neoforged.neoforge.common.world.ModifiableBiomeInfo.BiomeInfo.Builder();
                    var modifier = com.synth.demo.modporter_neoforge.ModporterNeoForgeRuntime.RuntimeBiomeModifier.INSTANCE;
                    modifier.modify(new net.minecraft.core.Holder<>(),
                        net.neoforged.neoforge.common.world.BiomeModifier.Phase.ADD, builder);
                    return builder.entries.toString();
                }
            }
        """)
        val doubles = mapOf(
            "com.mojang.serialization.MapCodec" to """
                public class MapCodec<T> { public static <T> MapCodec<T> unit(T value) { return new MapCodec<>(); } }
            """,
            "net.minecraft.core.Holder" to "public class Holder<T> { public boolean is(Object tag) { return true; } }",
            "net.minecraft.tags.BiomeTags" to "public class BiomeTags { public static final Object IS_OVERWORLD = new Object(); }",
            "net.minecraft.resources.Identifier" to """
                public class Identifier { public static Identifier fromNamespaceAndPath(String a, String b) { return null; } }
            """,
            "net.minecraft.world.entity.EntityType" to """
                public class EntityType<T> {
                    public static String getKey(EntityType<?> type) { return "same"; }
                    public MobCategory getCategory() { return MobCategory.CREATURE; }
                }
            """,
            "net.minecraft.world.entity.MobCategory" to "public enum MobCategory { MONSTER, CREATURE }",
            "net.minecraft.world.level.biome.Biome" to "public class Biome {}",
            "net.minecraft.world.level.biome.MobSpawnSettings" to """
                public class MobSpawnSettings {
                    public record SpawnerData(net.minecraft.world.entity.EntityType<?> type, int min, int max) {}
                }
            """,
            "net.neoforged.neoforge.common.world.BiomeModifier" to """
                public interface BiomeModifier {
                    enum Phase { ADD }
                    void modify(net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome, Phase phase,
                        ModifiableBiomeInfo.BiomeInfo.Builder builder);
                    com.mojang.serialization.MapCodec<? extends BiomeModifier> codec();
                }
            """,
            "net.neoforged.neoforge.common.world.ModifiableBiomeInfo" to """
                public class ModifiableBiomeInfo {
                    public static class BiomeInfo {
                        public static class Builder {
                            public final java.util.List<String> entries = new java.util.ArrayList<>();
                            public Builder getMobSpawnSettings() { return this; }
                            public void addSpawn(net.minecraft.world.entity.MobCategory category, int weight,
                                    net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData data) {
                                entries.add(category + ":" + weight + ":" + data.min() + "-" + data.max());
                            }
                        }
                    }
                }
            """,
            "net.neoforged.neoforge.registries.NeoForgeRegistries" to """
                public class NeoForgeRegistries { public static class Keys {
                    public static final Object BIOME_MODIFIER_SERIALIZERS = new Object();
                } }
            """,
            "net.neoforged.neoforge.registries.RegisterEvent" to """
                public class RegisterEvent {
                    public Object getRegistryKey() { return null; }
                    public void register(Object key, java.util.function.Consumer<RegisterEvent> action) {}
                    public void register(Object id, Object codec) {}
                }
            """,
        )
        assertEquals("[MONSTER:7:1-2, CREATURE:7:1-2, MONSTER:7:1-2]", runProbe(root, doubles))
    }

    @Test
    fun `array event preserves empty dispatch registration order old snapshots and cancellation`() {
        val root = tempDir.resolve("event")
        eventProject(root, "Decision.HOOK.register(v -> true); Decision.HOOK.invoker().allow(1);")
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors)
        assertTrue(result.passResults.flatMap { it.changes }.any { it.ruleId == FabricToNeo2612RuleIds.API_ARRAY_EVENT })
        val src = root.resolve("src/main/java")
        val probe = src.resolve("demo/Probe.java")
        probe.writeText("""
            package demo;
            public class Probe {
                public static String run() {
                    var log = new StringBuilder();
                    var hook = Decision.HOOK;
                    if (!hook.invoker().allow(0)) throw new AssertionError();
                    hook.register(v -> { log.append(v); return true; });
                    var snapshot = hook.invoker();
                    hook.register(v -> { log.append('x'); return false; });
                    hook.register(v -> { log.append('y'); return true; });
                    if (!snapshot.allow(1) || hook.invoker().allow(2)) throw new AssertionError();
                    return log.toString();
                }
            }
        """.trimIndent())
        val classes = Files.createDirectories(root.resolve("classes"))
        val files = Files.walk(src).use { paths ->
            paths.filter { it.fileName.toString() in setOf("Decision.java", "Caller.java", "Probe.java", "ModporterArrayEvent.java") }
                .map { it.toString() }.toList()
        }
        assertEquals(4, files.size)
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-proc:none", "-d", classes.toString(), *files.toTypedArray(),
        ))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL())).use { loader ->
            assertEquals("12x", loader.loadClass("demo.Probe").getMethod("run").invoke(null))
        }
    }

    @Test
    fun `array events reject phase ordering aliases phased registration and mismatched callback types`() {
        for ((idx, use) in listOf("Decision.HOOK.addPhaseOrdering(a,b);", "var escaped = Decision.HOOK;",
            "Decision.HOOK.register(phase, listener);", "Decision.HOOK.invoker();").withIndex()) {
            val root = tempDir.resolve("bad-event-$idx")
            eventProject(root, use, if (idx == 3) "Other.class" else "Decision.class")
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.first().refusals.any { it.ruleId == FabricToNeo2612RuleIds.API_ARRAY_EVENT })
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun inheritedEventFieldsRefusePhaseOrderingAtomically() {
        for (qualifier in listOf("Impl", "Child", "Indirect")) {
            val root = tempDir.resolve(qualifier)
            eventProject(root, "$qualifier.HOOK.addPhaseOrdering(a, b);")
            root.resolve("src/main/java/demo/Types.java").writeText("""
                package demo;
                class Impl implements Decision { public boolean allow(int x) { return true; } }
                interface Child extends Decision {}
                class Indirect extends Impl {}
            """.trimIndent())
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.first().refusals.any { it.ruleId == FabricToNeo2612RuleIds.API_ARRAY_EVENT })
            assertEquals(before, tree(root))
        }

        val root = tempDir.resolve("distinct")
        eventProject(root, "Other.HOOK.addPhaseOrdering(1, 2);")
        root.resolve("src/main/java/demo/Other.java").writeText("""
            package demo;
            class Other { static final Other HOOK = new Other(); void addPhaseOrdering(int a, int b) {} }
        """.trimIndent())
        assertEquals(0, stagedPipeline().run(root).totalErrors)
    }

    @Test
    fun settingsRetainIndependentPluginMappings() {
        val independent = """
            eachPlugin {
                if (requested.id.id == 'private.tool') {
                    useModule("private:tool:1.0")
                }
            }
        """.trimIndent()
        val loom = """
            eachPlugin {
                if (requested.id.id == 'net.fabricmc.fabric-loom') {
                    useModule("net.fabricmc:fabric-loom:${'$'}{loom_version}")
                }
            }
        """.trimIndent()
        for ((i, mapping) in listOf("", loom, loom.dropLast(1) + independent.substringAfter("{")).withIndex()) {
            val root = tempDir.resolve("plugins-$i")
            writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val settings = root.resolve("settings.gradle")
            settings.writeText("pluginManagement {\n    repositories { gradlePluginPortal() }\n" +
                "    plugins { id 'fabric-loom' version '1.17.21' }\n" +
                "    resolutionStrategy {\n$mapping\n$independent\n    }\n}\n")
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (i == 2) {
                assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE })
                assertEquals(before, tree(root))
            } else {
                assertEquals(0, result.totalErrors)
                val actual = settings.readText()
                assertTrue(independent in actual && "plugins { id 'fabric-loom' version '1.17.21' }" in actual)
                assertTrue("maven.neoforged.net/releases" in actual)
                assertFalse("loom_version" in actual)
            }
        }
    }

    @Test
    fun resourceCleanupPreservesUnrelatedTasksCommentsAndMaps() {
        val untouched = """
            tasks.register("independent") {
                inputs.property("loader_version", "independent")
                filesMatching("fabric.mod.json") { println "keep" }
            }
            // inputs.property "loader_version", project.loader_version
            // expand "version": project.version, "compat": project.loader_version
            /* processResources {
                inputs.property "loader_version", project.loader_version
                filesMatching("fabric.mod.json") { expand "loader_version": project.loader_version }
            } */
            def labels = ["keep": 1, "loader_version": "independent"]
        """.trimIndent().replace("\n", "\r\n")
        val template = """
            processResources {
                inputs.property("loader_version", project.loader_version)
                filesMatching("fabric.mod.json") {
                    expand "version": project.version, "loader_version": project.loader_version
                }
            }
        """.trimIndent().replace("\n", "\r\n")
        val root = tempDir.resolve("preserve")
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText().replace("\n", "\r\n") + untouched + "\r\n" + template)
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
        assertTrue(untouched in build.readText())
        val migrated = build.readText().substringAfter(untouched)
        assertTrue("filesMatching(\"META-INF/neoforge.mods.toml\")" in migrated)
        assertFalse("loader_version" in migrated)
    }

    @Test
    fun retireOnlyDirectProjectReadsInParenthesizedGroovyExpansion() {
        val template = """
            processResources {
                inputs.property "version", project.version
                inputs.property "loader_version", project.loader_version
                inputs.property "minecraft_version", project.minecraft_version
                filesMatching("fabric.mod.json") {
                    expand(
                        "version": project.version,
                        "loader_version": project.loader_version,
                        "minecraft_version": project.minecraft_version
                    )
                }
            }
        """.trimIndent()
        val root = tempDir.resolve("named-expansion")
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + template)
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
        val migrated = build.readText()
        assertFalse("loader_version" in migrated)
        assertTrue("""inputs.property "minecraft_version", project.minecraft_version""" in migrated)
        assertTrue("""filesMatching("META-INF/neoforge.mods.toml")""" in migrated)
        val expand = FabricToNeo2612Gradle.document(build, migrated)
            .blocks("processResources", "filesMatching").single().statements.single()
        assertEquals(listOf("expand", "(", "\"version\"", ":", "project", ".", "version", ",",
            "\"minecraft_version\"", ":", "project", ".", "minecraft_version", ")"), expand.words)
    }

    @Test
    fun nestedAndChainedResourceExpansionsRefuseWithoutWrites() {
        for ((i, expression) in listOf(
            """expand(other("version": project.version, "loader_version": project.loader_version))""",
            """expand("version": project.version).other("loader_version": project.loader_version)""",
            """expand("version": project.version, "loader_version": project.loader_version.toString())""",
            """expand("version": project.version, "compat": project.loader_version)""",
            """expand("loader_version": project.loader_version, "loader_version": project.loader_version)""",
        ).withIndex()) {
            val root = tempDir.resolve("unsafe-expansion-$i")
            writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + """processResources { filesMatching("fabric.mod.json") { $expression } }""")
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertVeto(result)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun liveRetiredPropertiesOutsideTheTemplateRefuseAtomically() {
        val extras = listOf(
            """def aliases = ["first": 1, "compat": project.loader_version]""",
            """tasks.register("other") { inputs.property("loader_version", project.loader_version) }""",
            """def alias = providers.gradleProperty("fabric_version")""",
            """println "${'$'}{project.loader_version}" """,
            """processResources { filesMatching("else.json") { expand "compat": project.loader_version } }""",
            """processResources { filesMatching("fabric.mod.json") { expand "compat": project.loader_version } }""",
        )
        for ((i, extra) in extras.withIndex()) {
            val root = tempDir.resolve("live-$i")
            writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + extra + "\n")
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT && "still used" in it.reason
            }, extra)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun `unrelated event factory remains untouched`() {
        val root = tempDir.resolve("unrelated")
        val body = "package demo; class EventFactory { Object x = EventFactory.createArrayBacked(); static Object createArrayBacked() { return null; } }"
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = mapOf("demo/EventFactory.java" to body))
        assertEquals(0, stagedPipeline().run(root).totalErrors)
        assertEquals(body, root.resolve("src/main/java/demo/EventFactory.java").readText())
    }

    private fun tree(root: Path) = Files.walk(root).use { paths ->
        paths.toList().associate { root.relativize(it) to if (Files.isDirectory(it)) null else Files.readAllBytes(it).toList() }
    }

    @Test
    fun `Loom root path without metadata emits compile and runtime access declarations`() {
        for (kts in listOf(false, true)) {
            val root = tempDir.resolve("root-path-$kts")
            writeFabric2612Project(root, kotlinDsl = kts, entrypointsJson = "{}", javaFiles = emptyMap())
            val build = root.resolve(if (kts) "build.gradle.kts" else "build.gradle")
            build.writeText(build.readText() + """
                // accessWidenerPath = file("wrong.aw")
                loom {
                    accessWidenerPath.set(rootDir.toPath().resolve("src/main/resources/fields.aw").toFile())
                }
            """.trimIndent())
            val resources = root.resolve("src/main/resources")
            val aw = resources.resolve("fields.aw")
            aw.writeText("accessWidener v2 official\naccessible field demo/Owner count I\naccessible method demo/Owner resize (I)V\n")
            assertEquals(0, stagedPipeline().run(root).totalErrors)
            val at = "META-INF/accesstransformer.cfg"
            assertEquals(
                listOf("public demo.Owner count", "public demo.Owner resize(I)V"),
                resources.resolve(at).readText().lines().drop(1).filter { it.isNotBlank() },
            )
            assertFalse(aw.exists())
            assertTrue("accessTransformers.from(file(" in build.readText() && "src/main/resources/$at" in build.readText())
            assertTrue("""file = "$at"""" in resources.resolve("META-INF/neoforge.mods.toml").readText())
        }
    }

    @Test
    fun `unproven Loom bindings refuse atomically even with valid metadata`() {
        val path = "src/main/resources/demo_mod.accesswidener"
        val statement = """accessWidenerPath.set(rootDir.toPath().resolve("$path").toFile())"""
        for ((i, body) in listOf(
            statement.replace(path, "src/main/resources/missing.aw"),
            statement.replace(path, "src/main/resources/other.aw"),
            statement.replace(path, "src/main/../main/resources/demo_mod.accesswidener"),
            statement.replace("\"$path\"", "computed()"),
            "$statement\n$statement",
            "if (enabled) {\n$statement\n}",
            "def rootDir = custom\n$statement",
            "$statement.orElse(other)",
            "accessWidenerPath = file(\"$path\") + suffix",
        ).withIndex()) {
            val root = tempDir.resolve("bad-path-$i")
            val aw = "accessWidener v2 official\naccessible class demo/Owner\n"
            writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap(), accessWidenerContent = aw)
            root.resolve("src/main/resources/other.aw").writeText(aw)
            val build = root.resolve("build.gradle")
            build.writeText(build.readText().replace("accessWidenerPath = file(\"$path\")", body))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo2612RuleIds.ACCESS_WIDENER }, body)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun `commented and quoted paths do not activate an undeclared resource`() {
        val root = tempDir.resolve("unrelated-path")
        writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "// accessWidenerPath = file('unused.aw')\nprintln 'accessWidenerPath'\n")
        val unused = root.resolve("src/main/resources/unused.aw")
        unused.writeText("not declared")
        assertEquals(0, stagedPipeline().run(root).totalErrors)
        assertEquals("not declared", unused.readText())
        assertFalse(root.resolve("src/main/resources/META-INF/accesstransformer.cfg").exists())
    }

    @Test
    fun `retire a loader string alias only inside the Fabric metadata expansion`() {
        for ((i, extra) in listOf("", "println loaderText", "println \"${'$'}loaderText\"", "// missing property").withIndex()) {
            val root = tempDir.resolve("alias-$i")
            writeFabric2612Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            if (extra == "// missing property") {
                val properties = root.resolve("gradle.properties")
                properties.writeText(properties.readText().replace("loader_version=0.19.5", ""))
            }
            val file = root.resolve("build.gradle")
            file.writeText(file.readText() + """

                def loaderText = project.loader_version.toString()
                processResources {
                    inputs.property "loader_version", project.loader_version
                    filesMatching("fabric.mod.json") {
                        expand "version": modVersion,
                            "minecraft_version": gameVersion,
                            "loader_version": loaderText
                    }
                }
                $extra
            """.trimIndent())
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (extra.isEmpty()) {
                assertEquals(0, result.totalErrors)
                val build = file.readText()
                assertFalse("loaderText" in build || "loader_version" in build)
                assertTrue("filesMatching(\"META-INF/neoforge.mods.toml\")" in build)
                assertTrue("\"minecraft_version\": gameVersion\n" in build)
            } else {
                assertTrue(result.passResults.flatMap { it.refusals }.any { "loaderText" in it.reason })
                assertEquals(before, tree(root))
            }
        }
    }

    @Test
    fun `required Fabric artifact variants block publication without matching unrelated coordinates`() {
        for ((index, dep) in listOf(
            "implementation \"demo:widgets-fabric-${'$'}{minecraft_version}:2\"",
            "runtimeOnly(\"demo:widgets-fabric:3\")",
            "implementation 'demo-fabric:widgets:2-fabric' // demo:widgets-fabric:3",
        ).withIndex()) {
            val root = tempDir.resolve("deps-$index")
            writeFabric2612Project(root, entrypointsJson = "{}", extraBuildDeps = dep, javaFiles = emptyMap())
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (index < 2) {
                assertTrue(result.passResults.flatMap { it.refusals }.any { "widgets-fabric" in it.reason })
                assertEquals(before, tree(root))
            } else {
                assertEquals(0, result.totalErrors)
                assertTrue(dep in root.resolve("build.gradle").readText())
            }
        }
    }

    @Test
    fun `late refusal leaves the entire tree unchanged and a corrected retry publishes once`() {
        val root = tempDir.resolve("retry")
        val api = "import net.fabricmc.fabric.api.unknown.Unsupported;"
        val source = """
            package com.synth.demo;
            import net.fabricmc.api.ModInitializer;
            $api
            public class DemoMod implements ModInitializer {
                @Override public void onInitialize() {}
            }
        """.trimIndent()
        val relative = "com/synth/demo/DemoMod.java"
        writeFabric2612Project(root, entrypointsJson = """{"main":["com.synth.demo.DemoMod"]}""",
            javaFiles = mapOf(relative to source))
        Files.createDirectories(root.resolve("build"))
        root.resolve("build/unrelated").writeText("keep")
        val pipeline = stagedPipeline()
        val before = tree(root)
        val failure = pipeline.run(root)
        assertTrue(failure.passResults.last().refusals.any {
            it.ruleId == FabricToNeo2612RuleIds.VALIDATE_NO_FABRIC_APIS && it.file == Path.of("src/main/java/$relative")
        })
        assertEquals(before, tree(root))
        val java = root.resolve("src/main/java/$relative")
        java.writeText(source.replace(api, ""))
        val result = pipeline.run(root)
        assertEquals(0, result.totalErrors)
        assertFalse(java.readText().contains("ModInitializer"))
        assertFalse(root.resolve("src/main/resources/fabric.mod.json").exists())
        assertTrue(root.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertEquals("keep", root.resolve("build/unrelated").readText())
    }

    @Test
    fun `a build refusal discards earlier edits and generated files`() {
        val root = tempDir.resolve("dependency")
        writeFabric2612Project(root, dependsJson = """{"missing_dependency":"*"}""", javaFiles = mapOf(
            "com/synth/demo/DemoMod.java" to "package com.synth.demo; public class DemoMod {}",
        ))
        val before = tree(root)
        val result = stagedPipeline().run(root)
        assertTrue(result.passResults.flatMap { it.refusals }.any { "missing_dependency" in it.reason })
        assertEquals(before, tree(root))
    }

    @Test
    fun `migrates complete Fabric 26_1_2 mod with events networking registry keybinds and accesswidener`() {
        val proj = tempDir.resolve("full-mod")
        writeFabric2612Project(
            root = proj,
            accessWidenerContent = """
                accessWidener v2 official
                accessible class net/minecraft/world/entity/Entity
                mutable field net/minecraft/world/item/Item maxStackSize I
                accessible method net/minecraft/world/level/Level tickBlockEntities ()V
            """.trimIndent() + "\n",
            mixinConfigs = mapOf(
                "demo_mod.mixins.json" to """{"required":true,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","refmap":"demo.refmap.json","mixins":["DemoMixin"]}"""
            ),
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;

                    import net.fabricmc.api.EnvType;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
                    import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
                    import net.fabricmc.loader.api.FabricLoader;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.server.packs.PackType;
                    import net.minecraft.world.item.CreativeModeTabs;
                    import net.minecraft.world.item.Item;

                    public class DemoMod implements ModInitializer {
                        public static final Identifier RELOAD_ID = Identifier.fromNamespaceAndPath("demo_mod", "data");
                        public static final Item TOKEN = Registry.register(BuiltInRegistries.ITEM, RELOAD_ID, null);
                        public static final Object SOUND = Registry.register(BuiltInRegistries.SOUND_EVENT, RELOAD_ID, null);

                        @Override
                        public void onInitialize() {
                            boolean hasJei = FabricLoader.getInstance().isModLoaded("jei");
                            var cfg = FabricLoader.getInstance().getConfigDir();
                            var dev = FabricLoader.getInstance().isDevelopmentEnvironment();
                            boolean client = FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
                            var tabBuilder = FabricCreativeModeTab.builder();
                            CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.INGREDIENTS).register(entries -> {
                                entries.accept(TOKEN);
                            });
                            ServerLifecycleEvents.SERVER_STARTED.register(server -> {});
                            ServerLevelEvents.LOAD.register((server, level) -> {});
                            ServerTickEvents.END_SERVER_TICK.register(this::onTick);
                            ServerTickEvents.END_LEVEL_TICK.register(level -> {});
                            CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> {});
                            ResourceLoader.get(PackType.SERVER_DATA).registerReloadListener(RELOAD_ID, null);
                            PayloadTypeRegistry.clientboundPlay().register(null, null);
                            PayloadTypeRegistry.serverboundPlay().register(null, null);
                            ServerPlayNetworking.registerGlobalReceiver(null, (payload, ctx) -> {
                                var p = ctx.player();
                                var s = ctx.server();
                            });
                            ServerPlayNetworking.send(null, null);
                        }

                        private void onTick(Object server) {}
                    }
                """.trimIndent(),
                "com/synth/demo/DemoClient.java" to """
                    package com.synth.demo;

                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.api.EnvType;
                    import net.fabricmc.api.Environment;
                    import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
                    import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
                    import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
                    import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.server.packs.PackType;

                    @Environment(EnvType.CLIENT)
                    public class DemoClient implements ClientModInitializer {
                        public static final Identifier CLIENT_RELOAD = Identifier.fromNamespaceAndPath("demo_mod", "res");

                        @Override
                        public void onInitializeClient() {
                            KeyMappingHelper.registerKeyMapping(null);
                            ClientTickEvents.END_CLIENT_TICK.register(client -> {});
                            ItemTooltipCallback.EVENT.register((stack, ctx, flag, lines) -> {});
                            ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {});
                            ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloader(CLIENT_RELOAD, null);
                            ClientPlayNetworking.registerGlobalReceiver(null, (payload, ctx) -> {
                                var c = ctx.client();
                            });
                            ClientPlayNetworking.send(null);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.world.entity.Entity;
                    import org.spongepowered.asm.mixin.Mixin;

                    @Mixin(Entity.class)
                    public class DemoMixin {}
                """.trimIndent(),
                "com/synth/demo/mixin/DemoMixinPlugin.java" to """
                    package com.synth.demo.mixin;

                    import net.fabricmc.loader.api.FabricLoader;
                    import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;

                    public abstract class DemoMixinPlugin implements IMixinConfigPlugin {
                        public boolean shouldApplyMixin(String t, String m) {
                            return !FabricLoader.getInstance().isModLoaded("lithium");
                        }
                    }
                """.trimIndent(),
            ),
        )

        val results = runPipeline(proj, write = true)
        val allRefusals = results.flatMap { it.refusals }
        assertTrue(allRefusals.isEmpty(), "Expected zero refusals, got: $allRefusals")
        assertTrue(results.all { it.errorCount == 0 })

        // Verify Unified Rule Architecture v2 rule IDs and registeredRuleIds
        for (res in results) {
            assertTrue(res.registeredRuleIds.isNotEmpty())
            assertTrue(res.registeredRuleIds.all { it.startsWith("fabric2612-neo2612.") })
            for (c in res.changes) {
                assertTrue(c.ruleId in res.registeredRuleIds, "Unregistered ruleId ${c.ruleId}")
            }
        }

        // Verify migrated Java sources
        val modSrc = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertFalse(modSrc.contains("net.fabricmc."))
        assertTrue(modSrc.contains("ModList.get().isLoaded(\"jei\")"))
        assertTrue(modSrc.contains("FMLPaths.CONFIGDIR.get()"))
        assertTrue(modSrc.contains("FMLLoader.getCurrent().isProduction()"))
        assertTrue(modSrc.contains("FMLEnvironment.getDist().isClient()"))
        assertTrue(modSrc.contains("CreativeModeTab.builder()"))
        assertTrue(modSrc.contains("ModporterNeoForgeRegistry.registerDeferred("))
        assertTrue(modSrc.contains("ModporterNeoForgeRegistry.register("))
        assertTrue(modSrc.contains("ModporterNeoForgeRuntime.modifyCreativeTab("))
        assertTrue(modSrc.contains("ModporterNeoForgeNetwork.registerClientboundPlay("))
        assertTrue(modSrc.contains("PacketDistributor.sendToPlayer("))
        assertTrue(modSrc.contains("this.onTick(_mpEv.getServer())"))
        assertTrue(modSrc.contains("AddServerReloadListenersEvent"))
        assertTrue(modSrc.contains("LevelEvent.Load"))
        assertTrue(modSrc.contains("LevelTickEvent.Post"))
        val pluginSrc = proj.resolve("src/main/java/com/synth/demo/mixin/DemoMixinPlugin.java").readText()
        assertTrue(pluginSrc.contains("FMLLoader.getCurrent().getLoadingModList().getModFileById(\"lithium\") != null"))
        assertFalse(pluginSrc.contains("ModList.get()"))
        assertFalse(pluginSrc.contains("import net.neoforged.fml.ModList;"))

        val clientSrc = proj.resolve("src/main/java/com/synth/demo/DemoClient.java").readText()
        assertFalse(clientSrc.contains("net.fabricmc."))
        assertFalse(clientSrc.contains("@Environment"))
        assertTrue(clientSrc.contains("ModporterNeoForgeClientRuntime.registerKeyMapping("))
        assertTrue(clientSrc.contains("ClientTickEvent.Post"))
        assertTrue(clientSrc.contains("ItemTooltipEvent"))
        assertTrue(clientSrc.contains("ScreenEvent.Init.Post"))
        assertTrue(clientSrc.contains("ClientPacketDistributor.sendToServer("))

        // Verify generated @Mod bootstrap & bridges
        val boot = proj.resolve("src/main/java/com/synth/demo/modporter_neoforge/ModporterNeoForgeBootstrap.java").readText()
        assertTrue(boot.contains("""@Mod("demo_mod")"""))
        assertTrue(boot.contains("ModporterNeoForgeRegistry::onRegister"))
        assertTrue(boot.contains("ModporterNeoForgeNetwork::onRegisterPayloads"))
        assertTrue(boot.contains("ModporterNeoForgeRuntime::onBuildCreativeTabContents"))
        assertTrue(boot.contains("FMLEnvironment.getDist().isClient()"))
        assertTrue(boot.contains("new com.synth.demo.DemoMod().onInitialize();"))
        assertTrue(proj.resolve("src/main/java/com/synth/demo/modporter_neoforge/ModporterNeoForgeClientBootstrap.java").exists())

        // Verify build, metadata, AT, and mixin configs
        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-9.2.1-bin.zip"))
        assertTrue(wrapper.contains(FabricToNeo2612BuildAndMetadataPass.TARGET_GRADLE_SHA256))
        val settings = proj.resolve("settings.gradle").readText()
        assertTrue(settings.contains("maven.neoforged.net/releases"))
        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("net.neoforged.moddev"))
        assertTrue(build.contains("2.0.148"))
        assertTrue(build.contains("26.1.2.126"))
        assertFalse(build.contains("fabric-loom"))
        assertTrue(build.contains("accesstransformer.cfg"))
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").exists())
        val toml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(toml.contains("""modId = "demo_mod""""))
        assertTrue(toml.contains("""version = "1.2.3""""))
        assertTrue(toml.contains("""config = "demo_mod.mixins.json""""))
        assertTrue(toml.contains("""file = "META-INF/accesstransformer.cfg""""))
        val at = proj.resolve("src/main/resources/META-INF/accesstransformer.cfg").readText()
        assertTrue(at.contains("public net.minecraft.world.entity.Entity"))
        assertTrue(at.contains("public-f net.minecraft.world.item.Item maxStackSize"))
        assertTrue(at.contains("public net.minecraft.world.level.Level tickBlockEntities()V"))
        val mixinCfg = proj.resolve("src/main/resources/demo_mod.mixins.json").readText()
        assertTrue(mixinCfg.contains("JAVA_25"))
        assertFalse(mixinCfg.contains("refmap"))
    }

    @Test
    fun `migrates Kotlin DSL build with splitEnvironmentSourceSets cleanly`() {
        val proj = tempDir.resolve("kts-split")
        writeFabric2612Project(
            root = proj,
            modId = "kts_mod",
            kotlinDsl = true,
            splitClient = true,
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class DemoMod implements ModInitializer {
                        @Override public void onInitialize() {}
                    }
                """.trimIndent(),
            ),
            clientJavaFiles = mapOf(
                "com/synth/demo/DemoClient.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
                    public class DemoClient implements ClientModInitializer {
                        @Override public void onInitializeClient() {
                            ClientTickEvents.START_CLIENT_TICK.register(c -> {});
                        }
                    }
                """.trimIndent(),
            ),
        )
        val results = runPipeline(proj, write = true)
        assertTrue(results.flatMap { it.refusals }.isEmpty(), "Refusals: ${results.flatMap { it.refusals }}")
        val buildKts = proj.resolve("build.gradle.kts").readText()
        assertTrue(buildKts.contains("""id("net.neoforged.moddev") version "2.0.148""""))
        assertTrue(buildKts.contains("""java.srcDir("src/client/java")"""))
        assertFalse(buildKts.contains("splitEnvironmentSourceSets"))
        assertTrue(proj.resolve("src/client/java/com/synth/demo/DemoClient.java").readText().contains("ClientTickEvent.Pre"))
    }

    @Test
    fun `preserves shadowed user types and comments untouched`() {
        val proj = tempDir.resolve("shadowed-owner")
        writeFabric2612Project(
            root = proj,
            entrypointsJson = """{"main": ["com.synth.demo.DemoMod"]}""",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class DemoMod implements ModInitializer {
                        static class FabricLoader {
                            static FabricLoader getInstance() { return new FabricLoader(); }
                            boolean isModLoaded(String id) { return true; }
                        }
                        @Override public void onInitialize() {
                            // FabricLoader.getInstance().isModLoaded("comment")
                            String literal = "FabricLoader.getInstance().getConfigDir()";
                            FabricLoader.getInstance().isModLoaded("custom");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val results = runPipeline(proj, write = true)
        assertTrue(results.flatMap { it.refusals }.isEmpty(), "Refusals: ${results.flatMap { it.refusals }}")
        val src = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertTrue(src.contains("static class FabricLoader"))
        assertTrue(src.contains("""// FabricLoader.getInstance().isModLoaded("comment")"""))
        assertTrue(src.contains("""FabricLoader.getInstance().isModLoaded("custom")"""))
        assertFalse(src.contains("ModList"))
    }

    @Test
    fun `refuses Fabric internals, preLaunch entrypoints, and Fabric-targeting mixins`() {
        val proj = tempDir.resolve("refuse-unsupported")
        writeFabric2612Project(
            root = proj,
            entrypointsJson = """{"main": ["com.synth.demo.DemoMod"], "preLaunch": ["com.synth.demo.Pre"]}""",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.loader.api.FabricLoader;
                    import net.fabricmc.loader.impl.FabricLoaderImpl;
                    public class DemoMod implements ModInitializer {
                        @Override public void onInitialize() {
                            FabricLoader.getInstance().getObjectShare();
                            Object x = FabricLoaderImpl.INSTANCE;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BadMixin.java" to """
                    package com.synth.demo;
                    import net.fabricmc.loader.api.FabricLoader;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(FabricLoader.class)
                    public class BadMixin {}
                """.trimIndent(),
            ),
        )
        val refusals = runPipeline(proj, write = true).flatMap { it.refusals }
        assertTrue(refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("getObjectShare") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("preLaunch") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("FabricLoaderImpl") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("BadMixin") }, "$refusals")
    }

    @Test
    fun `refuses non-lossless features, hyphenated modId, registerForHolder, transitive AW, and EnvironmentInterface`() {
        val proj = tempDir.resolve("refuse-non-lossless")
        writeFabric2612Project(
            root = proj,
            modId = "hyphen-mod",
            entrypointsJson = """{"main": ["com.synth.demo.DemoMod"]}""",
            accessWidenerContent = """
                accessWidener v2 official
                transitive-accessible class net/minecraft/world/entity/Entity
            """.trimIndent() + "\n",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.EnvType;
                    import net.fabricmc.api.EnvironmentInterface;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    @EnvironmentInterface(value = EnvType.CLIENT, itf = Runnable.class)
                    public class DemoMod implements ModInitializer {
                        @Override public void onInitialize() {
                            Registry.registerForHolder(BuiltInRegistries.ITEM, null, null);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val refusals = runPipeline(proj, write = true).flatMap { it.refusals }
        assertTrue(refusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("hyphen-mod") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("EnvironmentInterface") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("registerForHolder") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("Transitive access widener") }, "$refusals")
    }

    @Test
    fun `refuses missing target SDK dependencies, ambiguous pack type, and unsafe evaluation order`() {
        val proj = tempDir.resolve("refuse-sdk-and-order")
        writeFabric2612Project(
            root = proj,
            entrypointsJson = """{"main": ["com.synth.demo.DemoMod"]}""",
            dependsJson = """{"fabricloader": ">=0.19.0", "trinkets": ">=3.0.0"}""",
            extraBuildDeps = """implementation "com.terraformersmc:modmenu:12.0.0"""",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.server.packs.PackType;
                    import net.minecraft.world.item.Item;
                    public class DemoMod implements ModInitializer {
                        public static final Item EAGER_ITEM = Registry.register(BuiltInRegistries.ITEM, Identifier.fromNamespaceAndPath("demo_mod", "eager"), null);
                        private Identifier nextId() { return null; }
                        @Override public void onInitialize() {
                            System.out.println(EAGER_ITEM);
                            PackType dynamic = PackType.SERVER_DATA;
                            ResourceLoader.get(dynamic).registerReloader(null, null);
                            ResourceLoader.get(PackType.SERVER_DATA).registerReloader(nextId(), null);
                            ClientPlayNetworking.canSend(nextType());
                        }
                        private net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?> nextType() { return null; }
                    }
                """.trimIndent(),
            ),
        )
        val refusals = runPipeline(proj, write = true).flatMap { it.refusals }
        assertTrue(refusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("trinkets") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("modmenu") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[AMBIGUOUS_TARGET]") && it.reason.contains("PackType") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("nextId()") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("nextType()") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("EAGER_ITEM") }, "$refusals")
    }

    @Test
    fun `analyze does not mutate project files on disk`() {
        val proj = tempDir.resolve("analyze-readonly")
        writeFabric2612Project(
            root = proj,
            entrypointsJson = """{"main": ["com.synth.demo.DemoMod"]}""",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.loader.api.FabricLoader;
                    public class DemoMod implements ModInitializer {
                        @Override public void onInitialize() {
                            FabricLoader.getInstance().isModLoaded("demo");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val beforeMod = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        val beforeBuild = proj.resolve("build.gradle").readText()
        val sdk = FabricToNeo2612SdkContext(null)
        val r1 = FabricToNeo2612ApiPass(sdk).analyze(proj)
        val r2 = FabricToNeo2612EntrypointAndBridgePass(sdk).analyze(proj)
        val r3 = FabricToNeo2612BuildAndMetadataPass(sdk).analyze(proj)
        assertTrue(r1.changes.isNotEmpty() && r2.changes.isNotEmpty() && r3.changes.isNotEmpty())
        assertEquals(beforeMod, proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText())
        assertEquals(beforeBuild, proj.resolve("build.gradle").readText())
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
    }

    @Test
    fun `migrates datagen cleanup, static registry helpers, loot table replace, entity rendering, attributes, spawn placements, and biome spawns`() {
        val proj = tempDir.resolve("rich-mod")
        writeFabric2612Project(
            root = proj,
            modId = "richmod",
            entrypointsJson = """{"main": ["com.synth.rich.RichMod"], "client": ["com.synth.rich.RichClient"], "fabric-datagen": ["com.synth.rich.RichDataGen"]}""",
            javaFiles = mapOf(
                "com/synth/rich/RichMod.java" to """
                    package com.synth.rich;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
                    import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
                    import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
                    import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
                    import net.fabricmc.fabric.api.event.player.UseBlockCallback;
                    import net.fabricmc.fabric.api.event.player.UseItemCallback;
                    import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
                    import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.InteractionResult;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.MobCategory;
                    import net.minecraft.world.entity.SpawnPlacementTypes;
                    import net.minecraft.world.entity.SpawnPlacements;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.CreativeModeTabs;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.levelgen.Heightmap;
                    import net.minecraft.world.phys.BlockHitResult;
                    public class RichMod implements ModInitializer {
                        public static final Item GEM = registerItem("gem", null);
                        public static final EntityType<?> BIRD = registerEntity("bird", null);
                        private static <T extends Item> T registerItem(String name, T item) {
                            return Registry.register(BuiltInRegistries.ITEM, Identifier.fromNamespaceAndPath("richmod", name), item);
                        }
                        private static <T> EntityType<T> registerEntity(String name, EntityType<T> type) {
                            return Registry.register(BuiltInRegistries.ENTITY_TYPE, Identifier.fromNamespaceAndPath("richmod", name), type);
                        }
                        private InteractionResult onUseBlock(Player p, Level l, InteractionHand h, BlockHitResult hit) {
                            return InteractionResult.PASS;
                        }
                        @Override public void onInitialize() {
                            CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.INGREDIENTS).register(out -> out.accept(GEM));
                            AttackBlockCallback.EVENT.register((p, w, h, pos, dir) -> InteractionResult.PASS);
                            UseBlockCallback.EVENT.register(this::onUseBlock);
                            UseItemCallback.EVENT.register((p, w, h) -> InteractionResult.PASS);
                            LootTableEvents.REPLACE.register(RichLoot::replace);
                            FabricDefaultAttributeRegistry.register(BIRD, null);
                            SpawnPlacements.register(BIRD, SpawnPlacementTypes.ON_GROUND, Heightmap.Types.MOTION_BLOCKING, null);
                            BiomeModifications.addSpawn(BiomeSelectors.foundInOverworld(), MobCategory.CREATURE, BIRD, 10, 1, 2);
                        }
                    }
                """.trimIndent(),
                "com/synth/rich/RichLoot.java" to """
                    package com.synth.rich;
                    import net.fabricmc.fabric.api.loot.v3.LootTableSource;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.world.level.storage.loot.LootTable;
                    public class RichLoot {
                        public static LootTable replace(ResourceKey<LootTable> key, LootTable original, LootTableSource source, HolderLookup.Provider provider) {
                            return null;
                        }
                    }
                """.trimIndent(),
                "com/synth/rich/RichClient.java" to """
                    package com.synth.rich;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
                    import net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry;
                    public class RichClient implements ClientModInitializer {
                        @Override public void onInitializeClient() {
                            EntityRendererRegistry.register(RichMod.BIRD, null);
                            ModelLayerRegistry.registerModelLayer(null, null);
                        }
                    }
                """.trimIndent(),
                "com/synth/rich/RichDataGen.java" to """
                    package com.synth.rich;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    public class RichDataGen implements DataGeneratorEntrypoint {
                        @Override public void onInitializeDataGenerator(FabricDataGenerator gen) {}
                    }
                """.trimIndent(),
            ),
        )
        // Add pre-generated resources directory + fabricApi block + multi-plugin plugins {} block + machine-local org.gradle.java.home
        Files.createDirectories(proj.resolve("src/main/generated/data/richmod/recipe"))
        proj.resolve("src/main/generated/data/richmod/recipe/gem.json").writeText("{}\n")
        proj.resolve("gradle.properties").writeText(
            proj.resolve("gradle.properties").readText() + "org.gradle.java.home=C:/Users/author/.jdks/temurin-25\n"
        )
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            proj.resolve("src/main/resources/fabric.mod.json").readText().replace("\"\${mod_version}\"", "\"\${version}\"")
        )
        proj.resolve("settings.gradle").writeText(
            """
                pluginManagement {
                    repositories {
                        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }
                        gradlePluginPortal()
                    }
                    resolutionStrategy {
                        eachPlugin {
                            if (requested.id.id == 'net.fabricmc.fabric-loom') {
                                useModule("net.fabricmc:fabric-loom:${'$'}{loom_version}")
                            }
                        }
                    }
                }
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle").writeText(
            """
                plugins {
                	id 'net.fabricmc.fabric-loom'
                	id 'maven-publish'
                }
                fabricApi {
                	configureDataGeneration {
                		client = true
                	}
                }
                dependencies {
                	minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                	implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                }
                processResources {
                	inputs.property "version", project.version
                	inputs.property "minecraft_version", project.minecraft_version
                	inputs.property "loader_version", project.loader_version
                	filesMatching("fabric.mod.json") {
                		expand "version": project.version,
                				"minecraft_version": project.minecraft_version,
                				"loader_version": project.loader_version
                	}
                }
            """.trimIndent() + "\n"
        )

        val results = runPipeline(proj, write = true)
        val allRefusals = results.flatMap { it.refusals }
        assertTrue(allRefusals.isEmpty(), "Expected zero refusals, got: $allRefusals")
        assertFalse(proj.resolve("src/main/java/com/synth/rich/RichDataGen.java").exists())

        val modSrc = proj.resolve("src/main/java/com/synth/rich/RichMod.java").readText()
        assertFalse(modSrc.contains("net.fabricmc."))
        assertTrue(modSrc.contains("ModporterNeoForgeRegistry.registerAction("))
        assertTrue(modSrc.contains("Consumer<? super T>"))
        assertTrue(modSrc.contains("LootTableLoadEvent"))
        assertTrue(modSrc.contains("ModporterNeoForgeRuntime.registerEntityAttributes("))
        assertTrue(modSrc.contains("ModporterNeoForgeRuntime.registerSpawnPlacement("))
        assertTrue(modSrc.contains("ModporterNeoForgeRuntime.addBiomeSpawn("))
        val interactions = proj.resolve("src/main/java/com/synth/rich/modporter_neoforge/ModporterInteractions.java").readText()
        assertTrue(interactions.contains("PlayerInteractEvent.LeftClickBlock"))
        assertTrue(interactions.contains("PlayerInteractEvent.RightClickBlock"))
        assertTrue(interactions.contains("PlayerInteractEvent.RightClickItem"))
        assertTrue(modSrc.contains("ModporterInteractions.useBlock(this::onUseBlock)"))
        assertTrue(modSrc.contains("modifyCreativeTab(CreativeModeTabs.INGREDIENTS, (out) -> out.accept(GEM))"))
        val runtimeBridge = proj.resolve("src/main/java/com/synth/rich/modporter_neoforge/ModporterNeoForgeRuntime.java").readText()
        assertTrue(runtimeBridge.contains("addSpawn(spec.category(), spec.weight(),"))

        val lootSrc = proj.resolve("src/main/java/com/synth/rich/RichLoot.java").readText()
        assertFalse(lootSrc.contains("net.fabricmc."))
        assertTrue(lootSrc.contains("ModporterNeoForgeRuntime.LootTableSource"))

        val clientSrc = proj.resolve("src/main/java/com/synth/rich/RichClient.java").readText()
        assertFalse(clientSrc.contains("net.fabricmc."))
        assertTrue(clientSrc.contains("ModporterNeoForgeClientRuntime.registerEntityRenderer("))
        assertTrue(clientSrc.contains("ModporterNeoForgeClientRuntime.registerModelLayer("))

        assertTrue(proj.resolve("src/main/resources/data/richmod/neoforge/biome_modifier/modporter_runtime.json").exists())
        val buildSrc = proj.resolve("build.gradle").readText()
        assertFalse(buildSrc.contains("fabricApi"))
        assertFalse(buildSrc.contains("loader_version"))
        assertTrue(buildSrc.contains("id 'net.neoforged.moddev' version '2.0.148'\n\tid 'maven-publish'"))
        assertTrue(buildSrc.contains("filesMatching(\"META-INF/neoforge.mods.toml\")"))
        assertTrue(buildSrc.contains("src/main/generated"))
        val propsSrc = proj.resolve("gradle.properties").readText()
        assertFalse(propsSrc.contains("org.gradle.java.home"))
        val richToml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(richToml.contains("""version = "1.2.3""""))
        val richSettings = proj.resolve("settings.gradle").readText()
        assertTrue(richSettings.contains("maven.neoforged.net/releases"))
        assertFalse(richSettings.contains("loom_version"))
    }

    @Test
    fun `refuses runtime-referenced datagen, LootTableSource read, and unsupported BiomeSelector`() {
        val proj = tempDir.resolve("refuse-rich")
        writeFabric2612Project(
            root = proj,
            modId = "refuserich",
            entrypointsJson = """{"main": ["com.synth.bad.BadMod"], "fabric-datagen": ["com.synth.bad.SharedDataGen"]}""",
            javaFiles = mapOf(
                "com/synth/bad/BadMod.java" to """
                    package com.synth.bad;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
                    import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
                    import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
                    import net.minecraft.world.entity.MobCategory;
                    public class BadMod implements ModInitializer {
                        @Override public void onInitialize() {
                            String tag = SharedDataGen.SHARED_TAG;
                            LootTableEvents.REPLACE.register((key, orig, source, reg) -> source.isBuiltin() ? orig : null);
                            BiomeModifications.addSpawn(BiomeSelectors.spawnsOneOf(null), MobCategory.CREATURE, null, 1, 1, 1);
                        }
                    }
                """.trimIndent(),
                "com/synth/bad/SharedDataGen.java" to """
                    package com.synth.bad;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    public class SharedDataGen implements DataGeneratorEntrypoint {
                        public static final String SHARED_TAG = "used_at_runtime";
                        @Override public void onInitializeDataGenerator(FabricDataGenerator gen) {}
                    }
                """.trimIndent(),
            ),
        )
        val refusals = runPipeline(proj, write = true).flatMap { it.refusals }
        assertTrue(proj.resolve("src/main/java/com/synth/bad/SharedDataGen.java").exists(), "Runtime-referenced datagen must NOT be deleted")
        assertTrue(refusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("LootTableSource") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("BiomeModifications.addSpawn") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("DataGeneratorEntrypoint") }, "$refusals")
    }

    @Test
    fun `refuses missing or blank modId, version, or license in fabric_mod_json without mutating build_gradle`() {
        val sampleJava = mapOf(
            "com/synth/meta/MetaMod.java" to """
                package com.synth.meta;
                import net.fabricmc.api.ModInitializer;
                public class MetaMod implements ModInitializer {
                    @Override public void onInitialize() {}
                }
            """.trimIndent(),
        )

        // 1. Missing fabric.mod.json completely
        val missingFmj = tempDir.resolve("refuse-missing-fmj")
        writeFabric2612Project(root = missingFmj, modId = "metamod", javaFiles = sampleJava)
        Files.delete(missingFmj.resolve("src/main/resources/fabric.mod.json"))
        val origBuildMissingFmj = missingFmj.resolve("build.gradle").readText()
        val missingFmjRefusals = runPipeline(missingFmj, write = true).flatMap { it.refusals }
        assertTrue(missingFmjRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") }, "$missingFmjRefusals")
        assertEquals(origBuildMissingFmj, missingFmj.resolve("build.gradle").readText(), "build.gradle must remain untouched on missing fabric.mod.json")

        // 2. Missing/blank id
        val missingId = tempDir.resolve("refuse-missing-id")
        writeFabric2612Project(root = missingId, modId = "metamod", javaFiles = sampleJava)
        missingId.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "   ",
              "version": "1.2.3",
              "license": "MIT",
              "entrypoints": {"main": ["com.synth.meta.MetaMod"]}
            }
            """.trimIndent() + "\n"
        )
        val origBuildMissingId = missingId.resolve("build.gradle").readText()
        val missingIdRefusals = runPipeline(missingId, write = true).flatMap { it.refusals }
        assertTrue(missingIdRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("'id'") }, "$missingIdRefusals")
        assertEquals(origBuildMissingId, missingId.resolve("build.gradle").readText(), "build.gradle must remain untouched on blank modId")
        assertTrue(missingId.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(missingId.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())

        // 3. Missing version
        val missingVersion = tempDir.resolve("refuse-missing-version")
        writeFabric2612Project(root = missingVersion, modId = "metamod", javaFiles = sampleJava)
        missingVersion.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "metamod",
              "license": "MIT",
              "entrypoints": {"main": ["com.synth.meta.MetaMod"]}
            }
            """.trimIndent() + "\n"
        )
        val origBuildMissingVersion = missingVersion.resolve("build.gradle").readText()
        val missingVersionRefusals = runPipeline(missingVersion, write = true).flatMap { it.refusals }
        assertTrue(missingVersionRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("'version'") }, "$missingVersionRefusals")
        assertEquals(origBuildMissingVersion, missingVersion.resolve("build.gradle").readText(), "build.gradle must remain untouched on missing version")
        assertTrue(missingVersion.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(missingVersion.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())

        // 4. Missing license
        val missingLicense = tempDir.resolve("refuse-missing-license")
        writeFabric2612Project(root = missingLicense, modId = "metamod", javaFiles = sampleJava)
        missingLicense.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "metamod",
              "version": "1.2.3",
              "entrypoints": {"main": ["com.synth.meta.MetaMod"]}
            }
            """.trimIndent() + "\n"
        )
        val origBuildMissingLicense = missingLicense.resolve("build.gradle").readText()
        val missingLicenseRefusals = runPipeline(missingLicense, write = true).flatMap { it.refusals }
        assertTrue(missingLicenseRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("'license'") }, "$missingLicenseRefusals")
        assertEquals(origBuildMissingLicense, missingLicense.resolve("build.gradle").readText(), "build.gradle must remain untouched on missing license")
        assertTrue(missingLicense.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(missingLicense.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
    }

    @Test
    fun `nested SDK lookup returns the requested entry only from supported jar locations`() {
        fun archive(name: String, bytes: ByteArray): ByteArray {
            val output = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(output).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            return output.toByteArray()
        }
        val entry = "demo/Example.class"
        val payload = byteArrayOf(1, 2, 3)
        val nested = archive(entry, payload)
        for (folder in listOf("META-INF/jars", "META-INF/jarjar", "docs")) {
            val jar = tempDir.resolve("sdk.jar")
            Files.write(jar, archive("$folder/lib.jar", nested))
            val actual = FabricToNeo2612SdkContext.findClassBytesInJars(listOf(jar), listOf(entry))
            if (folder == "docs") assertEquals(null, actual)
            else assertTrue(payload.contentEquals(actual))
            assertEquals(null, FabricToNeo2612SdkContext.findClassBytesInJars(listOf(jar), listOf("demo/Other.class")))
        }
    }

    @Test
    fun `jvm classfile parser reads fields and methods from compiled bytecode`() {
        val bytes = FabricToNeo2612ContractsMarker::class.java.getResourceAsStream(
            "/com/modporter/rules/fabric2612toneoforge2612/FabricToNeo2612MigrationTest\$FabricToNeo2612ContractsMarker.class"
        )!!.use { it.readBytes() }
        val members = FabricToNeo2612SdkContext.parseJvmClassMembers(bytes)
        assertTrue(members.internalName.endsWith("FabricToNeo2612ContractsMarker"))
        assertTrue(("sampleField" to "I") in members.fields)
        assertTrue(("sampleMethod" to "(Ljava/lang/String;)Z") in members.methods)
    }

    internal class FabricToNeo2612ContractsMarker {
        @JvmField
        var sampleField: Int = 42
        fun sampleMethod(input: String): Boolean = input.isNotEmpty()
    }
}
