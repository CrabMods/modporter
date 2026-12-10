package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Forge1165RegistryDecoderCatalogTest {
    @TempDir lateinit var temp: Path
    private val sourceName = "source-named.jar"
    private val targetName = "target-named.jar"
    private val sourceBuf = "game/OldBuffer.class"
    private val targetBuf = "game/NewBuffer.class"
    private val edge = RegistryDecodeFactoryEdge("wire.Registry", "bind", "(Lwire/Value;Ljava/lang/Class;)V",
        "(Lwire/Value;Ljava/lang/Class;Ljava/util/function/Function;)V", "wire.Value", "wire.Legacy")
    private val root get() = temp.resolve("inputs")
    private val base get() = root.resolve("forge1165to1182")
    private val evidence get() = base.resolve("evidence")

    private fun archive(p: Path, files: Map<String, String>): String {
        Files.createDirectories(p.parent)
        ZipOutputStream(Files.newOutputStream(p)).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes.toByteArray())
                z.closeEntry()
            }
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    }

    private fun snapshot(name: String, classes: Map<String, String>) {
        val hash = archive(base.resolve(name), classes)
        Files.writeString(base.resolve(name + ".sha256"), hash)
    }

    // These opaque ZIP members exercise binding only, not ABI or game behavior. The factory pass tests actual classes.
    private fun stage(): Forge1165RegistryDecoderCatalog.Catalog {
        fun mk(side: String, named: String, buffer: String): Forge1165RegistryDecoderCatalog.Side {
            val wire = mapOf("wire/Registry.class" to "registry-" + side, "wire/Value.class" to "value-" + side)
            val helper = mapOf("helper/Codec.class" to "helper-" + side)
            val w = side + "-wire.jar"
            val h = side + "-helper.jar"
            val wp = Forge1165RegistryDecoderCatalog.LibraryPin(w, archive(evidence.resolve(w), wire), "wire/")
            val hp = Forge1165RegistryDecoderCatalog.LibraryPin(h, archive(evidence.resolve(h), helper), "helper/")
            snapshot(named, wire + helper + (buffer to "buffer-" + side))
            return Forge1165RegistryDecoderCatalog.Side(named, buffer, listOf(wp, hp))
        }
        return Forge1165RegistryDecoderCatalog.Catalog(mk("old", sourceName, sourceBuf), mk("new", targetName, targetBuf),
            listOf(edge))
    }

    @Test fun `exact reusable dependency pairing enrolls only its declarative edge`() {
        val c = stage()
        val good = Forge1165RegistryDecoderCatalog.enroll(root, c)
        assertEquals(listOf(edge), good.edges)
        assertEquals(null, good.refusal)
        val real = Forge1165RegistryDecoderCatalog.enroll(root)
        assertTrue(real.edges.isEmpty()) // Test receipts do not count as authentic production evidence.
        assertNotNull(real.refusal)
    }

    @Test fun `wrong authentic jar or mutated analysis snapshot is refused without trust in self hashes`() {
        val c = stage()
        archive(evidence.resolve("new-wire.jar"), mapOf("wire/Registry.class" to "different", "wire/Value.class" to "value-new"))
        val wrongSource = Forge1165RegistryDecoderCatalog.enroll(root, c)
        assertTrue(wrongSource.edges.isEmpty())
        assertTrue(wrongSource.refusal.orEmpty().contains("Publisher artifact SHA-256"))
        val d = stage()
        snapshot(targetName, mapOf("wire/Registry.class" to "different", "wire/Value.class" to "value-new",
            "helper/Codec.class" to "helper-new", targetBuf to "buffer-new"))
        val wrongNamed = Forge1165RegistryDecoderCatalog.enroll(root, d)
        assertTrue(wrongNamed.edges.isEmpty())
        assertTrue(wrongNamed.refusal.orEmpty().contains("rewrites a pinned library class"))
    }

    @Test fun `ambiguous package owners and multi release shadows never enroll`() {
        val c = stage()
        val baseline = mapOf("wire/Registry.class" to "registry-new", "wire/Value.class" to "value-new",
            "helper/Codec.class" to "helper-new", targetBuf to "buffer-new")
        snapshot(targetName, baseline + ("wire/Injected.class" to "shadow"))
        assertTrue(Forge1165RegistryDecoderCatalog.enroll(root, c).refusal.orEmpty().contains("shadowing library classes"))
        snapshot(targetName, baseline + (sourceBuf to "misbound"))
        assertTrue(Forge1165RegistryDecoderCatalog.enroll(root, c).refusal.orEmpty().contains("buffer ABI"))
        snapshot(targetName, baseline + ("META-INF/versions/21/wire/Registry.class" to "shadow"))
        assertTrue(Forge1165RegistryDecoderCatalog.enroll(root, c).refusal.orEmpty().contains("Multi-release entry"))
    }
}
