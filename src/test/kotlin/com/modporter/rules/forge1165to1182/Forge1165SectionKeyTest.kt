package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165SectionKeyTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.sectionKey."+role)
        assumeTrue(p!=null,"Supply real pinned SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165SectionKeyPass {
        val f=root.resolve("route-inputs")
        Files.writeString(f,listOf(Forge1165SectionKeyPass.profile,old,target,"").joinToString("\n"))
        return Forge1165SectionKeyPass(f)
    }
    private fun source(s:String):Path {
        val p=root.resolve("src/main/java/W.java");Files.createDirectories(p.parent)
        return Files.writeString(p,"import net.minecraft.util.math.SectionPos; import net.minecraft.util.math.ChunkPos; class W { "+s+" }")
    }
    @Test fun signedStaticRolesAreRebasedWithoutChangingLayout() {
        val f=source("int f(long p,int v){return SectionPos.extractY(SectionPos.withOffset(p,1,-3,4))+SectionPos.toChunk(v);}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.core.SectionPos.y(net.minecraft.core.SectionPos.offset(p,1,-3,4))" in Files.readString(f))
    }
    @Test fun officialFreshChunkAndSectionPackImmediately() {
        val f=source("long f(int x,int y,int z){return SectionPos.of(new ChunkPos(x,z),y).asLong();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.core.SectionPos.of(new net.minecraft.world.level.ChunkPos(x,z),y).asLong()" in Files.readString(f))
    }
    @Test fun publicSectionEscapeAndWrongSdkReadOnly() {
        val f=source("public SectionPos f(long k){return SectionPos.from(k);}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun legacyFixedHeightStreamNeverCallsNewDynamicSlice() {
        val f=source("Object f(ChunkPos p){return SectionPos.func_229421_b_(p,3);}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
