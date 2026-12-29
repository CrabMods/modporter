package com.modporter.registry

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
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
import kotlin.test.assertSame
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

    @Test fun `identical replacement preserving timestamps is detected only with a file key or changed metadata`() {
        val pair = resolve()
        val before = Files.readAttributes(pair.source, BasicFileAttributes::class.java)
        val copy = Files.copy(pair.source, temp.resolve("duplicate.jar"))
        Files.move(copy, pair.source, REPLACE_EXISTING)
        Files.getFileAttributeView(pair.source, BasicFileAttributeView::class.java)
            .setTimes(before.lastModifiedTime(), before.lastAccessTime(), before.creationTime())
        val after = Files.readAttributes(pair.source, BasicFileAttributes::class.java)
        assertEquals(before.lastModifiedTime(), after.lastModifiedTime())
        assertEquals(before.size(), after.size())
        if (before.fileKey() == null && after.fileKey() == null) {
            assertEquals(before.creationTime(), after.creationTime(), "Fixture must preserve both timestamps")
            // Windows JDK 21: no stable key. Identical content and metadata are indistinguishable.
            pair.verifyUnchanged()
        } else {
            // Unix may not allow setting birth time. A distinct key independently proves replacement.
            if (before.fileKey() != null) assertNotEquals(before.fileKey(), after.fileKey())
            assertFailsWith<IllegalArgumentException> { pair.verifyUnchanged() }
        }
    }

    @Test fun `callback failure cleans snapshot and retains original exception`() {
        val pair = resolve()
        lateinit var snapshot: Path
        val primary = IllegalStateException("provider")
        assertSame(primary, assertFailsWith<IllegalStateException> {
            pair.withVerifiedSnapshot {
                snapshot = it.source.parent.parent
                throw primary
            }
        })
        assertTrue(Files.notExists(snapshot))
    }

    @Test fun `partial snapshot attempts all deletions and suppresses cleanup failures on primary`() {
        val scratch = Files.createDirectory(temp.resolve("partial"))
        val dir = Files.createDirectory(scratch.resolve("0"))
        val copy = Files.createFile(dir.resolve("source.jar"))
        val attempted = mutableListOf<Path>()
        val primary = IllegalArgumentException("verification")
        val failure = assertFailsWith<IllegalArgumentException> {
            SdkPair.withSnapshotDirectory(scratch, delete = {
                attempted.add(it)
                throw IOException(it.toString())
            }) { throw primary }
        }
        assertSame(primary, failure)
        assertEquals(listOf(copy, dir, scratch), attempted)
        assertEquals(attempted.map { it.toString() }, failure.suppressed.map { it.message })
        val cleanup = assertFailsWith<IOException> {
            SdkPair.withSnapshotDirectory(scratch, delete = { throw IOException(it.toString()) }) { Unit }
        }
        assertEquals(copy.toString(), cleanup.message)
        assertEquals(2, cleanup.suppressed.size)
    }

    @Test fun `both Fabric joins require unique exact pinned text and hold immutable mapping bytes`() {
        val name = "mojang-client-mappings-1.21.1.txt"
        val text = "net.minecraft.client.Minecraft -> fgo:\n"
        fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val pin = sha(text.toByteArray())
        for (target in listOf("fabric@26.1.2", "neoforge@1.21.1")) {
            val ctx = MigrationEngine.context(MigrationRoutes.planner.plan(
                PlatformCoordinate.parse("fabric@1.21.1"), PlatformCoordinate.parse(target)
            ), allowExperimental = true)
            val base = Files.createDirectory(temp.resolve(ctx.route.id))
            fun artifact(path: String): String {
                val jar = base.resolve(path)
                writeJar(jar, path)
                return """{"path":"$path","sha256":"${sha(Files.readAllBytes(jar))}"}"""
            }
            val lock = Files.writeString(base.resolve("sdk.json"), """{
                "schema":"modporter.sdk-pair.v1","route":"${ctx.route.id}",
                "source":${artifact("source.jar")},"target":${artifact("target.jar")},
                "sourceClasspath":[${artifact("jars/intermediary-1.21.1-v2.jar")},
                    ${artifact("jars/yarn-1.21.1+build.3-v2.jar")}],"targetClasspath":[]
            }""")
            fun load() = requireNotNull(SdkPair.resolveWithMappingPin(lock, ctx, pin))
            val mapping = base.resolve("jars").resolve(name)
            val decoy = Files.writeString(mapping.resolveSibling("mojang-client-mappings-1.21.1-old.txt"), text)
            assertFailsWith<IllegalArgumentException> { load() }
            Files.writeString(mapping, text)
            assertFailsWith<IllegalArgumentException> { SdkPair.resolve(lock, ctx) }
            val pair = load()
            val duplicate = Files.writeString(base.resolve(name), text)
            assertFailsWith<IllegalArgumentException> { load() }
            Files.delete(duplicate)
            Files.writeString(mapping, "changed before snapshot")
            assertFailsWith<IllegalArgumentException> { load() }
            pair.withVerifiedSnapshot { snapshot ->
                Files.writeString(mapping, "changed during snapshot")
                val inputs = requireNotNull(snapshot.sourceMappings)
                assertEquals(text, inputs.mojang)
                assertEquals(snapshot.sourceClasspath, listOf(inputs.intermediary, inputs.yarn))
                assertEquals(pair.lockSha256, snapshot.lockSha256)
            }
            if (base.fileSystem.separator == "/") {
                Files.delete(mapping)
                Files.createSymbolicLink(mapping, decoy)
                assertFailsWith<IllegalArgumentException> { load() }
                Files.delete(mapping)
                Files.createLink(mapping, decoy)
                assertFailsWith<IllegalArgumentException> { load() }
            }
        }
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
