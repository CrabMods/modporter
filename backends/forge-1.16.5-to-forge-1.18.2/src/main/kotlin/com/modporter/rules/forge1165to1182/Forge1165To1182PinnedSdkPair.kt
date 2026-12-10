package com.modporter.rules.forge1165to1182

import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

/**
 * A read-only pair of independently pinned named Forge SDKs. The pins were taken from the
 * original ForgeGradle producer results, not from files next to a CLI-supplied path.
 * Other builds of the same coordinates remain unsupported until their producer output is
 * independently verified and pinned. This does not authenticate arbitrary dependencies,
 * attest gameplay, or activate a rule on its own.
 */
internal class Forge1165To1182PinnedSdkPair private constructor(
    private val old: Path,
    private val next: Path,
) {
    fun sourceSolver(): JarTypeSolver {
        verify(old, source)
        return JarTypeSolver(old)
    }

    fun targetSolver(): JarTypeSolver {
        verify(next, target)
        return JarTypeSolver(next)
    }

    /** Re-check actual bytes before applying a precomputed source edit plan. */
    fun revalidate() {
        verify(old, source)
        verify(next, target)
    }

    /** Authenticate the native component/serializer's Brigadier and Gson ancestor types. */
    internal class TextAncestors private constructor(private val old: Path, private val new: Path,
        private val oldGson: Path, private val newGson: Path) {
        fun sourceSolvers(): Array<JarTypeSolver> {
            verify(old, sourceTextAncestor)
            verify(oldGson, sourceSerializerAncestor)
            return arrayOf(JarTypeSolver(old), JarTypeSolver(oldGson))
        }
        fun targetSolvers(): Array<JarTypeSolver> {
            verify(new, targetTextAncestor)
            verify(newGson, targetSerializerAncestor)
            return arrayOf(JarTypeSolver(new), JarTypeSolver(newGson))
        }
        fun revalidate() {
            verify(old, sourceTextAncestor)
            verify(new, targetTextAncestor)
            verify(oldGson, sourceSerializerAncestor)
            verify(newGson, targetSerializerAncestor)
        }
        companion object {
            private val sourceTextAncestor = ProducerPin("brigadier-1.0.17.jar", 77392,
                "296b69b63f3d2a2092bf94fa12add4deb89e7d1f977157f7ee1b6b6d0fd52a58")
            private val targetTextAncestor = ProducerPin("brigadier-1.0.18.jar", 77116,
                "edc4926aa4b49010f6e7ac46efd623fb38f9517344d26f6251d79a26a9738c0b")
            private val sourceSerializerAncestor = ProducerPin("gson-2.8.0.jar", 231952,
                "c6221763bd79c4f1c3dc7f750b5f29a0bb38b367b81314c4f71896e340c40825")
            private val targetSerializerAncestor = ProducerPin("gson-2.8.9.jar", 258075,
                "d3999291855de495c94c743761b8ab5176cfeabe281a5ab0d8e8d45326fd703e")
            fun open(old: Path, new: Path, oldGson: Path, newGson: Path) =
                TextAncestors(old, new, oldGson, newGson).also { it.revalidate() }
        }
    }

    private data class ProducerPin(val file: String, val size: Long, val sha256: String)

    companion object {
        // ForgeGradle 4.1.7 / Gradle 6.8.1 / Java 8 exact official 0605 task output, EXIT 0.
        private val source = ProducerPin(
            "forge-1.16.5-36.2.34_mapped_snapshot_20210309-1.16.5.jar", 15017899,
            "5e48a5dfd8633f2bd0156ab2df8cd617055cf609cea82270dd3e9741206d066b"
        )
        // Exact stock ForgeGradle Mojang-mapped Forge 1.18.2-40.3.0 producer output.
        private val target = ProducerPin(
            "forge-1.18.2-40.3.0_mapped_official_1.18.2.jar", 16834737,
            "96c1be42004787f2701e5cace4736fa268b5b4f7f308cce8413022f017b7c0ea"
        )

        fun open(sourceNamedSdk: Path, targetNamedSdk: Path): Forge1165To1182PinnedSdkPair {
            verify(sourceNamedSdk, source)
            verify(targetNamedSdk, target)
            return Forge1165To1182PinnedSdkPair(sourceNamedSdk, targetNamedSdk)
        }

        private fun verify(path: Path, expected: ProducerPin) {
            require(path.isAbsolute && path.normalize() == path && path.fileName.toString() == expected.file &&
                Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path
            ) { "Not the expected physical named Forge producer artifact: " + expected.file }
            val before = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(before.isRegularFile && before.size() == expected.size) { "Unexpected named Forge artifact size: " + expected.file }
            val sha = MessageDigest.getInstance("SHA-256")
            Files.newByteChannel(path, READ, NOFOLLOW_LINKS).use { channel ->
                val input = Channels.newInputStream(channel)
                val b = ByteArray(65536)
                while (true) {
                    val got = input.read(b)
                    if (got < 0) break
                    sha.update(b, 0, got)
                }
            }
            val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(after.isRegularFile && after.fileKey() == before.fileKey() && after.size() == before.size() &&
                after.lastModifiedTime() == before.lastModifiedTime() && path.toRealPath() == path
            ) { "Named Forge artifact changed while being read: " + expected.file }
            require(HexFormat.of().formatHex(sha.digest()) == expected.sha256) {
                "Named Forge artifact does not match the independently pinned producer SHA: " + expected.file
            }
        }
    }
}
