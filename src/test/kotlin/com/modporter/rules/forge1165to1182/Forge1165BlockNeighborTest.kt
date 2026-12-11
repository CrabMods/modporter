package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165BlockNeighborTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.blockNeighbor."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165BlockNeighborPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165BlockNeighborPass.profile,old,target,"").joinToString("\n"))
        return Forge1165BlockNeighborPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.BlockPos; import net.minecraft.util.Direction; import net.minecraft.nbt.NBTUtil; class W { "+code+" }")
        return f
    }

    @Test fun preservesPrimitiveOperandsAndProvesNativeChainByAttribution() {
        val f=source("int f(int a){return new BlockPos(a,2,3).offset(Direction.NORTH,a).up(a).getZ();}")
        val before=Files.readString(f)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        assertTrue("new net.minecraft.core.BlockPos(a,2,3).relative(net.minecraft.core.Direction.NORTH,a).above(a).getZ()" in Files.readString(f))
    }

    @Test fun preservesNativeCoordinateNbtObservationOnOfficialInput() {
        val f=source("""int f(){return NBTUtil.writeBlockPos(BlockPos.ZERO.below()).getInt("Y");}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""net.minecraft.nbt.NbtUtils.writeBlockPos(net.minecraft.core.BlockPos.ZERO.below()).getInt("Y")""" in Files.readString(f))
    }

    @Test fun refusesMutableOrNullableRuntimeOriginWithoutPartialWrite() {
        val f=source("int f(){return BlockPos.ZERO.up().getY();} int g(Direction d){return BlockPos.ZERO.offset(d).getX();}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("int f(){return BlockPos.ZERO.up().getY();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
