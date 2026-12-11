package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DirectUuidTagTest {
    @TempDir lateinit var root: Path

    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.directUuidTag.source")
        val target = System.getProperty("modporter.directUuidTag.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165DirectUuidTagPass.profile}\n$inputs\n")
        return f to Forge1165DirectUuidTagPass(marker).apply(project)
    }





    private fun source(body:String) = "package proof; import net.minecraft.nbt.NBTUtil; import java.util.UUID; public class Probe { $body }"

    @Test fun exactPairKeepsArgumentOrder() {
        val (f,r)=run("exact",source("long v(long n){return n;} UUID get(){return NBTUtil.loadUUID(NBTUtil.createUUID(new UUID(v(1L),v(2L))));}"))
        assertEquals(1,r.changes.size)
        assertTrue(r.errors.isEmpty())
        assertTrue(r.skipped.isEmpty())
        assertTrue(Files.readString(f).contains("net.minecraft.nbt.NbtUtils.loadUUID(net.minecraft.nbt.NbtUtils.createUUID(new UUID(v(1L),v(2L))))"))
    }

    @Test fun borrowedOrNullInputsCannotWrite() {
        for ((n,body) in listOf("nullable" to "UUID get(UUID u){return NBTUtil.loadUUID(NBTUtil.createUUID(u));}",
            "null-tag" to "UUID get(){return NBTUtil.loadUUID(null);}")) {
            val before=source(body)
            val (f,r)=run(n,before)
            assertTrue(r.skipped.isNotEmpty())
            assertTrue(r.changes.isEmpty())
            assertEquals(before,Files.readString(f))
        }
    }

    @Test fun encoderResultMustNotEscape() {
        val before=source("Object out(){return NBTUtil.createUUID(new UUID(1L,2L));}")
        val (f,r)=run("escape",before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun inverseRolesCannotWrite() {
        val before=source("UUID get(){return NBTUtil.loadUUID(NBTUtil.createUUID(new UUID(1L,2L)));}")
        val (f,r)=run("inverse",before,reverse=true)
        assertTrue(r.errors.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }
}
