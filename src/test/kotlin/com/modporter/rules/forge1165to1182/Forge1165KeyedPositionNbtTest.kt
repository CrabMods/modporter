package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165KeyedPositionNbtTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.nbt.NBTUtil; import net.minecraft.nbt.CompoundNBT; import net.minecraft.util.math.BlockPos; class W { "

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.keyedPositionNbt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165KeyedPositionNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165KeyedPositionNbtPass.profile,old,target,"").joinToString("\n"))
        return Forge1165KeyedPositionNbtPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,code)
        return f
    }

    @Test fun ownedStoredPositionAndNoAnalyzeWrite() {
        val code=header+"""int f(int x){CompoundNBT a=new CompoundNBT();a.put("Pos",NBTUtil.writeBlockPos(new BlockPos(x,-16,7)));return NBTUtil.readBlockPos(a.getCompound("Pos")).getZ();} }"""
        val f=source(code)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        assertTrue("""net.minecraft.nbt.NbtUtils.readBlockPos(a.getCompound("Pos")).getZ()""" in Files.readString(f))
        assertTrue("new net.minecraft.core.BlockPos(x,-16,7)" in Files.readString(f))
    }

    @Test fun localEscapeCannotRewrite() {
        val code=header+"""int side(Object a){return 1;} int f(){CompoundNBT a=new CompoundNBT();a.putInt("X",side(a));return NBTUtil.readBlockPos(a).getY();} }"""
        val f=source(code)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }

    @Test fun officialSourceKeepsWrongTypeFallback() {
        val code=header+"""int f(){CompoundNBT a=new CompoundNBT();a.putInt("Pos",99);return NBTUtil.readBlockPos(a.getCompound("Pos")).getX();} }"""
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("a.putInt(\"Pos\",99)" in Files.readString(f))
    }

    @Test fun reversedRolesAndLiteralNullFailClosed() {
        val code=header+"int f(){return NBTUtil.readBlockPos(null).getX();} }"
        val f=source(code)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
