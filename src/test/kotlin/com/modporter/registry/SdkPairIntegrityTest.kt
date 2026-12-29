package com.modporter.registry

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SdkPairIntegrityTest {
    @TempDir lateinit var temp: Path
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(
        PlatformCoordinate.parse("forge@1.7.10"), PlatformCoordinate.parse("forge@1.8.9")
    ), allowExperimental = true)

    private fun writeJar(path: Path, marker: String) {
        Files.createDirectories(path.parent)
        val bytes = marker.toByteArray()
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            out.putNextEntry(JarEntry("marker").apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
                time = 1_700_000_000_000L
            })
            out.write(bytes)
            out.closeEntry()
        }
    }

    private fun marker(path: Path): String = JarFile(path.toFile()).use { jar ->
        jar.getInputStream(jar.getJarEntry("marker")).bufferedReader().use { it.readText() }
    }

    private fun resolve(): SdkPair {
        fun artifact(name: String, marker: String): String {
            val path = temp.resolve(name)
            writeJar(path, marker)
            val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
            return """{"path":"$name","sha256":"$sha"}"""
        }
        val shared = artifact("shared.jar", "common")
        val lock = Files.writeString(temp.resolve("sdk.json"), """{
            "schema":"modporter.sdk-pair.v1","route":"${context.route.id}",
            "source":${artifact("source.jar", "source")},"target":${artifact("target.jar", "target")},
            "sourceClasspath":[${artifact("a/lib.jar", "firstA")},$shared],
            "targetClasspath":[$shared,${artifact("b/lib.jar", "firstB")}]
        }""")
        return requireNotNull(SdkPair.resolve(lock, context))
    }

    @Test fun `valid replacement with matching size and mtime is rejected for every artifact role`() {
        val initial = resolve()
        for (path in (listOf(initial.source, initial.target) + initial.sourceClasspath + initial.targetClasspath).distinct()) {
            val pair = resolve()
            pair.verifyUnchanged()
            val time = Files.getLastModifiedTime(path)
            val size = Files.size(path)
            writeJar(path, "forged")
            Files.setLastModifiedTime(path, time)
            assertEquals(size, Files.size(path))
            assertEquals("forged", marker(path))
            assertFailsWith<IllegalArgumentException> { pair.verifyUnchanged() }
            assertFailsWith<IllegalArgumentException> {
                pair.withVerifiedSnapshot { error("Replaced SDK reached attribution") }
            }
        }
    }

    @Test fun `engine refuses a different valid jar at the resolved path before preview or apply`() {
        val pair = resolve()
        val other = temp.resolve("other.jar")
        writeJar(other, "forged")
        Files.move(other, pair.target, REPLACE_EXISTING)
        assertEquals("forged", marker(pair.target))
        val project = Files.createDirectory(temp.resolve("project"))
        val options = PipelineOptions(offline = true, resolveDeps = false, sdkPair = pair)
        for (preview in listOf(true, false)) {
            val error = assertFailsWith<IllegalArgumentException> {
                MigrationEngine.run(project, context, options, dryRun = preview)
            }
            assertTrue(error.message.orEmpty().contains(pair.target.toString()))
            assertTrue(Files.list(project).use { it.findAny().isEmpty })
        }
    }

    @Test fun `replacement with identical bytes still changes physical identity`() {
        val pair = resolve()
        val copy = Files.copy(pair.source, temp.resolve("duplicate.jar"))
        Files.setLastModifiedTime(copy, Files.getLastModifiedTime(pair.source))
        Files.move(copy, pair.source, REPLACE_EXISTING)
        assertFailsWith<IllegalArgumentException> { pair.verifyUnchanged() }
    }

    @Test fun `snapshot isolates later writes and preserves classpath order names and sidecar locations`() {
        val pair = resolve()
        val path = pair.withVerifiedSnapshot { sdk ->
            assertNotEquals(pair.source, sdk.source)
            assertEquals(pair.sourceClasspath.first().parent, sdk.originalDirectory(sdk.sourceClasspath.first()))
            assertEquals(sdk.sourceClasspath.last(), sdk.targetClasspath.first())
            assertEquals(listOf("lib.jar", "shared.jar"), sdk.sourceClasspath.map { it.fileName.toString() })
            writeJar(pair.source, "forged")
            writeJar(pair.targetClasspath.last(), "forged")
            sdk.verifyUnchanged()
            assertEquals("source", marker(sdk.source))
            assertEquals(listOf("firstA", "common"), sdk.sourceClasspath.map(::marker))
            assertEquals(listOf("common", "firstB"), sdk.targetClasspath.map(::marker))
            sdk.source
        }
        assertFalse(Files.exists(path))
        assertEquals("forged", marker(pair.source))
        assertFailsWith<IllegalArgumentException> { pair.verifyUnchanged() }
    }
}
