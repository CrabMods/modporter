package com.modporter.rules.fabric1171to1182

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.ServiceLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric1171MigrationTest {
    @TempDir lateinit var temp: Path
    private val project get() = temp.resolve("project")
    private val build get() = project.resolve("build.gradle")
    private val properties get() = project.resolve("gradle.properties")
    private val wrapper get() = project.resolve("gradle/wrapper/gradle-wrapper.properties")
    private val javaFile get() = project.resolve("src/main/java/example/Example.java")
    private val mod get() = project.resolve("src/main/resources/fabric.mod.json")
    private val pack get() = mod.resolveSibling("pack.mcmeta")
    private val provider = Fabric1171ToFabric1182RulePackProvider()
    private val sdk by lazy { fixturePair() }

    private fun Path.put(text: String) {
        parent.createDirectories()
        writeText(text.trimIndent() + "\n")
    }

    @BeforeEach fun prepare() {
        properties.put("""
            # minecraft_version=leave-alone
            minecraft_version=1.17.1
            yarn_mappings=1.17.1+build.1
            loader_version=0.12.0
            fabric_version=0.40.0+1.17.1
            untouched=1.17.1
        """)
        wrapper.put("distributionUrl=https\\://services.gradle.org/distributions/gradle-7.3-bin.zip")
        build.put("""
            plugins {
                id 'fabric-loom' version '0.10-SNAPSHOT'
                id 'maven-publish'
            }
            // sourceCompatibility = 16
            sourceCompatibility = JavaVersion.VERSION_16
            targetCompatibility = JavaVersion.VERSION_16
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.encoding = 'UTF-8'
                it.options.release = 16
            }
        """)
        mod.put("""
            { "schemaVersion":1, "id":"example", "version":"1.0.0", "description":"1.17.x",
              "depends":{"minecraft":"1.17.x","java":">=16","fabricloader":">=0.12.0","fabric":"*"} }
        """)
        pack.put("""{"pack":{"pack_format":7,"description":"format 7"},"other":{"pack_format":7}}""")
        javaFile.put("""
            package example;
            import net.minecraft.nbt.NbtCompound;
            import net.minecraft.world.World;
            import net.minecraft.world.gen.feature.Feature;
            import net.minecraft.client.MinecraftClient;
            class Example {
                String key() { return "readOld"; }
                NbtCompound next() { return new NbtCompound(); }
                String read() { return next().readOld(/* once */ key()); }
                int height(World world) { return world.floorOld(); }
                int feature(Feature f) { return f.countOld(); }
                void client(MinecraftClient mc) { mc.showOld(key()); }
                static class Local { String readOld(String value) { return value; } }
                String unrelated(Local next) { return next.readOld("readOld"); }
            }
        """)
    }

    private fun snapshot() = Files.walk(project).use { stream ->
        stream.filter { Files.isRegularFile(it) }.toList().associate { project.relativize(it) to it.readText() }
    }

    private fun run(preview: Boolean = false) = Pipeline(provider.passes { sdk }, dryRun = preview).run(project)

    private fun refused(rule: String, reason: String? = null) {
        val before = snapshot()
        val result = run()
        assertEquals(before, snapshot())
        assertEquals(0, result.totalChanges)
        assertEquals(1, result.totalErrors, result.toString())
        val refusal = result.passResults.last().refusals.single()
        assertEquals("fabric1171.$rule", refusal.ruleId, refusal.reason)
        if (reason != null) assertTrue(reason in refusal.reason, refusal.reason)
    }

    @Test fun rejectIndirectAndOutOfRootInputsBeforeStaging() {
        val outside = temp.resolve("outside")
        outside.writeText("sentinel")
        val edits = EditPlan(project, false)
        for (path in listOf(outside, project.resolve("../outside"), project.resolve("src/../build.gradle"))) {
            assertFailsWith<IllegalArgumentException> { edits.read(path) }
        }
        Files.createSymbolicLink(project.resolve("src/main/java/Alias.java"), outside)
        refused("loom")
        assertEquals("sentinel", outside.readText())
    }

    @Test fun staleSettingsAfterLastMoveRollBackEveryPlannedEdit() {
        val settings = project.resolve("settings.gradle")
        settings.put("rootProject.name = 'example'")
        val before = snapshot()
        val plan = twoEdits()
        plan.read(settings)
        assertFailsWith<IllegalArgumentException> {
            plan.publish { from, to ->
                install(from, to)
                if (to == mod) settings.writeText("include ':late'")
            }
        }
        assertEquals(before + (Path.of("settings.gradle") to "include ':late'"), snapshot())
    }

    @Test fun escapedMixinKeyCannotBypassResourcePreflight() {
        mod.writeText(mod.readText().replaceFirst("{", """{"m\u0069xins":["custom.json"],"""))
        refused("resources")
    }

    @Test fun arrowsInsideStringOrCommentCannotBindAClosureReceiver() {
        val comment = "// -> { it.options.release = 99 }"
        build.writeText(comment + "\n" + build.readText().replace("configureEach {", "configureEach { ->"))
        refused("loom")
        build.writeText(build.readText().replace("configureEach { ->", "configureEach {"))
        assertEquals(0, run().totalErrors)
        assertTrue(build.readText().startsWith(comment))
    }

    @Test fun rejectIndirectSdkLockBeforeReadingItsPayload() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.17.1-to-fabric-1.18.2"))
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), allowExperimental = true)
        val outside = temp.resolve("outside-lock.json")
        outside.writeText("not a lock")
        val dir = Files.createDirectory(temp.resolve("locks"))
        val link = Files.createSymbolicLink(dir.resolve("sdk.json"), outside)
        for (input in listOf(link, dir.resolve("../outside-lock.json"))) {
            val refusal = assertFailsWith<IllegalArgumentException> {
                com.modporter.registry.SdkPair.resolve(input, context)
            }
            assertEquals("Unsafe SDK lock path", refusal.message)
        }
        assertEquals("not a lock", outside.readText())
    }

    @Test fun validLockRejectsLinkedArtifactAndLinkedIntermediateDirectory() {
        val pair = lockedPair()
        val dir = pair.source.parent
        val lock = dir.resolve("sdk-lock.json")
        val original = lock.readText()
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate.parse("fabric@1.17.1"),
            PlatformCoordinate.parse("fabric@1.18.2")), allowExperimental = true)
        val outside = temp.resolve("external-sdk").createDirectories()
        val library = pair.targetClasspath.last()
        val copy = Files.copy(library, outside.resolve(library.fileName))
        val before = Files.readAllBytes(copy)
        Files.createSymbolicLink(dir.resolve("linked.jar"), copy)
        Files.createSymbolicLink(dir.resolve("indirect"), outside)
        for (alias in listOf("linked.jar", "indirect/" + library.fileName)) {
            lock.writeText(original.replace(library.fileName.toString(), alias))
            val error = assertFailsWith<IllegalArgumentException> { SdkPair.resolve(lock, context) }
            assertEquals("SDK artifact outside the lock directory", error.message)
            assertTrue(before.contentEquals(Files.readAllBytes(copy)))
        }
        lock.writeText(original)
        assertEquals(library, requireNotNull(SdkPair.resolve(lock, context)).targetClasspath.last())
    }

    @Test fun reportsRedactCredentialSegmentsAndUntrustedContextEvidence() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.17.1-to-fabric-1.18.2"))
        val facts = listOf("/private/sdk-canary", "/private/sdk-canary: loader=fabric", "src/../sdk-canary: minecraft=1.17.1",
            "C:\\private\\sdk-canary: loader=fabric", "src/main/resources/fabric.mod.json: loader=fabric")
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), sourceEvidence = facts, allowExperimental = true)
        val result = com.modporter.core.pipeline.PipelineResult(emptyList(), false, migrationContext = context)
        val markdown = temp.resolve("evidence.md")
        ReportGenerator().generate(result, markdown)
        assertTrue("sdk-canary" !in markdown.readText())
        assertEquals(facts.size - 1, markdown.readText().lines().count { it == "- Source evidence: [redacted]" })
        assertTrue(facts.last() in markdown.readText())
        for (segment in listOf("\$HOMEPATH", "\$HOME", "token=CANARY")) {
            val safe = com.modporter.report.publicPath(Path.of("src", segment, "Bad.java"))
            assertTrue(segment !in safe.toString() && safe.fileName.toString() == "Bad.java")
        }
    }

    @Test fun registrationRequiresExplicitExperimentalAndSdk() {
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate.parse("fabric@1.17.1"),
            PlatformCoordinate.parse("fabric@1.18.2"))
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        assertEquals(16, ctx.source.javaRelease)
        assertEquals(17, ctx.target.javaRelease)
        assertEquals(provider.javaClass, ServiceLoader.load(RulePackProvider::class.java).single { it.id == provider.id }.javaClass)
        assertFailsWith<IllegalArgumentException> { SdkPair.resolve(null, ctx) }
        val before = snapshot()
        val result = Pipeline(provider.create(ctx, PipelineOptions())).run(project)
        assertEquals(1, result.totalErrors)
        assertEquals(before, snapshot())
    }

    @Test fun previewThenApplyPreservesLexicalScopeAndEvaluation() {
        val before = snapshot()
        val preview = run(preview = true)
        assertEquals(0, preview.totalErrors, preview.toString())
        assertEquals(before, snapshot())
        val result = run()
        assertEquals(0, result.totalErrors, result.toString())
        assertEquals(6, result.totalChanges)
        assertEquals(preview.totalChanges, result.totalChanges)
        assertTrue(result.passResults.all { it.fallbacks.isEmpty() && it.skipped.isEmpty() })
        assertTrue("version '1.8.13'" in build.readText())
        assertTrue("// sourceCompatibility = 16" in build.readText())
        assertEquals(2, Regex("JavaVersion.VERSION_17").findAll(build.readText()).count())
        assertTrue("it.options.release = 17" in build.readText())
        assertTrue("gradle-8.10.2-bin.zip" in wrapper.readText())
        assertTrue("distributionSha256Sum=31c55713" in wrapper.readText())
        for (line in listOf("untouched=1.17.1", "minecraft_version=1.18.2", "yarn_mappings=1.18.2+build.4",
            "loader_version=0.16.10", "fabric_version=0.77.0+1.18.2", "# minecraft_version=leave-alone")) {
            assertTrue(line in properties.readText().lines(), line)
        }
        assertTrue(""""minecraft":">=1.18.2 <1.19"""" in mod.readText())
        assertTrue(""""java":">=17"""" in mod.readText())
        assertTrue(""""description":"1.17.x"""" in mod.readText())
        assertEquals("""{"pack":{"pack_format":8,"description":"format 7"},"other":{"pack_format":7}}""",
            pack.readText().trim())
        assertEquals(before.getValue(project.relativize(javaFile))
            .replace("next().readOld", "next().readNew")
            .replace("world.floorOld", "world.floorNew")
            .replace("f.countOld", "f.countNew")
            .replace("mc.showOld", "mc.showNew"), javaFile.readText())
    }

    @Test fun pairedLockBindsNamedGameAndExactCoordinates() {
        assertEquals("1.18.2+build.1", Fabric1171Sdk.load(lockedPair()).targetYarn)
        assertFailsWith<IllegalArgumentException> { Fabric1171Sdk.load(lockedPair(swap = true)) }
    }

    @Test fun everyLockedArchiveMustHaveAConfinedCompilerClasspath() {
        assertEquals("0.16.10", Fabric1171Sdk.load(lockedPair()).targetLoader)
        for (version in listOf("1.17.1", "1.18.2")) {
            for (name in listOf("game-$version.jar", "loader-$version.jar", "yarn-$version+build.1-v2.jar")) {
                val pair = lockedPair(manifestIn = name)
                val failure = assertFailsWith<IllegalArgumentException>(name) { Fabric1171Sdk.load(pair) }
                assertEquals("Unlocked SDK manifest class path", failure.message, name)
                val before = snapshot()
                val result = Pipeline(provider.passes { Fabric1171Sdk.load(pair) }).run(project)
                assertEquals("fabric1171.loom", result.passResults.last().refusals.single().ruleId)
                assertEquals(0, result.totalChanges)
                assertEquals(before, snapshot())
            }
        }
    }

    @Test fun compilerNamespaceIsConfinedAcrossBothEndpointsAndAllArchiveRoles() {
        val gameClass = "net/minecraft/item/ItemStack.class"
        for (version in listOf("1.17.1", "1.18.2")) {
            val game = "game-$version.jar"
            for (name in listOf(game, "loader-$version.jar", "yarn-$version+build.1-v2.jar")) {
                fun load(entry: String) = Fabric1171Sdk.load(lockedPair(extra = name to entry))
                for (alias in listOf("/$gameClass", "net//minecraft/item/ItemStack.class",
                    "net/./minecraft/item/ItemStack.class", "other/../$gameClass", "net\\minecraft\\Bad.class",
                    "META-INF/versions/16//$gameClass", "other//Bad.class")) {
                    val error = assertFailsWith<IllegalArgumentException>("$name $alias") { load(alias) }
                    assertEquals("Noncanonical SDK class entry", error.message)
                }
                for (release in listOf(16, 17, 21)) {
                    val entry = "META-INF/versions/$release/$gameClass"
                    val error = assertFailsWith<IllegalArgumentException>(name) { load(entry) }
                    assertEquals("Conflicting SDK owner $entry", error.message)
                }
                if (name == game) {
                    assertEquals("0.16.10", load(gameClass).targetLoader)
                } else {
                    val error = assertFailsWith<IllegalArgumentException>(name) { load(gameClass) }
                    assertEquals("Conflicting SDK owner $gameClass", error.message)
                }
                assertEquals("0.16.10", load("META-INF/versions/17/other/Helper.class").targetLoader)
            }
        }
    }

    private fun lockedPair(manifestIn: String? = null, swap: Boolean = false,
                           extra: Pair<String, String>? = null): SdkPair {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate.parse("fabric@1.17.1"),
            PlatformCoordinate.parse("fabric@1.18.2")), allowExperimental = true)
        val dir = temp.resolve("sdk").createDirectories()
        fun artifact(name: String, entries: Map<String, String>): String {
            val file = dir.resolve(name)
            JarOutputStream(Files.newOutputStream(file)).use { out ->
                if (name == manifestIn) {
                    out.putNextEntry(JarEntry("META-INF/MANIFEST.MF"))
                    out.write("Manifest-Version: 1.0\r\nClass-Path: unlisted.jar\r\n\r\n".toByteArray())
                    out.closeEntry()
                }
                val contents = if (extra != null && extra.first == name) entries + (extra.second to "fixture") else entries
                for ((path, value) in contents) {
                    out.putNextEntry(JarEntry(path))
                    out.write(value.toByteArray())
                    out.closeEntry()
                }
            }
            val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
            return """{"path":"$name","sha256":"$digest"}"""
        }
        fun game(version: String) = artifact("game-$version.jar", mapOf(
            "version.json" to """{"id":"$version"}""", "net/minecraft/world/World.class" to "fixture"))
        fun libs(version: String, loader: String): String {
            val yarn = artifact("yarn-$version+build.1-v2.jar", mapOf("mappings/mappings.tiny" to
                "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_1937\tnet/minecraft/world/World\n"))
            val platform = artifact("loader-$version.jar", mapOf("fabric.mod.json" to
                """{"id":"fabricloader","version":"$loader"}"""))
            return "[$yarn,$platform]"
        }
        if (manifestIn != null) artifact("unlisted.jar", mapOf("external/Extra.class" to "fixture"))
        val old = game("1.17.1")
        val target = game("1.18.2")
        val lock = dir.resolve("sdk-lock.json")
        lock.put("""
            {"schema":"modporter.sdk-pair.v1","route":"${context.route.id}",
             "source":${if (swap) target else old},"target":${if (swap) old else target},
             "sourceClasspath":${libs("1.17.1", "0.12.0")},"targetClasspath":${libs("1.18.2", "0.16.10")}}
        """)
        return requireNotNull(SdkPair.resolve(lock, context))
    }

    @Test fun exactRangeAndLiteralCoordinates() {
        mod.writeText(mod.readText().replace("1.17.x", "1.17.1"))
        properties.writeText(properties.readText().replace("\nminecraft_version=1.17.1\n", "\n"))
        build.writeText(build.readText().replace("\${project.minecraft_version}", "1.17.1"))
        val result = run()
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("com.mojang:minecraft:1.18.2" in build.readText())
        assertTrue(""""minecraft":"1.18.2"""" in mod.readText())
    }

    @Test fun refusesUnknownBuildLogicAndConflictingDeclarations() {
        val original = build.readText()
        for (bad in listOf(
            original.replace("id 'maven-publish'", "id 'unknown.plugin' version '1.0'"),
            original.replace("id 'maven-publish'", "alias(libs.plugins.loom)"),
            original.replace("dependencies {", "if (flag) { dependencies {"),
            original + "apply from: 'other.gradle'\n",
            original + "sourceCompatibility = 16\n",
            original.replace("project.yarn_mappings", "project.other"),
            original.replace("it.options.release = 16", "it.options.release = choose(16)"),
            original.replace("id 'fabric-loom'", "// id 'fabric-loom'"),
        )) {
            build.writeText(bad)
            refused("loom")
        }
        build.writeText(original)
        properties.writeText(properties.readText() + "minecraft_version=1.17.1\n")
        refused("loom", "Duplicate property")
    }

    @Test fun rejectsCatalogAndSettingsInjection() {
        project.resolve("settings.gradle").put("pluginManagement { plugins { id 'other' } }")
        refused("loom")
        project.resolve("settings.gradle").put("rootProject.name = 'example'")
        project.resolve("gradle/libs.versions.toml").put("[versions]")
        refused("loom", "libs.versions.toml")
    }

    @Test fun scopedGroovyTokensPreserveCommentsAndRejectForeignOwners() {
        val original = build.readText()
        val settings = project.resolve("settings.gradle")
        settings.put("""
            pluginManagement {
                repositories {
                    maven { url = 'https://maven.fabricmc.net/' }
                    gradlePluginPortal()
                }
            }
            rootProject.name = 'example'
        """)
        for (bad in listOf(
            original.replace("configureEach {", "configureEach { ->"),
            original.replace("it.options.release = 16", "other.options.release = 16"),
            original.replace("it.options.release = 16", "it.options.release.set(16 + 1)"),
            original.replace("id 'fabric-loom'", "id('fabric-loom' + suffix)"),
            original.replace("dependencies {", "java { dependencies { } }\ndependencies {")
        )) {
            build.writeText(bad)
            refused("loom")
        }
        build.writeText(original.replace("id 'fabric-loom'", "id('fabric-loom')")
            .replace("it.options.release = 16", "options.release.set(/* keep 16 */ 16)"))
        val result = run()
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("options.release.set(/* keep 16 */ 17)" in build.readText())
    }

    @Test fun ambiguousResourcesDoNotPublishBuildOrEarlierMetadata() {
        val original = mod.readText()
        for (bad in listOf(
            original.replace("1.17.x", ">=1.17"),
            original.replace("1.17.x", "1.18.2"),
            original.replace(""""minecraft":"1.17.x"""", """"minecraft":["1.17.1"]"""),
            original.replace(""""depends":""", """"mixins":["custom.json"],"depends":"""),
            original.replace(""""depends":""", """"dep\u0065nds":{},"depends":"""),
            "{"
        )) {
            mod.writeText(bad)
            refused("resources")
        }
        mod.writeText(original)
        pack.writeText(pack.readText().replace(":7", ":9"))
        refused("resources", "format 7")
    }

    @Test fun lateJavaRefusalLeavesEveryFileUntouchedAndClearsTransaction() {
        val original = javaFile.readText()
        val pipeline = Pipeline(provider.passes { sdk })
        for (bad in listOf(
            original.replace("world.floorOld()", "256 - world.floorOld()"),
            original.replace("class Example {", "class Example { static final int CAP = 256;")
                .replace("world.floorOld()", "CAP - world.floorOld()"),
            original.replace("world.floorOld()", "world.floorOld() < 0 ? -1 : 0"),
            original.replace("f.countOld()", "f.removed()"),
            original.replace("next().readOld", "missing.readOld"),
            original.replace("class Example", "@org.spongepowered.asm.mixin.Mixin(Example.class) class Example"),
            original.replace("class Example {", "class Example { net.minecraft.world.gen.chunk.ChunkGenerator terrain;"),
            original.replace("class Example {", "class Example { net.minecraft.util.math.noise.NoiseSampler noise;"),
            original.replace("class Example {", "class Example extends World { public int floorOld() { return 1; }"),
            original.replace("class Example {", "class Example { java.util.function.Function<String,String> ref = next()::readOld;"),
            original.replace("import net.minecraft.nbt.NbtCompound;", "import net.minecraft.nbt.*;"),
            original + "class Broken {"
        )) {
            javaFile.writeText(bad)
            val before = snapshot()
            val failure = pipeline.run(project)
            assertEquals(1, failure.totalErrors, bad)
            assertEquals("fabric1171.yarn", failure.passResults.last().refusals.single().ruleId)
            assertEquals(0, failure.totalChanges)
            assertEquals(before, snapshot())
        }
        javaFile.writeText(original)
        assertEquals(0, pipeline.run(project).totalErrors)
    }

    @Test fun rejectsConditionalCeilingsAndSplitOffsetsWithoutPublishing() {
        val original = javaFile.readText()
        for (expression in listOf("world.floorOld() < 1 ? 256 : 240", "world.floorOld() < 1 ? 240 : (128 + 128)",
            "128 - world.floorOld() + 128", "128 + (128 - world.floorOld())", "world.floorOld() - 32 - 32",
            "world.floorOld() - 128 - 128")) {
            javaFile.writeText(original.replace("world.floorOld()", expression))
            refused("yarn", "Fixed vertical bound")
        }
        javaFile.writeText(original.replace("world.floorOld()", "world.floorOld() < 1 ? 240 : 128"))
        assertEquals(0, run().totalErrors)
    }

    @Test fun normalizesSignedComparisonsInEitherOrderBeforePublication() {
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        fun comparison(body: String) = original.replace(signature, "boolean height(World world) { $body }")
        for (expression in listOf(
            "world.floorOld() - 128 < 128", "128 > world.floorOld() - 128",
            "world.floorOld() + 32 >= 32", "32 <= 32 + world.floorOld()",
            "128 - world.floorOld() > -128", "-128 < 128 - world.floorOld()",
            "-(world.floorOld() + 13) == -269", "world.floorOld() + 32 != -32",
            "world.floorOld() + 2147483640 < -2147483400",
            "(long) (world.floorOld() + 2147483640) + 7L < -2147483393L",
            "world.floorOld() + 9223372036854775800L < -9223372036854775560L",
            "world.floorOld() + 2147483392 < 17"
        )) {
            javaFile.writeText(comparison("return $expression;"))
            refused("yarn", "Fixed vertical bound")
        }
        javaFile.writeText(comparison("long h = 128 - world.floorOld(); return -128L < h;"))
        refused("yarn", "Fixed vertical bound")
        for (expression in listOf("128 - world.floorOld() < 127", "world.floorOld() - 128 < 126",
            "world.floorOld() + 2147483640L < -2147483400L")) {
            javaFile.writeText(comparison("return $expression;"))
            assertEquals(0, run(preview = true).totalErrors, expression)
        }
    }

    @Test fun orderedSplitsRespectOperandOrderCoefficientAndWidening() {
        val original = javaFile.readText()
        fun body(code: String) = javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $code }"))
        for (condition in listOf(
            "world.floorOld() + 32L > 31L", "31L < world.floorOld() + 32L",
            "world.floorOld() + 32 <= 31L", "31 >= world.floorOld() + 32",
            "32L - world.floorOld() < 33", "33 > 32 - world.floorOld()",
            "32 - world.floorOld() >= 33L", "33L <= 32L - world.floorOld()",
            "world.floorOld() + 17L > 400L", "12 - world.floorOld() >= 77",
            "(long) (32 - world.floorOld()) + 10 < 43L",
            "-(long) (32 - world.floorOld()) > -33L",
            "world.floorOld() + 2147483640 > -2147483402"
        )) {
            body("return $condition;")
            refused("yarn", "Fixed vertical bound")
        }
        for (condition in listOf("world.floorOld() + 32L >= 31L", "31L > world.floorOld() + 32L",
            "32 - world.floorOld() <= 33", "33L < 32 - world.floorOld()",
            "world.floorOld() + 32L == 31L", "world.floorOld() + 32L != 31L",
            "world.floorOld() + 2147483640L > -2147483402L",
            "world.floorOld() + 32 > Long.MAX_VALUE", "32 - world.floorOld() < Long.MIN_VALUE")) {
            body("return $condition;")
            assertEquals(0, run(preview = true).totalErrors, condition)
        }
    }

    @Test fun compoundUpdatesRefuseVerticalDataOnEitherSide() {
        val original = javaFile.readText()
        fun body(code: String) = javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $code return h > -128; }"))
        for (update in listOf("int h = 128; h -= world.floorOld();", "int h = world.floorOld(); h += 1;",
            "int h = 3; long y = world.floorOld(); h ^= (y + 2);")) {
            body(update)
            refused("yarn", "Unresolved vertical bound")
        }
        body("int h = 128; h -= 3;")
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun boxedVerticalAliasesCannotEscapeCompoundUpdates() {
        val original = javaFile.readText()
        fun body(code: String) = javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $code return h > 31L; }"))
        for (alias in listOf("Integer y = world.floorOld();", "Long y = (long) world.floorOld();",
            "Short y = world.shortOld();", "Byte y = world.byteOld();",
            "Integer y; y = world.floorOld();")) {
            body("$alias long h = 32L; h += y;")
            refused("yarn", "Unresolved vertical bound")
        }
        body("Long h = (long) world.floorOld(); h += 32L;")
        refused("yarn", "Unresolved vertical bound")
        body("Integer y = 3; long h = 32L; h += y;")
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun explicitUnboxingCannotHideVerticalCompoundUpdates() {
        val original = javaFile.readText()
        fun body(alias: String, operand: String) = javaFile.writeText(original.replace(
            "int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $alias long h = 32L; h += $operand; return h > 31L; }"))
        for ((alias, operand) in listOf(
            "Integer y = world.floorOld();" to "y.intValue()",
            "Short y = world.shortOld();" to "y.shortValue()",
            "Byte y = world.byteOld();" to "y.byteValue()",
            "Long y = (long) world.floorOld();" to "y.longValue()",
            "Integer y; y = world.floorOld();" to "y.longValue()",
            "Number y = Integer.valueOf(world.floorOld());" to "y.intValue()",
            "Integer y = world.floorOld();" to "((Number) y).longValue()",
            "" to "((Integer) world.floorOld()).intValue()",
            "" to "Long.valueOf(world.floorOld()).longValue()",
            "" to "Integer.valueOf(world.floorOld())",
            "" to "Integer.valueOf(world.floorOld()).byteValue()"
        )) {
            body(alias, operand)
            refused("yarn", "Unresolved vertical bound")
        }
        body("Integer y = Integer.valueOf(3);", "y.intValue()")
        assertEquals(0, run(preview = true).totalErrors)
        body("class LocalBox { Integer valueOf(int n) { return 3; } }",
            "new LocalBox().valueOf(world.floorOld()).intValue()")
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun referenceAliasesCannotHideVerticalCompoundUpdates() {
        val original = javaFile.readText()
        fun body(alias: String) = javaFile.writeText(original.replace(
            "int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $alias long h = 32L; h += ((Integer) y).intValue(); return h > 31L; }"))
        for (type in listOf("Object", "Comparable<?>", "java.io.Serializable", "Number", "var")) {
            body("$type y = Integer.valueOf(world.floorOld());")
            refused("yarn", "Unresolved vertical bound")
            body("$type y = Integer.valueOf(3);")
            assertEquals(0, run(preview = true).totalErrors, type)
        }
        body("Object y; y = world.floorOld();")
        refused("yarn", "Unresolved vertical bound")
        body("var y = (Object) (Comparable<?>) Integer.valueOf(world.floorOld());")
        refused("yarn", "Unresolved vertical bound")
    }

    @Test fun referenceDefinitionsRetainVerticalReadsAnywhereInTheValue() {
        val original = javaFile.readText()
        fun body(alias: String) = javaFile.writeText(original.replace(
            "int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $alias long h = 32L; h += ((Integer) y).intValue(); return h > 31L; }"))
        for (value in listOf(
            "world == null ? Integer.valueOf(3) : (Object) Integer.valueOf(world.floorOld())",
            "world.floorOld() > 12 ? (Object) 3 : (Object) 4",
            "switch (world == null ? 1 : 2) { case 1 -> 3; default -> { yield (Object) world.floorOld(); } }",
            "(Object) java.util.Objects.requireNonNull(Integer.valueOf(world.floorOld()))",
            "Math.abs(world.floorOld())"
        )) {
            for (definition in listOf("Object y = $value;", "Object y; y = $value;")) {
                body(definition)
                refused("yarn", "Unresolved vertical bound")
                body(definition.replace("world.floorOld()", "7"))
                assertEquals(0, run(preview = true).totalErrors, definition)
            }
        }
    }

    @Test fun verticalReadsSurviveWrappersAtThePointOfConsumption() {
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        val boxed = "Object y = world == null ? Integer.valueOf(3) : (Object) Integer.valueOf(world.floorOld());"
        for ((definition, operand) in listOf(
            boxed to "((Integer) java.util.Objects.requireNonNull(y)).intValue()",
            boxed to "((Number) (Object) (java.util.Objects.requireNonNull((Object) (y)))).longValue()",
            boxed to "((Integer) (world == null ? (Object) 3 : java.util.Objects.requireNonNull(y)))",
            "Integer y = world.floorOld();" to "java.util.Objects.requireNonNull(y).intValue()",
            "Integer y = world.floorOld();" to "java.util.Objects.requireNonNull(java.util.Objects.requireNonNull(y))",
            "class Box { int pass(int n) { return n; } }" to "new Box().pass(world.floorOld())"
        )) {
            val code = "boolean height(World world) { $definition long h = 32L; h += $operand; return h > 31L; }"
            javaFile.writeText(original.replace(signature, code))
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(original.replace(signature, code.replace("world.floorOld()", "7")))
            assertEquals(0, run(preview = true).totalErrors, code)
        }
    }

    @Test fun wrappedComparisonsRequireProofEvenWithoutACompoundUpdate() {
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        for (term in listOf(
            "java.util.Objects.requireNonNull(y).intValue()",
            "((Integer) java.util.Objects.requireNonNull((Object) y)).longValue()",
            "new Box().pass(y)"
        )) {
            val code = """
                boolean height(World world) {
                    class Box { int pass(Integer n) { return n; } }
                    Integer y = world.floorOld();
                    return $term + 32L > 31L;
                }
            """.trimIndent()
            javaFile.writeText(original.replace(signature, code))
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(original.replace(signature, code.replace("world.floorOld()", "7")))
            assertEquals(0, run(preview = true).totalErrors, term)
        }
    }

    @Test fun loopCarriedVerticalDefinitionsReachEarlierReadsBeforePublication() {
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        for (body in listOf(
            """
                Object y = Integer.valueOf(0);
                long h = 32L;
                for (int i = 0; i < 2; i++) {
                    h += ((Integer) y).intValue();
                    y = Integer.valueOf(world.floorOld());
                }
                return h > 31L;
            """,
            """
                Object a = 1, b = 2, c = 3;
                long h = 32L;
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 2; j++) {
                        Object y = java.util.Objects.requireNonNull(a);
                        h += ((Number) y).longValue();
                        a = b;
                        b = (Object) c;
                        c = j == 0 ? a : (Object) Integer.valueOf(world.floorOld());
                    }
                }
                return h > 31L;
            """,
            """
                Integer y = 3;
                long h = 32L;
                int i = 0;
                do {
                    h += java.util.Objects.requireNonNull(y);
                    y = world.floorOld();
                } while (++i < 2);
                return h > 31L;
            """
        )) {
            val code = "boolean height(World world) { $body }"
            javaFile.writeText(original.replace(signature, code))
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(original.replace(signature, code.replace("world.floorOld()", "7")))
            assertEquals(0, run(preview = true).totalErrors, body)
        }
    }

    private fun checkVerticalFlows(
        vararg bodies: String, returnType: String = "boolean", sourceCall: String = "world.floorOld()"
    ) {
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        for (body in bodies) {
            val code = "$returnType height(World world) { $body }"
            assertTrue(sourceCall in code, body)
            javaFile.writeText(original.replace(signature, code))
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(original.replace(signature, code.replace(sourceCall, "7")))
            val control = run(preview = true)
            assertEquals(0, control.totalErrors, "$body\n$control")
        }
    }

    @Test fun arrayWritesPrimitiveReadsAndLoopCarriedBindingsCannotHideBounds() {
        checkVerticalFlows(
            """
                Integer[] a = new Integer[1];
                a[0] = world.floorOld();
                long h = 32L;
                h += a[0];
                return h > 31L;
            """,
            """
                int[] a = { world.floorOld() };
                return a[0] + 32L > 31L;
            """,
            """
                Integer y = 0;
                long h = 32L;
                for (Integer v : new Integer[]{world.floorOld(), 7}) {
                    h += y;
                    y = v;
                }
                return h > 31L;
            """
        )
    }

    @Test fun descendantReadsRequireProofOnEitherSideOfAnOperator() {
        checkVerticalFlows(
            "int[][] a = new int[1][1]; (a[0])[0] = world.floorOld(); return 31L < 32L + a[0][0];",
            "int[] a = { world.floorOld() }; return -1 < a[0];",
            "int[] a = { world.floorOld() }; return -a[0] < 1;",
            "int[] a = { world.floorOld() }; return (long) a[0] + 32L > 31L;",
            "Integer[] a = { world.floorOld() }; return a[0].longValue() + 32L > 31L;",
            "int[] a = { world.floorOld() }; a[0] += 32; return a[0] > 31;",
            "int[][] a = new int[1][1]; int[] row = a[0]; row[0] = world.floorOld(); return a[0][0] > -1;"
        )
    }

    @Test fun mutationsReachTheirStorageAndCallbackBindings() {
        val list = "java.util.List<Integer> a = new java.util.ArrayList<>();"
        checkVerticalFlows(
            "$list a.add(world.floorOld()); long h = 32L; for (Integer v : a) h += v; return h > 31L;",
            "$list a.add(3); a.set(0, world.floorOld()); return a.get(0) + 32L > 31L;",
            "$list var b = a; b.add(world.floorOld()); return a.get(0) > -1;",
            "$list a.add(world.floorOld()); return a.stream().anyMatch(v -> v + 32L > 31L);",
            "$list a.add(world.floorOld()); long[] h = {32L}; a.forEach(v -> h[0] += v); return h[0] > 31L;",
            """
                $list
                java.util.function.Predicate<Integer> test = v -> v + 32L > 31L;
                var predicate = test;
                a.add(world.floorOld());
                return a.stream().anyMatch(predicate);
            """,
            """
                var rows = java.util.List.of(new java.util.ArrayList<Integer>());
                rows.get(0).add(world.floorOld());
                return rows.get(0).get(0) > -1;
            """,
            """
                var map = new java.util.HashMap<String, Integer>();
                map.put("y", world.floorOld());
                return map.get("y") + 32L > 31L;
            """,
            """
                class Box { int value; void store(int n) { value = n; } int read() { return value; } }
                Box box = new Box();
                box.store(world.floorOld());
                return box.read() + 32L > 31L;
            """,
            "int[] a = new int[1]; java.util.Arrays.fill(a, 0, 1, world.floorOld()); return a[0] > -1;",
            """
                int[] src = { world.floorOld() }, a = new int[1];
                System.arraycopy(src, 0, a, 0, 1);
                return a[0] + 32L > 31L;
            """
        )
    }

    @Test fun writesReachBackingArraysThroughReferenceViewsInEitherDirection() {
        checkVerticalFlows(
            """
                Integer[] a = {7};
                var view = java.util.Arrays.asList(a);
                view.set(0, world.floorOld());
                return a[0] + 32L > 31L;
            """,
            """
                Integer[] a = {7};
                var list = java.util.Arrays.asList(a);
                java.util.List<Integer> view;
                view = java.util.Collections.synchronizedList(java.util.Objects.requireNonNull(list.subList(0, 1)));
                view.set(0, world.floorOld());
                return a[0] + 32L > 31L;
            """,
            """
                Integer[] a = {7};
                var view = java.util.Arrays.asList(a);
                a[0] = world.floorOld();
                return view.get(0) + 32L > 31L;
            """,
            """
                class Box { Integer[] data; Box(Integer[] a) { data = a; } void put(int n) { data[0] = n; } }
                Integer[] a = {7};
                var view = new Box((Integer[]) (Object) a);
                view.put(world.floorOld());
                return a[0] + 32L > 31L;
            """
        )
    }

    @Test fun anyVerticalArgumentReachesReferenceArgumentsReceiversAndBackingStorage() {
        checkVerticalFlows(
            """
                Integer[] a = {7};
                var view = java.util.Arrays.asList(a);
                java.util.Collections.replaceAll(view, 7, world.floorOld());
                return a[0] + 32L > 31L;
            """,
            """
                class Writer {
                    static void containsAll(int n, Integer[] first, java.util.List<Integer> last) {
                        first[0] = n;
                        last.set(0, n);
                    }
                }
                Integer[] a = {7}, b = {7};
                var view = java.util.Arrays.asList(a);
                Writer.containsAll(Math.max(3, world.floorOld()), b, java.util.Collections.synchronizedList(view));
                return a[0] + 32L > 31L;
            """,
            """
                class Writer { void copy(Integer[] a, int n, Integer[] b) { a[0] = b[0] = n; } }
                Integer[] a = {7}, b = {7};
                var view = java.util.Arrays.asList(a);
                new Writer().copy(a, world.floorOld(), b);
                return view.get(0) + 32L > 31L;
            """,
            """
                class Writer { int n; void copy(Integer[] a, int v) { n = a[0] = v; } int read() { return n; } }
                var writer = new Writer();
                var alias = writer;
                alias.copy(new Integer[1], world.floorOld());
                return writer.read() + 32L > 31L;
            """
        )
    }

    @Test fun verticalReceiversWriteThroughDestinationArgumentsAndTheirAliases() {
        checkVerticalFlows(
            """
                var a = java.util.List.of(world.floorOld());
                Integer[] out = {7};
                a.toArray(out);
                return out[0] + 32L > 31L;
            """,
            """
                class Writer {
                    int n;
                    void writeInto(Integer[] out) { out[0] = n; }
                }
                var writer = new Writer();
                var receiver = writer;
                writer.n = world.floorOld();
                Integer[] out = {7};
                var destination = out;
                receiver.writeInto(destination);
                return out[0] + 32L > 31L;
            """
        )
    }

    @Test fun storesExposeTheOriginalReferenceToLaterWrites() {
        val source = "var a = java.util.List.of(world.floorOld()); Integer[] out = {7};"
        val bound = "return out[0] + 32L > 31L;"
        checkVerticalFlows(
            """
                var a = java.util.List.of(world.floorOld());
                Integer[] out = {7};
                Integer[][] slots = new Integer[1][];
                slots[0] = out;
                a.toArray(slots[0]);
                return out[0] + 32L > 31L;
            """,
            """
                $source
                Integer[][][] slots = new Integer[1][1][];
                int i = 0, j = 0;
                slots[i][j] = out;
                a.toArray(slots[i][j]);
                $bound
            """,
            "$source var slots = new Integer[][]{out}; a.toArray(slots[0]); $bound",
            """
                class Box { Integer[] data; void copy(java.util.List<Integer> src) { src.toArray(data); } }
                $source
                var box = new Box();
                box.data = out;
                box.copy(a);
                $bound
            """,
            """
                $source
                var slots = new java.util.ArrayList<Integer[]>();
                slots.add(out);
                a.toArray(slots.get(0));
                $bound
            """,
            """
                $source
                var slots = new java.util.HashMap<String, Integer[]>();
                slots.put("key", out);
                a.toArray(slots.get("key"));
                $bound
            """,
            """
                Integer[] out = {7};
                Integer[][] slots = new Integer[1][];
                slots[0] = out;
                out[0] = world.floorOld();
                return slots[0][0] + 32L > 31L;
            """
        )
    }

    @Test fun callbackResultsExposeCapturedStorageAcrossScopes() {
        val source = "var a = java.util.List.of(world.floorOld()); Integer[] out = {7};"
        val supplier = "java.util.function.Supplier<Integer[]>"
        val read = "class Reader { boolean check() { return out[0] + 32L > 31L; } } return new Reader().check();"
        checkVerticalFlows(
            "$source $supplier s = () -> out; a.toArray(s.get()); return out[0] + 32L > 31L;",
            """
                $source
                var slots = new java.util.HashMap<String, Integer[]>();
                a.toArray(slots.computeIfAbsent("k", k -> out));
                long h = 32L;
                h += out[0];
                return true;
            """,
            "$source $supplier s = () -> { var result = out; return result; }; a.toArray(s.get()); $read",
            """
                $source
                class Source { Integer[] data() { return out; } }
                $supplier s = new Source()::data;
                a.toArray(s.get());
                $read
            """,
            """
                $source
                $supplier s = new $supplier() { public Integer[] get() { return out; } };
                a.toArray(s.get());
                $read
            """,
            """
                $source
                class Source implements $supplier { public Integer[] get() { return out; } }
                $supplier s = new Source();
                a.toArray(s.get());
                $read
            """,
            """
                $source
                var slots = new java.util.HashMap<String, Integer[]>();
                slots.computeIfAbsent("k", k -> out);
                a.toArray(slots.get("k"));
                $read
            """,
            """
                $source
                java.util.function.Consumer<java.util.List<Integer>> copy = values -> values.toArray(out);
                copy.accept(a);
                $read
            """
        )
    }

    @Test fun virtualStorageHelpersExposeAnonymousAndNamedOverrides() {
        val supplier = "java.util.function.Supplier<Integer[]>"
        val read = "return out[0] + 32L > 31L;"
        fun copy(statement: String, instance: String) = """
            Integer[] out = {7};
            class Base {
                Integer[] getOut() { return new Integer[1]; }
                void copy() { $statement }
            }
            $instance
            $read
        """
        val reference = "$supplier s = this::getOut; java.util.List.of(world.floorOld()).toArray(s.get());"
        val named = """
            class Sink extends Base { @Override Integer[] getOut() { return out; } }
            new Sink().copy();
        """
        checkVerticalFlows(
            copy(reference, "new Base() { @Override Integer[] getOut() { return out; } }.copy();"),
            copy(reference, named),
            copy("$supplier s = () -> getOut(); java.util.List.of(world.floorOld()).toArray(s.get());", named),
            copy("java.util.List.of(world.floorOld()).toArray(getOut());", named)
        )
    }

    @Test fun interfaceDispatchFindsStorageInheritedFromANonImplementingParent() {
        val original = javaFile.readText()
        val body = """
            Integer[] out = {7};
            interface Access { Integer[] getOut(); }
            class Parent { public Integer[] getOut() { return out; } }
            class Sink extends Parent implements Access {}
            class Copier {
                static void copy(Access a, World w) {
                    java.util.List.of(w.floorOld()).toArray(a.getOut());
                }
            }
            Copier.copy(new Sink(), world);
            return out[0] + 32L > 31L;
        """
        checkVerticalFlows(body, sourceCall = "w.floorOld()")
        val separate = body.replace("return out;", "return new Integer[1];")
        javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $separate }"))
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
    }

    @Test fun unrelatedSameSignatureDoesNotExposeStorage() {
        javaFile.writeText(javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world) {
                Integer[] out = {7};
                class Other { Integer[] getOut() { return out; } }
                class Base {
                    Integer[] getOut() { return new Integer[1]; }
                    void copy() {
                        java.util.function.Supplier<Integer[]> s = this::getOut;
                        java.util.List.of(world.floorOld()).toArray(s.get());
                    }
                }
                new Base().copy();
                return out[0] + 32L > 31L;
            }
        """.trimIndent()))
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
    }

    private val forwardCall = """
        class Forward {
            static void call(Object f, int x) {
                ((java.util.function.IntConsumer) f).accept(x);
            }
        }
    """
    private val forward = "$forwardCall long[] h = {32L};"

    @Test fun invokedHelpersBindVerticalArgumentsToSourceParameters() {
        val methods = """
            Object get() {
                return (java.util.function.IntConsumer) v -> { long n = 32L; n += v; };
            }
            void send(int x) { Forward.call(get(), x); }
        """
        val box = "$forwardCall class Box { $methods }"
        // checkVerticalFlows also reruns each case with 7 in place of every height read.
        checkVerticalFlows(
            "$box new Box().send(world.floorOld()); return true;",
            """
                $box
                class Relay {
                    void run(java.util.function.IntConsumer action) {
                        action.accept(world.floorOld());
                    }
                }
                new Relay().run(new Box()::send);
                return true;
            """,
            """
                $box
                class Relay {
                    void run(Object target) {
                        if (target instanceof java.util.function.IntConsumer c) c.accept(world.floorOld());
                    }
                }
                Relay relay = new Relay();
                relay.run((java.util.function.IntConsumer) v -> {});
                relay.run((java.util.function.IntConsumer) new Box()::send);
                return true;
            """,
            """
                $box
                class Relay {
                    static void pass(Box box, int ignored, int x) { box.send(x); }
                }
                Relay.pass(new Box(), world.floorOld(), world.floorOld());
                return true;
            """,
            """
                $box
                class Relay { Relay(int x) { new Box().send(x); } }
                new Relay(world.floorOld());
                return true;
            """,
            """
                $forwardCall
                class Base { void send(int x) {} }
                class Box extends Base { $methods }
                Base target = new Box();
                target.send(world.floorOld());
                return true;
            """
        )
    }

    @Test fun erasedAndInlineCallbacksReceiveVerticalArguments() {
        val lambda = "(java.util.function.IntConsumer) (v -> h[0] += v)"
        val anonymous = "new java.util.function.IntConsumer() { public void accept(int v) { h[0] += v; } }"
        val call = "Forward.call(alias, world.floorOld()); return true;"
        checkVerticalFlows(
            "$forward Object alias = $lambda; $call",
            "$forward Object alias; alias = $lambda; $call",
            "$forward var f = (Object) $lambda; Object alias = f; $call",
            "$forward Object alias = $anonymous; $call",
            "$forward Forward.call((Object) $lambda, world.floorOld()); return true;",
            "$forward Forward.call($anonymous, world.floorOld()); return true;",
            """
                $forward
                class Sink { void take(int v) { h[0] += v; } }
                Object alias = (java.util.function.IntConsumer) new Sink()::take;
                $call
            """,
            """
                $forward
                Object[] callbacks = new Object[1];
                callbacks[0] = $lambda;
                Object alias = callbacks[0];
                $call
            """
        )
    }

    @Test fun factoryResultsRetainNestedExecutableParametersAfterErasure() {
        val consumer = "java.util.function.IntConsumer"
        val factory = "java.util.function.Supplier<$consumer>"
        val call = "Object alias = make.get(); Forward.call(alias, world.floorOld()); return true;"
        val sink = "class Sink { void take(int v) { h[0] += v; } }"
        checkVerticalFlows(
            "$forward $factory make = () -> v -> h[0] += v; $call",
            "$forward $sink $factory make = () -> new Sink()::take; $call",
            """
                $forward
                $factory make = () -> new $consumer() { public void accept(int v) { h[0] += v; } };
                $call
            """,
            """
                $forward
                class Sink implements $consumer { public void accept(int v) { h[0] += v; } }
                $factory make = Sink::new;
                $call
            """,
            """
                $forward
                class Factory { $consumer create() { return v -> { long local = 32L; local += v; }; } }
                $factory make = new Factory()::create;
                $call
            """,
            """
                $forward
                class Base implements $consumer { public void accept(int v) { long local = 32L; local += v; } }
                class Sink extends Base {}
                $factory make = () -> new Sink();
                $call
            """,
            """
                $forward
                $factory make = new $factory() {
                    public $consumer get() { return v -> h[0] += v; }
                };
                $call
            """,
            """
                $forward
                class Factory implements $factory {
                    final $consumer stored = v -> h[0] += v;
                    public $consumer get() { return stored; }
                }
                $factory make = new Factory();
                $call
            """,
            """
                $forward
                $sink
                java.util.function.Supplier<$factory> outer = () -> () -> new Sink()::take;
                var make = outer.get();
                $call
            """
        )
    }

    @Test fun sourceFactoryCallsReachNestedCallbacksThroughStaticAndVirtualDispatch() {
        val factory = "java.util.function.Supplier<java.util.function.IntConsumer>"
        val body = "return () -> v -> { long n = 32L; n += v; };"
        val call = "Object alias = make.get(); Forward.call(alias, world.floorOld()); return true;"
        checkVerticalFlows(
            """
                $forward
                class Factory { static $factory build() { $body } }
                var make = Factory.build();
                $call
            """,
            """
                $forward
                class Factory {
                    static $factory build() { return nested(); }
                    static $factory nested() { $body }
                }
                var make = Factory.build();
                $call
            """,
            """
                $forward
                class Base {
                    $factory build() { return () -> v -> {}; }
                    boolean run() { var make = build(); $call }
                }
                class Factory extends Base { @Override $factory build() { $body } }
                return new Factory().run();
            """,
            """
                $forward
                class Base {
                    $factory build() { return nested(); }
                    $factory nested() { return () -> v -> {}; }
                    boolean run() { var make = build(); $call }
                }
                class Factory extends Base { @Override $factory nested() { $body } }
                return new Factory().run();
            """
        )
    }

    @Test fun inlineFactoryReceiversRetainCallbacksAcrossMultipleCalls() {
        val factory = "java.util.function.Supplier<java.util.function.IntConsumer>"
        val sink = "v -> { long n = 32L; n += v; }"
        val call = "Forward.call(alias, world.floorOld()); return true;"
        checkVerticalFlows(
            """
                $forward
                class Factory { static $factory build() { return () -> $sink; } }
                Object alias = Factory.build().get();
                $call
            """,
            """
                $forward
                interface Stage { $factory b(); }
                class Factory { static Stage a() { return () -> () -> $sink; } }
                Object alias = Factory.a().b().get();
                $call
            """
        )
    }

    @Test fun sourceFactoriesRetainCallbacksThroughInlineAndBoundWrappers() {
        val consumer = "java.util.function.IntConsumer"
        val sink = "v -> { long n = 32L; n += v; }"
        val call = "Forward.call(alias, world.floorOld()); return true;"
        val holderFactory = """
            class Factory {
                static class Holder<T> {
                    final T value;
                    Holder(T value) { this.value = value; }
                    T get() { return value; }
                }
                static Holder<$consumer> build() { return new Holder<>($sink); }
            }
        """
        checkVerticalFlows(
            """
                $forward
                class Factory {
                    static java.util.Optional<$consumer> build() { return java.util.Optional.of($sink); }
                }
                Object alias = Factory.build().get();
                $call
            """,
            """
                $forward
                class Factory {
                    static java.util.List<$consumer> build() { return java.util.List.of($sink); }
                }
                Object alias = Factory.build().get(0);
                $call
            """,
            "$forward $holderFactory Object alias = Factory.build().get(); $call",
            "$forward $holderFactory var box = Factory.build(); Object alias = box.get(); $call"
        )
    }

    @Test fun directWrapperFieldsRetainCallbacksAfterErasure() {
        val consumer = "java.util.function.IntConsumer"
        val sink = "v -> { long n = 32L; n += v; }"
        val call = "Forward.call(alias, world.floorOld()); return true;"
        // Keep the lambda out of the field initializer so only its producer exposes it.
        javaFile.writeText(javaFile.readText().replace("class Example {", """
            class Example {
                static class Holder<T> {
                    final T value;
                    Holder(T value) { this.value = value; }
                }
                static class Factory {
                    static Holder<$consumer> build() { return new Holder<>($sink); }
                }
                static class StaticHolder extends Holder<$consumer> {
                    StaticHolder() { super($sink); }
                }
        """.trimIndent()))
        checkVerticalFlows(
            "$forwardCall Object alias = Factory.build().value; $call",
            "$forwardCall Holder<$consumer> h = Factory.build(); Object alias = h.value; $call",
            "$forwardCall Object alias = new StaticHolder().value; $call",
            "$forwardCall StaticHolder h = new StaticHolder(); Object alias = h.value; $call"
        )
    }

    @Test fun factoriesRetainInheritedCallbacksThroughWrapperConstructors() {
        val original = javaFile.readText()
        val consumer = "java.util.function.IntConsumer"
        val call = "Forward.call(alias, world.floorOld()); return true;"
        fun checkFactory(build: String, access: String) {
            javaFile.writeText(original.replace("class Example {", """
                class Example {
                    static class Holder<T> {
                        final T value;
                        Holder(T value) { this.value = value; }
                    }
                    static class StaticHolder extends Holder<$consumer> {
                        StaticHolder() { super(v -> { long n = 32L; n += v; }); }
                    }
                    static class Factory { $build }
            """.trimIndent()))
            checkVerticalFlows("$forwardCall $access $call")
        }
        checkFactory(
            "static Holder<$consumer> build() { return new StaticHolder(); }",
            "Object alias = Factory.build().value;"
        )
        checkFactory(
            """
                static class A {
                    final Holder<$consumer> b;
                    A(Holder<$consumer> b) { this.b = b; }
                }
                static A build() { return new A(new StaticHolder()); }
            """,
            "Factory.A a = Factory.build(); Object alias = a.b.value;"
        )
    }

    @Test fun erasedBuilderRetainsItsInheritedIntConsumerCallback() {
        javaFile.writeText(javaFile.readText().replace("class Example {", """
            class Example {
                static class Sink implements java.util.stream.IntStream.Builder {
                    public void accept(int v) { long n = 32L; n += v; }
                    public java.util.stream.IntStream build() { return null; }
                }
                static class Parent {
                    public void accept(int v) { long n = 32L; n += v; }
                }
                static class Inherited extends Parent implements java.util.stream.IntStream.Builder {
                    public java.util.stream.IntStream build() { return null; }
                }
        """.trimIndent()))
        val call = "Forward.call(alias, world.floorOld()); return true;"
        checkVerticalFlows(
            "$forwardCall Object alias = new Sink(); $call",
            "$forwardCall Object alias = new Inherited(); $call",
            """
                $forwardCall
                Object alias = new java.util.stream.IntStream.Builder() {
                    public void accept(int v) { long n = 32L; n += v; }
                    public java.util.stream.IntStream build() { return null; }
                };
                $call
            """
        )
    }

    @Test fun pureWrapperFieldsDoNotGuardUnrelatedArithmetic() {
        javaFile.writeText(javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            static class Plain {
                final Object value = new Object();
                static Plain build() { return new Plain(); }
                static Plain build(int ignored) { return new Plain(); }
                static Object unused() { return null; }
            }
            static void consume(Object value, int y) {}
            boolean height(World world) {
                Object first = Plain.build().value;
                Object second = new Plain().value;
                Object third = Plain.build(0).value;
                consume(first, world.floorOld());
                consume(second, world.floorOld());
                consume(third, world.floorOld());
                long n = 32L;
                n += 1;
                return true;
            }
        """.trimIndent()))
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
    }

    @Test fun explicitSuperInitDoesNotReachTheWrapperOverride() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            static class Base { void init() {} }
            static class Plain extends Base {
                final Object value = new Object();
                Plain() { super.init(); }
                @Override void init() { unused(); }
                static Object unused() { return null; }
                static Plain build(int ignored) { return new Plain(); }
            }
            static void consume(Object value, int y) {}
            boolean height(World world) {
                Object third = Plain.build(0).value;
                consume(third, world.floorOld());
                long n = 32L;
                n += 1;
                return true;
            }
        """.trimIndent())
        javaFile.writeText(code)
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
        javaFile.writeText(code.replace("super.init();", "this.init();"))
        refused("yarn", "Unresolved vertical bound")
    }

    @Test fun superCallsAndReferencesBindOnlyTheSelectedBody() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world) {
                $forwardCall
                class Base { void take(int v) {} }
                class Outer extends Base {
                    @Override void take(int v) { long n = 32L; n += v; }
                    void run() {
                        super.take(world.floorOld());
                        Forward.call((java.util.function.IntConsumer) super::take, world.floorOld());
                    }
                    class Inner {
                        void run() {
                            Outer.super.take(world.floorOld());
                            Forward.call((java.util.function.IntConsumer) Outer.super::take, world.floorOld());
                        }
                    }
                }
                Outer outer = new Outer();
                outer.run();
                outer.new Inner().run();
                return true;
            }
        """.trimIndent())
        javaFile.writeText(code)
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
        javaFile.writeText(code.replace("Outer.super::take", "Outer.this::take"))
        refused("yarn", "Unresolved vertical bound")
    }

    @Test fun forwardedSamUsesItsReceiverEvenWhenTheOverrideHasTheSamSignature() {
        val consumer = "java.util.function.IntConsumer"
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        val patternForward = """
            class Forward {
                static void call(Object target, int x) {
                    if (target instanceof $consumer c) c.accept(x);
                    long independent = 32L;
                    independent += 1;
                }
            }
        """
        fun body(forwarder: String, call: String) = samOverride(call, forwarder)
        for (forwarder in listOf(forwardCall, patternForward)) {
            val safe = body(forwarder, "Forward.call(($consumer) super::accept, world.floorOld());")
            javaFile.writeText(original.replace(signature, "boolean height(World world) { $safe }"))
            val result = run(preview = true)
            assertEquals(0, result.totalErrors, "$safe\n$result")
            javaFile.writeText(original)
            checkVerticalFlows(
                body(forwarder, "Forward.call(($consumer) this::accept, world.floorOld());"),
                body(forwarder, "Forward.call(new Outer(), world.floorOld());")
            )
        }
        val direct = body("", "super.accept(world.floorOld());")
        javaFile.writeText(original.replace(signature, "boolean height(World world) { $direct }"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(original)
        checkVerticalFlows(
            direct.replace("super.accept", "this.accept"),
            direct.replace("super.accept", "new Outer().accept"),
            direct.replace("accept(int v) {}", "accept(int v) { long n = 32L; n += v; }")
        )
    }

    private fun checkAcceptedFlows(vararg bodies: String) {
        val original = javaFile.readText()
        for (body in bodies) {
            javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
                "boolean height(World world) { $body }"))
            val result = run(preview = true)
            assertEquals(0, result.totalErrors, "$body\n$result")
        }
        javaFile.writeText(original)
    }

    private fun samOverride(call: String, forwarder: String = forwardCall) = """
        $forwarder
        class Base implements java.util.function.IntConsumer {
            public void accept(int v) {}
        }
        class Outer extends Base {
            @Override public void accept(int v) { long n = 32L; n += v; }
            void run() { $call }
        }
        new Outer().run();
        return true;
    """

    @Test fun interfaceCastsPreserveThisAndQualifiedThis() {
        val consumer = "java.util.function.IntConsumer"
        val direct = samOverride("(($consumer) this).accept(world.floorOld());")
        val qualified = samOverride("""
            class Inner {
                void call() { (($consumer) Outer.this).accept(world.floorOld()); }
            }
            new Inner().call();
        """)
        checkAcceptedFlows(direct.replace("n += v", "n += 1"), qualified.replace("n += v", "n += 1"))
        checkVerticalFlows(direct, qualified)
    }

    @Test fun samArgumentsBindOnlyToTheReceivingImplementation() {
        val action = "java.util.function.IntConsumer"
        val relay = "java.util.function.Consumer<$action>"
        val body = """
            class Relay implements $relay {
                public void accept($action action) { action.accept(world.floorOld()); }
                static void start($relay r) {
                    r.accept(v -> { long n = 32L; n += v; });
                }
            }
            class Other implements $relay {
                public void accept($action action) { action.accept(7); }
            }
            Relay.start(new Relay());
            return true;
        """
        checkAcceptedFlows(body.replace("new Relay()", "new Other()"), body.replace("n += v", "n += 1"))
        checkVerticalFlows(body, body.replace("r.accept(", "$relay alias = r; alias.accept("))
    }

    @Test fun nestedSamInvocationFollowsTheBoundSuperReference() {
        val consumer = "java.util.function.IntConsumer"
        val safe = samOverride("""
            $consumer safe = super::accept;
            Forward.call(($consumer) v -> safe.accept(v), world.floorOld());
        """)
        checkAcceptedFlows(safe)
        checkVerticalFlows(safe.replace("super::accept", "this::accept"),
            safe.replace("super::accept", "new Outer()"))
    }

    @Test fun independentForwardingSitesKeepTheirOwnCallbacks() {
        val safe = "Forward.call((java.util.function.IntConsumer) super::accept, world.floorOld());"
        val other = "Forward.call(new Outer(), 7);"
        val unsafe = other.replace("7", "world.floorOld()")
        checkAcceptedFlows(samOverride("$safe $other"), samOverride("$other $safe"))
        checkVerticalFlows(
            samOverride("$safe $unsafe"),
            samOverride("${safe.replace("world.floorOld()", "7")} $unsafe"),
            samOverride("""
                class Both {
                    void call(java.util.function.IntConsumer f, int x) {
                        f.accept(x);
                        f.accept(world.floorOld());
                    }
                }
                new Both().call(super::accept, world.floorOld());
                new Both().call(new Outer(), 7);
            """)
        )
    }

    @Test fun inheritedThisDispatchesToSourceSubclassesIncludingQualifiedReceivers() {
        val consumer = "java.util.function.IntConsumer"
        fun inherited(call: String) = """
            class Base implements $consumer {
                public void accept(int v) {}
                void run() { $call }
            }
            class Outer extends Base {
                @Override public void accept(int v) { long n = 32L; n += v; }
            }
            new Outer().run();
            return true;
        """
        val direct = inherited("(($consumer) this).accept(world.floorOld());")
        val qualified = inherited("""
            class Inner { void send() { (($consumer) Base.this).accept(world.floorOld()); } }
            new Inner().send();
        """)
        val relay = "java.util.function.Consumer<$consumer>"
        val callback = """
            class Base implements $relay {
                public void accept($consumer action) { action.accept(7); }
                void run() { (($relay) this).accept(v -> { long n = 32L; n += v; }); }
            }
            class Outer extends Base {
                @Override public void accept($consumer action) { action.accept(world.floorOld()); }
            }
            new Outer().run();
            return true;
        """
        checkAcceptedFlows(direct.replace("n += v", "n += 1"), qualified.replace("n += v", "n += 1"),
            callback.replace("n += v", "n += 1"))
        checkVerticalFlows(direct, qualified, callback)
    }

    @Test fun openThisReceiverRetainsTheUnknownSubclassGuard() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            static class Base implements java.util.function.IntConsumer {
                public void accept(int v) {}
                void run(World world) {
                    ((java.util.function.IntConsumer) this).accept(world.floorOld());
                    long n = 32L;
                    n += 1;
                }
            }
            void height(World world) { new Base().run(world); }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("static class Base", "static final class Base"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun factoryReturnedSamBindsOnlyTheReturnedReceiver() {
        val action = "java.util.function.IntConsumer"
        val relay = "java.util.function.Consumer<$action>"
        val body = """
            class Relay implements $relay {
                public void accept($action action) { action.accept(world.floorOld()); }
                static $relay id($relay r) { return r; }
                static void start($relay r) {
                    r.accept(v -> { long n = 32L; n += v; });
                }
            }
            class Other implements $relay {
                public void accept($action action) { action.accept(7); }
            }
            Relay.start(Relay.id(new Relay()));
            return true;
        """
        val nested = body.replace("id($relay r) { return r; }", """
            id($relay r, $relay ignored) {
                java.util.function.Supplier<$relay> unused = () -> { return ignored; };
                class Local { $relay get() { return ignored; } }
                return r;
            }
        """).replace("Relay.id(new Relay())", "Relay.id(new Other(), new Relay())")
        checkAcceptedFlows(body.replace("new Relay()", "new Other()"), body.replace("n += v", "n += 1"), nested)
        checkVerticalFlows(body, body.replace("Relay.id(new Relay())", "Relay.id(Relay.id(new Relay()))"),
            body.replace("Relay.id(new Relay())", "java.util.List.<$relay>of(new Relay()).get(0)"),
            nested.replace("return r;", "if (r == null) return r; return ignored;"))
    }

    @Test fun boundSamReferenceUsesItsQualifierInsteadOfEveryImplementation() {
        val consumer = "java.util.function.IntConsumer"
        val safe = samOverride("""
            $consumer safe = super::accept;
            Forward.call(($consumer) safe::accept, world.floorOld());
        """)
        checkAcceptedFlows(safe)
        checkVerticalFlows(safe.replace("super::accept", "this::accept"),
            safe.replace("super::accept", "new Outer()"))
    }

    private fun bothCalls(capture: String, body: String) = samOverride("""
        $capture
        class Both {
            void call(java.util.function.IntConsumer f, int x) { $body }
        }
        new Both().call(super::accept, world.floorOld());
        new Both().call(new Outer(), 7);
    """, "")

    @Test fun capturedHeightReopensPreviouslyFilteredCallbackSites() {
        val captured = "int y = world.floorOld();"
        val body = bothCalls(captured, "f.accept(x); f.accept(y);")
        checkAcceptedFlows(body.replace("f.accept(y)", "f.accept(7)"))
        checkVerticalFlows(body, bothCalls(captured, "f.accept(y); f.accept(x);"),
            bothCalls(captured, "int a = y; int b = a; int z = x; z = b; f.accept(z);"))
    }

    @Test fun unrelatedHeightDoesNotReopenParameterOnlyCallbackSites() {
        val unused = "int unused = world.floorOld();"
        val body = bothCalls("", "$unused f.accept(x);")
        checkAcceptedFlows(body, bothCalls("", "int z = x; f.accept(z); $unused"),
            bothCalls("java.util.function.IntConsumer other = super::accept;",
                "other.accept(world.floorOld()); f.accept(x);"))
        checkVerticalFlows(body.replace("f.accept(x)", "f.accept(unused)"),
            body.replace("new Outer(), 7", "new Outer(), world.floorOld()"))
    }

    @Test fun staticAndInstanceFieldsCarryHeightBetweenCallbackInvocations() {
        val shared = samOverride("""
            class Both {
                static int saved;
                static void call(java.util.function.IntConsumer f, int x) {
                    f.accept(saved);
                    saved = x;
                }
            }
            Both.call(super::accept, world.floorOld());
            Both.call(new Outer(), 7);
        """, "")
        val instance = samOverride("""
            class Both {
                int saved;
                void call(java.util.function.IntConsumer f, int x) {
                    f.accept(saved);
                    saved = x;
                }
            }
            Both both = new Both();
            both.call(super::accept, world.floorOld());
            both.call(new Outer(), 7);
        """, "")
        checkAcceptedFlows(shared.replace("saved = x", "saved = 7"), instance.replace("saved = x", "saved = 7"))
        checkVerticalFlows(shared, instance)
    }

    @Test fun sharedContainerParametersCarryHeightBetweenCallbackInvocations() {
        // Put the first height read inside a helper so the caller's shared
        // container cannot reach both callbacks through call-site aliases alone.
        val array = samOverride("""
            class Both {
                void first(java.util.function.IntConsumer f, int[] box) {
                    call(f, world.floorOld(), box);
                }
                static void call(java.util.function.IntConsumer f, int x, int[] box) {
                    f.accept(box[0]);
                    box[0] = x;
                }
            }
            int[] box = {7};
            new Both().first(super::accept, box);
            Both.call(new Outer(), 7, box);
        """, "")
        val list = """
            class Both extends java.util.ArrayList<Integer> {
                void run() {
                    add(7);
                    call(v -> {}, world.floorOld(), this);
                    call(v -> { long n = 32L; n += v; }, 7, this);
                }
                static void call(java.util.function.IntConsumer f, int x, java.util.List<Integer> list) {
                    int saved = list.get(0);
                    f.accept(saved);
                    list.add(0, x);
                }
            }
            new Both().run();
            return true;
        """
        checkAcceptedFlows(array.replace("box[0] = x", "box[0] = 7"), list.replace("add(0, x)", "add(0, 7)"))
        checkVerticalFlows(array, list)
    }

    @Test fun boundSamReferenceAdaptsTheFactoryResultToConsumer() {
        val action = "java.util.function.IntConsumer"
        checkVerticalFlows("""
            interface Sink { void send($action action); }
            class Relay {
                static Sink make(World world) {
                    return action -> action.accept(world.floorOld());
                }
                static void start(java.util.function.Consumer<$action> r) {
                    r.accept(v -> { long n = 32L; n += v; });
                }
            }
            Relay.start(Relay.make(world)::send);
            return true;
        """)
    }

    @Test fun unboundSamReferenceUsesTheFirstBiConsumerArgumentAsReceiver() {
        val action = "java.util.function.IntConsumer"
        checkVerticalFlows("""
            interface Sink { void send($action action); }
            class Relay {
                static Sink make(World world) {
                    return action -> action.accept(world.floorOld());
                }
                static void start(java.util.function.BiConsumer<Sink, $action> r, World world) {
                    r.accept(make(world), v -> { long n = 32L; n += v; });
                }
            }
            Relay.start(Sink::send, world);
            return true;
        """)
    }

    @Test fun distinctHelpersShareWritesThroughTheCallersArray() {
        val direct = samOverride("""
            class Both {
                void first(java.util.function.IntConsumer f, int[] box) {
                    f.accept(box[0]);
                    box[0] = world.floorOld();
                }
                static void call(java.util.function.IntConsumer f, int x, int[] box) {
                    f.accept(box[0]);
                    box[0] = x;
                }
            }
            int[] box = {7};
            new Both().first(super::accept, box);
            Both.call(new Outer(), 7, box);
        """, "")
        val nested = direct.replace("box[0] = world.floorOld();", "forward(box);")
            .replace("class Both {", """
                class Both {
                    void forward(int[] next) { store(next); }
                    void store(int[] dest) { dest[0] = world.floorOld(); }
            """)
        val factory = direct.replace("new Both().first(super::accept, box);", """
            class Storage { int[] getBox() { return box; } }
            new Both().first(super::accept, new Storage().getBox());
        """)
        checkVerticalFlows(direct, nested, factory)
    }

    @Test fun opaqueBoundSamReferenceGuardsTheAdaptedLambdaArgument() {
        val action = "java.util.function.IntConsumer"
        val bound = """
            interface Sink { void send($action action); }
            class Relay {
                static Sink make(World world) {
                    return action -> action.accept(world.floorOld());
                }
                static void start(java.util.function.Consumer<$action> r) {
                    r.accept(v -> { long n = 32L; n += v; });
                }
            }
            Relay.start(java.util.List.of(Relay.make(world)).get(0)::send);
            return true;
        """
        val specialized = bound.replace("class Relay", """
            interface Specialized extends Sink { @Override void send($action action); }
            class Relay
        """).replace("return action ->", "return (Specialized & java.io.Serializable) action ->")
        checkVerticalFlows(bound, specialized)
    }

    @Test fun opaqueUnboundSamReferenceUsesTheAdaptedArgumentIndex() {
        val action = "java.util.function.IntConsumer"
        checkVerticalFlows("""
            interface Sink { void send($action action); }
            class Relay {
                static Sink make(World world) {
                    return action -> action.accept(world.floorOld());
                }
                static void start(java.util.function.BiConsumer<Sink, $action> r, World world) {
                    r.accept(java.util.List.of(make(world)).get(0), v -> { long n = 32L; n += v; });
                }
            }
            Relay.start(Sink::send, world);
            return true;
        """)
    }

    @Test fun opaqueConsumerGuardsTheNonAdaptedLambdaArgument() {
        val relay = "java.util.function.Consumer<java.util.function.IntConsumer>"
        checkVerticalFlows("""
            class Relay {
                static void start($relay r) {
                    r.accept(v -> { long n = 32L; n += v; });
                }
            }
            Relay.start(java.util.List.of(($relay) a -> a.accept(world.floorOld())).get(0));
            return true;
        """)
    }

    @Test fun opaqueConsumerFollowsTheReferencedMethodParameter() {
        val relay = "java.util.function.Consumer<java.util.function.IntConsumer>"
        checkVerticalFlows("""
            class Relay {
                void fire(java.util.function.IntConsumer a) {
                    a.accept(world.floorOld());
                }
                static void start($relay r) {
                    r.accept(v -> { long n = 32L; n += v; });
                }
            }
            Relay.start(java.util.List.of(($relay) new Relay()::fire).get(0));
            return true;
        """)
    }

    @Test fun opaqueConsumerWritesThroughTheCallersArray() {
        checkVerticalFlows("""
            class Relay {
                static java.util.function.Consumer<int[]> make(World world) {
                    return dest -> dest[0] = world.floorOld();
                }
                static void start(java.util.function.Consumer<int[]> r) {
                    int[] box = {7};
                    r.accept(box);
                    long n = 32L;
                    n += box[0];
                }
            }
            Relay.start(java.util.List.of(Relay.make(world)).get(0));
            return true;
        """)
    }

    private fun opaqueSinkWrite(call: String, interfaces: String = "") = """
        interface Sink { void send(int[] dest); }
        $interfaces
        class Relay {
            static Sink make(World world) {
                return dest -> dest[0] = world.floorOld();
            }
            static void start(Sink s) {
                int[] box = {7};
                $call
                long n = 32L;
                n += box[0];
            }
        }
        Relay.start(Relay.make(world));
        return true;
    """

    @Test fun opaqueUnboundSamReferenceWritesThroughTheSecondArgument() {
        checkVerticalFlows(opaqueSinkWrite("""
            java.util.List.of((java.util.function.BiConsumer<Sink, int[]>) Sink::send).get(0).accept(s, box);
        """))
    }

    @Test fun opaqueHopSuppliesTheReceiverOfAnArrayWrite() {
        checkVerticalFlows(opaqueSinkWrite(
            "java.util.List.of((Hop) f -> f.send(box)).get(0).run(s);",
            "interface Hop { void run(Sink f); }"
        ))
    }

    @Test fun nestedOpaqueHopsPropagateTheArrayWrite() {
        val hops = """
            interface Hop { void run(Sink f); }
            interface Hop2 { void run(Hop h); }
        """
        val nested = opaqueSinkWrite("""
            java.util.List.of((Hop2) h -> h.run(s)).get(0).run(
                java.util.List.of((Hop) f -> f.send(box)).get(0));
        """, hops)
        // The direct call proves one receiver for f before the opaque hop adds another.
        val mixed = opaqueSinkWrite("""
            class Forward { void invoke(Sink f) { f.send(box); } }
            Forward forward = new Forward();
            forward.invoke(dest -> {});
            java.util.List.of((Hop2) h -> h.run(s)).get(0).run(forward::invoke);
        """, hops)
        checkVerticalFlows(nested, mixed)
    }

    private fun sinkArrayWrite(interfaces: String, destination: String, call: String) = """
        $interfaces
        class Relay {
            static Sink make(World world) {
                return dest -> $destination = world.floorOld();
            }
            static void start(World world) {
                int[] box = {7};
                $call
                long n = 32L;
                n += box[0];
            }
        }
        Relay.start(world);
        return true;
    """

    private fun inheritedSinkWrite(call: String, redeclaration: String = "") = sinkArrayWrite("""
        interface Base { void send(int[] dest); void reset(); }
        interface Sink extends Base { default void reset() {} $redeclaration }
    """, "dest[0]", "Sink s = make(world); $call")

    @Test fun inheritedSamWritesThroughDirectAndReferencedReceivers() {
        checkVerticalFlows(
            inheritedSinkWrite("s.send(box);"),
            inheritedSinkWrite("java.util.function.Consumer<int[]> send = s::send; send.accept(box);"),
            inheritedSinkWrite("""
                java.util.List.of((java.util.function.BiConsumer<Sink, int[]>) Sink::send).get(0).accept(s, box);
            """)
        )
    }

    @Test fun nonFunctionalBaseReachesInheritedAndRedeclaredSamLambdas() {
        val call = "Base b = s; b.send(box);"
        checkVerticalFlows(inheritedSinkWrite(call), inheritedSinkWrite(call, "@Override void send(int[] dest);"))
    }

    @Test fun expandedVarargsBindTheSecondArrayToDirectAndOpaqueSamLambdas() {
        val sink = "interface Sink { void send(int[]... dest); }"
        checkVerticalFlows(
            sinkArrayWrite(sink, "dest[1][0]", "Sink s = make(world); s.send(new int[1], box);"),
            sinkArrayWrite(sink, "dest[1][0]", "java.util.List.of(make(world)).get(0).send(new int[1], box);")
        )
    }

    private fun baseSinkWrite(call: String, factory: String) = """
        interface Base { void send(int[] dest); void reset(); }
        interface Sink extends Base { default void reset() {} }
        class Relay {
            static Sink make(World world) {
                $factory
            }
            static void start(Sink s) {
                int[] box = {7};
                $call
                long n = 32L;
                n += box[0];
            }
        }
        Relay.start(Relay.make(world));
        return true;
    """

    private val writerFactory = """
        class Writer {
            void write(int[] dest) { dest[0] = world.floorOld(); }
        }
        return new Writer()::write;
    """

    @Test fun opaqueBaseReferenceReachesInheritedLambdaAndMethodReference() {
        val call = """
            java.util.List.of((java.util.function.BiConsumer<Base, int[]>) Base::send).get(0).accept(s, box);
        """
        checkVerticalFlows(
            baseSinkWrite(call, "return dest -> dest[0] = world.floorOld();"),
            baseSinkWrite(call, writerFactory)
        )
    }

    @Test fun baseDispatchAndDirectBaseReferenceReachInheritedMethodReference() {
        checkVerticalFlows(
            baseSinkWrite("Base b = s; b.send(box);", writerFactory),
            baseSinkWrite("""
                java.util.function.BiConsumer<Base, int[]> send = Base::send;
                send.accept(s, box);
            """, writerFactory)
        )
    }

    private fun adaptedSinkWrite(
        interfaces: String, factory: String, call: String, start: String = "void start(Sink s)"
    ) = """
        $interfaces
        class Relay {
            static Sink make(World world) {
                $factory
            }
            static $start {
                int[] box = {7};
                $call
                long n = 32L;
                n += box[0];
            }
        }
        Relay.start(Relay.make(world));
        return true;
    """

    @Test fun reabstractedDefaultReachesWriterThroughBaseDispatchAndReferences() {
        val interfaces = """
            interface Base { default void send(int[] dest) {} }
            interface Sink extends Base { @Override void send(int[] dest); }
        """
        checkVerticalFlows(
            adaptedSinkWrite(interfaces, writerFactory, "Base b = s; b.send(box);"),
            adaptedSinkWrite(interfaces, writerFactory, """
                java.util.function.BiConsumer<Base, int[]> send = Base::send;
                send.accept(s, box);
            """),
            adaptedSinkWrite(interfaces, writerFactory, """
                java.util.List.of((java.util.function.BiConsumer<Base, int[]>) Base::send).get(0).accept(s, box);
            """)
        )
    }

    @Test fun typeVariableReferenceConsumesTheReceiverBeforeBindingTheArray() {
        val interfaces = """
            interface Base { void send(int a, int[] dest, int b); void reset(); }
            interface Sink extends Base { default void reset() {} }
            interface Quad<R> { void accept(R r, int a, int[] d, int b); }
        """
        val factory = """
            class Writer {
                void write(int a, int[] dest, int b) { dest[0] = world.floorOld(); }
            }
            return new Writer()::write;
        """
        val start = "<T extends Base> void start(T s)"
        checkVerticalFlows(
            adaptedSinkWrite(interfaces, factory, "Quad<T> f = T::send; f.accept(s, 0, box, 0);", start),
            adaptedSinkWrite(interfaces, factory, """
                java.util.List.of((Quad<T>) T::send).get(0).accept(s, 0, box, 0);
            """, start)
        )
    }

    @Test fun expandedVarargsReachTheArrayFormalAcrossABoundSamReference() {
        val interfaces = """
            interface Base { void send(int[]... dest); void reset(); }
            interface Sink extends Base { default void reset() {} }
            interface Target { void write(int[][] dest); }
        """
        val factory = """
            Target t = dest -> dest[1][0] = world.floorOld();
            return t::write;
        """
        checkVerticalFlows(
            adaptedSinkWrite(interfaces, factory, "Base b = s; b.send(new int[1], box);"),
            adaptedSinkWrite(interfaces, factory, "s.send(new int[1], box);")
        )
    }

    @Test fun explicitInterfaceThisReachesFunctionalWritersInDefaultMethods() {
        fun forward(receiver: String, factory: String) = adaptedSinkWrite("""
            interface Base { default void send(int[] d) {} }
            interface Sink extends Base {
                @Override void send(int[] d);
                default void forward(int[] d) { $receiver.send(d); }
            }
        """, factory, "s.forward(box);")
        checkVerticalFlows(
            forward("this", writerFactory),
            forward("Sink.this", writerFactory),
            forward("((Sink) this)", "return dest -> dest[0] = world.floorOld();")
        )
    }

    private val sinkFactories = """
        interface Sink { void send(int[] d); }
        interface Base { default Sink get() { return d -> {}; } }
        interface Maker extends Base { @Override Sink get(); }
    """

    @Test fun reabstractedFactoryReturnsWritersThroughLambdasAndReferences() {
        fun invoke(setup: String) = adaptedSinkWrite(sinkFactories, writerFactory, """
            $setup
            m.get().send(box);
        """)
        checkVerticalFlows(
            invoke("Base m = (Maker) () -> s;"),
            invoke("Base m = (Maker) () -> { return s; };"),
            invoke("""
                class Factory {
                    static Sink value;
                    static Sink make() { return value; }
                }
                Factory.value = s;
                Base m = (Maker) Factory::make;
            """),
            invoke("""
                interface Supplier { Sink get(); }
                Supplier supplier = () -> s;
                Maker first = supplier::get;
                Supplier again = first::get;
                Base m = (Maker) again::get;
            """)
        )
    }

    @Test fun constructorReferenceFactoryBindsTheConstructedWriter() {
        checkVerticalFlows("""
            $sinkFactories
            class Writer implements Sink {
                public void send(int[] d) { d[0] = world.floorOld(); }
            }
            Base m = (Maker) Writer::new;
            int[] box = {7};
            m.get().send(box);
            long n = 32L;
            n += box[0];
            return true;
        """)
    }

    @Test fun reabstractedStorageFactoriesPropagateWritesThroughReturnedCalls() {
        fun write(setup: String) = """
            interface BoxBase { default int[] get() { return new int[1]; } }
            interface BoxMaker extends BoxBase { @Override int[] get(); }
            class Writer {
                void write(int[] dest) { dest[0] = world.floorOld(); }
                void run() {
                    int[] box = {7};
                    $setup
                    write(m.get());
                    long n = 32L;
                    n += box[0];
                }
            }
            new Writer().run();
            return true;
        """
        checkVerticalFlows(
            write("BoxBase m = (BoxMaker) () -> box;"),
            write("""
                BoxMaker first = () -> box;
                BoxBase m = (BoxMaker) () -> { return first.get(); };
            """)
        )
    }

    private fun checkFactoryWrite(write: String) {
        fun body(factory: String) = """
            interface BoxBase { default int[] get() { return new int[1]; } }
            interface BoxMaker extends BoxBase { @Override int[] get(); }
            class Writer {
                void run(BoxMaker m) { $write }
            }
            int[] box = {7};
            $factory
            long n = 32L;
            n += box[0];
            return true;
        """
        checkVerticalFlows(
            body("new Writer().run(() -> box);"),
            body("""
                class Source { int[] read() { return box; } }
                new Writer().run(new Source()::read);
            """)
        )
    }

    @Test fun inlineFactoryWritesReachCapturedStorage() {
        checkFactoryWrite("((BoxBase) m).get()[0] = world.floorOld();")
    }

    @Test fun aliasedFactoryWritesReachCapturedStorage() {
        checkFactoryWrite("int[] a = ((BoxBase) m).get(); a[0] = world.floorOld();")
    }

    private fun numericFactory(type: String, setup: String) = """
        interface Base { default $type get() { return 7; } }
        interface Maker extends Base { @Override $type get(); }
        $setup
        long n = 32L;
        n += m.get();
        return true;
    """

    @Test fun numericFactoryReferencesCarryReturnedBoundsToTheInvocation() {
        fun reference(type: String) = numericFactory(type, """
            class Reader { $type read() { return world.floorOld(); } }
            Base m = (Maker) new Reader()::read;
        """)
        checkVerticalFlows(reference("int"), reference("Integer"))
    }

    @Test fun numericFactoryLambdasCarryReturnedBoundsToTheInvocation() {
        checkVerticalFlows(
            numericFactory("int", "Base m = (Maker) () -> world.floorOld();"),
            numericFactory("int", """
                class Factory { Maker make() { return () -> world.floorOld(); } }
                Base m = new Factory().make();
            """),
            numericFactory("Integer", """
                class Factory { Maker make() { return () -> { return world.floorOld(); }; } }
                Base m = new Factory().make();
            """)
        )
    }

    @Test fun aKnownCallDoesNotCloseAnExternallyCallableParameter() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            public void relay(java.util.function.IntConsumer action, World world) {
                action.accept(world.floorOld());
                long independent = 32L;
                independent += 1;
            }
            void height(World world) { relay(v -> {}, world); }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun opaqueAlternativeGuardsPreviouslyVisitedFactoryScopes() {
        val original = javaFile.readText()
        val body = """
            $forward
            class Factory {
                static java.util.function.IntConsumer build() { return nested(); }
                static java.util.function.IntConsumer nested() {
                    long n = 32L;
                    n += 1;
                    return v -> {};
                }
            }
            java.util.function.Supplier<Object> other = () -> (java.util.function.IntConsumer) v -> {};
            boolean choose = true;
            Object alias = choose ? Factory.build() : other.get();
            Forward.call(alias, world.floorOld());
            return true;
        """
        checkVerticalFlows(body)
        val known = body.replace("choose ? Factory.build() : other.get()", "Factory.build()")
        javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { $known }"))
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
    }

    @Test fun anErasedFactoryResultKeepsTheOpaqueGuardEvenWithoutASourceTarget() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world, java.util.function.Supplier<Object> factory, int x) {
                $forward
                Forward.call(factory.get(), world.floorOld());
                h[0] += x;
                return true;
            }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun opaqueCallbacksGuardOperatorsWithoutLiteralThresholds() {
        val original = javaFile.readText()
        val updates = listOf("+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", ">>>=")
        val operations = updates.map { "x $it y;" } +
            updates.map { "long result = x ${it.dropLast(1)} y;" } +
            listOf("long result = -x;", "long result = +x;", "long result = ~x;", "++x;", "x--;",
                "boolean result = x < y;", "boolean result = x != y;")
        for (operation in operations) {
            val code = original.replace("int height(World world) { return world.floorOld(); }", """
                boolean height(World world, java.util.function.IntConsumer unknown, int x, int y) {
                    unknown.accept(world.floorOld());
                    $operation
                    return true;
                }
            """.trimIndent())
            javaFile.writeText(code)
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(code.replace("world.floorOld()", "7"))
            assertEquals(0, run(preview = true).totalErrors, operation)
        }
    }

    @Test fun erasedCallbackKeepsTheOpaqueGuardForUnresolvedAlternatives() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world, Object other) {
                class Forward {
                    static void call(Object f, int x) { ((java.util.function.IntConsumer) f).accept(x); }
                }
                java.util.function.IntPredicate unused = v -> v + 32L > 31L;
                Object alias = (java.util.function.IntConsumer) (v -> {});
                if (world == null) alias = other;
                Forward.call(alias, world.floorOld());
                return true;
            }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(code.replace("if (world == null) alias = other;", ""))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun taintedFunctionalVariablesReachAllParametersAcrossForwarders() {
        checkVerticalFlows(
            """
                class Forward {
                    static boolean call(java.util.function.Predicate<Integer> p, int x) {
                        return p.test(x);
                    }
                }
                java.util.function.Predicate<Integer> p = v -> v + 32L > 31L;
                var a = java.util.List.of(world.floorOld());
                return a.stream().anyMatch(x -> Forward.call(p, x));
            """,
            """
                class Forward {
                    boolean call(java.util.function.BiPredicate<Integer, Integer> p, int x) {
                        return p.test(7, x);
                    }
                }
                java.util.function.BiPredicate<Integer, Integer> p = (u, v) -> v + 32L > 31L;
                var alias = p;
                return new Forward().call(alias, world.floorOld());
            """,
            """
                class Forward {
                    boolean result;
                    Forward(java.util.function.Predicate<Integer> p, int x) { result = p.test(x); }
                }
                java.util.function.Predicate<Integer> p = v -> v + 32L > 31L;
                return new Forward(p, world.floorOld()).result;
            """,
            """
                class Forward {
                    static void call(Object f, int x) { ((java.util.function.IntConsumer) f).accept(x); }
                }
                long[] h = {32L};
                java.util.function.IntConsumer p = v -> h[0] += v;
                Object alias = p;
                Forward.call(alias, world.floorOld());
                return true;
            """
        )
    }

    @Test fun opaqueFunctionalArgumentBlocksFixedComparisonsOnlyWithVerticalInput() {
        val predicate = "java.util.function.Predicate<Integer>"
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world, $predicate p) {
                class Forward {
                    static boolean call($predicate f, int x) { return f.test(x); }
                }
                $predicate unused = v -> v + 32L > 31L;
                return Forward.call(p, world.floorOld());
            }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(code.replace("Forward.call(p,", "Forward.call(v -> true,"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(code.replace("return Forward.call(p,",
            "$predicate known = v -> true; return Forward.call(known,"))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun forwardingCallsPropagateThroughNestedAndWrappedFunctionalTargets() {
        val list = "var a = new java.util.ArrayList<Integer>(); a.add(world.floorOld());"
        val predicate = "java.util.function.Predicate<Integer>"
        checkVerticalFlows(
            """
                $list
                $predicate p = v -> v + 32L > 31L;
                return a.stream().anyMatch(x -> p.test(x));
            """,
            """
                $list
                java.util.function.Function<Integer, Boolean> p = v -> v + 32L > 31L;
                $predicate q = y -> p.apply(y);
                $predicate r = z -> java.util.Objects.requireNonNull(q).test(z);
                return a.stream().anyMatch(x -> r.test(x));
            """,
            """
                long[] h = {32L};
                $predicate p = v -> true;
                $predicate q = v -> { h[0] += v; return true; };
                return p.and(q).test(world.floorOld());
            """,
            """
                $list
                long[] h = {32L};
                java.util.function.Consumer<Integer> p = v -> h[0] += v;
                a.forEach(x -> p.accept(x));
                return true;
            """,
            """
                interface Gate { boolean check(int first, int second); }
                Gate p = (u, v) -> v + 32L > 31L;
                return p.check(7, world.floorOld());
            """
        )
    }

    @Test fun opaqueForwardingTargetBlocksFixedComparisonsOnlyWithVerticalInput() {
        val predicate = "java.util.function.Predicate<Integer>"
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world, $predicate p) {
                $predicate unused = v -> v + 32L > 31L;
                var a = java.util.List.of(world.floorOld());
                return a.stream().anyMatch(x -> p.test(x));
            }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(code.replace("var a =", "$predicate known = v -> true; var a =")
            .replace("p.test(x)", "known.test(x)"))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun wrappedCallbacksReceiveVerticalParametersIncludingMethodReferences() {
        val list = "var a = new java.util.ArrayList<Integer>(); a.add(world.floorOld());"
        checkVerticalFlows(
            """
                $list
                java.util.function.Predicate<Integer> p = v -> v + 32L > 31L;
                return a.stream().anyMatch(java.util.Objects.requireNonNull(p));
            """,
            """
                $list
                java.util.function.Predicate<Integer> p = v -> v + 32L > 31L;
                var q = java.util.Objects.requireNonNull(p);
                return a.stream().filter((java.util.function.Predicate<Integer>) q).findFirst().isPresent();
            """,
            """
                class Gate { boolean accepts(Integer v) { return v + 32L > 31L; } }
                $list
                java.util.function.Predicate<Integer> p = new Gate()::accepts;
                return a.stream().allMatch(java.util.Objects.requireNonNull(p));
            """,
            """
                class Wrapper {
                    java.util.function.Consumer<Integer> wrap(java.util.function.Consumer<Integer> c) { return c; }
                }
                $list
                long[] h = {32L};
                java.util.function.Consumer<Integer> p = v -> h[0] += v;
                a.forEach(new Wrapper().wrap(p));
                return true;
            """
        )
    }

    @Test fun unresolvedCallbackOnVerticalDataBlocksFixedComparisonsInItsMethod() {
        val original = javaFile.readText()
        val predicate = "java.util.function.Predicate<Integer>"
        val members = "$predicate field = v -> true; $predicate choose($predicate p) { return field; }"
        for (callback in listOf("field", "choose(v -> true)", "world == null ? p : field")) {
            val code = original.replace("int height(World world) { return world.floorOld(); }", """
                $members
                boolean height(World world) {
                    var a = new java.util.ArrayList<Integer>();
                    a.add(world.floorOld());
                    $predicate p = v -> v + 32L > 31L;
                    return a.stream().noneMatch($callback);
                }
            """.trimIndent())
            javaFile.writeText(code)
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(code.replace("world.floorOld()", "7"))
            assertEquals(0, run(preview = true).totalErrors, callback)
        }
        javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world) {
                var a = new java.util.ArrayList<Integer>();
                a.add(world.floorOld());
                $predicate unused = v -> v + 32L > 31L;
                $predicate p = v -> true;
                return a.stream().noneMatch(java.util.Objects.requireNonNull(p));
            }
        """.trimIndent()))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun executableComparisonsReceiveVerticalInputs() {
        val comparator = "java.util.Comparator<Integer> c = (u, v) -> v + 32L > 31L ? 1 : -1;"
        checkVerticalFlows(
            """
                Comparable<Integer> c = v -> v + 32L > 31L ? 1 : -1;
                return c.compareTo(world.floorOld());
            """,
            """
                Object f = (Comparable<Integer>) (v -> v + 32L > 31L ? 1 : -1);
                Comparable<Integer> c = (Comparable<Integer>) f;
                return c.compareTo(world.floorOld());
            """,
            """
                Comparable<Integer> c = new Comparable<Integer>() {
                    public int compareTo(Integer v) { return v + 32L > 31L ? 1 : -1; }
                };
                return c.compareTo(world.floorOld());
            """,
            "Integer[] a = {7}; $comparator return java.util.Arrays.binarySearch(a, world.floorOld(), c);",
            """
                Integer[] a = {7}, b = {world.floorOld()};
                return java.util.Arrays.mismatch(a, b, (u, v) -> v + 32L > 31L ? 1 : -1);
            """,
            "Integer[] a = {7}, b = {world.floorOld()}; $comparator return java.util.Arrays.compare(a, b, c);",
            returnType = "int"
        )
    }

    @Test fun compareToRequiresProofOfEveryReceiverDefinition() {
        val gate = """
            class Gate implements Comparable<Integer> {
                public int compareTo(Integer v) { return v + 32L > 31L ? 1 : -1; }
            }
        """
        val compare = "return c.compareTo(world.floorOld());"
        checkVerticalFlows(
            "$gate Comparable<Integer> c = new Gate(); $compare",
            "$gate Gate c = new Gate(); $compare",
            "$gate Comparable<Integer> c = 7; if (world != null) c = new Gate(); $compare",
            "$gate Object x = new Gate(); Comparable<Integer> c = (Comparable<Integer>) x; $compare",
            "$gate Comparable<Integer> c = world == null ? 7 : new Gate(); $compare",
            """
                class Base { public int compareTo(Integer v) { return v + 32L > 31L ? 1 : -1; } }
                class Gate extends Base implements Comparable<Integer> {}
                Gate c = new Gate();
                $compare
            """,
            """
                class Custom extends java.math.BigInteger {
                    Custom() { super("7"); }
                    public int compareTo(java.math.BigInteger v) { return v.intValue() + 32L > 31L ? 1 : -1; }
                }
                java.math.BigInteger c = new Custom();
                return c.compareTo(java.math.BigInteger.valueOf(world.floorOld()));
            """,
            returnType = "int"
        )
    }

    @Test fun inheritedCompareToChecksImplicitSuperAndEnclosingReceivers() {
        val base = """
            class Base {
                public int compareTo(Integer v) { return v + 32L > 31L ? 1 : -1; }
            }
        """
        fun gate(code: String) = """
            $base
            class Gate extends Base implements Comparable<Integer> { $code }
            return new Gate().run();
        """
        checkVerticalFlows(
            gate("int run() { return compareTo(world.floorOld()); }"),
            gate("int run() { return super.compareTo(world.floorOld()); }"),
            gate("""
                class Nested { int check() { return compareTo(world.floorOld()); } }
                int run() { return new Nested().check(); }
            """),
            returnType = "int"
        )
    }

    @Test fun genericReceiversRetainInheritedComparableImplementations() {
        fun check(bound: String) = """
            class Base {
                public int compareTo(Integer v) { return v + 32L > 31L ? 1 : -1; }
            }
            class Gate extends Base implements Comparable<Integer> {}
            class Check {
                static <T extends $bound> int run(T c, World w) {
                    return c.compareTo(w.floorOld());
                }
            }
            return Check.run(new Gate(), world);
        """
        checkVerticalFlows(
            check("Gate"), check("Base & Comparable<Integer>"),
            returnType = "int", sourceCall = "w.floorOld()"
        )
    }

    @Test fun unboundComparableCannotClaimTheQueryExemption() {
        val code = javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            int height(World world, Comparable<Integer> external) {
                return external.compareTo(world.floorOld());
            }
        """.trimIndent())
        javaFile.writeText(code)
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(code.replace("world.floorOld()", "7"))
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun readOnlyComparisonsSkipBothMutationAndOpaqueCallbackChecks() {
        val original = javaFile.readText()
        for (body in listOf(
            """
                class Base {
                    public int compareTo(Integer v) { return v + 32L > 31L ? 1 : -1; }
                    public int compareTo(int v) { return 1; }
                }
                class Gate extends Base implements Comparable<Integer> {}
                class Check {
                    static <T extends Base & Comparable<Integer>> int run(T c, World w) {
                        return c.compareTo(w.floorOld());
                    }
                }
                Check.run(new Gate(), world);
                return true;
            """,
            """
                Integer value = Integer.valueOf(7);
                Comparable<Integer> c = value;
                Comparable<Integer> alias = c;
                alias.compareTo(world.floorOld());
                value.compareTo(world.floorOld());
                long h = 32L;
                h += value;
                return h > 31L;
            """,
            """
                java.math.BigInteger n = new java.math.BigInteger("7");
                n.compareTo(java.math.BigInteger.valueOf(world.floorOld()));
                java.math.BigDecimal d = java.math.BigDecimal.valueOf(7);
                d.compareTo(java.math.BigDecimal.valueOf(world.floorOld()));
                "7".compareTo(String.valueOf(world.floorOld()));
                int[] a = {7};
                java.util.Arrays.binarySearch(a, world.floorOld());
                return a[0] + 32L > 31L;
            """,
            """
                Comparable<Integer> c = 7;
                c.compareTo(world.floorOld());
                var a = java.util.List.of(7);
                return a.stream().anyMatch(v -> v + 32L > 31L);
            """,
            """
                int[] a = {7};
                java.util.Arrays.binarySearch(a, world.floorOld());
                return a[0] + 32L > 31L;
            """,
            """
                Comparable<Integer> c = 7;
                Integer[] a = {7};
                c.compareTo(world.floorOld());
                java.util.Arrays.binarySearch(a, world.floorOld());
                return a[0] + 32L > 31L;
            """,
            """
                int[] a = {7}, b = {world.floorOld()};
                java.util.Arrays.mismatch(a, b);
                java.util.Arrays.compare(b, a);
                return a[0] + 32L > 31L;
            """
        )) {
            javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
                "boolean height(World world) { $body }"))
            val result = run(preview = true)
            assertEquals(0, result.totalErrors, "$body\n$result")
        }
    }

    @Test fun readOnlyQueriesLeaveIndependentContainersAndCallbacksClean() {
        val original = javaFile.readText()
        for (query in listOf("a.contains(world.floorOld());",
            "a.containsAll(java.util.List.of(world.floorOld()));",
            """
                var other = java.util.List.of(world.floorOld());
                java.util.Objects.equals(other, a);
                java.util.Collections.frequency(a, world.floorOld());
                java.util.Collections.disjoint(a, other);
                java.util.Arrays.equals(a.toArray(), other.toArray());
            """,
            "a.indexOf(world.floorOld()); a.lastIndexOf(world.floorOld()); a.equals(world.floorOld());",
            "a.get(world.floorOld());")) {
            javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }", """
                boolean height(World world) {
                    var a = new java.util.ArrayList<Integer>();
                    a.add(7);
                    $query
                    return a.stream().anyMatch(v -> v + 32L > 31L);
                }
            """.trimIndent()))
            val result = run(preview = true)
            assertEquals(0, result.totalErrors, "$query\n$result")
        }
        javaFile.writeText(original)
        checkVerticalFlows("""
            class Box { int n; void contains(int v) { n = v; } int read() { return n; } }
            var a = new Box();
            a.contains(world.floorOld());
            return a.read() + 32L > 31L;
        """)
    }

    @Test fun fieldsAreTrackedAcrossMethodsAndSourceUnits() {
        val original = javaFile.readText()
        val box = javaFile.resolveSibling("Box.java")
        box.put("package example; class Box { Integer value; boolean check() { return value + 32L > 31L; } }")
        for (members in listOf(
            "int y; boolean check() { return y > -1; } void write(World world) { this.y = world.floorOld(); }",
            "void write(World world, Box box) { box.value = world.floorOld(); }",
            "int[] a = new int[1]; boolean check() { return a[0] > -1; } " +
                "void write(World world) { this.a[0] = world.floorOld(); }"
        )) {
            val code = original.replace("class Example {", "class Example { $members")
            javaFile.writeText(code)
            refused("yarn", "Unresolved vertical bound")
            javaFile.writeText(code.replace("world.floorOld()", "7"))
            assertEquals(0, run(preview = true).totalErrors, members)
        }
    }

    @Test fun onlyClosedLiteralArraysCanExcludeAnUnrelatedZeroComparison() {
        val original = javaFile.readText()
        fun body(code: String) = javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
            "boolean height(World world, int input) { $code }"))
        body("int[] a = { input }; return a[0] > 0;")
        refused("yarn", "Fixed vertical bound")
        body("int[] a = { 3 }; a[0] = input; for (int v : a) if (v > 0) return true; return false;")
        refused("yarn", "Fixed vertical bound")
        val loop = "for (int i = 0; i < a.length; i++) if (a[i] > 0) return true; return false;"
        body("int[] a = {3, 7}; a[0] = input; $loop")
        refused("yarn", "Fixed vertical bound")
        body("int[] a = {3, 7}; $loop")
        assertEquals(0, run(preview = true).totalErrors)
        for (length in listOf("(a).length", "((a)).length")) {
            val wrapped = loop.replace("a.length", length)
            body("int[] a = {3, 7}; $wrapped")
            assertEquals(0, run(preview = true).totalErrors, length)
            body("int[] a = {3, 7}; ((a))[0] = input; $wrapped")
            refused("yarn", "Fixed vertical bound")
        }
        body("int[] a = {3, 7}; return ((a)).length > 0 && (a)[0] > 0;")
        assertEquals(0, run(preview = true).totalErrors)
        body("int[] a = {3, 7}; return a.length > 0 && a[0] > 0;")
        assertEquals(0, run(preview = true).totalErrors)
        body("int[] a = { 3, 7 }; for (int v : a) if (v > 0) return a[0] > 0; return false;")
        val result = run(preview = true)
        assertEquals(0, result.totalErrors, result.toString())
    }

    @Test fun independentArraysIndicesLoopsAndCallbacksRemainUnmarkedInWorldCode() {
        javaFile.writeText(javaFile.readText().replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world) {
                int i = 0;
                int[] heights = new int[1], plain = { 3 };
                heights[i] = world.floorOld();
                int[] other = plain;
                other = heights;
                long h = 32L;
                h += i;
                for (int v : plain) h += v;
                { var list = new java.util.ArrayList<Integer>(); list.add(world.floorOld()); }
                var list = new java.util.ArrayList<Integer>();
                list.add(plain[0]);
                return h > 31L && list.stream().anyMatch(v -> v + 32L > 31L);
            }
        """.trimIndent()))
        val result = run()
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("heights[i] = world.floorNew()" in javaFile.readText())
    }

    @Test fun unrelatedLocalsWithTheSameSpellingStayIndependent() {
        val original = javaFile.readText()
        javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }", """
            boolean height(World world) {
                long h = 32L;
                { Object y = 3; h += ((Integer) java.util.Objects.requireNonNull(y)).intValue(); }
                { Object y = 3; y = Integer.valueOf(world.floorOld()); }
                return h > 31L;
            }
        """.trimIndent()))
        assertEquals(0, run().totalErrors)
        assertTrue("Integer.valueOf(world.floorNew())" in javaFile.readText())
    }

    @Test fun referenceCastsPreserveProvedVerticalComparisonWidths() {
        val original = javaFile.readText()
        fun body(op: String) = javaFile.writeText(original.replace(
            "int height(World world) { return world.floorOld(); }",
            "boolean height(World world) { Object box = Integer.valueOf(world.floorOld()); " +
                "var y = (java.io.Serializable) (box); return ((Number) y).longValue() + 32L $op 31L; }"))
        body(">")
        refused("yarn", "Fixed vertical bound")
        body(">=")
        assertEquals(0, run(preview = true).totalErrors)
    }

    @Test fun integralConversionsRetainTheProvedComparisonWidth() {
        val original = javaFile.readText()
        for (term in listOf("Integer.valueOf(world.floorOld()).intValue()",
            "Integer.valueOf(world.floorOld()).longValue()", "Long.valueOf(world.floorOld()).longValue()")) {
            fun body(op: String) = javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
                "boolean height(World world) { return $term + 32L $op 31L; }"))
            body(">")
            refused("yarn", "Fixed vertical bound")
            body(">=")
            assertEquals(0, run(preview = true).totalErrors, term)
        }
    }

    @Test fun boxedVerticalAliasesPreserveProvedComparisonWidths() {
        val original = javaFile.readText()
        for (alias in listOf("Integer y = world.floorOld();", "Long y = (long) world.floorOld();")) {
            fun body(op: String) = javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
                "boolean height(World world) { $alias return (y) + 32L $op 31L; }"))
            body(">")
            refused("yarn", "Fixed vertical bound")
            body(">=")
            assertEquals(0, run(preview = true).totalErrors, alias)
        }
    }

    @Test fun refusesComparisonsWithoutASingleProvedVerticalTerm() {
        val original = javaFile.readText()
        for (condition in listOf(
            "world.floorOld() - 128 < world.floorOld() + 128",
            "world.floorOld() == -world.floorOld()",
            "(short) world.floorOld() < 19",
            "(flag ? world.floorOld() : 12) < 20"
        )) {
            javaFile.writeText(original.replace("int height(World world) { return world.floorOld(); }",
                "boolean height(World world, boolean flag) { return $condition; }"))
            refused("yarn", "Unresolved vertical bound")
        }
    }

    @Test fun evaluatesVerticalOperandsWithJavaPromotionAndOverflow() {
        val original = javaFile.readText()
        val signature = "int height(World world) { return world.floorOld(); }"
        for (limit in listOf("(1 << 8)", "(1 << 40L)", "((int)(1L << 72))", "(128 + 128)",
            "(0x7fffffff + 0x7fffffff + 258)", "((char) 0x10100)", "((byte) 192)",
            "((short) 0xffc0)", "(-1 >>> 24)", "((~0 ^ -257) * 2 / 2)", "(true ? 256 : 12)")) {
            javaFile.writeText(original.replace("world.floorOld()", "$limit - world.floorOld()"))
            refused("yarn", "Fixed vertical bound")
        }
        javaFile.writeText(original.replace(signature,
            "int height(World world) { int h = world.floorOld(); return (h + 1) < (512 % 257) ? 1 : 2; }"))
        refused("yarn", "Fixed vertical bound")
        javaFile.writeText(original.replace(signature,
            "int height(World world, int limit) { return (limit << 1) - world.floorOld(); }"))
        refused("yarn", "Unresolved vertical bound")
        javaFile.writeText(original.replace(signature,
            "int height(World world) { return (byte) (128 + 128) - world.floorOld() + 1; }"))
        assertEquals(0, run().totalErrors)
    }

    @Test fun onlyMiddlePositionArgumentIsAVerticalBound() {
        val original = javaFile.readText()
        fun position(y: String) = original.replace("class Example {", """
            class Example {
                Object position(int unknown) {
                    return new net.minecraft.util.math.BlockPos(128 + 128, $y, (1 << 8));
                }
        """.trimIndent())
        javaFile.writeText(position("128 + 128"))
        refused("yarn", "Fixed vertical bound")
        javaFile.writeText(position("unknown"))
        refused("yarn", "Unresolved vertical bound")
        fun comparison(axis: String) = position("42").replace("class Example {", """
            class Example {
                boolean check(net.minecraft.util.math.BlockPos pos) { return pos.get$axis() < (1 << 8); }
        """.trimIndent())
        javaFile.writeText(comparison("Y"))
        refused("yarn", "Fixed vertical bound")
        javaFile.writeText(comparison("X"))
        assertEquals(0, run(preview = true).totalErrors)
        javaFile.writeText(comparison("Z"))
        assertEquals(0, run().totalErrors)
    }

    @Test fun parameterShadowsFieldInOneMethodAndLambdaInAnother() {
        val original = javaFile.readText().replace("class Example {", """
            class Example {
                NbtCompound value;
                String field() { return value.readOld(key()); }
                String parameter(Local value) { return value.readOld(key()); }
                java.util.function.Function<Local, String> fn = value -> value.readOld(key());
                String commented() { return this.value./* keep */readOld("readOld"); }
        """.trimIndent())
        javaFile.writeText(original)
        val result = run()
        assertEquals(0, result.totalErrors, result.toString())
        val source = javaFile.readText()
        assertTrue("field() { return value.readNew(key()); }" in source)
        assertTrue("parameter(Local value) { return value.readOld(key()); }" in source)
        assertTrue("value -> value.readOld(key());" in source)
        assertTrue("this.value./* keep */readNew(\"readOld\")" in source)
    }

    @Test fun rejectsUnprovenMappingsAndReboundOverloads() {
        assertFailsWith<IllegalArgumentException> {
            YarnNames("tiny\t2\t0\tintermediary\tnamed\nc\ta\tb\nc\tc\tb\n".reader())
        }
        val before = snapshot()
        val conflicting = fixturePair(overload = true)
        val result = Pipeline(provider.passes { conflicting }).run(project)
        assertTrue("binding" in result.passResults.last().refusals.single().reason)
        assertEquals(before, snapshot())
    }

    @Test fun detectsConcurrentEditsBeforeOpeningAnyOutput() {
        val edits = EditPlan(project, false)
        edits.rule = "test"
        edits.replace(build, "changed")
        edits.replace(mod, "changed")
        mod.writeText("author change")
        val before = snapshot()
        assertFailsWith<IllegalArgumentException> { edits.publish() }
        assertEquals(before, snapshot())
    }

    @Test fun publicationRollsBackIfSecondMoveFails() {
        val before = snapshot()
        val edits = EditPlan(project, false)
        edits.rule = "test"
        edits.replace(build, "changed")
        edits.replace(mod, "changed")
        var count = 0
        assertFailsWith<IOException> {
            edits.publish { from, to ->
                if (++count == 2) throw IOException("simulated second move failure")
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        assertEquals(2, count)
        assertEquals(before, snapshot())
    }

    private fun twoEdits() = EditPlan(project, false).apply {
        rule = "test"
        replace(build, "changed build")
        replace(mod, "changed descriptor")
    }

    private fun install(from: Path, to: Path) {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Test fun cleanupFailureAfterCommitIsOnlyAWarning() {
        var retained: Path? = null
        val passes = provider.passes(publish = { plan ->
            plan.publish(remove = { file ->
                if (retained == null) {
                    retained = file
                    throw IOException("cannot delete $file")
                }
                Files.deleteIfExists(file)
            })
        }) { sdk }
        val result = Pipeline(passes).run(project)
        assertEquals(0, result.totalErrors)
        assertEquals(6, result.totalChanges)
        assertTrue("world.floorNew()" in javaFile.readText())
        val note = result.passResults.last().notes.single()
        assertEquals("Cleanup warnings", note.section)
        assertTrue(requireNotNull(retained).fileName.toString() in note.text && temp.toString() !in note.text)
        assertTrue(Files.exists(requireNotNull(retained)))
    }

    @Test fun cleanupPreservesReoccupiedStageNameAfterMoveThrows() {
        val before = snapshot()
        val failure = IOException("post-rename")
        lateinit var reused: Path
        val removed = mutableListOf<Path>()
        val error = assertFailsWith<IOException> {
            twoEdits().publish(remove = { removed.add(it); Files.deleteIfExists(it) }) { from, to ->
                install(from, to)
                if (to == mod) {
                    reused = from
                    from.writeText("new occupant")
                    throw failure
                }
            }
        }
        assertTrue(error === failure)
        assertTrue(reused !in removed)
        assertEquals(before + (project.relativize(reused) to "new occupant"), snapshot())
        assertTrue(error.suppressed.any { reused.fileName.toString() in it.message.orEmpty() })
    }

    @Test fun cleanupChecksBackupIdentityEvenWhenContentsAreIdentical() {
        val original = build.readText()
        val held = temp.resolve("original-backup")
        lateinit var reused: Path
        val removed = mutableListOf<Path>()
        val notes = twoEdits().publish(remove = { removed.add(it); Files.deleteIfExists(it) }) { from, to ->
            install(from, to)
            if (to == build) {
                reused = Files.list(project).use { files ->
                    files.filter { it.fileName.toString().endsWith(".tmp") && it.readText() == original }
                        .toList().single()
                }
                Files.move(reused, held)
                Files.copy(held, reused, StandardCopyOption.COPY_ATTRIBUTES)
                assertTrue(!Files.isSameFile(held, reused))
            }
        }
        assertTrue(reused !in removed)
        assertEquals(original, reused.readText())
        assertEquals("changed build", build.readText())
        assertEquals("changed descriptor", mod.readText())
        assertEquals("Cleanup warnings", notes.single().section)
        assertTrue(reused.fileName.toString() in notes.single().text)
    }

    @Test fun cleanupRechecksEachAnchorImmediatelyBeforeRemovingIt() {
        val outside = temp.resolve("outside")
        outside.writeText("unrelated")
        lateinit var anchor: Path
        var swapped = false
        val notes = twoEdits().publish(remove = { file ->
            if (!swapped) {
                assertTrue(file != anchor)
                Files.move(anchor, temp.resolve("held-anchor"))
                Files.createSymbolicLink(anchor, outside)
                swapped = true
            }
            Files.deleteIfExists(file)
        }) { from, to ->
            if (to == mod) anchor = from.resolveSibling("${from.fileName}.identity")
            install(from, to)
        }
        assertTrue(swapped && Files.isSymbolicLink(anchor))
        assertEquals("unrelated", outside.readText())
        assertEquals("Cleanup warnings", notes.single().section)
        assertTrue(anchor.fileName.toString() in notes.single().text)
    }

    @Test fun exceptionAfterLastRenameRollsBackThatFileToo() {
        val before = snapshot()
        val error = assertFailsWith<IOException> {
            twoEdits().publish { from, to ->
                install(from, to)
                if (to == mod) throw IOException("after final move")
            }
        }
        assertEquals("after final move", error.message)
        assertEquals(before, snapshot())
    }

    @Test fun rechecksLaterDestinationAndFullInventory() {
        val original = build.readText()
        var moves = 0
        assertFailsWith<IllegalArgumentException> {
            twoEdits().publish { from, to ->
                install(from, to)
                if (++moves == 1) mod.writeText("concurrent change")
            }
        }
        assertEquals(1, moves)
        assertEquals(original, build.readText())
        assertEquals("concurrent change", mod.readText())
        val added = javaFile.resolveSibling("Added.java")
        assertFailsWith<IllegalArgumentException> {
            twoEdits().publish { from, to ->
                install(from, to)
                if (to == build) added.put("class Added {}")
            }
        }
        assertEquals(original, build.readText())
        assertEquals("concurrent change", mod.readText())
        assertTrue(Files.exists(added))
    }

    @Test fun rollbackDoesNotOverwriteWriterOrLosePrimaryFailureAndRecoveryCopy() {
        val original = build.readText()
        val failure = IOException("primary failure")
        val thrown = assertFailsWith<IOException> {
            twoEdits().publish(remove = { throw IOException("cleanup failure") }) { from, to ->
                if (to == mod) {
                    build.writeText("author edit")
                    throw failure
                }
                install(from, to)
            }
        }
        assertTrue(thrown === failure)
        assertEquals("author edit", build.readText())
        val recovery = thrown.suppressed.single { "restoring from" in it.message.orEmpty() }
        val backup = project.resolve(requireNotNull(recovery.message).substringAfter("restoring from "))
        assertEquals(original, backup.readText())
        assertTrue(thrown.suppressed.any { it.cause?.message == "cleanup failure" })
    }

    @Test fun disjointRootsProducePortableReportsWithoutSourceOrDiagnosticLeaks() {
        val other = temp.resolve("sibling")
        val secret = "private-canary-429"
        val original = javaFile.readText()
        val ctx = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate.parse("fabric@1.17.1"),
            PlatformCoordinate.parse("fabric@1.18.2")), allowExperimental = true)
        fun reports(root: Path, broken: Boolean): Pair<String, String> {
            if (root != project) for ((file, text) in snapshot()) root.resolve(file).put(text.trimEnd())
            val source = root.resolve(project.relativize(javaFile))
            source.writeText(original.replace("/* once */", "/* $secret ${root.toUri()} */") +
                if (broken) "\nclass Broken { /* $secret ${root.toUri()} */" else "")
            val result = Pipeline(provider.passes { sdk }, dryRun = true, migrationContext = ctx).run(root)
            val last = result.passResults.last()
            assertEquals(if (broken) 1 else 0, result.totalErrors)
            val path = if (broken) last.refusals.single().file else last.changes.single { it.ruleId == "fabric1171.yarn" }.file
            assertEquals("src/main/java/example/Example.java", path.toString())
            val md = temp.resolve("report.md")
            val json = temp.resolve("ledger.json")
            // The Markdown writer prints excerpts only for medium/low confidence changes.
            val visible = result.copy(passResults = result.passResults.map { pass ->
                pass.copy(changes = pass.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            })
            ReportGenerator().apply { generate(visible, md); generateRuleReport(result, json) }
            val output = md.readText() to json.readText()
            assertTrue("src/main/java/example/Example.java:" in output.first)
            if (broken) assertTrue("src/main/java/example/Example.java" in output.second)
            else assertTrue("Before:" in output.first && "After:" in output.first)
            val all = output.first + output.second + last.changes
            for (canary in listOf(secret, temp.toString(), temp.fileName.toString(), root.toUri().toString())) {
                assertTrue(canary !in all)
            }
            return output
        }
        for (broken in listOf(false, true)) {
            assertEquals(reports(project, broken), reports(other, broken))
        }
        val privateFailure = Pipeline(provider.passes { throw IOException("$secret at $temp") }).run(project)
        val refusal = privateFailure.passResults.single().refusals.single()
        assertEquals(".", refusal.file.toString())
        assertEquals("Project or SDK I/O failed", refusal.reason)
    }

    // Synthetic symbols exercise the binding algorithm. They are not a claim about published Yarn names.
    private fun fixturePair(overload: Boolean = false): Fabric1171Sdk {
        fun side(target: Boolean): YarnNames.Side {
            val prefix = if (target) "New" else "Old"
            val root = temp.resolve(prefix)
            val classes = root.resolve("classes").createDirectories()
            val sources = mutableListOf<String>()
            val tiny = StringBuilder("tiny\t2\t0\tintermediary\tnamed\n")
            fun type(name: String, body: String = "", kind: String = "class") {
                val leaf = name.substringAfterLast('.')
                val file = root.resolve("src/${name.replace('.', '/')}.java")
                file.put("package ${name.substringBeforeLast('.')}; public $kind $leaf { $body }")
                sources.add(file.toString())
                tiny.append("c\tintermediary/$leaf\t${name.replace('.', '/')}\n")
            }
            val extra = if (target && overload) "public String readNew(String s) { return s; }" else ""
            type("net.minecraft.nbt.NbtCompound", "public String read$prefix(Object s) { return null; } $extra")
            tiny.append("\tm\t(Ljava/lang/Object;)Ljava/lang/String;\tmethod_1\tread$prefix\n")
            if (extra.isNotEmpty()) tiny.append("\tm\t(Ljava/lang/String;)Ljava/lang/String;\tmethod_5\treadNew\n")
            type("net.minecraft.world.World", "public int floor$prefix() { return 1; } " +
                "public short short$prefix() { return 1; } public byte byte$prefix() { return 1; }")
            tiny.append("\tm\t()I\tmethod_2\tfloor$prefix\n")
            tiny.append("\tm\t()S\tmethod_7\tshort$prefix\n")
            tiny.append("\tm\t()B\tmethod_8\tbyte$prefix\n")
            type("net.minecraft.util.math.BlockPos", "public BlockPos(int x, int y, int z) {} " +
                "public int getX(){return 0;} public int getY(){return 0;} public int getZ(){return 0;}")
            for (axis in listOf("X", "Y", "Z")) tiny.append("\tm\t()I\tmethod_$axis\tget$axis\n")
            type("net.minecraft.world.gen.feature.Feature", "public int count$prefix() { return 1; }" +
                if (!target) "public int removed() { return 1; }" else "")
            tiny.append("\tm\t()I\tmethod_3\tcount$prefix\n")
            if (!target) tiny.append("\tm\t()I\tmethod_6\tremoved\n")
            type("net.minecraft.client.MinecraftClient", "public void show$prefix(String s) {}")
            tiny.append("\tm\t(Ljava/lang/String;)V\tmethod_4\tshow$prefix\n")
            type("net.minecraft.world.gen.chunk.ChunkGenerator")
            type("net.minecraft.util.math.noise.NoiseSampler")
            type("org.spongepowered.asm.mixin.Mixin", "Class<?> value();", "@interface")
            val status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "--release",
                if (target) "17" else "16", "-d", classes.toString(), *sources.toTypedArray())
            assertEquals(0, status)
            return YarnNames.Side(listOf(classes), YarnNames(tiny.toString().reader()))
        }
        return Fabric1171Sdk(side(false), side(true), "1.17.1+build.1", "1.18.2+build.4",
            "0.12.0", "0.16.10", "0.40.0+1.17.1", "0.77.0+1.18.2", setOf("fabric"))
    }
}
