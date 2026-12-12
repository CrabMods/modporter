package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NeoBackportDependenciesTest {
    @TempDir lateinit var root: Path
    private val currentApi = "mezz.jei:jei-26.1.2-common-api:29.53.0.115"
    private val currentFull = "mezz.jei:jei-26.1.2-neoforge:29.53.0.115"
    private val oldApi = "mezz.jei:jei-1.21.1-common-api:19.21.2.313"
    private val oldFull = "mezz.jei:jei-1.21.1-neoforge:19.21.2.313"
    private val exclusion = """{ exclude(group: "net.mezzdev.config", module: "mezz_config-26.1.2-neoforge") }"""
    private val source = """
        plugins {
            id("net.neoforged.moddev") version "2.0.148"
        }
        java.toolchain.languageVersion = JavaLanguageVersion.of(25)
        tasks.withType(Jar) {
            if (enabled) { manifest { attributes("Note": "r") } }
        }
        repositories {
            maven {
                url = "https://maven.blamejared.com"
            }
            maven { url = 'https://example.org/releases' }
        }
        dependencies {
            // compileOnly "$currentFull"
            compileOnly "$currentApi"
            compileOnly '$currentFull'
            runtimeOnly("$currentFull") $exclusion
        }
        publishing {
            repositories { maven { url "file:///build" } }
        }
    """.trimIndent()

    private fun plan(script: String): NeoBackportDependencies.Proposal {
        root.resolve("gradle.properties").writeText("minecraft_version=26.1.2\nneo_forge_version=26.1.2.126\n")
        root.resolve("build.gradle").writeText(script)
        val pins = BackportNeoBuildPass(changeWrapper = false).analyze(root)
        assertTrue(pins.errors.isEmpty(), pins.errors.joinToString())
        return NeoBackportDependencies.propose(root, pins)
    }

    @Test fun `catalog matching composes with pins but is not a binary proof or a second file writer`() {
        for (s in listOf(source, source.replace("\n", "\r\n"))) {
            val proposal = plan(s)
            assertEquals(setOf(16, 17, 18), proposal.reportedLines)
            val result = proposal.build
            assertEquals(3, result.skipped.size)
            assertTrue(result.skipped.all { "unresolved binary classpath" in it })
            assertTrue("exclusion retained" in result.skipped.last())
            val edit = result.changes.single { it.file == root.resolve("build.gradle") }
            assertEquals(Confidence.MEDIUM, edit.confidence)
            assertEquals(s, edit.before)
            assertEquals(s.replace("2.0.148", "2.0.140").replace("of(25)", "of(21)")
                .replace(currentApi, oldApi).replace("'$currentFull'", "'$oldFull'")
                .replace("""runtimeOnly("$currentFull")""", """runtimeOnly("$oldFull")"""), edit.after)
            assertEquals(s, edit.file.readText())
        }
    }

    @Test fun `developer build is withheld even when every dependency literal projects`() {
        val s = source + "\nneoForge { version = project.neo_forge_version }\n"
        val src = root.resolve("input")
        fun put(path: String, value: String) {
            val file = src.resolve(path)
            java.nio.file.Files.createDirectories(file.parent)
            file.writeText(value)
        }
        put("build.gradle", s)
        put("gradle.properties", "minecraft_version=26.1.2\nneo_forge_version=26.1.2.126\n")
        put("src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader = "javafml"
            loaderVersion = "[1,)"
            license = "MIT"
            [[mods]]
            modId = "example"
            version = "1"
            [[dependencies.example]]
            modId = "neoforge"
            type = "required"
            versionRange = "[26.1.2.126,)"
            ordering = "NONE"
            side = "BOTH"
            [[dependencies.example]]
            modId = "minecraft"
            type = "required"
            versionRange = "[26.1.2]"
            ordering = "NONE"
            side = "BOTH"
        """.trimIndent())
        put("gradle/wrapper/gradle-wrapper.properties", """
            distributionUrl=https\://services.gradle.org/distributions/gradle-9.2.1-bin.zip
            distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f
        """.trimIndent())
        requireNotNull(javaClass.getResourceAsStream("/modporter/legacy-resolver/gradle/wrapper/gradle-wrapper.payload"))
            .use { java.nio.file.Files.copy(it, src.resolve("gradle/wrapper/gradle-wrapper.jar")) }
        val out = root.resolve("not-an-output")
        for (dryRun in listOf(true, false)) {
            val result = NeoBackportDeveloper.execute(NeoBackportDeveloper.Request(src, out, null, dryRun))
            assertEquals("SOURCE_BLOCKED_NOT_BUILT", result.status, result.text())
            assertEquals(3, result.details.count { "catalog proposal only" in it }, result.text())
            assertTrue(result.details.none { "needs target equivalence" in it }, result.text())
            assertTrue(result.details.filter { "unsupported," in it }.all { "0 unsupported" in it }, result.text())
            assertTrue(!java.nio.file.Files.exists(out))
            assertEquals(s, src.resolve("build.gradle").readText())
        }
    }

    @Test fun `incomplete graphs and ambiguous ownership leave every literal to native scope inspection`() {
        for (s in listOf(
            source.replace(currentApi, oldApi),
            source.replace("29.53.0.115", "29.53.0.9999"),
            source.replace("runtimeOnly(", "implementation("),
            source.replace("compileOnly '$currentFull'", ""),
            source.replace(exclusion, ""),
            source.replace(exclusion, "$exclusion { transitive = false }"),
            source.replace("mezz_config", "other_config"),
            source.replace("maven.blamejared.com", "mirror.example.org"),
            source.replace("maven {", "maven { content { includeGroup('inert') }"),
            source.replace("dependencies {", "if (enabled) {\ndependencies {") + "\n}",
            source.replace("dependencies {", "dependencies {\n    add('api','a:b:1')"),
            source.replace("dependencies {", "dependencies {\n    compileOnly('a:b:1')"),
            source + "\ndependencies { }",
            source.replace("dependencies {", "x =\ndependencies {"),
            source.replace("dependencies {", "project.\ndependencies {"),
            source.replace("repositories {", "def repositories = {}\nrepositories {"),
            source.replace("runtimeOnly(\"$currentFull\")", "runtimeOnly \"$currentFull\""),
            source.replace("dependencies {", "if (enabled)\ndependencies {"),
            source.replace("dependencies {", "call(\ndependencies {") + "\n)",
            source + "\nconfigurations.all { resolutionStrategy.force('a:b:1') }",
            source.replace("dependencies {", "def raw = /\ndependencies {") + "\n/",
            source.replace("dependencies {", "def raw = '''\ndependencies {") + "\n'''",
            source.replace("dependencies {", "dependencies {\n    constraints { }"),
            source.replace("runtimeOnly(", "runtimeOnly(platform(").replace(") { exclude", ")) { exclude"),
            source.replace("compileOnly '$currentFull'", "compileOnly '$currentFull')"),
            source.replace("compileOnly '$currentFull'", "compileOnly('$currentFull'"),
        )) {
            val proposal = plan(s)
            assertTrue(proposal.reportedLines.isEmpty(), s)
            assertTrue(proposal.build.skipped.isEmpty(), s)
            assertEquals(BackportNeoBuildPass(changeWrapper = false).analyze(root), proposal.build, s)
        }
    }
}
