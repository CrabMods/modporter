package com.modporter.rules.fabric262toneoforge262

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.report.ReportGenerator
import com.modporter.rules.fabric262toneoforge262.FabricToNeo262Publication.Step
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FabricToNeo262MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeFabric262Project(
        root: Path,
        modId: String = "demo_mod",
        kotlinDsl: Boolean = false,
        extraFabricModFields: String = "",
        dependsJson: String = """{"fabricloader": ">=0.19.0", "fabric-api": "*", "minecraft": "26.2", "java": ">=25"}""",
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
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.4-bin.zip\n" +
                "distributionSha256Sum=b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b\n"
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
            minecraft_version=26.2
            loader_version=0.20.1
            fabric_version=0.161.2+26.2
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
                id("net.fabricmc.fabric-loom") version "1.20.2"
            }
            $loomBlock
            dependencies {
                minecraft("com.mojang:minecraft:26.2")
                implementation("net.fabricmc:fabric-loader:0.20.1")
                implementation("net.fabricmc.fabric-api:fabric-api:0.161.2+26.2")
                $extraBuildDeps
            }
            """.trimIndent() + "\n"
        } else {
            """
            plugins {
                id 'net.fabricmc.fabric-loom' version '1.20.2'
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
              "description": "Demo Fabric 26.2 mod",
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

    private fun runPipeline(projectDir: Path, write: Boolean = true): List<PassResult> =
        stagedPipeline(preview = !write).run(projectDir).passResults

    private fun stagedPipeline(preview: Boolean = false) = Pipeline(
        FabricToNeo262RulePackProvider().stagedPasses(FabricToNeo262SdkContext()) { owner ->
            // Synthetic declarations only. The provider test separately exercises actual paired classfiles.
            val fields = when (owner) {
                "demo/Owner" -> setOf("count" to "I")
                "net/minecraft/world/item/Item" -> setOf("maxStackSize" to "I")
                "demo/A" -> setOf("x" to "I")
                else -> emptySet()
            }
            val methods = when (owner) {
                "demo/Owner" -> setOf("resize" to "(I)V")
                "net/minecraft/world/level/Level" -> setOf("tickBlockEntities" to "()V")
                else -> emptySet()
            }
            if (fields.isEmpty() && methods.isEmpty() && owner != "net/minecraft/world/entity/Entity") null
            else FabricToNeo262SdkContext.ClassMembers(owner, fields, methods)
        },
        dryRun = preview,
    )

    private fun eventProject(root: Path, use: String, literal: String = "Decision.class") {
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = mapOf(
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
    private fun runProbe(root: Path, doubles: Map<String, String>): Any? {
        val src = root.resolve("src/main/java")
        for ((name, body) in doubles) {
            val file = src.resolve(name.replace('.', '/') + ".java")
            Files.createDirectories(file.parent)
            file.writeText("package ${name.substringBeforeLast('.')};\n$body")
        }
        val files = Files.walk(src).use { paths ->
            paths.filter { it.toString().endsWith(".java") && it.fileName.toString() != "ModporterNeoForgeBootstrap.java" }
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
    fun serviceRegistrationRequiresTheExactSdkPair() {
        val provider = java.util.ServiceLoader.load(com.modporter.rules.RulePackProvider::class.java)
            .single { it.id == "fabric262-neoforge262" }
        assertTrue(provider is FabricToNeo262RulePackProvider)
        val route = com.modporter.routes.MigrationRoute(
            "fabric-26.2-to-neoforge-26.2", "fabric@26.2", "neoforge@26.2", listOf(provider.id),
            "neoforge-26.2", com.modporter.routes.RouteStatus.EXPERIMENTAL,
        )
        val context = com.modporter.routes.MigrationContext(
            route, com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), allowExperimental = true,
        )
        val unboundPasses = provider.create(context, com.modporter.registry.PipelineOptions(offline = true))
        assertEquals(listOf(10, 20, 30, 40), unboundPasses.map { it.order })
        val probeRoot = tempDir.resolve("unbound-sdk-probe")
        writeFabric262Project(probeRoot, entrypointsJson = "{}", javaFiles = emptyMap())
        val beforeProbe = tree(probeRoot)
        for (dryRun in listOf(true, false)) {
            val probeResult = com.modporter.core.pipeline.Pipeline(unboundPasses, dryRun = dryRun).run(probeRoot)
            assertTrue(probeResult.totalErrors > 0)
            assertEquals(0, probeResult.totalChanges)
            assertTrue(probeResult.passResults.all { pass ->
                pass.errors.any { "requires the route-bound unobfuscated SDK pair" in it }
            })
            assertEquals(beforeProbe, tree(probeRoot))
        }
        val marker = FabricToNeo262ContractsMarker::class.java
        val owner = marker.name.replace('.', '/')
        val bytes = marker.getResourceAsStream("/$owner.class")!!.use { it.readBytes() }
        fun artifact(label: String): String {
            val jar = tempDir.resolve("$label.jar")
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use {
                it.putNextEntry(java.util.jar.JarEntry("$owner.class"))
                it.write(bytes)
                it.closeEntry()
                it.putNextEntry(java.util.jar.JarEntry(label))
                it.closeEntry()
            }
            val hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)),
            )
            return """{"path":"$label.jar","sha256":"$hash"}"""
        }
        val source = artifact("source")
        val target = artifact("target")
        val duplicate = artifact("duplicate")
        for (extra in listOf("", duplicate)) {
            val lock = tempDir.resolve("sdk-lock.json")
            lock.writeText("""
                {"schema":"modporter.sdk-pair.v1","route":"${route.id}",
                 "source":$source,"target":$target,"sourceClasspath":[],"targetClasspath":[$extra]}
            """.trimIndent())
            val pair = requireNotNull(com.modporter.registry.SdkPair.resolve(lock, context))
            val options = com.modporter.registry.PipelineOptions(sdkPair = pair)
            if (extra.isNotEmpty()) {
                val error = kotlin.test.assertFailsWith<IllegalArgumentException> { provider.create(context, options) }
                assertTrue("Duplicate SDK class $owner.class" in error.message.orEmpty())
                continue
            }
            val passes = provider.create(context, options)
            assertEquals(listOf(10, 20, 30, 40), passes.map { it.order })
            val sdk = FabricToNeo262SdkContext(pair)
            val owners = listOf(
                FabricToNeo262ApiPass(sdk), FabricToNeo262EntrypointAndBridgePass(sdk),
                FabricToNeo262BuildAndMetadataPass(sdk), FabricToNeo262ValidationPass(sdk),
            )
            assertEquals(owners.map { it.registeredRuleIds }, passes.map { it.registeredRuleIds })
            val ids = passes.flatMap { it.registeredRuleIds }
            val declared = FabricToNeo262RuleIds::class.java.declaredFields
                .filter { it.type == String::class.java }.map { it.get(null) as String }
            assertEquals(34, declared.size)
            assertEquals(declared.sorted(), ids.sorted())
            assertEquals(34, ids.distinct().size)
            assertTrue(passes.all { it.registeredRuleIds.isNotEmpty() })
            val members = sdk.accessOwner(owner)
            assertTrue(("sampleField" to "I") in requireNotNull(members).fields)
        }
    }

    @Test
    fun accessTransformerRefusesAbsentOrMismatchedMembersAndExistingOutputs() {
        for ((index, row) in listOf(
            "accessible field demo/Owner count J",
            "accessible method demo/Owner resize ()V",
            "accessible class demo/Unknown",
            "accessible class demo/Owner",
        ).withIndex()) {
            val root = tempDir.resolve("member-$index")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap(),
                accessWidenerContent = "accessWidener v2 official\n$row\n")
            if (index == 3) {
                Files.createDirectories(root.resolve("src/main/resources/META-INF"))
                    .resolve("accesstransformer.cfg").writeText("# existing\n")
            }
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo262RuleIds.ACCESS_WIDENER })
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun stagedPreviewOrderAndConcurrentEditsDoNotPublish() {
        val root = tempDir.resolve("staging")
        eventProject(root, "Decision.HOOK.invoker().allow(2);")
        val before = tree(root)
        val preview = stagedPipeline(preview = true).run(root)
        assertEquals(0, preview.totalErrors)
        assertTrue(preview.totalChanges > 0)
        assertEquals(before, tree(root))

        val passes = FabricToNeo262RulePackProvider().stagedPasses(FabricToNeo262SdkContext())
        assertTrue(passes[2].apply(root).errorCount > 0)
        assertEquals(before, tree(root))
        passes.take(3).forEach { assertEquals(0, it.apply(root).errorCount) }
        assertEquals(before, tree(root))
        root.resolve("settings.gradle").writeText("// edited outside the migration\n")
        val concurrent = tree(root)
        assertTrue(passes.last().apply(root).errorCount > 0)
        assertEquals(concurrent, tree(root))

        passes.take(3).forEach { assertEquals(0, it.apply(root).errorCount) }
        root.resolve("src/main/java/demo/NewUser.java").writeText("package demo; class NewUser {}")
        val added = tree(root)
        assertTrue(passes.last().apply(root).errorCount > 0)
        assertEquals(added, tree(root))
    }

    @Test
    fun publicationRestoresTheWholeTreeInReverseAtEachBoundary() {
        for (fault in listOf(Step.PREPARED, Step.WRITE, Step.DELETE)) {
            val root = tempDir.resolve("rollback-$fault")
            eventProject(root, "Decision.HOOK.invoker().allow(2);")
            val before = tree(root)
            val installed = mutableListOf<Path>()
            val restored = mutableListOf<Path>()
            val passes = FabricToNeo262RulePackProvider().stagedPasses(FabricToNeo262SdkContext(),
                checkpoint = { step, relative ->
                    if (step == Step.WRITE || step == Step.DELETE) installed.add(relative)
                    if (step == Step.RESTORE) restored.add(relative)
                    if (step == fault && (step != Step.WRITE || installed.size == 2)) {
                        throw java.io.IOException("private canary $root")
                    }
                })
            val failed = Pipeline(passes).run(root)
            assertTrue(failed.passResults.last().errors.single().startsWith("Publication failed"))
            assertEquals(0, failed.totalChanges)
            assertTrue(failed.passResults.all { it.acceptedMatches.isEmpty() })
            assertEquals(installed.reversed(), restored)
            if (fault == Step.WRITE) assertEquals(2, installed.size)
            if (fault == Step.DELETE) {
                assertEquals("fabric.mod.json", installed.last().fileName.toString())
                assertTrue(installed.any { it !in before })
            }
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun failedRestorationKeepsVerifiedBackupAndContinuesOtherRestores() {
        val root = tempDir.resolve("recovery")
        eventProject(root, "Decision.HOOK.invoker().allow(2);")
        val original = root.resolve("build.gradle").readText()
        val metadata = root.resolve("src/main/resources/fabric.mod.json").readText()
        val passes = FabricToNeo262RulePackProvider().stagedPasses(FabricToNeo262SdkContext(),
            checkpoint = { step, _ ->
                if (step == Step.DELETE) {
                    root.resolve("build.gradle").writeText("concurrent change")
                    throw java.io.IOException("sensitive private failure")
                }
            })
        val result = Pipeline(passes).run(root)
        val error = result.passResults.last().errors.single()
        assertTrue("Publication failed" in error && "Rollback failed" in error)
        assertFalse("sensitive" in error || root.toString() in error)
        assertEquals(0, result.totalChanges)
        assertEquals(metadata, root.resolve("src/main/resources/fabric.mod.json").readText())
        assertEquals("concurrent change", root.resolve("build.gradle").readText())
        val recovery = Files.list(root).use { files -> files.filter { it.toString().endsWith(".recovery") }.toList().single() }
        assertEquals(original, recovery.readText())
        assertTrue(recovery.fileName.toString() in error)
    }

    @Test
    fun cleanupFailureDoesNotUndoOrMisreportACommit() {
        val root = tempDir.resolve("cleanup")
        eventProject(root, "Decision.HOOK.invoker().allow(2);")
        val passes = FabricToNeo262RulePackProvider().stagedPasses(FabricToNeo262SdkContext(),
            checkpoint = { step, path ->
                if (step == Step.CLEANUP && path.toString().endsWith(".recovery")) throw java.io.IOException()
            })
        val result = Pipeline(passes).run(root)
        assertEquals(0, result.totalErrors)
        assertTrue(result.totalChanges > 0 && result.passResults.last().notes.any { it.section == "Cleanup" })
        assertTrue(root.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertFalse(root.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun reportsAreIndependentOfHostRootsAndDoNotEchoSecrets() {
        for (failure in listOf("none", "refusal", "exception")) {
            val reports = listOf("private-root-a", "different-root-b").map { name ->
                val root = tempDir.resolve(name).resolve(failure)
                eventProject(root, "Decision.HOOK.invoker().allow(2);")
                val properties = root.resolve("gradle.properties")
                properties.writeText(properties.readText() + "org.gradle.java.home=$root\npassword=SECRET_CANARY\n")
                if (failure == "refusal") {
                    val source = root.resolve("src/main/java/demo/Caller.java")
                    source.writeText(source.readText().replace("package demo;", "package demo; import net.fabricmc.hidden.Unknown;"))
                    val meta = root.resolve("src/main/resources/fabric.mod.json")
                    meta.writeText(meta.readText().replace("\"fabric-api\": \"*\"", "\"fabric-api\": \"/tmp/$name/SECRET_CANARY\""))
                }
                val passes = FabricToNeo262RulePackProvider().stagedPasses(FabricToNeo262SdkContext(),
                    checkpoint = { step, _ ->
                        if (failure == "exception" && step == Step.WRITE) throw java.io.IOException("$root SECRET_CANARY")
                    })
                val result = Pipeline(passes).run(root)
                if (failure == "none") {
                    assertTrue(result.totalChanges > 0)
                    assertTrue(result.passResults.flatMap { it.changes }.all {
                        !it.file.isAbsolute && '\\' !in it.file.toString() && !it.file.startsWith("..")
                    })
                } else {
                    assertTrue(result.totalErrors > 0)
                    assertEquals(0, result.totalChanges)
                }
                val json = root.resolveSibling("$failure.json")
                val md = root.resolveSibling("$failure.md")
                ReportGenerator().generateRuleReport(result, json)
                ReportGenerator().generate(result, md)
                val both = json.readText() + md.readText()
                if (failure == "refusal") {
                    for (report in listOf(json, md)) assertTrue("src/main/java/demo/Caller.java" in report.readText())
                }
                assertFalse(name in both || "SECRET_CANARY" in both || "modporter-fabric262-" in both)
                both
            }
            assertEquals(reports.first(), reports.last())
        }
    }

    @Test
    fun fabricPredicatesUseStableSdkVersionsAndRequireEveryBound() {
        val loader = Fabric262Versions.LOADER
        val api = Fabric262Versions.API
        for (range in listOf("*", "=0.20.1", "0.20.1", "0.20.x", "^0.19.3", "~0.20.0",
            ">0.20.1-rc.1 <=0.20.1", ">=0.19.3 <0.21")) {
            assertTrue(Fabric262Versions.satisfies(loader, range), range)
        }
        for (range in listOf("=0.161.2+26.2", ">=0.152.1+26.2 <0.162.0", "0.161.2", ">=0.99.9")) {
            assertTrue(Fabric262Versions.satisfies(api, range), range)
        }
        for (range in listOf("", "0.19.3", ">0.20.1", "~0.19.3", ">=0.20.x", ">=0.19 <0.20.1",
            ">=2147483648.0.0", ">=0.19.0 || <0.1", ">=0.19.0+bad..tag", "==0.20.1")) {
            assertFalse(Fabric262Versions.satisfies(loader, range), range)
        }
    }

    @Test
    fun unsupportedAndUnsatisfiedDependenciesLeaveProjectUntouched() {
        for ((i, deps) in listOf(
            """{"fabricloader":"=0.19.3"}""", """{"fabric-api":">=999.0.0+26.2"}""",
            """{"fabric-api":"=0.152.1+26.2"}""", """{"fabric-api":"bogus+26.2"}""",
            """{"fabricloader":">=${'$'}{missing}"}""", """{"fabric-api":">=0.152.1 <0.161.2"}""",
        ).withIndex()) {
            val root = tempDir.resolve("constraint-$i")
            writeFabric262Project(root, dependsJson = deps, entrypointsJson = "{}", javaFiles = emptyMap())
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo262RuleIds.METADATA_MODS_TOML && it.reason.startsWith("[MISSING_TARGET_SDK]")
            }, deps)
            assertEquals(0, result.totalChanges)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun gradleCoordinatesMustMatchThePinnedSdkArtifacts() {
        for (version in listOf("0.19.3", "0.19.5", "0.20.1")) {
            assertTrue(Fabric262Versions.isSupportedLoaderCoordinate(version), version)
        }
        for (version in listOf("0.153.0+26.2", "0.158.0+26.2", "0.160.0+26.2", "0.161.2+26.2")) {
            assertTrue(Fabric262Versions.isSupportedApiCoordinate(version), version)
        }
        for (version in listOf("0.20.2", "0.21.0", "1.0.0", "0.0.0", "0.19.5-rc.1", "0.19.5-SNAPSHOT",
            "0.019.5", "0.19.+", "+", "0.20.1+26.2")) {
            assertFalse(Fabric262Versions.isSupportedLoaderCoordinate(version), version)
        }
        for (version in listOf("0.161.3+26.2", "0.162.0+26.2", "999.0.0+26.2", "1.0.0+26.2",
            "0.158.0+26.1.2", "0.158.0+26.2.1", "0.158.0", "0.160.0-beta.1+26.2", "0.0158.0+26.2",
            "0.0.0+26.2", "0.160.+")) {
            assertFalse(Fabric262Versions.isSupportedApiCoordinate(version), version)
        }

        // Accepted older compatible 26.2 pins + exact pins migrate cleanly when fabric.mod.json is satisfied.
        for ((i, pair) in listOf(
            "0.19.3" to "0.153.0+26.2",
            "0.19.5" to "0.160.0+26.2",
            "0.19.3" to "0.158.0+26.2",
            "0.20.1" to "0.161.2+26.2",
        ).withIndex()) {
            val root = tempDir.resolve("coordinate-ok-$i")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val properties = root.resolve("gradle.properties")
            properties.writeText(
                properties.readText()
                    .replace("0.20.1", pair.first)
                    .replace("0.161.2+26.2", pair.second),
            )
            val result = stagedPipeline().run(root)
            assertEquals(0, result.totalErrors, "$pair: ${result.passResults.flatMap { it.refusals }}")
        }

        // Newer, wrong-MC, prerelease, zero, leading-zero, and range pins fail closed with zero disk changes.
        for ((i, replacement) in listOf(
            "0.20.1" to "0.20.2",
            "0.20.1" to "0.21.0",
            "0.20.1" to "1.0.0",
            "0.20.1" to "0.0.0",
            "0.20.1" to "0.19.5-rc.1",
            "0.20.1" to "0.019.5",
            "0.161.2+26.2" to "0.161.3+26.2",
            "0.161.2+26.2" to "999.0.0+26.2",
            "0.161.2+26.2" to "0.158.0+26.1.2",
            "0.161.2+26.2" to "0.158.0",
            "0.161.2+26.2" to "0.0.0+26.2",
        ).withIndex()) {
            val root = tempDir.resolve("coordinate-bad-$i")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val properties = root.resolve("gradle.properties")
            properties.writeText(properties.readText().replace(replacement.first, replacement.second))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.totalErrors > 0, replacement.toString())
            assertEquals(0, result.totalChanges, replacement.toString())
            assertEquals(before, tree(root))
        }

        // Combined negative control: older loader_version=0.19.3 with fabric.mod.json "=0.19.3" MUST still fail closed.
        val combinedRoot = tempDir.resolve("coordinate-combined-neg")
        writeFabric262Project(
            combinedRoot,
            dependsJson = """{"fabricloader":"=0.19.3"}""",
            entrypointsJson = "{}",
            javaFiles = emptyMap(),
        )
        val combinedProps = combinedRoot.resolve("gradle.properties")
        combinedProps.writeText(combinedProps.readText().replace("0.20.1", "0.19.3"))
        val beforeCombined = tree(combinedRoot)
        val combinedResult = stagedPipeline().run(combinedRoot)
        assertTrue(combinedResult.passResults.flatMap { it.refusals }.any {
            it.ruleId == FabricToNeo262RuleIds.METADATA_MODS_TOML && it.reason.startsWith("[MISSING_TARGET_SDK]")
        })
        assertEquals(0, combinedResult.totalChanges)
        assertEquals(beforeCombined, tree(combinedRoot))
    }

    @Test
    fun dependencyRefusalsKeepOnlyFixedReasonsAndRelativeLocationsInBothReports() {
        val root = tempDir.resolve("rejected-constraints")
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap(),
            dependsJson = """{"fabric-api":"Bearer CANARY987","private_canary":"*"}""",
            extraBuildDeps = """implementation "demo:artifact_canary-fabric:1"""",
        )
        val before = tree(root)
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalChanges)
        assertEquals(before, tree(root))
        val refusals = result.passResults.flatMap { it.refusals }
        val descriptor = "src/main/resources/fabric.mod.json"
        val metadataRule = FabricToNeo262RuleIds.METADATA_MODS_TOML
        val buildRule = FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT
        val reason = "[MISSING_TARGET_SDK] Required dependency constraint has no proven NeoForge 26.2 target."
        assertEquals(2, refusals.count { it.ruleId == metadataRule && it.file.toString() == descriptor &&
            it.line == 1 && it.reason == reason })
        assertTrue(refusals.any { it.ruleId == buildRule && it.file.toString() == "build.gradle" &&
            it.reason.startsWith("[MISSING_TARGET_SDK] Required Fabric-only artifact") })
        val json = tempDir.resolve("dependency.json")
        val markdown = tempDir.resolve("dependency.md")
        ReportGenerator().generateRuleReport(result, json)
        ReportGenerator().generate(result, markdown)
        for (report in listOf(json.readText(), markdown.readText())) {
            assertTrue(metadataRule in report && descriptor in report && reason in report)
            assertTrue(buildRule in report && "build.gradle" in report && "Required Fabric-only artifact" in report)
            assertFalse("canary" in report.lowercase() || "Bearer" in report || root.toString() in report)
        }
    }

    @Test
    fun intrusiveRegistrationRejectsValueCapturesEffectsAndUnprovedOrder() {
        val factory = "new Item(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id)))"
        for ((i, body) in listOf(
            "Item item = make(); Registry.register(BuiltInRegistries.ITEM, id, item); item = other();",
            "final Item item = make(); Registry.register(BuiltInRegistries.ITEM, id, item);",
            "Registry.register(BuiltInRegistries.ITEM, id, makeWithSideEffect());",
            "Registry.register(BuiltInRegistries.ITEM, id, new Item(makeProperties()));",
            "Registry.register(BuiltInRegistries.ITEM, id, $factory); makeWithSideEffect();",
            "Registry.register(BuiltInRegistries.ITEM, id, $factory {});",
        ).withIndex()) {
            val root = tempDir.resolve("unsafe-registration-$i")
            writeFabric262Project(root, entrypointsJson = """{"main":["demo.Probe"]}""", javaFiles = mapOf(
                "demo/Probe.java" to """
                    package demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.world.item.Item;
                    public class Probe implements ModInitializer {
                        static final Identifier id = Identifier.fromNamespaceAndPath("probe", "item");
                        static int count;
                        Item make() { return null; }
                        Item other() { return null; }
                        Item makeWithSideEffect() { count++; return make(); }
                        Item.Properties makeProperties() { count++; return new Item.Properties(); }
                        public void onInitialize() { $body }
                    }
                """.trimIndent(),
            ))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo262RuleIds.API_REGISTRY && it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]")
            }, body)
            assertEquals(0, result.totalChanges)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun intrusiveStaticHelpersAndIndirectEagerReadsRequireProof() {
        val factory = "new Item(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id)))"
        for ((i, member) in listOf(
            "static final Item KEY = Registry.register(BuiltInRegistries.ITEM, id, make());",
            """static final Item KEY = helper(id);
               private static Item helper(Identifier id) {
                   make();
                   return Registry.register(BuiltInRegistries.ITEM, id, $factory);
               }""",
            """static final Item KEY = helper(make());
               private static Item helper(Item item) {
                   return Registry.register(BuiltInRegistries.ITEM, id, item);
               }""",
            """static final Item KEY = Registry.register(BuiltInRegistries.ITEM, id, $factory);
               static Item read() { return KEY; }
               static final Item observed = read();""",
        ).withIndex()) {
            val root = tempDir.resolve("unsafe-static-$i")
            writeFabric262Project(root, entrypointsJson = """{"main":["demo.Probe"]}""", javaFiles = mapOf(
                "demo/Probe.java" to """
                    package demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.resources.ResourceKey;
                    public class Probe implements ModInitializer {
                        static final Identifier id = Identifier.fromNamespaceAndPath("probe", "item");
                        static Item make() { return null; }
                        $member
                        public void onInitialize() {}
                    }
                """.trimIndent(),
            ))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo262RuleIds.API_REGISTRY && it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]")
            }, member)
            assertEquals(0, result.totalChanges)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun onlyTheReviewedItemConstructorRunsAtTheRegistrationEvent() {
        fun register(key: String) = "Registry.register(BuiltInRegistries.ITEM, $key, " +
            "new Item(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, $key))))"
        val registration = register("id")
        val helperRegistration = register("demo")
        fun writeProbe(root: Path, members: String, init: String = "") {
            val source = """
                package demo;
                import net.fabricmc.api.ModInitializer;
                import net.minecraft.core.Registry;
                import net.minecraft.core.registries.BuiltInRegistries;
                import net.minecraft.core.registries.Registries;
                import net.minecraft.resources.Identifier;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.world.item.Item;
                public class Probe implements ModInitializer {
                    static final Identifier id = new Identifier();
                    $members
                    public void onInitialize() { $init }
                }
            """.trimIndent()
            writeFabric262Project(root, entrypointsJson = """{"main":["demo.Probe"]}""",
                javaFiles = mapOf("demo/Probe.java" to source))
        }
        val field = "static final Item TOKEN = $registration;"
        for ((index, source) in listOf(
            "" to """String demo = "local"; $registration;""",
            "" to """Object obj = "text"; if (!(obj instanceof String demo)) return; $registration;""",
            "" to "record demo() {} $registration;",
            "static String demo; $field" to "",
            "static class demo {} $field" to "",
            """static final Item TOKEN = helper(id);
               private static Item helper(Identifier demo) { return $helperRegistration; }""" to "",
        ).withIndex()) {
            val rejected = tempDir.resolve("shadowed-bridge-$index")
            writeProbe(rejected, source.first, source.second)
            val before = tree(rejected)
            val refusal = stagedPipeline().run(rejected)
            assertTrue(refusal.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo262RuleIds.API_REGISTRY && it.reason.startsWith("[SHADOWED_OWNER]") &&
                    it.file.toString() == "src/main/java/demo/Probe.java" && it.line > 1
            }, source.toString())
            assertEquals(0, refusal.totalChanges)
            assertEquals(before, tree(rejected))
        }

        val root = tempDir.resolve("factory")
        writeProbe(root, "$field void unrelated() { String demo = null; }")
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.toString())
        val probe = root.resolve("src/main/java/demo/Probe.java")
        assertTrue("Item::new" in probe.readText())
        probe.writeText(probe.readText().trimEnd().dropLast(1) + """
            public static String run() {
                String before = Item.log;
                demo.modporter_neoforge.ModporterNeoForgeRegistry.onRegister(
                    new net.neoforged.neoforge.registries.RegisterEvent());
                return before + "/" + Item.log + "/" + (TOKEN != null);
            }
        }
        """.trimIndent())
        val output = runProbe(root, mapOf(
            "net.minecraft.resources.Identifier" to """
                public class Identifier { public static Identifier parse(String id) { return new Identifier(); } }
            """,
            "net.minecraft.resources.ResourceKey" to """
                public class ResourceKey<T> {
                    public Identifier identifier() { return new Identifier(); }
                    public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> key,
                                                           Identifier id) { return new ResourceKey<>(); }
                }
            """,
            "net.minecraft.core.Registry" to """
                import net.minecraft.resources.ResourceKey;
                public class Registry<T> {
                    private final ResourceKey<Registry<T>> key = new ResourceKey<>();
                    public ResourceKey<? extends Registry<T>> key() { return key; }
                }
            """,
            "net.minecraft.core.registries.BuiltInRegistries" to """
                import net.minecraft.core.Registry;
                public class BuiltInRegistries {
                    public static final Registry<net.minecraft.world.item.Item> ITEM = new Registry<>();
                }
            """,
            "net.minecraft.core.registries.Registries" to """
                import net.minecraft.core.Registry;
                import net.minecraft.resources.ResourceKey;
                public class Registries {
                    public static final ResourceKey<? extends Registry<net.minecraft.world.item.Item>> ITEM = BuiltInRegistries.ITEM.key();
                }
            """,
            "net.minecraft.world.item.Item" to """
                public class Item {
                    public static String log = "";
                    public Item(Properties p) { log += "I"; }
                    public static class Properties {
                        public Properties setId(net.minecraft.resources.ResourceKey<Item> id) { log += "P"; return this; }
                    }
                }
            """,
            "net.neoforged.neoforge.registries.RegisterEvent" to """
                import net.minecraft.core.Registry;
                import net.minecraft.resources.*;
                public class RegisterEvent {
                    public interface RegisterHelper<T> { void register(Identifier id, T value); }
                    public ResourceKey<? extends Registry<?>> getRegistryKey() {
                        return net.minecraft.core.registries.Registries.ITEM;
                    }
                    public <T> void register(ResourceKey<? extends Registry<T>> key,
                                             java.util.function.Consumer<RegisterHelper<T>> callback) {
                        callback.accept((id, value) -> net.minecraft.world.item.Item.log += "R");
                    }
                }
            """,
        ))
        assertEquals("P/PIR/true", output)
    }

    @Test
    fun datagenCompanionsMarkersServicesAndTransitiveUsersVetoDeletion() {
        for (mode in listOf("marker", "unused-companion", "service", "service-type", "transitive", "nested",
                "list", "binary", "nul", "unrelated")) {
            val root = tempDir.resolve("datagen-$mode")
            val companion = if (mode == "marker" || mode == "unused-companion") "@interface RuntimeHelper {}" else ""
            val nested = if (mode == "nested") "public static class Shared {}" else ""
            val annotation = if (mode == "marker") "@RuntimeHelper" else ""
            val provider = when (mode) {
                "transitive" -> "Provider data;"
                "list", "unrelated" -> """
                    Class<?> provider() throws Exception {
                        try (var in = Runtime.class.getResourceAsStream("/provider.list")) {
                            return Class.forName(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
                        }
                    }
                """
                else -> ""
            }
            val files = mutableMapOf(
                "demo/Generator.java" to """
                    package demo;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    public class Generator implements DataGeneratorEntrypoint {
                        $nested
                        public void onInitializeDataGenerator(FabricDataGenerator g) {}
                    }
                    $companion
                """.trimIndent(),
                "demo/Runtime.java" to "package demo; $annotation class Runtime { $provider }",
            )
            if (mode == "transitive") files["demo/Provider.java"] = """
                package demo;
                import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                class Provider implements DataGeneratorEntrypoint {
                    Generator generator;
                    public void onInitializeDataGenerator(FabricDataGenerator g) {}
                }
            """.trimIndent()
            val generators = if (mode == "transitive") """"demo.Provider", "demo.Generator"""" else """"demo.Generator""""
            writeFabric262Project(root, entrypointsJson = """{"fabric-datagen":[$generators]}""", javaFiles = files)
            if (mode.startsWith("service")) {
                val dir = Files.createDirectories(root.resolve("src/main/resources/META-INF/services"))
                if (mode == "service") dir.resolve("demo.Service").writeText("demo.Generator # registration")
                else dir.resolve("demo.Generator").writeText("demo.Runtime")
            }
            val resource = root.resolve("src/main/resources/provider.list")
            when (mode) {
                "list" -> resource.writeText("demo.Generator\n")
                "binary" -> Files.write(resource, byteArrayOf(-1, -2))
                "nul" -> resource.writeText("d\u0000e\u0000m\u0000o\u0000")
                "unrelated" -> resource.writeText("demo.Runtime\n")
            }
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (mode == "unrelated") {
                assertEquals(0, result.totalErrors, result.passResults.toString())
                assertFalse(root.resolve("src/main/java/demo/Generator.java").exists())
                assertEquals("demo.Runtime\n", resource.readText())
                continue
            }
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo262RuleIds.BUILD_DATAGEN_CLEANUP &&
                    (mode != "list" || "Runtime resource" in it.reason)
            }, mode)
            assertEquals(0, result.totalChanges)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun tickMethodReferenceCapturesOnceBeforeInstallation() {
        val root = tempDir.resolve("tick-bound")
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = mapOf(
            "demo/Probe.java" to """
                package demo;
                import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
                public class Probe {
                    static int evaluations, calls;
                    static Probe select() { evaluations++; return new Probe(); }
                    static Probe absent() { evaluations++; return null; }
                    void tick(Object server) { calls++; }
                    public static String run() {
                        ServerTickEvents.END_SERVER_TICK.register(select()::tick);
                        try {
                            ServerTickEvents.END_SERVER_TICK.register(absent()::tick);
                            throw new AssertionError("null receiver");
                        } catch (NullPointerException expected) {}
                        if (evaluations != 2) throw new AssertionError("receiver timing");
                        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.fire();
                        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.fire();
                        return evaluations + "/" + calls;
                    }
                }
            """.trimIndent(),
        ))
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
        assertEquals("2/2", runProbe(root, mapOf(
            "net.minecraft.server.MinecraftServer" to "public class MinecraftServer {}",
            "net.neoforged.neoforge.event.tick.ServerTickEvent" to """
                public class ServerTickEvent {
                    public static class Post {
                        public net.minecraft.server.MinecraftServer getServer() { return new net.minecraft.server.MinecraftServer(); }
                    }
                }
            """,
            "net.neoforged.neoforge.common.NeoForge" to """
                import java.util.function.Consumer;
                import net.neoforged.neoforge.event.tick.ServerTickEvent.Post;
                public class NeoForge {
                    public static final NeoForge EVENT_BUS = new NeoForge();
                    Consumer<Post> listener;
                    public void addListener(Consumer<Post> fn) {
                        if (listener != null) throw new AssertionError("duplicate install");
                        listener = fn;
                    }
                    public void fire() { listener.accept(new Post()); }
                }
            """,
        )))
    }

    @Test
    fun lexicalBindingsWinOverAnImportedOwner() {
        val root = tempDir.resolve("lexical")
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = mapOf(
            "demo/Example.java" to """
                package demo;
                import net.fabricmc.loader.api.FabricLoader;
                class Example {
                    static class Local {
                        Local getInstance() { return this; }
                        boolean isModLoaded(String id) { return true; }
                    }
                    void check(Local FabricLoader) { FabricLoader.getInstance().isModLoaded("param"); }
                    void check() {
                        FabricLoader.getInstance().isModLoaded("real");
                        java.util.function.Consumer<Local> c = FabricLoader -> FabricLoader.getInstance().isModLoaded("lambda");
                        { Local FabricLoader = new Local(); FabricLoader.getInstance().isModLoaded("local"); }
                    }
                }
            """.trimIndent(),
        ))
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors)
        val text = root.resolve("src/main/java/demo/Example.java").readText()
        for (kind in listOf("param", "lambda", "local")) {
            assertTrue("FabricLoader.getInstance().isModLoaded(\"$kind\")" in text, text)
        }
        assertTrue("ModList.get().isLoaded(\"real\")" in text)
    }

    @Test
    fun scopedKotlinSettingsAndResourceInputsPreserveUnrelatedStatements() {
        val root = tempDir.resolve("kts-scope")
        writeFabric262Project(root, kotlinDsl = true, entrypointsJson = "{}", javaFiles = emptyMap())
        val settings = root.resolve("settings.gradle.kts")
        val other = """eachPlugin { if (requested.id.id == "independent") { useModule("demo:other:2") } }"""
        settings.writeText("""
            pluginManagement {
                resolutionStrategy {
                    $other
                    eachPlugin {
                        if (requested.id.id == "net.fabricmc.fabric-loom") {
                            useModule("net.fabricmc:fabric-loom:1.20.2")
                        }
                    }
                }
            }
        """.trimIndent())
        val build = root.resolve("build.gradle.kts")
        val independent = """inputs.property("loader_version", "keep")"""
        build.writeText(build.readText() + """
            tasks.register("custom") { $independent }
            tasks.processResources {
                inputs.property("loader_version", project.property("loader_version"))
                inputs.property("author", project.property("author"))
                filesMatching("fabric.mod.json") {
                    expand(mapOf("version" to project.version, "loader_version" to project.property("loader_version")))
                }
            }
        """.trimIndent())
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
        assertTrue(other in settings.readText())
        assertFalse("fabric-loom" in settings.readText())
        assertTrue(independent in build.readText())
        assertTrue("""inputs.property("author", project.property("author"))""" in build.readText())
        assertFalse("loader_version" in build.readText().substringAfter("tasks.processResources"))
    }

    @Test
    fun sharedDslRejectsComputedReadsAndUnscopedDependenciesInBothDialects() {
        for (kts in listOf(false, true)) for (variant in 0..2) {
            val root = tempDir.resolve("scopes-$kts-$variant")
            writeFabric262Project(root, kotlinDsl = kts, entrypointsJson = "{}", javaFiles = emptyMap())
            val build = root.resolve(if (kts) "build.gradle.kts" else "build.gradle")
            val text = build.readText()
            build.writeText(when (variant) {
                0 -> text + "\nversion = project.property(\"loader_\" + \"version\")\n"
                1 -> text.replace("dependencies {", "dependencies {\n    if (false)")
                else -> text + "\nprocessResources { filesMatching(\"fabric.mod.json\") { expand(dynamic()) } }\n"
            })
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT })
            assertEquals(0, result.totalChanges)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun unknownLoomClausesAndPartialPluginMatchesAreAtomicRefusals() {
        for ((index, edit) in listOf<(String) -> String>(
            { it + "\nloom { splitEnvironmentSourceSets(); customTask() }\n" },
            { it + "\nloom { accessWidenerPathAlias = file('ignored') }\n" },
            { it.replace("version '1.20.2'", "version '1.20.2' apply false") },
            { it.replace("net.fabricmc.fabric-loom", "independent.tool") },
            { it + "\nneoForge { version = 'other' }\n" },
            { it + "\ndependencies { implementation(\"net.fabricmc:fabric-loader:0.20.1\") { exclude(group: 'keep') } }\n" },
        ).withIndex()) {
            val root = tempDir.resolve("ambiguous-build-$index")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val build = root.resolve("build.gradle")
            build.writeText(edit(build.readText()))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT })
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun unsupportedMetadataAndOutputCollisionsLeaveEveryFileUntouched() {
        for (index in 0..7) {
            val root = tempDir.resolve("metadata-$index")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val resources = root.resolve("src/main/resources")
            val metadata = resources.resolve("fabric.mod.json")
            fun change(input: String, output: String) {
                val source = metadata.readText()
                assertTrue(input in source)
                metadata.writeText(source.replace(input, output))
            }
            when (index) {
                0 -> change("\"entrypoints\": {}", "\"entrypoints\": {\"client\": [\"demo.Missing\"]}")
                1 -> change("\"entrypoints\": {}", "\"entrypoints\": {\"main\": [\"demo.App::run\"]}")
                2 -> change("\"entrypoints\": {}", "\"entrypoints\": {\"main\": {}}")
                3 -> change("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"schemaVersion\": 1")
                4 -> change("mod_version", "unknown_version")
                5 -> Files.createDirectories(resources.resolve("META-INF")).resolve("neoforge.mods.toml").writeText("existing")
                6 -> root.resolve("settings.gradle.kts").writeText("// conflicting settings")
                7 -> change("\"entrypoints\": {}", "\"entrypoints\": {}, \"accessWidener\": \"duplicate.aw\"").also {
                    resources.resolve("duplicate.aw").writeText("accessWidener v2 official\naccessible field demo/A x I\nmutable field demo/A x I\n")
                }
            }
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.totalErrors > 0, "metadata case $index")
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun boundInteractionsCaptureOnceAndRejectNullAtRegistration() {
        val root = tempDir.resolve("bound")
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = mapOf(
            "demo/Probe.java" to """
                package demo;
                import net.fabricmc.fabric.api.event.player.UseItemCallback;
                import net.fabricmc.fabric.api.event.player.UseBlockCallback;
                import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
                import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
                import net.fabricmc.fabric.api.event.player.UseEntityCallback;
                import net.minecraft.world.InteractionResult;
                import net.neoforged.neoforge.common.NeoForge;
                import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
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
                        AttackEntityCallback.EVENT.register(selectHandler()::use);
                        UseEntityCallback.EVENT.register(selectHandler()::use);
                        if (selections != 5 || calls.length() != 0) throw new AssertionError();
                        try {
                            UseItemCallback.EVENT.register(missing()::use);
                            throw new AssertionError("null receiver was not rejected immediately");
                        } catch (NullPointerException expected) {}
                        try {
                            UseEntityCallback.EVENT.register(missing()::use);
                            throw new AssertionError("null entity receiver was not rejected immediately");
                        } catch (NullPointerException expected) {}
                        if (NeoForge.EVENT_BUS.listeners.size() != 5) throw new AssertionError();
                        for (int i = 0; i < 2; i++) {
                            NeoForge.EVENT_BUS.fire(0, new PlayerInteractEvent.RightClickItem());
                            NeoForge.EVENT_BUS.fire(1, new PlayerInteractEvent.RightClickBlock());
                            NeoForge.EVENT_BUS.fire(2, new PlayerInteractEvent.LeftClickBlock());
                            NeoForge.EVENT_BUS.fire(3, new AttackEntityEvent());
                            NeoForge.EVENT_BUS.fire(4, new PlayerInteractEvent.EntityInteract());
                        }
                        return selections + ":" + calls;
                    }
                }
            """.trimIndent(),
        ))
        val result = stagedPipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
        val doubles = listOf("core.BlockPos", "core.Direction", "world.entity.Entity",
            "world.level.Level", "world.phys.BlockHitResult", "world.phys.Vec3").associate {
            "net.minecraft.$it" to "public class ${it.substringAfterLast('.')} {}"
        } + mapOf(
            "net.minecraft.world.InteractionHand" to "public enum InteractionHand { MAIN_HAND }",
            "net.minecraft.world.entity.player.Player" to "public class Player { public net.minecraft.world.level.Level level() { return null; } }",
            "net.minecraft.world.phys.EntityHitResult" to "public class EntityHitResult { public EntityHitResult(net.minecraft.world.entity.Entity e, net.minecraft.world.phys.Vec3 v) {} }",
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
            "net.neoforged.neoforge.event.entity.player.AttackEntityEvent" to """
                public class AttackEntityEvent {
                    public net.minecraft.world.entity.player.Player getEntity() { return new net.minecraft.world.entity.player.Player(); }
                    public net.minecraft.world.entity.Entity getTarget() { return null; }
                    public void setCanceled(boolean canceled) {}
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
                    public static class EntityInteract extends PlayerInteractEvent {
                        public net.minecraft.world.entity.Entity getTarget() { return null; }
                        public net.minecraft.world.phys.Vec3 getLocation() { return null; }
                    }
                }
            """,
        )
        assertEquals("5:13243545551324354555", runProbe(root, doubles))
    }

    @Test
    fun overlappingBiomeSpawnsKeepCategoriesAndDuplicates() {
        val root = tempDir.resolve("overlap")
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = mapOf(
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
                public class EntityType<T> { public MobCategory getCategory() { return MobCategory.CREATURE; } }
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
        assertTrue(result.passResults.last().changes.any { it.ruleId == FabricToNeo262RuleIds.API_ARRAY_EVENT })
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
            assertTrue(result.passResults.first().refusals.any { it.ruleId == FabricToNeo262RuleIds.API_ARRAY_EVENT })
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
            assertTrue(result.passResults.first().refusals.any { it.ruleId == FabricToNeo262RuleIds.API_ARRAY_EVENT })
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
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val settings = root.resolve("settings.gradle")
            settings.writeText("pluginManagement {\n    repositories { gradlePluginPortal() }\n" +
                "    plugins { id 'fabric-loom' version '1.20.2' }\n" +
                "    resolutionStrategy {\n$mapping\n$independent\n    }\n}\n")
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (i == 2) {
                assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE })
                assertEquals(before, tree(root))
            } else {
                assertEquals(0, result.totalErrors)
                val actual = settings.readText()
                assertTrue(independent in actual && "plugins { id 'fabric-loom' version '1.20.2' }" in actual)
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
            println project.'mod_version'
            project.property 'mod_version'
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
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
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
    fun liveRetiredPropertiesOutsideTheTemplateRefuseAtomically() {
        val extras = listOf(
            """def aliases = ["first": 1, "compat": project.loader_version]""",
            """tasks.register("other") { inputs.property("loader_version", project.loader_version) }""",
            """def alias = providers.gradleProperty("fabric_version")""",
            """println project.'loader_version'""",
            """println project?."loader_version" """,
            """project.property 'loader_version'""",
            """project.'property' 'loader_version'""",
            """project.findProperty 'loader_' + 'version'""",
            """def key = 'loader_version'; project.property key""",
            """def key = 'loader_version'; println project."${'$'}key" """,
            """println "${'$'}{project.loader_version}" """,
            """processResources { filesMatching("else.json") { expand "compat": project.loader_version } }""",
            """processResources { filesMatching("fabric.mod.json") { expand "compat": project.loader_version } }""",
        )
        for ((i, extra) in extras.withIndex()) {
            val root = tempDir.resolve("live-$i")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + extra + "\n")
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT && "still used" in it.reason
            }, extra)
            assertEquals(0, result.totalChanges)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun `unrelated event factory remains untouched`() {
        val root = tempDir.resolve("unrelated")
        val body = "package demo; class EventFactory { Object x = EventFactory.createArrayBacked(); static Object createArrayBacked() { return null; } }"
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = mapOf("demo/EventFactory.java" to body))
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
            writeFabric262Project(root, kotlinDsl = kts, entrypointsJson = "{}", javaFiles = emptyMap())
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
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap(), accessWidenerContent = aw)
            root.resolve("src/main/resources/other.aw").writeText(aw)
            val build = root.resolve("build.gradle")
            build.writeText(build.readText().replace("accessWidenerPath = file(\"$path\")", body))
            val before = tree(root)
            val result = stagedPipeline().run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == FabricToNeo262RuleIds.ACCESS_WIDENER }, body)
            assertEquals(before, tree(root))
        }
    }

    @Test
    fun `commented and quoted paths do not activate an undeclared resource`() {
        val root = tempDir.resolve("unrelated-path")
        writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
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
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            if (extra == "// missing property") {
                val properties = root.resolve("gradle.properties")
                properties.writeText(properties.readText().replace("loader_version=0.20.1", ""))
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
            writeFabric262Project(root, entrypointsJson = "{}", extraBuildDeps = dep, javaFiles = emptyMap())
            val before = tree(root)
            val result = stagedPipeline().run(root)
            if (index < 2) {
                assertTrue(result.passResults.flatMap { it.refusals }.any {
                    it.ruleId == FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT &&
                        it.reason.startsWith("[MISSING_TARGET_SDK] Required Fabric-only artifact")
                })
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
        writeFabric262Project(root, entrypointsJson = """{"main":["com.synth.demo.DemoMod"]}""",
            javaFiles = mapOf(relative to source))
        Files.createDirectories(root.resolve("build"))
        root.resolve("build/unrelated").writeText("keep")
        val pipeline = stagedPipeline()
        val before = tree(root)
        val failure = pipeline.run(root)
        assertTrue(failure.passResults.last().refusals.any {
            it.ruleId == FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS && it.file.toString() == "src/main/java/$relative"
        })
        assertEquals(0, failure.totalChanges)
        assertTrue(failure.passResults.all { it.acceptedMatches.isEmpty() && it.hiddenRuleChanges.isEmpty() })
        assertEquals(before, tree(root))
        val java = root.resolve("src/main/java/$relative")
        java.writeText(source.replace(api, ""))
        val result = pipeline.run(root)
        assertEquals(0, result.totalErrors)
        assertTrue(result.totalChanges > 0)
        assertTrue(result.passResults.dropLast(1).all { it.changes.isEmpty() })
        assertFalse(java.readText().contains("ModInitializer"))
        assertFalse(root.resolve("src/main/resources/fabric.mod.json").exists())
        assertTrue(root.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertEquals("keep", root.resolve("build/unrelated").readText())
    }

    @Test
    fun `a build refusal discards earlier edits and generated files`() {
        val root = tempDir.resolve("dependency")
        writeFabric262Project(root, dependsJson = """{"missing_dependency":"*"}""", javaFiles = mapOf(
            "com/synth/demo/DemoMod.java" to "package com.synth.demo; public class DemoMod {}",
        ))
        val before = tree(root)
        val result = stagedPipeline().run(root)
        assertTrue(result.passResults.flatMap { it.refusals }.any {
            it.ruleId == FabricToNeo262RuleIds.METADATA_MODS_TOML &&
                it.reason.startsWith("[MISSING_TARGET_SDK] Required dependency constraint")
        })
        assertEquals(before, tree(root))
    }

    @Test
    fun `migrates complete Fabric 26_2 mod with events networking registry keybinds and accesswidener`() {
        val proj = tempDir.resolve("full-mod")
        writeFabric262Project(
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
                        public static final Item TOKEN = Registry.register(BuiltInRegistries.ITEM, RELOAD_ID,
                            new Item(new Item.Properties().setId(net.minecraft.resources.ResourceKey.create(
                                net.minecraft.core.registries.Registries.ITEM, RELOAD_ID))));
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
            assertTrue(res.registeredRuleIds.all { it.startsWith("fabric262-neo262.") })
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
        assertTrue(modSrc.contains("bind(this::onTick,"))
        assertTrue(modSrc.contains("_mpCallback.accept(_mpEv.getServer())"))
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
        assertTrue(wrapper.contains(FabricToNeo262BuildAndMetadataPass.TARGET_GRADLE_SHA256))
        val settings = proj.resolve("settings.gradle").readText()
        assertTrue(settings.contains("maven.neoforged.net/releases"))
        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("net.neoforged.moddev"))
        assertTrue(build.contains("2.0.151"))
        assertTrue(build.contains("26.2.0.95"))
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
        writeFabric262Project(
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
        assertTrue(buildKts.contains("""id("net.neoforged.moddev") version "2.0.151""""))
        assertTrue(buildKts.contains("""java.srcDir("src/client/java")"""))
        assertFalse(buildKts.contains("splitEnvironmentSourceSets"))
        assertTrue(proj.resolve("src/client/java/com/synth/demo/DemoClient.java").readText().contains("ClientTickEvent.Pre"))
    }

    @Test
    fun `preserves shadowed user types and comments untouched`() {
        val proj = tempDir.resolve("shadowed-owner")
        writeFabric262Project(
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
        writeFabric262Project(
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
        writeFabric262Project(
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
        writeFabric262Project(
            root = proj,
            entrypointsJson = """{"main": ["com.synth.demo.DemoMod"]}""",
            dependsJson = """{"fabricloader": ">=0.19.0", "trinkets": ">=3.0.0"}""",
            extraBuildDeps = """implementation "demo:widgets-fabric:12.0.0"""",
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
        assertTrue(refusals.any { it.ruleId == FabricToNeo262RuleIds.METADATA_MODS_TOML &&
            it.reason.startsWith("[MISSING_TARGET_SDK] Required dependency constraint") }, "$refusals")
        assertTrue(refusals.any { it.ruleId == FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT &&
            it.reason.startsWith("[MISSING_TARGET_SDK] Required Fabric-only artifact") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[AMBIGUOUS_TARGET]") && it.reason.contains("PackType") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("nextId()") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("nextType()") }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("EAGER_ITEM") }, "$refusals")
    }

    @Test
    fun `analyze does not mutate project files on disk`() {
        val proj = tempDir.resolve("analyze-readonly")
        writeFabric262Project(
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
        val sdk = FabricToNeo262SdkContext(null)
        val r1 = FabricToNeo262ApiPass(sdk).analyze(proj)
        val r2 = FabricToNeo262EntrypointAndBridgePass(sdk).analyze(proj)
        val r3 = FabricToNeo262BuildAndMetadataPass(sdk).analyze(proj)
        assertTrue(r1.changes.isNotEmpty() && r2.changes.isNotEmpty() && r3.changes.isNotEmpty())
        assertEquals(beforeMod, proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText())
        assertEquals(beforeBuild, proj.resolve("build.gradle").readText())
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
    }

    @Test
    fun `migrates datagen cleanup, static registry helpers, loot table replace, entity rendering, attributes, spawn placements, and biome spawns`() {
        val proj = tempDir.resolve("rich-mod")
        writeFabric262Project(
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
                        public static final Item GEM = registerItem(Identifier.fromNamespaceAndPath("richmod", "gem"));
                        public static final EntityType<?> BIRD = null;
                        private static Item registerItem(Identifier id) {
                            return Registry.register(BuiltInRegistries.ITEM, id,
                                new Item(new Item.Properties().setId(net.minecraft.resources.ResourceKey.create(
                                    net.minecraft.core.registries.Registries.ITEM, id))));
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
                        static LootTable replace(ResourceKey<LootTable> key, LootTable original, LootTableSource source, HolderLookup.Provider provider) {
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
            proj.resolve("gradle.properties").readText() + "org.gradle.java.home=/opt/example-jdk-25\n"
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
        assertTrue(modSrc.contains("ModporterNeoForgeRegistry.registerDeferred("))
        assertTrue(modSrc.contains("Consumer<? super Item>"))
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
        assertFalse(lootSrc.contains("LootTableSource"))
        assertFalse(modSrc.contains("LootTableSource"))

        val clientSrc = proj.resolve("src/main/java/com/synth/rich/RichClient.java").readText()
        assertFalse(clientSrc.contains("net.fabricmc."))
        assertTrue(clientSrc.contains("ModporterNeoForgeClientRuntime.registerEntityRenderer("))
        assertTrue(clientSrc.contains("ModporterNeoForgeClientRuntime.registerModelLayer("))

        assertTrue(proj.resolve("src/main/resources/data/richmod/neoforge/biome_modifier/modporter_runtime.json").exists())
        val buildSrc = proj.resolve("build.gradle").readText()
        assertFalse(buildSrc.contains("fabricApi"))
        assertFalse(buildSrc.contains("loader_version"))
        assertTrue(buildSrc.contains("id 'net.neoforged.moddev' version '2.0.151'\n\tid 'maven-publish'"))
        assertTrue(buildSrc.contains("filesMatching(\"META-INF/neoforge.mods.toml\")"))
        assertTrue(buildSrc.contains("src/main/generated"))
        val propsSrc = proj.resolve("gradle.properties").readText()
        assertTrue(propsSrc.contains("org.gradle.java.home"))
        val richToml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(richToml.contains("""version = "1.2.3""""))
        val richSettings = proj.resolve("settings.gradle").readText()
        assertTrue(richSettings.contains("maven.neoforged.net/releases"))
        assertFalse(richSettings.contains("loom_version"))
    }

    @Test
    fun `refuses runtime-referenced datagen, LootTableSource read, and unsupported BiomeSelector`() {
        val proj = tempDir.resolve("refuse-rich")
        writeFabric262Project(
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
        writeFabric262Project(root = missingFmj, modId = "metamod", javaFiles = sampleJava)
        Files.delete(missingFmj.resolve("src/main/resources/fabric.mod.json"))
        val origBuildMissingFmj = missingFmj.resolve("build.gradle").readText()
        val missingFmjRefusals = runPipeline(missingFmj, write = true).flatMap { it.refusals }
        assertTrue(missingFmjRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") }, "$missingFmjRefusals")
        assertEquals(origBuildMissingFmj, missingFmj.resolve("build.gradle").readText(), "build.gradle must remain untouched on missing fabric.mod.json")

        // 2. Missing/blank id
        val missingId = tempDir.resolve("refuse-missing-id")
        writeFabric262Project(root = missingId, modId = "metamod", javaFiles = sampleJava)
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
        writeFabric262Project(root = missingVersion, modId = "metamod", javaFiles = sampleJava)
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
        writeFabric262Project(root = missingLicense, modId = "metamod", javaFiles = sampleJava)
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
    fun sdkRestoresPrimarySlotWithoutSortingLibraries() {
        val z = tempDir.resolve("z.jar")
        val a = tempDir.resolve("a.jar")
        val main = tempDir.resolve("gradle-index-1/minecraft.jar")
        assertEquals(listOf(z, main, a), FabricToNeo262SdkContext.gradleOrder(main, listOf(z, a)))
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            FabricToNeo262SdkContext.gradleOrder(tempDir.resolve("gradle-index-3/main.jar"), listOf(z, a))
        }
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
            val actual = FabricToNeo262SdkContext.findClassBytesInJars(listOf(jar), listOf(entry))
            if (folder == "docs") assertEquals(null, actual)
            else assertTrue(payload.contentEquals(actual))
            assertEquals(null, FabricToNeo262SdkContext.findClassBytesInJars(listOf(jar), listOf("demo/Other.class")))
        }
    }

    @Test
    fun sdkRejectsInvalidArchivesAndAmbiguousNestedClassesEvenAfterAnEarlierHit() {
        fun jar(file: String, name: String, bytes: ByteArray): Path {
            val path = tempDir.resolve(file)
            java.util.zip.ZipOutputStream(Files.newOutputStream(path)).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            return path
        }
        val entry = "demo/Owner.class"
        val direct = jar("direct.jar", entry, byteArrayOf(1))
        val other = jar("other.jar", entry, byteArrayOf(2))
        val copy = jar("repeat.jar", "META-INF/jars/copy.jar", Files.readAllBytes(direct))
        fun lookup(otherJar: Path) = FabricToNeo262SdkContext.findClassBytesInJars(listOf(direct, otherJar), listOf(entry))
        assertTrue(byteArrayOf(1).contentEquals(lookup(copy)))
        val conflict = jar("conflict.jar", "META-INF/jarjar/lib.jar", Files.readAllBytes(other))
        val failure = kotlin.test.assertFailsWith<IllegalArgumentException> { lookup(conflict) }
        assertTrue("Duplicate SDK class $entry" in failure.message.orEmpty())
        val broken = Files.write(tempDir.resolve("invalid.jar"), byteArrayOf(0))
        kotlin.test.assertFailsWith<java.util.zip.ZipException> { lookup(broken) }
        val nested = jar("invalid-nested.jar", "META-INF/jars/truncated.jar", Files.readAllBytes(other).dropLast(22).toByteArray())
        kotlin.test.assertFailsWith<java.util.zip.ZipException> { lookup(nested) }
        kotlin.test.assertFailsWith<java.io.IOException> { lookup(tempDir.resolve("absent.jar")) }
    }

    @Test
    fun `migrates BreakBlockEvent, suggests, contributors, semver depends, and template loom mods block while refusing invalid variants`() {
        val good = tempDir.resolve("template-good")
        writeFabric262Project(
            good,
            entrypointsJson = """{"main": ["demo.DemoMod"]}""",
            javaFiles = mapOf(
                "demo/DemoMod.java" to """
                    package demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, be) -> !world.isClientSide());
                        }
                    }
                """.trimIndent(),
            ),
        )
        good.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demomod",
              "version": "${'$'}{mod_version}",
              "name": "Demo Mod",
              "description": "Template checks",
              "authors": ["Alice"],
              "contributors": ["Bob", {"name": "Carol"}],
              "license": "MIT",
              "environment": "*",
              "entrypoints": {"main": ["demo.DemoMod"]},
              "depends": {
                "fabricloader": ">=0.19.3",
                "fabric-api": ">=0.152.1+26.2",
                "minecraft": ">=26.2",
                "java": ">=21"
              },
              "suggests": {
                "another-mod": "*"
              }
            }
            """.trimIndent() + "\n",
        )
        val buildFile = good.resolve("build.gradle")
        buildFile.writeText(
            buildFile.readText() + """
            loom {
                splitEnvironmentSourceSets()
                mods {
                    "demomod" {
                        sourceSet sourceSets.main
                        sourceSet sourceSets.client
                    }
                }
            }
            """.trimIndent() + "\n",
        )
        val okResult = stagedPipeline().run(good)
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.refusals }.toString())
        val migratedJava = good.resolve("src/main/java/demo/DemoMod.java").readText()
        assertTrue("net.neoforged.neoforge.event.level.block.BreakBlockEvent" in migratedJava, migratedJava)
        assertTrue("BreakBlockEvent _mpEv" in migratedJava, migratedJava)
        assertTrue("_mpEv.getLevel() instanceof net.minecraft.world.level.Level world" in migratedJava, migratedJava)
        assertFalse("BlockEvent.BreakEvent" in migratedJava, migratedJava)
        val toml = good.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue("""credits = "Bob, Carol"""" in toml, toml)
        assertFalse("loom {" in buildFile.readText(), buildFile.readText())

        // Negative controls: unsatisfied loader version, malformed suggests, breaks metadata, unknown loom sourceSet must refuse atomically
        for (case in 0..3) {
            val bad = tempDir.resolve("template-bad-$case")
            writeFabric262Project(bad, entrypointsJson = "{}", javaFiles = emptyMap())
            val fmj = bad.resolve("src/main/resources/fabric.mod.json")
            val bg = bad.resolve("build.gradle")
            when (case) {
                0 -> fmj.writeText(fmj.readText().replace(">=0.19.0", ">=0.25.0"))
                1 -> fmj.writeText(fmj.readText().replace(""""entrypoints": {}""", """"entrypoints": {}, "suggests": {"bad": 123}"""))
                2 -> fmj.writeText(fmj.readText().replace(""""entrypoints": {}""", """"entrypoints": {}, "breaks": {"foo": "*"}"""))
                3 -> bg.writeText(bg.readText() + "\nloom {\n    mods {\n        \"demomod\" {\n            sourceSet sourceSets.extra\n        }\n    }\n}\n")
            }
            val before = tree(bad)
            val res = stagedPipeline().run(bad)
            assertTrue(res.totalErrors > 0, "Expected refusal for negative case $case")
            assertEquals(before, tree(bad), "Negative case $case must leave tree untouched")
        }
    }

    @Test
    fun tomlDescriptionsPreserveLineEndingsAndEscapeControls() {
        val cases = listOf(
            "one\ntwo" to "'''\none\ntwo'''",
            "\none\n\n" to "'''\n\none\n\n'''",
            "a\r\nb\rc" to "\"a\\r\\nb\\rc\"",
            "x\n\u0000\u001f\u007f" to "\"x\\n\\u0000\\u001f\\u007f\"",
            "'''\n\\\"\"\"" to "\"'''\\n\\\\\\\"\\\"\\\"\"",
        )
        for ((i, pair) in cases.withIndex()) {
            val root = tempDir.resolve("description-$i")
            writeFabric262Project(root, entrypointsJson = "{}", javaFiles = emptyMap())
            val fmj = root.resolve("src/main/resources/fabric.mod.json")
            val encoded = kotlinx.serialization.json.JsonPrimitive(pair.first).toString()
            fmj.writeText(fmj.readText().replace("\"Demo Fabric 26.2 mod\"", encoded))
            val result = stagedPipeline().run(root)
            assertEquals(0, result.totalErrors, result.passResults.flatMap { it.refusals }.toString())
            val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
            assertTrue("\ndescription = ${pair.second}\n" in toml, toml)
        }
    }

    @Test
    fun `migrates nested Fabric API calls inside event lambdas and emits TOML multiline description`() {
        val root = tempDir.resolve("nested-lambda-multiline")
        writeFabric262Project(
            root,
            entrypointsJson = """{"main": ["demo.NestedMod"]}""",
            javaFiles = mapOf(
                "demo/NestedMod.java" to """
                    package demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.event.player.UseEntityCallback;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.InteractionResult;
                    public class NestedMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
                                if (player instanceof ServerPlayer sp && ServerPlayNetworking.canSend(sp, DemoPayload.TYPE)) {
                                    ServerPlayNetworking.send(sp, new DemoPayload());
                                }
                                return InteractionResult.PASS;
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val fmj = root.resolve("src/main/resources/fabric.mod.json")
        fmj.writeText(fmj.readText().replace(""""description": "Demo Fabric 26.2 mod",""", """"description": "Line one\n\nLine two\n","""))
        val res = stagedPipeline().run(root)
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.refusals }.toString())
        val javaOut = root.resolve("src/main/java/demo/NestedMod.java").readText()
        assertFalse("net.fabricmc." in javaOut, javaOut)
        assertTrue("ModporterInteractions.useEntity(" in javaOut, javaOut)
        assertTrue("PacketDistributor.sendToPlayer(" in javaOut, javaOut)
        assertTrue("sp.connection.hasChannel(DemoPayload.TYPE)" in javaOut, javaOut)
        val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue("description = '''\nLine one\n\nLine two\n'''" in toml, toml)
        assertTrue("it.options.release = 25" in root.resolve("build.gradle").readText())
    }

    private fun storedJar(vararg entries: Pair<String, ByteArray>): ByteArray =
        sdkJar(ZipEntry.STORED, *entries)

    private fun sdkJar(compression: Int, vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name).apply {
                    method = compression
                    size = data.size.toLong()
                    crc = java.util.zip.CRC32().apply { update(data) }.value
                })
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun assertRejectedDirectAndNested(
        data: ByteArray, reason: String, centralZip64Length: Boolean = false, missingDiskWithoutExtra: Boolean = false,
    ) {
        val direct = Files.write(tempDir.resolve("direct.jar"), data)
        val nested = Files.write(tempDir.resolve("umbrella.jar"), storedJar("META-INF/jars/lib.jar" to data))
        for (path in listOf(direct, nested)) {
            val failure = kotlin.test.assertFails {
                FabricToNeo262SdkContext.findClassBytesInJars(listOf(path), listOf("demo/Foo.class"))
            }
            // JarFile can reject a malformed central ZIP64 length before DirectoryRecords runs.
            if (missingDiskWithoutExtra && failure is java.util.zip.ZipException) {
                assertEquals("Invalid CEN header (invalid zip64 extra len size)", failure.message, path.toString())
            } else if (centralZip64Length && failure is java.util.zip.ZipException) {
                assertTrue("invalid zip64 extra data field size" in failure.message.orEmpty().lowercase(), "$path: $failure")
            } else {
                assertTrue(failure is IllegalArgumentException && reason in failure.message.orEmpty(), "$path: $failure")
            }
        }
    }

    @Test
    fun sdkRejectsDuplicateJarEntriesBeforeDeduplication() {
        for (name in listOf("demo/Foo.class", "data/config", "META-INF/MANIFEST.MF", "demo/")) {
            // ZipOutputStream disallows duplicates. Rename the second entry in both ZIP headers.
            val alias = "X" + name.drop(1)
            val one = if (name.endsWith("/")) byteArrayOf() else "one".toByteArray()
            val two = if (name.endsWith("/")) byteArrayOf() else "two".toByteArray()
            for ((first, second) in listOf(one to two, two to one)) {
                val data = storedJar(name to first, alias to second).toString(Charsets.ISO_8859_1)
                    .replace(alias, name).toByteArray(Charsets.ISO_8859_1)
                assertRejectedDirectAndNested(data, "Duplicate JAR entry: $name")
            }
        }
    }

    @Test
    fun sdkChecksDirectoryCrcBeforeRejectingNonemptyPayloads() {
        val data = storedJar("demo/" to "abcdef".toByteArray())
        assertRejectedDirectAndNested(data, "Non-empty JAR directory: demo/")
        val corrupt = data.toString(Charsets.ISO_8859_1).replace("abcdef", "abcdeX").toByteArray(Charsets.ISO_8859_1)
        assertRejectedDirectAndNested(corrupt, "Bad SDK entry CRC:")
    }

    @Test
    fun sdkRejectsDirectoryPayloadHiddenBehindZeroSizeAndCrc() {
        val entry = "demo/Foo.class"
        val payload = "same".toByteArray()
        val hidden = "abcdef".toByteArray()
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            fun library(data: ByteArray) = sdkJar(method, "demo/" to data, entry to payload)
            val genuine = Files.write(tempDir.resolve("genuine.jar"), library(byteArrayOf()))
            val found = FabricToNeo262SdkContext.findClassBytesInJars(listOf(genuine), listOf(entry))
            assertTrue(payload.contentEquals(found))

            // An empty stream alone cannot prove that the central directory declares zero bytes.
            val inconsistent = library(byteArrayOf())
            val header = ByteBuffer.wrap(inconsistent).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(header.getInt(inconsistent.size - 6) + 24, hidden.size)
            assertRejectedDirectAndNested(inconsistent, "Non-empty JAR directory: demo/")

            val forged = library(hidden)
            val fields = ByteBuffer.wrap(forged).order(ByteOrder.LITTLE_ENDIAN)
            // First local and central records, preserving the actual compressed size.
            val central = fields.getInt(forged.size - 6)
            fields.putInt(14, 0).putInt(22, 0)
            fields.putInt(central + 16, 0).putInt(central + 24, 0)
            if (method == ZipEntry.DEFLATED) {
                // ZipOutputStream also writes the CRC and size in a signed data descriptor.
                val start = 30 + fields.getShort(26).toInt() + fields.getShort(28).toInt()
                val descriptor = start + fields.getInt(central + 20)
                assertEquals(0x08074b50, fields.getInt(descriptor))
                fields.putInt(descriptor + 4, 0).putInt(descriptor + 12, 0)
            }
            val direct = Files.write(tempDir.resolve("forged.jar"), forged)
            ZipFile(direct.toFile()).use { zip ->
                val directory = zip.getEntry("demo/")
                assertEquals(0L, directory.size)
                assertEquals(0L, directory.crc)
                assertTrue(hidden.contentEquals(zip.getInputStream(directory).use { it.readBytes() }))
            }
            val jars = Files.write(tempDir.resolve("jars.jar"), storedJar("META-INF/jars/lib.jar" to forged))
            val jarjar = Files.write(tempDir.resolve("jarjar.jar"), storedJar("META-INF/jarjar/lib.jar" to forged))
            val middle = storedJar("META-INF/jars/middle.jar" to Files.readAllBytes(jarjar))
            val double = Files.write(tempDir.resolve("double.jar"), middle)
            for (paths in listOf(listOf(direct), listOf(jars), listOf(jarjar), listOf(double), listOf(genuine, jars))) {
                val failure = kotlin.test.assertFailsWith<IllegalArgumentException>("method=$method paths=$paths") {
                    FabricToNeo262SdkContext.findClassBytesInJars(paths, listOf(entry))
                }
                assertTrue("Bad SDK entry CRC:" in failure.message.orEmpty() &&
                    failure.message.orEmpty().endsWith("!/demo/"), "$paths: $failure")
            }
        }
    }

    @Test
    fun sdkRejectsHiddenStoredBytesAndInconsistentDirectoryHeaders() {
        val hidden = storedJar("demo/" to "abcdef".toByteArray(), "demo/Foo.class" to byteArrayOf(1))
        val fields = ByteBuffer.wrap(hidden).order(ByteOrder.LITTLE_ENDIAN)
        val central = fields.getInt(hidden.size - 6)
        for (offset in listOf(14, 18, 22, central + 16, central + 20, central + 24)) {
            fields.putInt(offset, 0)
        }
        assertRejectedDirectAndNested(hidden, "Non-empty JAR directory: demo/")

        val mismatch = storedJar("demo/" to byteArrayOf())
        ByteBuffer.wrap(mismatch).order(ByteOrder.LITTLE_ENDIAN).putShort(8, ZipEntry.DEFLATED.toShort())
        assertRejectedDirectAndNested(mismatch, "Inconsistent JAR directory header: demo/")

        val empty = storedJar("demo/" to byteArrayOf())
        val start = ByteBuffer.wrap(empty).order(ByteOrder.LITTLE_ENDIAN).getInt(empty.size - 6)
        val trailer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(0x08074b50).array()
        val descriptor = empty.copyOfRange(0, start) + trailer + empty.copyOfRange(start, empty.size)
        val header = ByteBuffer.wrap(descriptor).order(ByteOrder.LITTLE_ENDIAN)
        val cen = start + trailer.size
        header.putInt(descriptor.size - 6, cen)
        for (at in listOf(6, cen + 8)) descriptor[at] = (descriptor[at].toInt() or 8).toByte()
        assertRejectedDirectAndNested(descriptor, "Non-empty JAR directory: demo/")
    }

    @Test
    fun sdkRejectsDeflateTrailingBytesAndMalformedDirectoryDescriptors() {
        val original = sdkJar(ZipEntry.DEFLATED, "demo/" to byteArrayOf())
        val header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val central = header.getInt(original.size - 6)
        val compressed = header.getInt(central + 20)
        val descriptor = central - 16
        assertEquals(0x08074b50, header.getInt(descriptor))
        for (field in listOf(0, 4, 8, 12)) {
            val bad = original.clone()
            bad[descriptor + field] = (bad[descriptor + field].toInt() xor 1).toByte()
            assertRejectedDirectAndNested(bad, "Invalid JAR directory data descriptor: demo/")
        }

        // Extend both declarations and move the intact descriptor and central directory.
        // Only the inflater can see that the stream ends before the declared boundary.
        val junk = "abcdef".toByteArray()
        val trailing = original.copyOfRange(0, descriptor) + junk + original.copyOfRange(descriptor, original.size)
        val fields = ByteBuffer.wrap(trailing).order(ByteOrder.LITTLE_ENDIAN)
        fields.putInt(descriptor + junk.size + 8, compressed + junk.size)
        fields.putInt(central + junk.size + 20, compressed + junk.size)
        fields.putInt(trailing.size - 6, central + junk.size)
        assertRejectedDirectAndNested(trailing, "Incomplete or trailing JAR directory stream: demo/")
    }

    // As with force_zip64, the central header can still use ordinary 32-bit sizes.
    private fun zip64Directory(
        method: Int, central64: Boolean, offset64: Boolean = false, disk64: Boolean = false,
        surplus: ByteArray = byteArrayOf(), trailing: ByteArray = byteArrayOf(),
        otherCentralExtra: ByteArray = byteArrayOf(),
    ): ByteArray {
        val name = "demo/".toByteArray()
        val stream = if (method == ZipEntry.DEFLATED) byteArrayOf(3, 0) else byteArrayOf()
        // The sole local record starts at offset zero on disk zero.
        fun fields(central: Boolean): ByteArray {
            val selected = central == central64
            val offsetBytes = if (central && offset64) 8 else 0
            val diskBytes = if (central && disk64) 4 else 0
            val length = 16 + offsetBytes + diskBytes + (if (selected) surplus.size else 0)
            val field = ByteBuffer.allocate(4 + length).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(1).putShort(length.toShort()).putLong(0).putLong(stream.size.toLong())
                .put(ByteArray(offsetBytes + diskBytes))
            return if (selected) field.put(surplus).array() + trailing else field.array()
        }
        val extra = fields(false)
        val central = 30 + name.size + extra.size + stream.size
        val centralExtra = if (central64) fields(true) else otherCentralExtra
        val centralLength = 46 + name.size + centralExtra.size
        val bytes = ByteBuffer.allocate(central + centralLength + 22).order(ByteOrder.LITTLE_ENDIAN)
        bytes.putInt(0x04034b50).putShort(45).putShort(0).putShort(method.toShort())
            .putInt(0).putInt(0).putInt(-1).putInt(-1)
            .putShort(name.size.toShort()).putShort(extra.size.toShort()).put(name).put(extra).put(stream)
        bytes.putInt(0x02014b50).putShort(45).putShort(45).putShort(0).putShort(method.toShort())
            .putInt(0).putInt(0).putInt(if (central64) -1 else stream.size).putInt(if (central64) -1 else 0)
            .putShort(name.size.toShort()).putShort(centralExtra.size.toShort())
            .putShort(0).putShort(if (disk64) (-1).toShort() else 0).putShort(0).putInt(0)
            .putInt(if (offset64) -1 else 0).put(name).put(centralExtra)
        bytes.putInt(0x06054b50).putInt(0).putShort(1).putShort(1)
            .putInt(centralLength).putInt(central).putShort(0)
        return bytes.array()
    }

    private fun assertZip64DirectoryAccepted(data: ByteArray) {
        val direct = Files.write(tempDir.resolve("zip64.jar"), data)
        val nested = Files.write(tempDir.resolve("wrapper.jar"), storedJar("META-INF/jars/lib.jar" to data))
        for (path in listOf(direct, nested)) {
            kotlin.test.assertNull(FabricToNeo262SdkContext.findClassBytesInJars(listOf(path), listOf("absent")))
        }
    }

    @Test
    fun sdkRejectsSurplusZip64BytesAndTruncatedExtraHeaders() {
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            for (central in listOf(false, true)) {
                val surplus = zip64Directory(method, central, surplus = byteArrayOf(1))
                assertRejectedDirectAndNested(surplus, "Invalid ZIP64 field length", centralZip64Length = central)
                for (length in 1..3) {
                    val tail = byteArrayOf(0xfe.toByte(), 0xca.toByte(), 0).copyOf(length)
                    val truncated = zip64Directory(method, central, trailing = tail)
                    assertRejectedDirectAndNested(truncated, "Truncated ZIP extra field")
                }
            }
        }
    }

    @Test
    fun sdkRequiresExactZip64CentralOffsetAndDiskLengths() {
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            for (disk64 in listOf(false, true)) {
                val valid = zip64Directory(method, central64 = true, offset64 = true, disk64 = disk64)
                assertZip64DirectoryAccepted(valid)
                val surplus = zip64Directory(method, central64 = true, offset64 = true, disk64 = disk64,
                    surplus = byteArrayOf(1))
                assertRejectedDirectAndNested(surplus, "Invalid ZIP64 field length", centralZip64Length = true)
            }
        }
    }

    @Test
    fun sdkRejectsUnrequestedZip64SizesAndMissingDisk() {
        val unrequested = zip64Directory(ZipEntry.STORED, false)
        ByteBuffer.wrap(unrequested).order(ByteOrder.LITTLE_ENDIAN).putInt(18, 0).putInt(22, 0)
        assertRejectedDirectAndNested(unrequested, "Invalid ZIP64 field length")
        val noExtra = zip64Directory(ZipEntry.STORED, central64 = false, disk64 = true)
        assertRejectedDirectAndNested(noExtra, "Missing ZIP64 disk number", missingDiskWithoutExtra = true)

        // A complete unrelated field lets JarFile open the archive so DirectoryRecords must reject it.
        val unrelated = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0xCAFE.toShort()).putShort(0).array()
        val missing = zip64Directory(ZipEntry.STORED, central64 = false, disk64 = true, otherCentralExtra = unrelated)
        assertRejectedDirectAndNested(missing, "Missing ZIP64 disk number")

        // DEFLATE ends at its own stream boundary. Keep the uncompressed size zero so the
        // directory scan reaches the missing ZIP64 compressed size before the disk number.
        val missingSize = zip64Directory(ZipEntry.DEFLATED, central64 = false, disk64 = true, otherCentralExtra = unrelated)
        val bytes = ByteBuffer.wrap(missingSize).order(ByteOrder.LITTLE_ENDIAN)
        bytes.putInt(bytes.getInt(missingSize.size - 6) + 20, -1)
        assertRejectedDirectAndNested(missingSize, "Missing ZIP64 value")
    }

    @Test
    fun sdkResolvesZip64DirectorySizesInBothHeaders() {
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            for (central64 in listOf(false, true)) {
                val data = zip64Directory(method, central64)
                assertZip64DirectoryAccepted(data)
                val extra = 30 + "demo/".length
                val missing = data.clone()
                missing[extra] = 2
                assertRejectedDirectAndNested(missing, "Missing ZIP64 value")
                val truncated = data.clone()
                truncated[extra + 2] = 8
                assertRejectedDirectAndNested(truncated, "Missing ZIP64 value")
                for (field in listOf(0, 8)) {
                    val bad = data.clone()
                    val at = extra + 4 + field
                    bad[at] = (bad[at].toInt() xor 1).toByte()
                    assertRejectedDirectAndNested(bad, "Inconsistent JAR directory header: demo/")
                }
            }
        }
    }

    @Test
    fun sdkAcceptsEmptyDirectoriesAndIncludesTheirNamesInJijMembership() {
        val entry = "demo/Foo.class"
        val payload = "same".toByteArray()
        val direct = Files.write(tempDir.resolve("direct.jar"), storedJar(entry to payload, "demo/" to byteArrayOf()))
        fun lookup(directory: String): ByteArray? {
            val library = storedJar(directory to byteArrayOf(), entry to payload)
            val nested = Files.write(tempDir.resolve("umbrella.jar"), storedJar("META-INF/jars/lib.jar" to library))
            return FabricToNeo262SdkContext.findClassBytesInJars(listOf(direct, nested), listOf(entry))
        }
        assertTrue(payload.contentEquals(lookup("demo/")))
        val failure = kotlin.test.assertFailsWith<IllegalArgumentException> { lookup("other/") }
        assertTrue("Duplicate SDK class $entry" in failure.message.orEmpty())
    }

    @Test
    fun `sdk classpath deduplicates nested jij reordered loom manifest but rejects changed entries`() {
        val marker = FabricToNeo262ContractsMarker::class.java
        val owner = marker.name.replace('.', '/')
        val classBytes = marker.getResourceAsStream("/$owner.class")!!.use { it.readBytes() }
        fun jarBytes(entries: Map<String, ByteArray>): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            java.util.jar.JarOutputStream(out).use { jos ->
                for ((name, data) in entries) {
                    jos.putNextEntry(java.util.jar.JarEntry(name))
                    jos.write(data)
                    jos.closeEntry()
                }
            }
            return out.toByteArray()
        }
        val mfA = (
            "Manifest-Version: 1.0\r\n" +
                "Fabric-Loom-Client-Only-Entries: a/ClientA.class;b/ClientB.class\r\n" +
                "Fabric-Loom-Split-Environment: true\r\n\r\n"
            ).toByteArray()
        val mfB = (
            "Manifest-Version: 1.0\r\n" +
                "Fabric-Loom-Client-Only-Entries: b/ClientB.class;\r\n a/ClientA.class\r\n" +
                "Fabric-Loom-Split-Environment: true\r\n\r\n"
            ).toByteArray()
        val mfDiff = (
            "Manifest-Version: 1.0\r\n" +
                "Fabric-Loom-Client-Only-Entries: a/ClientA.class\r\n" +
                "Fabric-Loom-Split-Environment: true\r\n\r\n"
            ).toByteArray()
        val direct = tempDir.resolve("mod-direct.jar").apply {
            Files.write(this, jarBytes(mapOf("$owner.class" to classBytes, "META-INF/MANIFEST.MF" to mfA)))
        }
        val umbrellaOk = tempDir.resolve("fabric-api.jar").apply {
            Files.write(this, jarBytes(mapOf("META-INF/jars/mod-direct.jar" to jarBytes(mapOf("$owner.class" to classBytes, "META-INF/MANIFEST.MF" to mfB)))))
        }
        val umbrellaBad = tempDir.resolve("fabric-api-bad.jar").apply {
            Files.write(this, jarBytes(mapOf("META-INF/jars/mod-direct.jar" to jarBytes(mapOf("$owner.class" to classBytes, "META-INF/MANIFEST.MF" to mfDiff)))))
        }
        val found = FabricToNeo262SdkContext.findClassBytesInJars(listOf(umbrellaOk, direct), listOf("$owner.class"))
        assertTrue(found != null && found.contentEquals(classBytes))
        val err = kotlin.test.assertFailsWith<IllegalArgumentException> {
            FabricToNeo262SdkContext.findClassBytesInJars(listOf(umbrellaBad, direct), listOf("$owner.class"))
        }
        assertTrue("Duplicate SDK class $owner.class" in err.message.orEmpty())
    }

    @Test
    fun `jvm classfile parser reads fields and methods from compiled bytecode`() {
        val bytes = FabricToNeo262ContractsMarker::class.java.getResourceAsStream(
            "/com/modporter/rules/fabric262toneoforge262/FabricToNeo262MigrationTest\$FabricToNeo262ContractsMarker.class"
        )!!.use { it.readBytes() }
        val members = FabricToNeo262SdkContext.parseJvmClassMembers(bytes)
        assertTrue(members.internalName.endsWith("FabricToNeo262ContractsMarker"))
        assertTrue(("sampleField" to "I") in members.fields)
        assertTrue(("sampleMethod" to "(Ljava/lang/String;)Z") in members.methods)
    }

    internal class FabricToNeo262ContractsMarker {
        @JvmField
        var sampleField: Int = 42
        fun sampleMethod(input: String): Boolean = input.isNotEmpty()
    }
}
