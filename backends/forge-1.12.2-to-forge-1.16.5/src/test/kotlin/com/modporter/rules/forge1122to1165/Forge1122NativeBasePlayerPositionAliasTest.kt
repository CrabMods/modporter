package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeBasePlayerPositionAliasTest {
    @TempDir lateinit var scratch: Path

    private fun pass(): Forge1122EntityPositionPass {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(source != null && target != null,"Verified legacy and target native Forge ABIs required")
        return Forge1122EntityPositionPass(source,null,target,null)
    }

    @Test fun `base player type and proved cross-file read move while native writes stay held`() {
        val project=Files.createDirectory(scratch.resolve("base"))
        val producer=write(project,"PlayerLookup.java","""
            import net.minecraft.entity.player.EntityPlayer;
            class PlayerLookup { static EntityPlayer player() { return null; } }
        """)
        val consumer=write(project,"Probe.java","""
            import net.minecraft.entity.player.EntityPlayer;
            class Probe {
                double read(EntityPlayer p) {
                    EntityPlayer local = p, peer = p;
                    local.posX += 3;
                    return local.posX + peer.posZ + PlayerLookup.player().posY;
                }
            }
        """)
        val out=pass().apply(project)
        val source=Files.readString(consumer)
        check(out.errors.isEmpty() && out.skipped.count { "native position mutation" in it }==1)
        check("static PlayerEntity player()" in Files.readString(producer))
        check("read(PlayerEntity p)" in source && "local.posX += 3;" in source &&
            "PlayerEntity local = p, peer = p;" in source &&
            "local.getPosX() + peer.getPosZ() + PlayerLookup.player().getPosY()" in source) { source }
    }

    @Test fun `unproved nested enum and static API stay unchanged and visible as residual work`() {
        val project=Files.createDirectory(scratch.resolve("static"))
        val source=write(project,"Probe.java","""
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.entity.player.EntityPlayer.SleepResult;
            class Probe {
                double read(EntityPlayer p) {
                    SleepResult oldBehavior = EntityPlayer.SleepResult.OK;
                    String oldStatic = EntityPlayer.PERSISTED_NBT_TAG;
                    return p.posY;
                }
            }
        """)
        val out=pass().apply(project)
        val actual=Files.readString(source)
        check(out.errors.isEmpty() && out.skipped.any { "independent API proof" in it })
        check("read(net.minecraft.entity.player.PlayerEntity p)" in actual && "return p.getPosY();" in actual)
        check("import net.minecraft.entity.player.EntityPlayer.SleepResult;" in actual &&
            "EntityPlayer.SleepResult.OK" in actual && "EntityPlayer.PERSISTED_NBT_TAG" in actual)
    }

    @Test fun `source resolver pins reject wrong bytes and externally supplied native owners`() {
        val good=jar("good.jar","app/Owned.class")
        val invalid=jar("native-shadow.jar","META-INF/versions/9/net/minecraft/entity/Entity.class")
        val manifest=Files.createFile(scratch.resolve("abi-pins.tsv"))
        fun configure(jar: Path, sha: String) { Files.writeString(manifest,"$sha\t$jar\n") }
        configure(good,sha(good))
        check(PinnedSourceBinaryAbi.read(manifest.toString()).single().jar == good)
        configure(good,"0".repeat(64))
        val wrong=runCatching { PinnedSourceBinaryAbi.read(manifest.toString()) }.exceptionOrNull()
        check(wrong is IllegalArgumentException && wrong.message?.contains("bytes changed") == true)
        configure(invalid,sha(invalid))
        val shadow=runCatching { PinnedSourceBinaryAbi.read(manifest.toString()) }.exceptionOrNull()
        check(shadow is IllegalArgumentException && shadow.message?.contains("cannot add or shadow") == true)
    }

    @Test fun `source compile inventory cannot add unpinned manifest class paths`() {
        val manifest = java.util.jar.Manifest().apply {
            mainAttributes[java.util.jar.Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[java.util.jar.Attributes.Name.CLASS_PATH] = "unlisted.jar"
        }
        val abi = jar("indirect.jar", "app/Owned.class", manifest)
        assertRejected(pins(abi), "unpinned manifest Class-Path")
    }

    @Test fun `cross archive class owners cannot be selected by inventory order`() {
        val plain = jar("ordinary.jar", "app/Owned.class")
        val mod = java.util.jar.Manifest().apply {
            mainAttributes[java.util.jar.Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[java.util.jar.Attributes.Name.MULTI_RELEASE] = "true"
        }
        val variant = jar("variant.jar", "META-INF/versions/9/app/Owned.class", mod)
        assertRejected(pins(plain, variant), "Duplicate source compile class owner app/Owned.class")
        assertRejected(pins(variant, plain), "Duplicate source compile class owner app/Owned.class")
        check(PinnedSourceBinaryAbi.read(pins(plain, jar("disjoint.jar", "app/Other.class")).toString()).size == 2)
    }

    @Test fun `source compile inventory refuses input symlinks rather than normalizing them`() {
        val jar = jar("authentic.jar", "app/Owned.class")
        val manifest = pins(jar)
        val link = try {
            Files.createSymbolicLink(scratch.resolve("alias.jar"), jar)
        } catch (e: Exception) {
            assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        assertRejected(pins(link), "not a canonical regular JAR")
        val folder = Files.createDirectory(scratch.resolve("abidir"))
        val real = Files.copy(jar, folder.resolve("dep.jar"))
        val parentLink = Files.createSymbolicLink(scratch.resolve("alias-dir"), folder)
        assertRejected(pins(parentLink.resolve(real.fileName)), "not a canonical regular JAR")
        assertRejected(Files.createSymbolicLink(scratch.resolve("alias.tsv"), manifest),
            "Invalid pinned source compile ABI manifest")
    }

    private fun pins(vararg jars: Path): Path = Files.writeString(
        Files.createTempFile(scratch.toRealPath(), "pins-", ".tsv"),
        jars.joinToString("\n", postfix = "\n") { "${sha(it)}\t$it" })

    private fun assertRejected(pins: Path, expected: String) {
        val failure = runCatching { PinnedSourceBinaryAbi.read(pins.toString()) }.exceptionOrNull()
        check(failure is IllegalArgumentException && failure.message?.contains(expected) == true) { failure.toString() }
    }

    private fun write(root: Path, n: String, source: String): Path {
        val f=root.resolve("src/main/java/$n")
        Files.createDirectories(f.parent)
        return Files.writeString(f,source.trimIndent())
    }

    private fun jar(n: String, entry: String, manifest: java.util.jar.Manifest? = null): Path {
        val target=scratch.toRealPath().resolve(n)
        Files.newOutputStream(target).let { stream ->
            if (manifest == null) JarOutputStream(stream) else JarOutputStream(stream, manifest)
        }.use { out ->
            out.putNextEntry(JarEntry(entry))
            out.write(byteArrayOf(0xca.toByte(),0xfe.toByte(),0xba.toByte(),0xbe.toByte()))
            out.closeEntry()
        }
        return target
    }

    private fun sha(jar: Path): String = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)))
}
