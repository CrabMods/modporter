package com.modporter.dependencies

import com.modporter.core.transforms.build.*
import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.*
import kotlin.test.*

class PortCandidateCatalogTest {
    @TempDir lateinit var temp: Path
    private val target = PlatformCoordinate("neoforge", "1.21.1")
    private fun hash(path: Path) = MessageDigest.getInstance("SHA-256").digest(path.readBytes())
        .joinToString("") { "%02x".format(it) }

    private fun fixture(platform: String = target.toString()): Path {
        val jar = temp.resolve("maven/org/crabmods/example-port/1.0/example-port-1.0.jar")
        jar.parent.createDirectories()
        jar.writeBytes(byteArrayOf(1, 2, 3)) // Hash fixture only; no native acceptance claim.
        val receipt = temp.resolve("receipt.json").apply { writeText("{\"testFixture\":true}") }
        val entry = PortCandidate("upstream:example", platform, "org.crabmods:example-port:1.0", "maven", hash(jar),
            "https://example.org/upstream", "a".repeat(40), "MIT", listOf("example.api."),
            "receipt.json", hash(receipt), transitive = false)
        val document = buildJsonObject {
            put("schemaVersion", 1)
            put("candidates", buildJsonArray { add(Json.encodeToJsonElement(entry)) })
        }
        return temp.resolve("ports.json").apply { writeText(document.toString()) }
    }

    @Test fun `explicit candidate resolves offline with exact module target configuration and provenance`() {
        val catalog = PortCandidateCatalog.load(fixture())
        val resolver = DependencyResolver(offlineMode = true, portCandidates = catalog)
        for (configuration in listOf("compileOnly", "runtimeOnly", "customCompileOnly")) {
            val result = resolver.resolve("$configuration(\"upstream:example:old\")") as DepResolution.Resolved
            assertEquals(configuration, result.coords.single().config)
            assertEquals("org.crabmods:example-port:1.0", result.coords.single().coord)
            assertFalse(result.coords.single().transitive)
            assertTrue(result.mavenUrl!!.startsWith("file:"))
            assertTrue(result.notes.contains("ModPorter candidate"))
            assertTrue(result.notes.contains("license=MIT"))
        }
        assertNull(catalog.find("upstream:example-extra", target))
        assertNull(resolver.knownDependencyFor("upstream", "example-extra"))
        assertTrue(resolver.isKnownTargetNotation("org.crabmods:example-port:1.0"))
        assertTrue(resolver.resolveReferencedClass("example.api.Contract") is DepResolution.Resolved)
    }

    @Test fun `wrong target is never reused and modified files never fall back to online lookup`() {
        val catalog = PortCandidateCatalog.load(fixture())
        assertNull(catalog.find("upstream:example", PlatformCoordinate("neoforge", "26.1.2")))
        val jar = temp.resolve("maven/org/crabmods/example-port/1.0/example-port-1.0.jar")
        jar.writeBytes(byteArrayOf(7))
        assertFailsWith<IllegalArgumentException> {
            DependencyResolver(onlineLookup = { _, _ -> error("must not fall back") }, portCandidates = catalog)
        }
    }

    @Test fun `missing artifacts tampered receipts and duplicate pins are refused`() {
        val manifest = fixture()
        val original = manifest.readText()
        temp.resolve("receipt.json").writeText("modified")
        assertFailsWith<IllegalArgumentException> { PortCandidateCatalog.load(manifest).verifyFor(target) }
        fixture()
        val document = Json.parseToJsonElement(original).jsonObject
        manifest.writeText(buildJsonObject {
            put("schemaVersion", 1)
            put("candidates", buildJsonArray {
                add(document.getValue("candidates").jsonArray.single())
                add(document.getValue("candidates").jsonArray.single())
            })
        }.toString())
        assertFailsWith<IllegalArgumentException> { PortCandidateCatalog.load(manifest) }
        fixture()
        val missing = original.replace("example-port:1.0", "example-port:missing")
        manifest.writeText(missing)
        assertFailsWith<IllegalArgumentException> { PortCandidateCatalog.load(manifest).verifyFor(target) }
    }

    @Test fun `dependency maps cannot leak between target versions`() {
        assertFailsWith<IllegalArgumentException> { DependencyResolver(target = PlatformCoordinate("neoforge", "26.1.2")) }
        val resolver = DependencyResolver(mappingsPrefix = "/test-no-known-mappings", target = PlatformCoordinate("neoforge", "26.1.2"))
        val response = """[
            {"version_number":"wrong-loader","game_versions":["26.1.2"],"loaders":["fabric"]},
            {"version_number":"wrong-version","game_versions":["1.21.1"],"loaders":["neoforge"]},
            {"version_number":"correct","game_versions":["26.1.2"],"loaders":["neoforge"]}
        ]"""
        val result = resolver.parseModrinthResponse("example", response) as DepResolution.Resolved
        assertEquals("maven.modrinth:example:correct", result.coords.single().coord)
        assertTrue(resolver.modrinthUrl("example").contains("26.1.2"))
        assertTrue(resolver.parseModrinthResponse("example", "[]") is DepResolution.Unavailable)
    }

    @Test fun `dependency preparation preserves candidate pins in the source graph receipt`() {
        val catalog = PortCandidateCatalog.load(fixture())
        val stage = temp.resolve(".modporter/tmp/candidate/target").createDirectories()
        stage.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
                compileOnly fg.deobf("upstream:example:old")
            }
        """.trimIndent())
        val source = stage.resolve("src/main/java/example/Example.java")
        source.parent.createDirectories()
        source.writeText("package example; public class Example {}")
        val receipt = BuildSystemPass(offlineMode = true, portCandidates = catalog)
            .offlineForDependencyPreparation().prepareDependencies(stage,
                listOf(BuildResolvedSourceDependency("upstream:example:old", setOf("compileOnly"), "a".repeat(64))))
        val decision = receipt.decisions.single()
        assertEquals("upstream:example", decision.sourceSelector)
        assertEquals(listOf("example.api."), decision.packagePrefixes)
        assertEquals("compileOnly", decision.targetCoordinates.single().configuration)
        assertEquals("org.crabmods:example-port:1.0", decision.targetCoordinates.single().selector)
        assertFalse(decision.targetCoordinates.single().transitive)
        assertTrue(stage.resolve("build.gradle").readText().contains("org.crabmods:example-port:1.0"))
        assertTrue(receipt.changedSourceFiles.isEmpty())
    }

    @Test fun `sourceAliases resolve exact alias and fail closed on duplicates or malformed aliases`() {
        val jar = temp.resolve("maven/org/crabmods/alias-port/1.0/alias-port-1.0.jar")
        jar.parent.createDirectories()
        jar.writeBytes(byteArrayOf(4, 5, 6))
        val receipt = temp.resolve("alias-receipt.json").apply { writeText("{\"testFixture\":true}") }
        val entry = PortCandidate(
            "upstream:example-1.21.1", target.toString(), "org.crabmods:alias-port:1.0", "maven", hash(jar),
            "https://example.org/upstream", "b".repeat(40), "MIT", listOf("example.alias."),
            "alias-receipt.json", hash(receipt), transitive = false,
            sourceAliases = listOf("upstream:example-1.21")
        )
        fun writeCatalog(vararg candidates: PortCandidate): Path {
            val doc = buildJsonObject {
                put("schemaVersion", 1)
                put("candidates", buildJsonArray { candidates.forEach { add(Json.encodeToJsonElement(it)) } })
            }
            return temp.resolve("alias-ports.json").apply { writeText(doc.toString()) }
        }
        val catalog = PortCandidateCatalog.load(writeCatalog(entry))
        assertEquals("org.crabmods:alias-port:1.0", catalog.find("upstream:example-1.21", target)?.entry?.coordinate)
        assertNull(catalog.find("upstream:example-1.20", target))

        val resolver = DependencyResolver(offlineMode = true, portCandidates = catalog)
        val resolved = resolver.resolve("compileOnly(\"upstream:example-1.21:old\")") as DepResolution.Resolved
        assertEquals("org.crabmods:alias-port:1.0", resolved.coords.single().coord)
        assertFalse(resolved.coords.single().transitive)

        val stage = temp.resolve(".modporter/tmp/alias/target").createDirectories()
        stage.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }\ndependencies {\n    compileOnly fg.deobf(\"upstream:example-1.21:old\")\n}\n")
        val prepReceipt = BuildSystemPass(offlineMode = true, portCandidates = catalog)
            .offlineForDependencyPreparation().prepareDependencies(
                stage,
                listOf(BuildResolvedSourceDependency("upstream:example-1.21:old", setOf("compileOnly"), "b".repeat(64)))
            )
        assertEquals("upstream:example-1.21", prepReceipt.decisions.single().sourceSelector)

        assertFailsWith<IllegalArgumentException> {
            PortCandidateCatalog.load(writeCatalog(entry.copy(sourceAliases = listOf("upstream:example-1.21.1"))))
        }
        assertFailsWith<IllegalArgumentException> {
            PortCandidateCatalog.load(writeCatalog(entry.copy(sourceAliases = listOf("not-a-module"))))
        }
        val other = entry.copy(
            sourceModule = "upstream:other-mod",
            coordinate = "org.crabmods:other-port:1.0",
            sourceAliases = listOf("upstream:example-1.21")
        )
        assertFailsWith<IllegalArgumentException> {
            PortCandidateCatalog.load(writeCatalog(entry, other))
        }
    }

    @Test fun `apiInMainArtifact defaults to false and round-trips when true`() {
        val jar = temp.resolve("maven/org/crabmods/api-main-port/1.0/api-main-port-1.0.jar")
        jar.parent.createDirectories()
        jar.writeBytes(byteArrayOf(7, 8, 9))
        val receipt = temp.resolve("api-main-receipt.json").apply { writeText("{\"testFixture\":true}") }
        val entry = PortCandidate(
            "upstream:apimain", target.toString(), "org.crabmods:api-main-port:1.0", "maven", hash(jar),
            "https://example.org/upstream", "c".repeat(40), "MIT", listOf("example.apimain."),
            "api-main-receipt.json", hash(receipt), transitive = false, apiInMainArtifact = true
        )
        assertFalse(entry.copy(apiInMainArtifact = false).apiInMainArtifact)
        val doc = buildJsonObject {
            put("schemaVersion", 1)
            put("candidates", buildJsonArray { add(Json.encodeToJsonElement(entry)) })
        }
        val file = temp.resolve("api-main-ports.json").apply { writeText(doc.toString()) }
        val loaded = PortCandidateCatalog.load(file).find("upstream:apimain", target)
        assertNotNull(loaded)
        assertTrue(loaded.entry.apiInMainArtifact)
    }
}
