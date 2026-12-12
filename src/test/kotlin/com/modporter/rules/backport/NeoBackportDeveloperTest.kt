package com.modporter.rules.backport

import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.core.UsageError
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import com.modporter.cli.ModPorter
import com.modporter.cli.PortCommand
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NeoBackportDeveloperTest {
    @TempDir lateinit var root: Path
    private val source get() = root.resolve("source")
    private val candidate get() = root.resolve("candidate")

    @Test fun `only explicit developer invocation can report a plan and leaves source unchanged`() {
        createSource()
        val args = arguments() + "--dry-run"
        val explicit = runCli(args + "--developer-backport")
        assertEquals(null, explicit.second, explicit.first)
        assertTrue("SOURCE_PREVIEW_NOT_BUILT" in explicit.first, explicit.first)
        assertTrue("backport-standard-pack-envelope" in explicit.first, explicit.first)
        assertTrue("backport-target-gradle-wrapper" in explicit.first, explicit.first)
        assertFalse(Files.exists(candidate))
        assertTrue("minecraft_version=26.1.2" in Files.readString(source.resolve("gradle.properties")))

        val ordinary = runCli(args + "--experimental")
        assertTrue(ordinary.second != null, ordinary.first)
        assertFalse("SOURCE_PREVIEW_NOT_BUILT" in ordinary.first, ordinary.first)
    }

    @Test fun `unbound shapes report localized evidence and neither code nor manifest partially apply`() {
        createSource()
        val bad = source.resolve("src/main/resources/data/example/recipe/unknown.json")
        Files.createDirectories(bad.parent)
        val text = """{"type":"minecraft:crafting_shapeless","ingredients":["#c:rods/wooden"],"result":{"id":"minecraft:stone"}}"""
        Files.writeString(bad, text)
        val checked = runCli(arguments() + listOf("--dry-run", "--developer-backport"))
        assertTrue(checked.second != null, checked.first)
        assertTrue("SOURCE_BLOCKED_NOT_BUILT" in checked.first &&
            "unknown.json" in checked.first && "tag membership" in checked.first, checked.first)
        assertFalse(Files.exists(candidate))
        assertEquals(text, Files.readString(bad))
        assertTrue("minecraft_version=26.1.2" in Files.readString(source.resolve("gradle.properties")))
        Files.list(root).use { assertTrue(it.noneMatch { p -> p.fileName.toString().startsWith(".modporter-backport-development-") }) }
    }

    @Test fun `plain pack documentation stays inert but no other extension can pass`() {
        createSource()
        val path = source.resolve("src/main/resources/pack.mcmeta")
        val layout = """"description":"example","min_format":[84,0],"max_format":[101,1]"""
        for ((extra, issue) in listOf(
            """"_comment":"keep the author's note",""" to null,
            """"_comment":{},""" to "simple pack documentation",
            """"_comment":false,""" to "simple pack documentation",
            """"_comment":"one","_comment":"two",""" to "duplicate JSON member",
            """"extra":"not documentation",""" to "unknown native pack metadata shape"
        )) {
            val raw = """{"pack":{${extra}${layout}}}"""
            Files.writeString(path, raw)
            val (message, failure) = runCli(arguments() + listOf("--dry-run", "--developer-backport"))
            if (issue == null) {
                assertEquals(null, failure, message)
                assertTrue("SOURCE_PREVIEW_NOT_BUILT" in message, message)
                assertTrue("backport-standard-pack-envelope" in message, message)
                val translated = NeoBackportRecipeIngredients.packMetadata(raw, 84, 0, 101, 1, 34, 48)
                val parsed = com.google.gson.JsonParser.parseString(translated).asJsonObject.getAsJsonObject("pack")
                assertEquals("keep the author's note", parsed.get("_comment").asString)
            } else {
                assertTrue(failure != null, message)
                assertTrue("SOURCE_BLOCKED_NOT_BUILT" in message && issue in message, message)
            }
            assertFalse(Files.exists(candidate))
            assertEquals(raw, Files.readString(path))
        }
    }

    @Test fun runtimeCarrierReachesDeveloperBoundaryWithoutWritingDuringPreview() {
        createSource()
        val file = "src/main/java/example/Catalog.java"
        val java = "package example; interface Catalog { @org.jspecify.annotations.Nullable String entry(); }"
        put(file, java)
        val args = arguments() + listOf("--dry-run", "--developer-backport")
        val (message, failure) = runCli(args)
        assertEquals(null, failure, message)
        assertTrue("SOURCE_PREVIEW_NOT_BUILT" in message && "+backport-jspecify-jarjar" in message, message)
        assertFalse(Files.exists(candidate))
        assertFalse(Files.exists(source.resolve("src/main/resources/META-INF/modporter")))
        assertEquals(java, Files.readString(source.resolve(file)))
        put("settings.gradle", "includeBuild('extras')")
        val (blocked, error) = runCli(args)
        assertTrue(error != null && "SOURCE_BLOCKED_NOT_BUILT" in blocked &&
            "JSpecify: cannot isolate" in blocked, blocked)
    }

    private fun runCli(args: List<String>): Pair<String, UsageError?> {
        val original = System.out
        val captured = ByteArrayOutputStream()
        val failure = try {
            System.setOut(PrintStream(captured, true, Charsets.UTF_8))
            ModPorter().subcommands(PortCommand()).parse(args)
            null
        } catch (err: UsageError) {
            err
        } finally {
            System.setOut(original)
        }
        return captured.toString(Charsets.UTF_8) to failure
    }

    private fun arguments() = listOf("port", "--src", source.toString(), "--out", candidate.toString(),
        "--from", "neoforge@26.1.2", "--to", "neoforge@1.21.1")

    private fun put(relative: String, text: String) {
        val p = source.resolve(relative)
        Files.createDirectories(p.parent)
        Files.writeString(p, text)
    }

    private fun createSource() {
        put("build.gradle", """
            plugins {
               id("net.neoforged.moddev") version "2.0.148"
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(25)
            neoForge { version = project.neo_forge_version }
        """.trimIndent())
        put("gradle.properties", "minecraft_version=26.1.2\nneo_forge_version=26.1.2.126\n")
        put("gradle/wrapper/gradle-wrapper.properties", """
            distributionUrl=https\://services.gradle.org/distributions/gradle-9.2.1-bin.zip
            distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f
        """.trimIndent())
        // Syntax-only fixtures never launch a subprocess or produce a success receipt.
        // Use the real packaged wrapper bytes, not a script impersonating Gradle.
        val archive = source.resolve("gradle/wrapper/gradle-wrapper.jar")
        requireNotNull(javaClass.getResourceAsStream("/modporter/legacy-resolver/gradle/wrapper/gradle-wrapper.payload"))
            .use { Files.copy(it, archive) }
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
        put("src/main/resources/pack.mcmeta", """{"pack":{"description":"example","min_format":[84,0],"max_format":[101,1]}}""")
        put("src/main/resources/data/example/recipe/ordinary.json", """{"type":"minecraft:crafting_shapeless","ingredients":["minecraft:stick"],"result":{"id":"minecraft:stone"}}""")
    }
}
