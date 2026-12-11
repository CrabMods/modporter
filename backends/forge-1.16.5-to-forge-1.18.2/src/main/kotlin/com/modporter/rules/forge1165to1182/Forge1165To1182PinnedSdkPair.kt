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
import java.util.jar.JarFile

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
            fun open(old: Path, new: Path, oldGson: Path, newGson: Path) =
                TextAncestors(old, new, oldGson, newGson).also { it.revalidate() }
        }
    }

    /** Exact Mojang Gson used by both the native serializer and JSON helper rules. */
    internal class GsonAncestors private constructor(val oldJar: Path, val targetJar: Path) {
        fun revalidate() {
            verify(oldJar, sourceSerializerAncestor)
            verify(targetJar, targetSerializerAncestor)
        }
        companion object {
            fun open(old: Path, target: Path) = GsonAncestors(old,target).also { it.revalidate() }
        }
    }

    /**
     * Scope-limited authority for the independently replayed official ForgeGradle outputs.
     * This is not a substitute for either historical full SDK pin. The JSON contracts
     * additionally attribute every supported source and target method against these classes.
     */
    internal class JsonNamedProducer private constructor(private val old: Path, private val next: Path) {
        fun revalidate() {
            verifyRole(old, replayedOld, "net/minecraft/util/JSONUtils.class",
                "d7ffd85624ce446d14d0a083c841918d769c78a1e2ddd115f18a936136be341b")
            verifyRole(next, replayedTarget, "net/minecraft/util/GsonHelper.class",
                "c541093bb426e8414d01827f091e33e00344d9b44463ea968f4bbdccfa2d00df")
        }
        companion object {
            // Official ForgeGradle 4.1.7 / JDK8, Forge 36.2.34 snapshot 20210309.
            private val replayedOld = ProducerPin("forge-1.16.5-36.2.34_mapped_snapshot_20210309-1.16.5.jar", 15017899,
                "148f6c10939834d5668c5a1f4272446227704b89b7b34027521908f0502f7cb0")
            // Official ForgeGradle 6.0.54 / JDK17, Forge 40.3.0 Mojang official 1.18.2.
            private val replayedTarget = ProducerPin("forge-1.18.2-40.3.0_mapped_official_1.18.2.jar", 16834737,
                "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5")
            private fun verifyRole(path: Path, pin: ProducerPin, name: String, expectedSHA: String) {
                verify(path, pin)
                JarFile(path.toFile(), false).use { jar ->
                    val entry = requireNotNull(jar.getJarEntry(name)) { "Missing pinned native JSON class: " + name }
                    require(!entry.isDirectory && entry.size in 1L..65536L) { "Invalid pinned native JSON class: " + name }
                    val declared = jar.getInputStream(entry).use { it.readNBytes(entry.size.toInt() + 1) }
                    require(declared.size.toLong() == entry.size &&
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(declared)) == expectedSHA) {
                        "Wrong pinned native JSON class bytes: " + name
                    }
                }
            }
            fun open(old: Path, next: Path) = JsonNamedProducer(old,next).also { it.revalidate() }
        }
    }

    /** Shared read-only MathHelper/Mth roles for explicitly selected, independently verified math contracts. */
    internal class RestoredNativeMathPair private constructor(private val old: Path, private val next: Path) {
        fun revalidate() {
            role(old, oldInput, "net/minecraft/util/math/MathHelper.class", 16019,
                "c919e0ac5d49098ec6f66c7e33de791c58260f66a9441c508a64ecda003c0fa3")
            role(next, targetInput, "net/minecraft/util/Mth.class", 23821,
                "be044ee976f32ebd83412c7b82ff0d5a65cc7187c90f6126ef4f3b9fc1c99e1b")
        }

        companion object {
            private val oldInput = ProducerPin("forge-1.16.5-36.2.34_mapped_snapshot_20210309-1.16.5.jar", 15017899,
                "148f6c10939834d5668c5a1f4272446227704b89b7b34027521908f0502f7cb0")
            private val targetInput = ProducerPin("forge-1.18.2-40.3.0_mapped_official_1.18.2.jar", 16834737,
                "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5")
            private fun role(path: Path, pin: ProducerPin, name: String, size: Int, sha256: String) {
                verify(path,pin)
                JarFile(path.toFile(),false).use { jar ->
                    val entry=requireNotNull(jar.getJarEntry(name)) { "Missing pinned native math class: " + name }
                    require(!entry.isDirectory && entry.size==size.toLong()) { "Wrong native math role size: " + name }
                    val data=jar.getInputStream(entry).use { it.readNBytes(size+1) }
                    require(data.size==size && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))==sha256) {
                        "Wrong independently pinned native math role bytes: " + name
                    }
                }
            }
            fun open(old: Path, next: Path) = RestoredNativeMathPair(old,next).also { it.revalidate() }
        }
    }

    /** Exact Mojang classpath ancestors used solely for Util.make caller attribution. */
    internal class GuavaAncestors private constructor(val oldJar: Path, val targetJar: Path) {
        fun revalidate() {
            verify(oldJar, oldGuava)
            verify(targetJar, targetGuava)
        }

        companion object {
            private val oldGuava = ProducerPin("guava-21.0.jar", 2521113,
                "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480")
            private val targetGuava = ProducerPin("guava-31.0.1-jre.jar", 2974216,
                "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9")
            fun open(old: Path,target: Path) = GuavaAncestors(old,target).also { it.revalidate() }
        }
    }

    /** Scope only the independently verified native Util owner roles, not other SDK consumers. */
    internal class UtilProducer private constructor(private val old: Path, private val next: Path) {
        fun revalidate() {
            role(old, oldInput, "net/minecraft/util/Util.class", 27894,
                "3db28d1719a4308d117cd89aea8fd8b814d96ad927b7bf8f2c382ecae8dad3af")
            role(next, targetInput, "net/minecraft/Util.class", 34830,
                "e20264cbde2361e5b552de3af4d01ed572893630e21518e0abef021945218015")
        }

        companion object {
            private val oldInput = ProducerPin("forge-1.16.5-36.2.34_mapped_snapshot_20210309-1.16.5.jar", 15017899,
                "148f6c10939834d5668c5a1f4272446227704b89b7b34027521908f0502f7cb0")
            private val targetInput = ProducerPin("forge-1.18.2-40.3.0_mapped_official_1.18.2.jar", 16834737,
                "3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5")
            private fun role(path: Path, pin: ProducerPin, name: String, size: Int, sha256: String) {
                verify(path,pin)
                JarFile(path.toFile(),false).use { jar ->
                    val entry=requireNotNull(jar.getJarEntry(name)) { "Missing pinned native Util class: " + name }
                    require(!entry.isDirectory && entry.size==size.toLong()) { "Wrong native Util role size: " + name }
                    val data=jar.getInputStream(entry).use { it.readNBytes(size+1) }
                    require(data.size==size && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))==sha256) {
                        "Wrong independently pinned Util role bytes: " + name
                    }
                    require(jar.entries().asSequence().none { it.name.startsWith("com/google/common/") ||
                        it.name.startsWith("java/util/function/") }) { "Forge SDK shadows a separately authoritative Util argument type" }
                }
            }
            fun open(old: Path, next: Path) = UtilProducer(old,next).also { it.revalidate() }
        }
    }

    /** Target-only dependency authority for the unchanged native registration/material slice. */
    internal class MaterialTarget private constructor(private val files: List<Path>) {
        fun solvers(): Array<JarTypeSolver> {
            revalidate()
            return files.map(::JarTypeSolver).toTypedArray()
        }

        fun revalidate() {
            files.zip(pins).forEach { (file, pin) -> verify(file, pin) }
        }

        companion object {
            private val pins = listOf(target,
                ProducerPin("TConstruct-1.18.2-3.7.2.167.jar", 17490018,
                    "f3ee9421fc214dcfd863b304fd09e9ad09b21e12f75a80b2133063972e23e6bd"),
                ProducerPin("Mantle-1.18.2-1.9.54.jar", 1017823,
                    "6d3845b4a835c19552ea7052ea26570c8c92d70b29451c35978b2f48cca156e2"),
                ProducerPin("javafmllanguage-1.18.2-40.3.0.jar", 16292,
                    "f159657015dcd6512f68d2e589ba81aa94288a0a63c2fe5be7baa443ce9ffac3"),
                ProducerPin("eventbus-5.0.3.jar", 42838,
                    "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9"),
                ProducerPin("fmlloader-1.18.2-40.3.0.jar", 258241,
                    "6fdcfaaf5748eec738a4a374ee773389d90f9f61cbbb4b542cdc000420eb41d9")
            )
            fun open(paths: List<Path>): MaterialTarget {
                require(paths.size == pins.size) { "Expected one path per pinned target material API artifact" }
                return MaterialTarget(paths.toList()).also { it.revalidate() }
            }
        }
    }

    internal class LegacyRgbSource private constructor(private val file: Path) {
        fun solver(): JarTypeSolver {
            revalidate()
            return JarTypeSolver(file)
        }
        fun revalidate() = verify(file, pin)

        companion object {
            private val pin = ProducerPin("TConstruct-1.16.5-3.3.4.335.jar", null,
                "a2a15f193f73b9e9418f18a3c99f31644c6ac61d9bf8119d17013c6b46fa0ac7")
            fun open(file: Path) = LegacyRgbSource(file).also { it.revalidate() }
        }
    }

    internal class PackedKeySupport private constructor(val file: Path) {
        fun revalidate() = verify(file, oldFastutil)
        companion object {
            private val oldFastutil = ProducerPin("fastutil-8.2.1.jar", null,
                "7d336e2b61ddf6e4193a55627b7e606bf42b7e2f652df2fb836fc343dd51ba4a")
            fun open(path: Path) = PackedKeySupport(path).also { it.revalidate() }
        }
    }

    private data class ProducerPin(val file: String, val size: Long?, val sha256: String)

    companion object {
        private val sourceSerializerAncestor = ProducerPin("gson-2.8.0.jar", 231952,
            "c6221763bd79c4f1c3dc7f750b5f29a0bb38b367b81314c4f71896e340c40825")
        private val targetSerializerAncestor = ProducerPin("gson-2.8.9.jar", 258075,
            "d3999291855de495c94c743761b8ab5176cfeabe281a5ab0d8e8d45326fd703e")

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
            require(before.isRegularFile && (expected.size == null || before.size() == expected.size)) { "Unexpected named Forge artifact size: " + expected.file }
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
