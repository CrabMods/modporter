package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * ENROLLMENT ONLY. IDs here are external library artifacts/API owners, never benchmark or user mod IDs.
 * Named snapshots are analysis inputs: their dependency classes must be the authentic raw classes,
 * not an unrelated/dependency-shadowing remap. Game base classes have their separate Forge provenance.
 * Deliberately no network I/O; the local dependency pins are inputs, not stubs or replacements.
 */
internal object Forge1165RegistryDecoderCatalog {
    data class LibraryPin(val file: String, val sha256: String, val prefix: String)
    data class Side(val named: String, val gameBufferClass: String, val pins: List<LibraryPin>)
    data class Catalog(
        val source: Side, val target: Side,
        val edges: List<RegistryDecodeFactoryEdge>
    )
    data class Enrollment(val edges: List<RegistryDecodeFactoryEdge>, val refusal: String? = null)

    private const val OLD_TCON = "a2a15f193f73b9e9418f18a3c99f31644c6ac61d9bf8119d17013c6b46fa0ac7"
    private const val NEW_TCON = "f3ee9421fc214dcfd863b304fd09e9ad09b21e12f75a80b2133063972e23e6bd"
    private const val OLD_MANTLE = "74fd7d71e4384d26b1e3f4f10088f52574a2937c5901c9ad57b0884ea88965ef"
    private const val NEW_MANTLE = "6d3845b4a835c19552ea7052ea26570c8c92d70b29451c35978b2f48cca156e2"

    private val production = Catalog(
        Side("source-named.jar", "net/minecraft/network/PacketBuffer.class", listOf(
            LibraryPin("source-tconstruct.jar", OLD_TCON, "slimeknights/tconstruct/"),
            LibraryPin("source-mantle.jar", OLD_MANTLE, "slimeknights/mantle/")
        )),
        Side("target-named.jar", "net/minecraft/network/FriendlyByteBuf.class", listOf(
            LibraryPin("target-tconstruct.jar", NEW_TCON, "slimeknights/tconstruct/"),
            LibraryPin("target-mantle.jar", NEW_MANTLE, "slimeknights/mantle/")
        )),
        listOf(RegistryDecodeFactoryEdge(
            registryOwner = "slimeknights.tconstruct.library.materials.IMaterialRegistry",
            registryName = "registerStatType",
            oldRegisterDescriptor = "(Lslimeknights/tconstruct/library/materials/stats/IMaterialStats;Ljava/lang/Class;)V",
            newRegisterDescriptor = "(Lslimeknights/tconstruct/library/materials/stats/IMaterialStats;Ljava/lang/Class;Ljava/util/function/Function;)V",
            stableStatInterface = "slimeknights.tconstruct.library.materials.stats.IMaterialStats",
            oldCodecOwner = "slimeknights.tconstruct.library.network.INetworkSendable"
        ))
    )

    /** Enroll only when both dependency graphs are present and the same ones actually consumed as named inputs. */
    fun enroll(inputs: Path?): Enrollment = enroll(inputs, production)

    internal fun enroll(inputs: Path?, catalog: Catalog): Enrollment {
        if (inputs == null) return Enrollment(emptyList(), "No --named-api-inputs for decoder factory edge")
        return try {
            val base = inputs.resolve("forge1165to1182")
            val evidence = base.resolve("evidence")
            require(listOf(inputs, base, evidence).all { Files.isDirectory(it, NOFOLLOW_LINKS) }) {
                "Missing non-symlink decoder-factory evidence directory"
            }
            checkSide(base, evidence, catalog.source, catalog.target.gameBufferClass)
            checkSide(base, evidence, catalog.target, catalog.source.gameBufferClass)
            Enrollment(catalog.edges)
        } catch (e: Exception) {
            Enrollment(emptyList(), "Decoder factory edge not enrolled: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    private fun checked(dir: Path, file: String): Path {
        require(file.endsWith(".jar") || file.endsWith(".jar.sha256"))
        require(file == Path.of(file).fileName.toString())
        val p = dir.resolve(file)
        require(Files.isRegularFile(p, NOFOLLOW_LINKS)) { "Missing non-symlink artifact: " + file }
        return p
    }

    private fun hash(path: Path): String = Files.newInputStream(path).use { stream ->
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").let { digest ->
            val buf = ByteArray(65536)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
            digest.digest()
        })
    }

    private fun classEntries(zip: ZipFile): Map<String, ZipEntry> {
        val result = linkedMapOf<String, ZipEntry>()
        for (e in zip.entries()) {
            if (e.isDirectory || !e.name.endsWith(".class")) continue
            val path = e.name
            require('\\' !in path && !path.startsWith('/') && path.split('/').none { it in setOf("", ".", "..") }) {
                "Ambiguous class entry path: " + path
            }
            require(result.putIfAbsent(path, e) == null) { "Duplicate class entry: " + path }
        }
        return result
    }

    private fun checkSide(base: Path, evidence: Path, side: Side, incompatibleBufferClass: String) {
        val named = checked(base, side.named)
        val expected = Files.readString(checked(base, side.named + ".sha256")).trim()
        require(expected.matches(Regex("[a-f0-9]{64}")) && hash(named) == expected) { "Named snapshot SHA-256 mismatch" }
        ZipFile(named.toFile()).use { actual ->
            val snapshot = classEntries(actual)
            require(side.gameBufferClass in snapshot && incompatibleBufferClass !in snapshot) { "Wrong or ambiguous named buffer ABI" }
            val ownedPrefixes = side.pins.map { it.prefix }
            val versioned = Regex("^META-INF/versions/[0-9]+/(.+)$")
            require(snapshot.keys.none { path ->
                val hidden = versioned.matchEntire(path)?.groupValues?.get(1) ?: return@none false
                hidden == side.gameBufferClass || hidden == incompatibleBufferClass || ownedPrefixes.any { hidden.startsWith(it) }
            }) { "Multi-release entry shadows selected API classes" }
            for (pin in side.pins) {
                val jar = checked(evidence, pin.file)
                require(hash(jar) == pin.sha256) { "Publisher artifact SHA-256 mismatch: " + pin.file }
                ZipFile(jar.toFile()).use { original ->
                    val authentic = classEntries(original).filterKeys { it.startsWith(pin.prefix) }
                    val provided = snapshot.filterKeys { it.startsWith(pin.prefix) }
                    require(authentic.isNotEmpty() && provided.keys == authentic.keys) {
                        "Missing, additional or shadowing library classes in " + side.named + ": " + pin.prefix
                    }
                    for ((path, pristine) in authentic) {
                        val supplied = provided.getValue(path)
                        require(pristine.size in 1..(16L * 1024 * 1024) && pristine.size == supplied.size &&
                            pristine.crc == supplied.crc &&
                            original.getInputStream(pristine).use { it.readNBytes(pristine.size.toInt() + 1) }
                                .contentEquals(actual.getInputStream(supplied).use { it.readNBytes(pristine.size.toInt() + 1) })) {
                            "Named snapshot rewrites a pinned library class: " + path
                        }
                    }
                }
            }
        }
    }
}
