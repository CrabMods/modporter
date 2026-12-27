package com.modporter.rules.fabric1182to1171

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.Pipeline
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class Fabric1182MigrationTest {
    @TempDir lateinit var temp: Path
    private val root get() = temp.resolve("project")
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

    private fun passes(targetId: String = "method_1", withApi: Boolean = false): List<Pass> {
        val (source, oldMappings) = endpoint("1.18.2", "newName", 17, "method_1")
        val (target, newMappings) = endpoint("1.17.1", "oldName", 16, targetId)
        val loader = archive("loader.jar", mapOf("fabric.mod.json" to
            """{"id":"fabricloader","version":"0.16.10"}""".toByteArray()))
        fun artifact(file: Path): String {
            val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
            return """{"path":"${file.fileName}","sha256":"$hash"}"""
        }
        val lock = temp.resolve("sdk.json")
        fun api(version: String): String {
            if (!withApi) return ""
            val file = archive("fabric-api-$version.jar", mapOf("fabric.mod.json" to
                """{"id":"fabric","version":"$version"}""".toByteArray()))
            return "," + artifact(file)
        }
        put(lock, """
            {"schema":"modporter.sdk-pair.v1","route":"${route.id}",
             "source":${artifact(source)},"target":${artifact(target)},
             "sourceClasspath":[${artifact(oldMappings)},${artifact(loader)}${api("1.0+1.18.2")}],
             "targetClasspath":[${artifact(newMappings)},${artifact(loader)}${api("0.9+1.17")}]}
        """.trimIndent())
        return RulePacks.create(route.rulePacks.single(), context, PipelineOptions(sdkPair = SdkPair.resolve(lock, context)))
    }

    private fun snapshot(): Map<String, String> = Files.walk(root).use { paths ->
        paths.toList().associate { root.relativize(it).toString() to
            if (Files.isDirectory(it)) "dir" else HexFormat.of().formatHex(Files.readAllBytes(it)) }
    }

    private fun refused(rule: String, stages: List<Pass> = passes()) {
        val before = snapshot()
        for (dry in listOf(true, false)) {
            val result = Pipeline(stages, dryRun = dry, migrationContext = context).run(root)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == rule }, result.toString())
            assertTrue(result.passResults.all { it.fallbacks.isEmpty() })
            assertEquals(before, snapshot())
        }
    }

    @Test fun previewIsReadOnlyAndAllEditsWaitForTheFinalPass() {
        fixture()
        val stages = passes()
        val before = snapshot()
        val dry = Pipeline(stages, dryRun = true, migrationContext = context).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(before, snapshot())
        for (stage in stages.dropLast(1)) {
            val result = stage.apply(root)
            assertEquals(0, result.errorCount, result.toString())
            assertEquals(before, snapshot())
        }
        assertEquals(0, stages.last().apply(root).errorCount)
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
        "dependencies { modImplementation 'unknown:api:1.18.2' }", "tasks.withType(JavaCompile) { options.release = 17 }"])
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
        val result = Pipeline(passes()).run(root)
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
}
