package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Forge189FrozenRuntimeArtifactTest {
    @TempDir lateinit var dir: Path

    @Test fun exactCoordinateAndSelfSignedHashesCannotAuthorizeDifferentClasses() {
        for (version in listOf("1.2.0", "1.3.0")) {
            val candidate = writeCandidate(version, bytes(version))
            val failure = assertFailsWith<IllegalArgumentException> {
                Forge189LegacyRuntimePin.resolve(candidate, target)
            }
            assertTrue(failure.message.orEmpty().contains("not the audited SHA-256 pin"), failure.message)
        }
    }

    @Test fun rejectsClassPathAndExtraEntriesInCanonicalArchivePolicy() {
        for (profile in listOf(Forge189LegacyRuntimePin.difficultyRangedAndMelee,
            Forge189LegacyRuntimePin.difficultyRangedMeleeAndBlockRead)) {
            // This is the archive policy only; the full resolver still requires the authentic artifact hash.
            val clean = Files.write(dir.resolve("clean.jar"), bytes(profile.version))
            JarFile(clean.toFile()).use { Forge189LegacyRuntimePin.requireCanonicalArchive(it, profile) }
            val extra = Files.write(dir.resolve("extra.jar"), bytes(profile.version, extra = "foreign.class"))
            JarFile(extra.toFile()).use {
                assertTrue(assertFailsWith<IllegalArgumentException> {
                    Forge189LegacyRuntimePin.requireCanonicalArchive(it, profile)
                }.message.orEmpty().contains("non-canonical archive entry"))
            }
            val classPath = Files.write(dir.resolve("class-path.jar"), bytes(profile.version, withClassPath = true))
            JarFile(classPath.toFile()).use {
                assertTrue(assertFailsWith<IllegalArgumentException> {
                    Forge189LegacyRuntimePin.requireCanonicalArchive(it, profile)
                }.message.orEmpty().contains("external Class-Path"))
            }
        }
    }

    private fun writeCandidate(version: String, jar: ByteArray): PortCandidateCatalog {
        val coordinate = "${Forge189LegacyRuntimePin.module}:$version"
        val artifact = dir.resolve("maven/com/modporter/forge1122-legacy-runtime/$version/forge1122-legacy-runtime-$version.jar")
        Files.createDirectories(artifact.parent)
        Files.write(artifact, jar)
        val digest = sha(jar)
        val receipt = ("runtimeAbi=forge1122-legacy-world-difficulty/1\nruntimeSha256=$digest\n")
            .toByteArray(Charsets.US_ASCII)
        Files.write(dir.resolve("receipt.properties"), receipt)
        val catalog = Files.writeString(dir.resolve("candidate.json"), """{
            "schemaVersion":1,
            "candidates":[{
                "sourceModule":"${Forge189LegacyRuntimePin.module}",
                "targetPlatform":"$target",
                "coordinate":"$coordinate",
                "repository":"maven",
                "sha256":"$digest",
                "upstreamUrl":"https://example.invalid/owner/repository",
                "sourceRevision":"${"0".repeat(40)}",
                "license":"Apache-2.0",
                "packagePrefixes":["com.modporter.runtime.forge1122.legacy."],
                "validationReceipt":"receipt.properties",
                "validationReceiptSha256":"${sha(receipt)}"
            }]}""".trimIndent())
        return PortCandidateCatalog.load(catalog).also {
            // Demonstrate the caller actually provided matching catalog and receipt bytes.
            it.verifyFor(target)
        }
    }

    private fun bytes(version: String, withClassPath: Boolean = false, extra: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            val line = if (withClassPath) "Class-Path: append-me.jar\r\n" else ""
            entry("META-INF/MANIFEST.MF", ("Manifest-Version: 1.0\r\n" +
                "Maven-Artifact: ${Forge189LegacyRuntimePin.module}:$version\r\n$line\r\n").toByteArray(Charsets.US_ASCII))
            val closure = listOf("LegacyRuntimeAbi", "LegacyRuntimeMod", "LegacyWorldDifficulty",
                "ai/LegacyRangedAttackGoal", "ai/LegacyRangedAttackMob", "LegacyMeleeRuntimeAbi",
                "ai/LegacyMeleeAttackGoal", "ai/LegacyMeleeSwing", "ai/LegacyMeleeSwing\$1") +
                if (version == "1.3.0") listOf("LegacyWorldBlockState", "LegacyWorldBlockState\$1") else emptyList()
            for (name in closure) entry("com/modporter/runtime/forge1122/legacy/$name.class", byteArrayOf(42))
            if (extra != null) entry(extra, byteArrayOf(0))
        }
        return out.toByteArray()
    }

    private fun sha(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        val target = PlatformCoordinate.parse("forge@1.12.2")
    }
}
