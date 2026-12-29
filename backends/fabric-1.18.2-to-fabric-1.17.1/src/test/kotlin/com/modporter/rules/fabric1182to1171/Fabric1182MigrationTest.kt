package com.modporter.rules.fabric1182to1171

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class Fabric1182MigrationTest {
    @TempDir lateinit var temp: Path
    private var projectName = "project"
    private val root get() = temp.resolve(projectName)
    private val build get() = root.resolve("build.gradle")
    private val props get() = root.resolve("gradle.properties")
    private val java get() = root.resolve("src/main/java/demo/Example.java")
    private val mod get() = root.resolve("src/main/resources/fabric.mod.json")
    private val pack get() = mod.resolveSibling("pack.mcmeta")
    private val wrapper get() = root.resolve("gradle/wrapper/gradle-wrapper.properties")
    private val route = requireNotNull(MigrationRoutes.get("fabric-1.18.2-to-fabric-1.17.1"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)

    private fun put(path: Path, contents: String) {
        Files.createDirectories(path.parent)
        path.writeText(contents)
    }

    private fun fixture() {
        put(props, """
            minecraft_version=1.18.2
            yarn_mappings=1.18.2+build.4
            loader_version=0.16.10
            loom_version=1.6.12
            mod_version=1.18.2
        """.trimIndent() + "\n")
        put(build, """
            plugins { id "fabric-loom" version "${'$'}{loom_version}" }
            // minecraft "com.mojang:minecraft:1.18.2"
            version = project.mod_version
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
            }
            java {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            tasks.withType(JavaCompile).configureEach { it.options.release = 17 }
        """.trimIndent())
        put(root.resolve("settings.gradle"), """
            pluginManagement { repositories { maven { url = 'https://maven.fabricmc.net/' }; gradlePluginPortal() } }
            rootProject.name = 'example'
        """.trimIndent())
        put(wrapper, "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.6-bin.zip\n")
        put(java, """
            package demo;
            import net.minecraft.util.math.MathHelper;
            class Example {
                String message = "MathHelper.newName(i++)";
                int once(int i) { return MathHelper.newName(/* keep */ i++); }
                int nested(int i) { return MathHelper.newName(MathHelper.newName(i)); }
                static class Local { int newName(int i) { return i; } int getBottomY() { return -64; } }
                int unrelatedHeight(Local other) { return other.getBottomY(); }
                int shadow(Local MathHelper) { return MathHelper.newName(42); }
                int unrelated(Local other) { return other.newName(1); }
            }
        """.trimIndent())
        put(mod, """{"schemaVersion":1,"id":"example","version":"1.18.2","depends":{"minecraft":"1.18.x","java":">=17","fabricloader":">=0.16.10"}}""")
        put(pack, """{"pack":{"pack_format":8,"description":"pack_format 8"},"extra":{"pack_format":8}}""")
    }

    // Synthetic signatures exercise the resolver and actual SDK lock reader. They are not Yarn release evidence.
    private fun archive(name: String, files: Map<String, ByteArray>): Path {
        val path = temp.resolve(name)
        JarOutputStream(Files.newOutputStream(path)).use { jar ->
            for ((entry, bytes) in files) {
                jar.putNextEntry(JarEntry(entry))
                jar.write(bytes)
                jar.closeEntry()
            }
        }
        return path
    }

    private fun endpoint(version: String, spelling: String, release: Int, intermediary: String): Pair<Path, Path> {
        val src = temp.resolve(version)
        val list = mapOf(
            "net.minecraft.util.math.MathHelper" to "public static int $spelling(int i) { return i; }",
            "net.minecraft.util.math.BlockPos" to "public BlockPos(int x, int y, int z) {}",
            "net.minecraft.world.World" to "public int getBottomY() { return 0; }",
            "net.minecraft.world.gen.NoiseConfig" to ""
        ).map { (fqn, body) ->
            val file = src.resolve(fqn.replace('.', '/') + ".java")
            put(file, "package ${fqn.substringBeforeLast('.')}; public class ${fqn.substringAfterLast('.')} { $body }")
            file.toString()
        }
        val mixin = src.resolve("org/spongepowered/asm/mixin/Mixin.java")
        put(mixin, "package org.spongepowered.asm.mixin; public @interface Mixin { String[] targets(); }")
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "--release", release.toString(), "-proc:none", mixin.toString(), *list.toTypedArray()))
        val files = (list + mixin.toString()).associate {
            val path = Path.of(it.removeSuffix(".java") + ".class")
            src.relativize(path).toString().replace('\\', '/') to Files.readAllBytes(path)
        }
        val game = archive("game-$version.jar", files + ("version.json" to """{"id":"$version"}""".toByteArray()))
        val tiny = "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_123\tnet/minecraft/util/math/MathHelper\n" +
            "\tm\t(I)I\t$intermediary\t$spelling\n"
        val mapping = archive("yarn-$version+build.4-v2.jar", mapOf("mappings/mappings.tiny" to tiny.toByteArray()))
        return game to mapping
    }

    private fun passes(targetId: String = "method_1", withApi: Boolean = false, files: PublicationFiles? = null): List<Pass> {
        val pair = if (withApi) lockedPair(targetId, "1.0+1.18.2", "0.9+1.17") else lockedPair(targetId)
        if (files != null) return backportPasses(files) { YarnSdk.open(pair) }
        return RulePacks.create(route.rulePacks.single(), context, PipelineOptions(sdkPair = pair))
    }

    private fun lockedPair(
        targetId: String = "method_1", sourceApi: String? = null, targetApi: String? = null,
        sourceExtra: Path? = null, targetExtra: Path? = null, duplicateGameOwner: Boolean = false
    ): SdkPair {
        val (source, oldMappings) = endpoint("1.18.2", "newName", 17, "method_1")
        val (target, newMappings) = endpoint("1.17.1", "oldName", 16, targetId)
        val loader = archive("loader.jar", mapOf("fabric.mod.json" to
            """{"id":"fabricloader","version":"0.16.10"}""".toByteArray()))
        val targetLoader = archive("target-loader.jar", mapOf("fabric.mod.json" to
            """{"id":"fabricloader","version":"0.16.14"}""".toByteArray()))
        fun artifact(file: Path): String {
            val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
            return """{"path":"${file.fileName}","sha256":"$hash"}"""
        }
        val lock = temp.resolve("sdk.json")
        if (duplicateGameOwner) {
            // JarOutputStream disallows duplicate names. Rename equal-length entries in both ZIP headers.
            val first = "net/minecraft/item/ItemStack.class"
            val second = "net/minecraft/item/ItemStacx.class"
            val entries = JarFile(source.toFile()).use { jar ->
                jar.entries().asSequence().associate { entry ->
                    entry.name to jar.getInputStream(entry).use { it.readBytes() }
                }
            }
            archive(source.fileName.toString(), entries + mapOf(first to byteArrayOf(1), second to byteArrayOf(2)))
            val raw = Files.readAllBytes(source).toString(Charsets.ISO_8859_1)
            assertEquals(3, raw.split(second).size)
            Files.write(source, raw.replace(second, first).toByteArray(Charsets.ISO_8859_1))
        }
        fun extra(file: Path?) = file?.let { "," + artifact(it) }.orEmpty()
        fun api(version: String?): String {
            if (version == null) return ""
            val file = archive("fabric-api-$version.jar", mapOf("fabric.mod.json" to
                """{"id":"fabric","version":"$version"}""".toByteArray()))
            return "," + artifact(file)
        }
        put(lock, """
            {"schema":"modporter.sdk-pair.v1","route":"${route.id}",
             "source":${artifact(source)},"target":${artifact(target)},
             "sourceClasspath":[${artifact(oldMappings)},${artifact(loader)}${api(sourceApi)}${extra(sourceExtra)}],
             "targetClasspath":[${artifact(newMappings)},${artifact(targetLoader)}${api(targetApi)}${extra(targetExtra)}]}
        """.trimIndent())
        return requireNotNull(SdkPair.resolve(lock, context))
    }

    private fun snapshot(): Map<String, String> = Files.walk(root).use { paths ->
        paths.toList().associate { root.relativize(it).toString() to
            if (Files.isDirectory(it)) "dir" else HexFormat.of().formatHex(Files.readAllBytes(it)) }
    }

    private fun refused(rule: String, stages: List<Pass> = passes()) {
        val before = snapshot()
        for (dry in listOf(true, false)) {
            val result = Pipeline(stages, dryRun = dry, migrationContext = context).run(root)
            assertEquals(0, result.totalChanges, result.toString())
            assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all { it.changes == 0 && it.hiddenChanges == 0 })
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == rule }, result.toString())
            assertTrue(result.passResults.all { it.fallbacks.isEmpty() })
            assertEquals(before, snapshot())
        }
    }

    @Test fun sdkRejectsSecondaryMinecraftOwnersAndDuplicateGameEntries() {
        fun reject(pair: SdkPair, owner: String) {
            val failure = assertFailsWith<IllegalArgumentException> { YarnSdk.open(pair) }
            assertEquals("Conflicting SDK owner $owner", failure.message)
        }
        val item = "net/minecraft/item/ItemStack.class"
        val nbt = "net/minecraft/nbt/NbtCompound.class"
        fun library(entry: String) = archive("library.jar", mapOf(entry to byteArrayOf(1)))
        reject(lockedPair(sourceExtra = library(item)), item)
        reject(lockedPair(targetExtra = library(nbt)), nbt)
        reject(lockedPair(sourceExtra = library("META-INF/versions/17/$item")), item)
        reject(lockedPair(duplicateGameOwner = true), item)
        val ordinary = library("example/ItemStack.class")
        assertTrue(ordinary in YarnSdk.open(lockedPair(targetExtra = ordinary)).target.classpath)
    }

    @Test fun aggregateMustMatchItsOwnEndpointEvenWhenTheLockHashIsValid() {
        fun reject(source: String, target: String, expected: String) {
            val pair = lockedPair(sourceApi = source, targetApi = target)
            val failure = assertFailsWith<IllegalArgumentException> { YarnSdk.open(pair) }
            assertEquals("Fabric API version is not bound to Minecraft $expected", failure.message)
        }
        reject("0.46.1+1.17", "0.46.1+1.17.1", "1.18.2")
        reject("0.77.0+1.18.2", "0.77.0+1.18.1", "1.17.1")
        reject("0.77.0+1.18", "0.46.1+1.17", "1.18.2")
        reject("0.77.0+1.18.2", "0.46.1+1.17.1-extra", "1.17.1")
        val valid = YarnSdk.open(lockedPair(sourceApi = "0.77.0+1.18.2", targetApi = "0.46.1+1.17.1"))
        assertEquals("0.77.0+1.18.2", valid.source.api?.version)
        assertEquals("0.46.1+1.17.1", valid.target.api?.version)
    }

    @Test fun renameThenThrowRestoresAllFilesAndReportsNoChanges() {
        fixture()
        val before = snapshot()
        val moved = mutableListOf<Path>()
        val files = object : PublicationFiles() {
            override fun move(from: Path, to: Path) {
                super.move(from, to)
                moved.add(to)
                if (to == pack) throw IOException("after rename")
            }
        }
        val result = Pipeline(passes(files = files)).run(root)
        assertEquals(0, result.totalChanges)
        assertEquals(pack, moved.last())
        val refusal = result.passResults.last().refusals.single()
        assertEquals(COMMIT, refusal.ruleId)
        assertEquals("I/O failure during $COMMIT", refusal.reason)
        assertEquals(before, snapshot())
    }

    @Test fun indirectAndOutsideFilesAreRejectedBeforePlanning() {
        fixture()
        val outside = temp.resolve("outside")
        outside.writeText("sentinel")
        val link = Files.createSymbolicLink(root.resolve("alias"), temp)
        val plan = BackportPlan(root, true)
        val before = snapshot()
        for (path in listOf(outside, root.resolve("../outside"), link.resolve("outside"), root.resolve("src/../build.gradle"))) {
            assertFailsWith<IllegalArgumentException> { plan.read(path) }
        }
        assertEquals(before, snapshot())
        assertEquals("sentinel", outside.readText())
    }

    @Test fun exactLoaderPinsFollowBothSdkEndpointsAndKeepUnrelatedStrings() {
        fixture()
        mod.writeText(mod.readText().replace(">=0.16.10", "0.16.10")
            .replaceFirst("{", """{"description":"0.16.10","mixins":[],"""))
        val result = Pipeline(passes()).run(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("loader_version=0.16.14" in props.readText())
        assertTrue(""""fabricloader":"0.16.14"""" in mod.readText())
        assertTrue(""""description":"0.16.10"""" in mod.readText())
    }

    @Test fun rejectNestedDecoyDependencyWithoutEditingGradleOrJava() {
        fixture()
        build.writeText("// } dependencies { minecraft 'ignored' }\n" +
            build.readText().replace("dependencies {", "repositories { dependencies { } }\ndependencies {"))
        refused(BUILD)
    }

    @Test fun escapedMixinMetadataBlocksTheTransaction() {
        fixture()
        mod.writeText(mod.readText().replaceFirst("{", """{"m\u0069xins":["custom.json"],"""))
        refused(METADATA)
    }

    @Test fun rejectsCompilerAliasesInBothGamesMappingsAndLibraries() {
        val clean = lockedPair()
        YarnSdk.open(clean)
        val lock = clean.source.resolveSibling("sdk.json")
        val original = lock.readText()
        val owner = "net/minecraft/item/Shadow.class"
        fun digest(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        for (path in listOf(clean.source, clean.target) + clean.sourceClasspath + clean.targetClasspath) {
            val bytes = Files.readAllBytes(path)
            val entries = JarFile(path.toFile()).use { jar ->
                jar.entries().asSequence().associate { it.name to jar.getInputStream(it).use { input -> input.readBytes() } }
            }
            fun inject(extra: String, duplicate: Boolean = false): SdkPair {
                val alias = "net/minecraft/item/Shadox.class"
                JarOutputStream(Files.newOutputStream(path)).use { out ->
                    for ((name, content) in entries + (extra to byteArrayOf(1))) {
                        out.putNextEntry(JarEntry(name))
                        out.write(content)
                        out.closeEntry()
                    }
                    if (duplicate) {
                        out.putNextEntry(JarEntry(alias))
                        out.write(2)
                        out.closeEntry()
                    }
                }
                if (duplicate) {
                    // Replace equal-length names in the local and central headers.
                    val raw = Files.readAllBytes(path).toString(Charsets.ISO_8859_1)
                    assertEquals(3, raw.split(alias).size)
                    Files.write(path, raw.replace(alias, owner).toByteArray(Charsets.ISO_8859_1))
                }
                lock.writeText(original.replace(digest(bytes), digest(Files.readAllBytes(path))))
                return requireNotNull(SdkPair.resolve(lock, context))
            }
            for (name in listOf("/$owner", "$owner/", "net//minecraft/item/Shadow.class", "net/./minecraft/item/Shadow.class",
                "net/../$owner", "net\\minecraft\\item\\Shadow.class", "META-INF/versions/16//$owner")) {
                val sdk = inject(name)
                val error = assertFailsWith<IllegalArgumentException>("$path: $name") { YarnSdk.open(sdk) }
                assertEquals("Noncanonical SDK class entry", error.message)
            }
            val versioned = inject("META-INF/versions/16/$owner")
            val versionError = assertFailsWith<IllegalArgumentException> { YarnSdk.open(versioned) }
            assertEquals("Conflicting SDK owner $owner", versionError.message)
            val conflict = inject(owner, duplicate = path == clean.source || path == clean.target)
            val error = assertFailsWith<IllegalArgumentException> { YarnSdk.open(conflict) }
            assertEquals("Conflicting SDK owner $owner", error.message)
            YarnSdk.open(inject("META-INF/versions/16/example/Shadow.class"))
            Files.write(path, bytes)
            lock.writeText(original)
        }
    }

    @Test fun rejectsLinkedArtifactsEvenWithTheCorrectDigestAndAnInTreeTarget() {
        val clean = lockedPair()
        val lock = clean.source.resolveSibling("sdk.json")
        val original = lock.readText()
        for (artifact in listOf(clean.source, clean.targetClasspath.first())) {
            val name = artifact.fileName.toString()
            val directory = Files.createDirectory(lock.resolveSibling("real-$name"))
            val copy = Files.copy(artifact, directory.resolve(name))
            Files.createSymbolicLink(lock.resolveSibling("link-$name"), copy)
            Files.createSymbolicLink(lock.resolveSibling("parent-$name"), directory)
            for (alias in listOf("link-$name", "parent-$name/$name")) {
                lock.writeText(original.replace("\"$name\"", "\"$alias\""))
                val error = assertFailsWith<IllegalArgumentException> { SdkPair.resolve(lock, context) }
                assertEquals("SDK artifact outside the lock directory", error.message)
            }
            lock.writeText(original.replace("\"$name\"", "\"real-$name/$name\""))
            YarnSdk.open(requireNotNull(SdkPair.resolve(lock, context)))
            lock.writeText(original)
        }
    }

    @Test fun rejectIndirectSdkLockBeforeReadingItsPayload() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.18.2-to-fabric-1.17.1"))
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

    @Test fun reportsRedactCredentialSegmentsAndUntrustedContextEvidence() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.18.2-to-fabric-1.17.1"))
        val facts = listOf("/private/sdk-canary: loader=fabric", "src/../sdk-canary: minecraft=1.17.1",
            "src/main/resources/fabric.mod.json: loader=fabric")
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), sourceEvidence = facts, allowExperimental = true)
        val result = com.modporter.core.pipeline.PipelineResult(emptyList(), false, migrationContext = context)
        val markdown = temp.resolve("evidence.md")
        ReportGenerator().generate(result, markdown)
        assertTrue("sdk-canary" !in markdown.readText())
        assertEquals(2, markdown.readText().lines().count { it == "- Source evidence: [redacted]" })
        assertTrue(facts.last() in markdown.readText())
        for (segment in listOf("\$HOMEPATH", "\$HOME", "token=CANARY")) {
            val safe = com.modporter.report.publicPath(Path.of("src", segment, "Bad.java"))
            assertTrue(segment !in safe.toString() && safe.fileName.toString() == "Bad.java")
        }
    }

    @Test fun previewIsReadOnlyAndAllEditsWaitForTheFinalPass() {
        fixture()
        val stages = passes()
        assertEquals(listOf(setOf(BUILD), setOf(API), setOf(METADATA, PACK), setOf(COMMIT)),
            stages.map { it.registeredRuleIds })
        val before = snapshot()
        val dry = Pipeline(stages, dryRun = true, migrationContext = context).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertTrue(dry.totalChanges > 0)
        assertEquals(before, snapshot())
        for (stage in stages.dropLast(1)) {
            val result = stage.apply(root)
            assertEquals(0, result.errorCount, result.toString())
            assertEquals(0, result.changeCount)
            assertEquals(before, snapshot())
        }
        val installed = stages.last().apply(root)
        assertEquals(0, installed.errorCount)
        assertEquals(dry.totalChanges, installed.changeCount)
        assertEquals(setOf(BUILD, API, METADATA, PACK), installed.changes.map { it.ruleId }.toSet())
        assertTrue(installed.ruleOutcomes().all { it.registered })
        assertTrue("minecraft_version=1.17.1" in props.readText())
        assertTrue("yarn_mappings=1.17.1+build.4" in props.readText())
        assertTrue("loom_version=1.8.13" in props.readText())
        assertTrue("mod_version=1.18.2" in props.readText())
        assertTrue("VERSION_16" in build.readText() && "options.release = 16" in build.readText())
        assertTrue("// minecraft \"com.mojang:minecraft:1.18.2\"" in build.readText())
        assertTrue("gradle-8.10.2-bin.zip" in wrapper.readText() && "distributionSha256Sum=" in wrapper.readText())
        assertTrue(">=1.17.1 <1.18" in mod.readText() && ">=16" in mod.readText() && "\"version\":\"1.18.2\"" in mod.readText())
        assertEquals("""{"pack":{"pack_format":7,"description":"pack_format 8"},"extra":{"pack_format":8}}""", pack.readText())
        val output = java.readText()
        assertTrue("MathHelper.oldName(/* keep */ i++)" in output)
        assertTrue("MathHelper.oldName(MathHelper.oldName(i))" in output)
        assertEquals(2, Regex("""i\+\+""").findAll(output).count()) // One expression and one string.
        assertTrue("\"MathHelper.newName(i++)\"" in output)
        assertTrue("MathHelper.newName(42)" in output && "other.newName(1)" in output)
    }

    @ParameterizedTest
    @ValueSource(strings = ["plugins { id 'other' }", "apply plugin: 'other'", "dependencies { minecraft 'x' }",
        "if (flag) { sourceCompatibility = 17 }", "def minecraft_version = '1.18.2'", "alias(libs.plugins.loom)",
        "dependencies { modImplementation 'unknown:api:1.18.2' }", "tasks.withType(JavaCompile) { options.release = 17 }",
        "repositories { repo -> mavenCentral() }", "repositories { mavenCentral() }.clear()", "/* unfinished"])
    fun ambiguousOrUnsupportedBuildIsAtomic(extra: String) {
        fixture()
        build.writeText(build.readText() + "\n" + extra)
        refused(BUILD)
    }

    @Test fun catalogDuplicatePropertyAndParallelBuildAreRejected() {
        val stages = passes()
        for (case in listOf("catalog", "duplicate", "both", "missing")) {
            fixture()
            when (case) {
                "catalog" -> put(root.resolve("gradle/libs.versions.toml"), "[plugins]")
                "duplicate" -> props.writeText(props.readText() + "minecraft_version=1.18.2\n")
                "both" -> put(root.resolve("build.gradle.kts"), "")
                "missing" -> props.writeText(props.readText().replace("yarn_mappings=", "other="))
            }
            refused(BUILD, stages)
            if (case == "catalog") Files.delete(root.resolve("gradle/libs.versions.toml"))
            if (case == "both") Files.delete(root.resolve("build.gradle.kts"))
        }
    }

    @Test fun exactMinecraftConstraintAndKotlinLiterals() {
        fixture()
        Files.delete(build)
        props.writeText("mod_version=1.18.2\n")
        val kotlinBuild = root.resolve("build.gradle.kts")
        put(kotlinBuild, """
            plugins { id("fabric-loom") version "1.6.12" }
            dependencies {
                minecraft("com.mojang:minecraft:1.18.2")
                mappings("net.fabricmc:yarn:1.18.2+build.4:v2")
                modImplementation("net.fabricmc:fabric-loader:0.16.10")
            }
            tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
        """.trimIndent())
        mod.writeText(mod.readText().replace("1.18.x", "1.18.2"))
        val stages = passes()
        val valid = kotlinBuild.readText()
        kotlinBuild.writeText(valid.replace("id(\"fabric-loom\")", "id 'fabric-loom'"))
        refused(BUILD, stages)
        kotlinBuild.writeText(valid)
        val result = Pipeline(stages).run(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("minecraft:1.17.1" in kotlinBuild.readText() && "release.set(16)" in kotlinBuild.readText())
        assertTrue("\"minecraft\":\"1.17.1\"" in mod.readText())
    }

    @Test fun missingSdkOrUnboundFabricApiFailsClosed() {
        fixture()
        refused(BUILD, RulePacks.create(route.rulePacks.single(), context, PipelineOptions()))
        build.writeText(build.readText().replace("dependencies {",
            "dependencies {\n    modImplementation \"net.fabricmc.fabric-api:fabric-api:1.0+1.18.2\""))
        mod.writeText(mod.readText().replace("\"depends\":{", "\"depends\":{\"fabric\":\"1.0+1.18.2\","))
        refused(BUILD)
        val result = Pipeline(passes(withApi = true)).run(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("fabric-api:0.9+1.17" in build.readText() && "\"fabric\":\"0.9+1.17\"" in mod.readText())
    }

    @Test fun unsupportedPluginInsideTheOnlyPluginsBlockRejects() {
        fixture()
        build.writeText(build.readText().replace("plugins {", "plugins { id 'unreviewed.plugin';"))
        refused(BUILD)
    }

    @ParameterizedTest
    @ValueSource(strings = ["sealed class Foo permits Bar {} final class Bar extends Foo {}",
        "class Foo { java.util.HexFormat format; }", "class Foo { java.util.random.RandomGenerator rng; }",
        "@org.spongepowered.asm.mixin.Mixin(targets = \"net.minecraft.Foo\") class Foo {}",
        "class Foo { net.minecraft.world.gen.NoiseConfig config; }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, -64, 0); }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, 128 + 128, 0); }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, 1 << 40L, 0); }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, (int)((1L << 40) >>> 32), 0); }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, (byte)255, 0); }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, (char)-1, 0); }",
        "class Foo { Object p = new net.minecraft.util.math.BlockPos(0, Integer.MAX_VALUE + 1, 0); }",
        "class Foo { Object p(int y) { return new net.minecraft.util.math.BlockPos(0, y + 1, 0); } }",
        "class Foo extends net.minecraft.util.math.BlockPos { Foo() { super(0, 256, 0); } }",
        "class Foo { static final int Y = 319; Object p = new net.minecraft.util.math.BlockPos(0, Y, 0); }",
        "class Foo { int y(net.minecraft.world.World w) { return w.getBottomY(); } }",
        "class Foo { int run() { return Missing.newName(1); } }",
        "class Foo { int run() { return MathHelper.newName(1, 2); } }",
        "class Foo { java.util.function.IntUnaryOperator f = MathHelper::newName; }"])
    fun unsupportedJavaNeverPublishesEarlierEdits(declaration: String) {
        fixture()
        java.writeText(java.readText() + "\n" + declaration)
        refused(API)
    }

    @Test fun verticalArithmeticUsesJavaWidthsAndIgnoresHorizontalBounds() {
        fixture()
        java.writeText(java.readText() + """

            class Positions {
                static final char OFFSET = 'A';
                Object check(int x, int z) {
                    new net.minecraft.util.math.BlockPos(128 + 128, -1 >>> 24, -64);
                    new net.minecraft.util.math.BlockPos(x, (1 << 32L) + OFFSET, z);
                    new net.minecraft.util.math.BlockPos(x, (int)((1L << 40) >>> 40), z);
                    new net.minecraft.util.math.BlockPos(x, (byte)257 + (short)65538, z);
                    new net.minecraft.util.math.BlockPos(x, (Integer.MAX_VALUE + 1) / Integer.MIN_VALUE, z);
                    new net.minecraft.util.math.BlockPos(x, (int)((Long.MAX_VALUE + 1) >>> 63), z);
                    return new net.minecraft.util.math.BlockPos(x, ((~0 & 511) ^ 256) * 2 / 2 % 256, z);
                }
                static class BlockPos { BlockPos(int x, int y, int z) {} }
                Object unrelated = new BlockPos(0, 128 + 128, 0);
            }
        """.trimIndent())
        val result = Pipeline(passes()).run(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(result.totalChanges > 0)
    }

    @Test fun absentIntermediaryAndAmbiguousTinyRowsRefuse() {
        fixture()
        refused(API, passes("method_2"))
        val row = "\tm\t(I)I\tmethod_1\tnewName"
        assertFailsWith<IllegalArgumentException> {
            YarnNames.parse(listOf("tiny\t2\t0\tintermediary\tnamed",
                "c\tnet/minecraft/class_123\tnet/minecraft/util/math/MathHelper", row, row))
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["[\"1.18.2\"]", "\"1.19.x\"", "\"1.18.2\",\"minecraft\":\"1.18.2\"",
        "\"1.18.x\",\"unknown\":\"*\"", "\"1.18.x\",\"\\u006dinecraft\":\"1.18.2\""])
    fun invalidDependencyRollsBackJavaAndBuild(value: String) {
        fixture()
        mod.writeText(mod.readText().replace("\"1.18.x\"", value))
        refused(METADATA)
    }

    @Test fun unverifiedMixinAndWorldDataReject() {
        fixture()
        val stages = passes()
        mod.writeText(mod.readText().replaceFirst("{", """{"mixins":["example.mixins.json"],"""))
        refused(METADATA, stages)
        fixture()
        put(mod.resolveSibling("data/demo/worldgen/placed_feature/example.json"), "{}")
        refused(METADATA, stages)
    }

    @Test fun latePackRefusalDoesNotPoisonAnotherRun() {
        fixture()
        val stages = passes()
        for (bad in listOf("9", "\"8\"", "8.0", "8,\"pack_format\":8")) {
            put(pack, """{"pack":{"pack_format":$bad}}""")
            refused(PACK, stages)
        }
        fixture()
        val ok = Pipeline(stages).run(root)
        assertEquals(0, ok.totalErrors, ok.toString())
        assertTrue("\"pack_format\":7" in pack.readText())
    }

    @Test fun staleInputOrWrongModeCannotPublish() {
        fixture()
        val stages = passes()
        for (pass in stages.dropLast(1)) assertEquals(0, pass.apply(root).errorCount)
        props.writeText(props.readText() + "# changed externally\n")
        val before = snapshot()
        assertTrue(stages.last().apply(root).errorCount > 0)
        assertEquals(before, snapshot())
        assertEquals(0, stages.first().analyze(root).errorCount)
        assertTrue(stages[1].apply(root).errorCount > 0)
        assertTrue(stages.last().apply(root).errorCount > 0)
        assertEquals(before, snapshot())
        assertFalse("1.17.1" in build.readText())
    }

    @Test fun cleanupFailureAfterLastMoveLeavesCommittedCountsAndWarning() {
        fixture()
        val moved = mutableListOf<Path>()
        val cleaned = mutableListOf<Path>()
        val files = object : PublicationFiles() {
            override fun move(from: Path, to: Path) {
                super.move(from, to)
                moved.add(to)
            }
            override fun cleanup(path: Path) {
                cleaned.add(path)
                if (cleaned.size == 1) throw AccessDeniedException(path.toString())
                super.cleanup(path)
            }
        }
        val result = Pipeline(passes(files = files), migrationContext = context).run(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(result.totalChanges > 0)
        assertEquals(setOf(build, props, wrapper, java, mod, pack), moved.toSet())
        assertEquals(moved.size, cleaned.size)
        assertTrue(Files.isRegularFile(cleaned.first()))
        assertTrue(cleaned.drop(1).none { Files.exists(it) })
        val note = result.passResults.last().notes.single()
        assertTrue("warning" in note.section && cleaned.first().fileName.toString() in note.text)
        assertFalse(temp.toString() in note.text)
        assertTrue("minecraft_version=1.17.1" in props.readText())
        assertTrue("\"pack_format\":7" in pack.readText())
    }

    @Test fun failedInstallKeepsPrimaryExceptionAndRecoveryCopyDespiteCleanupFailure() {
        fixture()
        val plan = BackportPlan(root, true)
        plan.files()
        val original = build.readText()
        plan.stage(build, listOf(Edit(0, "", "// staged\n")))
        plan.stage(props, listOf(Edit(0, "", "# staged\n")))
        val primary = IOException("install canary")
        var calls = 0
        lateinit var recovery: Path
        val files = object : PublicationFiles() {
            override fun move(from: Path, to: Path) {
                if (++calls == 2) throw primary
                super.move(from, to)
            }
            override fun restore(backup: Path, file: Path) {
                calls++
                recovery = backup
                throw AccessDeniedException(backup.toString())
            }
            override fun cleanup(path: Path) {
                throw AccessDeniedException(path.toString())
            }
        }
        assertSame(primary, assertFailsWith<IOException> { plan.publish(files) })
        assertEquals(3, calls)
        assertEquals(original, recovery.readText())
        assertTrue(primary.suppressed.any { recovery.toString() in it.message.orEmpty() })
        assertEquals(4, primary.suppressed.size)
        assertTrue(plan.notes.any { recovery.fileName.toString() in it.text && "build.gradle" in it.text })
        assertTrue(plan.notes.none { temp.toString() in it.text })
    }

    @Test fun finalMoveFailureRollsBackAndReportsNoAppliedChanges() {
        fixture()
        val before = snapshot()
        val files = object : PublicationFiles() {
            override fun move(from: Path, to: Path) {
                if (to == pack) throw AccessDeniedException(from.toString())
                super.move(from, to)
            }
        }
        val result = Pipeline(passes(files = files), migrationContext = context).run(root)
        assertEquals(before, snapshot())
        assertEquals(0, result.totalChanges)
        val refusal = result.passResults.last().refusals.single()
        assertEquals(COMMIT, refusal.ruleId)
        assertEquals("src/main/resources/pack.mcmeta", refusal.file.toString())
        assertTrue("Access denied" in refusal.reason)
        assertFalse(temp.toString() in refusal.reason)
    }

    @Test fun reportsAreIndependentOfProjectAndExceptionRoots() {
        val stages = passes()
        val generator = ReportGenerator()
        fun render(result: PipelineResult): List<String> {
            val md = temp.resolve("report.md")
            val json = temp.resolve("ledger.json")
            generator.generate(result, md)
            generator.generateRuleReport(result, json)
            return listOf(md.readText(), json.readText()).also { reports ->
                for (report in reports) {
                    for (canary in listOf(temp.toString(), "root-canary", "sdk-canary", "secret-canary")) {
                        assertFalse(canary in report)
                    }
                }
            }
        }
        fun runAt(name: String): List<List<String>> {
            projectName = name
            fixture()
            props.writeText(props.readText() + "password=secret-canary\n")
            val ok = Pipeline(stages, migrationContext = context).run(root)
            assertEquals(0, ok.totalErrors, ok.toString())
            val edits = ok.passResults.flatMap { it.changes }
            assertTrue(edits.any { it.file.toString() == "src/main/java/demo/Example.java" })
            assertTrue(edits.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
            // Exercise the Markdown change-detail branch as well as the real HIGH summary.
            val details = render(ok.copy(passResults = ok.passResults.map { pass ->
                pass.copy(changes = pass.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            }))
            assertTrue("src/main/java/demo/Example.java" in details.first())
            fixture()
            java.writeText(java.readText() + "\nclass Bad { Object p = new net.minecraft.util.math.BlockPos(0,128+128,0); }")
            val veto = Pipeline(stages, migrationContext = context).run(root)
            assertEquals(0, veto.totalChanges)
            assertEquals(API, veto.passResults.flatMap { it.refusals }.single().ruleId)
            val denied = render(veto)
            assertTrue(denied.all { "src/main/java/demo/Example.java" in it && "expanded world height" in it })
            val badSdk = backportPasses { throw IOException(temp.resolve("sdk-canary").toString() + " secret-canary") }
            val unavailable = Pipeline(badSdk, migrationContext = context).run(root)
            assertEquals(BUILD, unavailable.passResults.flatMap { it.refusals }.single().ruleId)
            return listOf(render(ok), details, denied, render(unavailable))
        }
        assertEquals(runAt("root-canary-a"), runAt("root-canary-b"))
    }
}
