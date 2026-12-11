package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StockHardnessTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.block.Blocks; import net.minecraft.world.EmptyBlockReader; import net.minecraft.util.math.BlockPos; class W { "
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.stockHardness."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165StockBlockStatePass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165StockBlockStatePass.hardnessProfile,old,target,"").joinToString("\n"))
        return Forge1165StockBlockStatePass(marker,hardness=true)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent);Files.writeString(f,code)
        return f
    }
    @Test fun exactFreshPosKeepsArgumentsAndAnalyzeNoWrite() {
        val code=header+"int arg(int n){return n;} float f(){return Blocks.STONE.getDefaultState().getBlockHardness(EmptyBlockReader.INSTANCE,new BlockPos(arg(1),arg(2),arg(3)));} }"
        val f=source(code);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue(".getDestroySpeed(net.minecraft.world.level.EmptyBlockGetter.INSTANCE,new net.minecraft.core.BlockPos(arg(1),arg(2),arg(3)))" in Files.readString(f))
    }
    @Test fun worldAndDynamicStateHeldWithoutWrites() {
        val code=header+"float f(net.minecraft.block.BlockState s,net.minecraft.world.IBlockReader w){return s.getBlockHardness(w,BlockPos.ZERO);} }"
        val f=source(code);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
    @Test fun officialNameAndNativeZeroRetained() {
        val code=header+"float f(){return Blocks.BARRIER.defaultBlockState().getDestroySpeed(EmptyBlockReader.INSTANCE,BlockPos.ZERO);} }"
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.level.block.Blocks.BARRIER.defaultBlockState().getDestroySpeed(net.minecraft.world.level.EmptyBlockGetter.INSTANCE,net.minecraft.core.BlockPos.ZERO)" in Files.readString(f))
    }
    @Test fun swappedSdkRolesNotTrusted() {
        val code=header+"float f(){return Blocks.GLASS.getDefaultState().getBlockHardness(EmptyBlockReader.INSTANCE,BlockPos.ZERO);} }"
        val f=source(code);val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
