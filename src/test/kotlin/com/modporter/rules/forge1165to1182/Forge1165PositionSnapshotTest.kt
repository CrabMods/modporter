package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165PositionSnapshotTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.positionSnapshot."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165MutablePositionPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165MutablePositionPass.snapshotProfile,old,target,"").joinToString("\n"))
        return Forge1165MutablePositionPass(marker, snapshots = true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.BlockPos; class W { "+code+" }")
        return f
    }

    @Test fun snapshotStaysBeforeMutationAndCanBeReadAfterIt() {
        val f=source("int f(){BlockPos.Mutable m=new BlockPos.Mutable(1,2,3); BlockPos snap=m.toImmutable();m.setPos(4,5,6);return snap.getX()+m.toImmutable().getZ();}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("new net.minecraft.core.BlockPos.MutableBlockPos(1,2,3)" in s)
        assertTrue("snap=m.immutable();m.set(4,5,6);return snap.getX()+m.immutable().getZ()" in s)
    }

    @Test fun noExternalMutableOrImmutableReceiver() {
        val f=source("int f(BlockPos p){return p.immutable().getX();}")
        val original=Files.readString(f)
        val r=pass(sdk("official")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun noSnapshotEscapeOrAliases() {
        val f=source("public BlockPos f(){BlockPos.Mutable m=new BlockPos.Mutable(); BlockPos copy=m.toImmutable(); return copy;}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("int f(){BlockPos.Mutable m=new BlockPos.Mutable();return m.toImmutable().getX();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
