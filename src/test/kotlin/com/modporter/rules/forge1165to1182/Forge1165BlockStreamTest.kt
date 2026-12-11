package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165BlockStreamTest {
    @TempDir lateinit var root:Path
    private val h="import net.minecraft.util.math.BlockPos; class W { "
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.blockStream."+role)
        assumeTrue(p!=null,"Supply real pinned SDK for $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165BlockRangePass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165BlockRangePass.streamProfile,old,target,"").joinToString("\n"))
        return Forge1165BlockRangePass(marker,streamMode=true)
    }
    private fun source(s:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,h+s+" }")
    }
    @Test fun primitiveSumKeepsBoundsAndOriginalCursorApi() {
        val f=source("int f(){return BlockPos.getAllInBox(new BlockPos(2,1,3),new BlockPos(-1,1,3)).mapToInt(p->17*p.getX()+p.getZ()).sum();}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("net.minecraft.core.BlockPos.betweenClosedStream(" in after)
        assertTrue("mapToInt(p->17*p.getX()+p.getZ()).sum()" in after)
    }
    @Test fun officialCountRetainsTheNativeStream() {
        val f=source("long f(){return BlockPos.betweenClosedStream(-1,0,0,2,3,3).count();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.core.BlockPos.betweenClosedStream(-1,0,0,2,3,3).count()" in Files.readString(f))
    }
    @Test fun collectedCursorAndWrongSdkRefuse() {
        val f=source("Object f(){return BlockPos.getAllInBox(0,0,0,2,3,3).collect(java.util.stream.Collectors.toList());}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun customConsumerAndUnboundedDimensionsRefuse() {
        val f=source("int save(BlockPos p){return p.getX();} int f(){return BlockPos.getAllInBox(0,0,0,32,3,3).mapToInt(p->save(p)).sum();}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
