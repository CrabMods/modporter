package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165PackedPositionDecodeTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.packedPositionDecode."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165PackedPositionDecodePass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165PackedPositionDecodePass.profile,old,target,"").joinToString("\n"))
        return Forge1165PackedPositionDecodePass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.BlockPos; class W { "+code+" }")
        return f
    }

    @Test fun preservesClosedLocalAndEvaluationOnce() {
        val f=source("long read(){return -1L;} int f(){BlockPos pos=BlockPos.fromLong(read()); return (pos).getX()+pos.getY();}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val emitted=Files.readString(f)
        assertTrue("net.minecraft.core.BlockPos pos=net.minecraft.core.BlockPos.of(read()); return (pos).getX()+pos.getY();" in emitted)
    }

    @Test fun bindsOfficialOfAndPreservesTheLongRoundTrip() {
        val f=source("long f(long p){return (BlockPos.of(p)).asLong();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("(net.minecraft.core.BlockPos.of(p)).asLong()" in Files.readString(f))
    }

    @Test fun escapingResultBoxedAndMixedDoNotWrite() {
        val f=source("int f(Long p){return BlockPos.fromLong(p).getX();} Object g(long p){return BlockPos.fromLong(p);} int h(long p){return BlockPos.unpackZ(p);}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("int f(long p){return BlockPos.fromLong(p).getY();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
