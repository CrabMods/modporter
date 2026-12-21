package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class Forge1122PinnedDependencyOwnershipTest {
    @TempDir lateinit var area: Path
    private val root get() = area.resolve("external")
    private val relative = "generated/ResourceLocation.java"
    private fun write(source: String): Path {
        val file = root.resolve(relative)
        Files.createDirectories(file.parent)
        return Files.writeString(file, source)
    }

    // Independent, unchanged manifest format. A valid digest is not a proof of type ownership.
    private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun manifest(): String {
        val content = sha(Files.readAllBytes(root.resolve(relative)))
        val tree = sha("$relative\t$content\n".toByteArray())
        return Files.writeString(area.resolve("pins.tsv"), "$tree\t$root\n").toString()
    }

    @Test fun ordinaryAndDisguisedDeclarationsCannotHideInGeneratedDirectories() {
        for (pkg in listOf(
            "package net.minecraft.util;",
            "package net.minecraft;",
            "package net.minecraftforge;",
            "package net.minecraftforge.eventbus.api;",
            "package/* gap */net. /* gap */ minecraft.util;",
            "package net // gap\r\n .minecraftforge.fml;",
            "package\u000Cnet.\u000Cminecraft.util;",
            "\\u0070ackage net.minecr\\uu0061ft.util;",
            "package n\\u0065t.minecraft.util;",
            "//\\u000apackage net.minecraft.util;",
            "package net.minecra\\u0000ft.util;",
            "package net.minecra\u200Bft.util;"
        )) {
            write("$pkg public final class ResourceLocation {}")
            val pin = manifest()
            assertThrows(IllegalArgumentException::class.java, { PinnedSourceRoots.read(pin) }, pkg)
        }
    }

    @Test fun genuinePrefixSiblingsImportsCommentsAndStringsRemainOrdinaryDependencies() {
        for (decl in listOf(
            "package author;",
            "package net.minecraftx;",
            "package net.minecraftforgeaddons.events;",
            "package net /* gap */ .author;",
            "package org.net.minecraft;",
            "package org.\\u0061uthor;",
            ""
        )) {
            write("""/* package net.minecraft.util; */
                |$decl
                |import net.minecraft.util.EnumFacing;
                |public class ResourceLocation {
                |    String example = "package net.minecraftforge.event;";
                |    EnumFacing direction;
                |}
            """.trimMargin())
            val pin = PinnedSourceRoots.read(manifest()).single()
            assertEquals(root.toRealPath(), pin.root)
            assertDoesNotThrow { pin.verify() }
        }
    }

    @Test fun unprovableNativeDeclarationsAndLinkedTreesAreNotUntrackedSolverInputs() {
        write("package net.minecraft.; class ResourceLocation {}")
        val malformed = manifest()
        assertThrows(IllegalArgumentException::class.java) { PinnedSourceRoots.read(malformed) }
        write("package author; public class ResourceLocation {}")
        val safe = manifest()
        val outside = Files.createDirectory(area.resolve("other"))
        Files.writeString(outside.resolve("Face.java"), "package net.minecraft.util; class Face {}")
        try {
            Files.createSymbolicLink(root.resolve("linked"), outside)
        } catch (e: Exception) {
            assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        assertThrows(IllegalArgumentException::class.java) { PinnedSourceRoots.read(safe) }
    }

    @Test fun verificationRechecksBothDeclarationsAndOriginalBytes() {
        write("package demo; class ResourceLocation {}")
        val pin = PinnedSourceRoots.read(manifest()).single()
        write("package peer; class ResourceLocation {}")
        val stale = assertThrows(IllegalArgumentException::class.java) { pin.verify() }
        assertTrue(stale.message.orEmpty().contains("SHA-256 mismatch"))
        write("package net.minecraft.util; class ResourceLocation {}")
        val shadow = assertThrows(IllegalArgumentException::class.java) { pin.verify() }
        assertTrue(shadow.message.orEmpty().contains("declares net.minecraft.util"))
    }

    @Test fun authenticatedResourceAccessorsDoNotRewriteAnExternalAuthorOwner() {
        val sdk = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!sdk.isNullOrBlank(), "Requires the authenticated 2859 resource ABI")
        val module = area.resolve("module")
        val java = Files.createDirectories(module.resolve("src/main/java/demo")).resolve("Label.java")
        val consumer = """package demo;
            |import net.minecraft.util.ResourceLocation;
            |class Label { String label() {
            |    return new ResourceLocation("sample:example").getResourceDomain() + ":" +
            |        new ResourceLocation("sample:example").getResourcePath();
            |} }
        """.trimMargin()
        Files.writeString(java, consumer)
        write("""package net.minecraft.util;
            |public final class ResourceLocation {
            |    public ResourceLocation(String key) {}
            |    public String getResourceDomain() { return "author-domain"; }
            |    public String getResourcePath() { return "author-path"; }
            |}
        """.trimMargin())
        val pass = Forge1122ResourceLocationPass(sdk, manifest())
        for (result in listOf(pass.analyze(module), pass.apply(module))) {
            assertEquals(0, result.changeCount)
            assertTrue(result.errors.single().contains("declares net.minecraft.util"))
            assertEquals(consumer, Files.readString(java))
        }
        write("package author; public final class ResourceLocation {}")
        val normal = Forge1122ResourceLocationPass(sdk, manifest())
        val plan = normal.analyze(module)
        assertEquals(2, plan.changeCount)
        assertEquals(consumer, Files.readString(java))
        assertEquals(plan, normal.apply(module))
        assertEquals(consumer.replace("getResourceDomain", "getNamespace")
            .replace("getResourcePath", "getPath"), Files.readString(java))
    }
}
