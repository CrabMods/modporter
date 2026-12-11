package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165PositionDistanceTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.positionDistance."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165PositionDistancePass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165PositionDistancePass.profile,old,target,"").joinToString("\n"))
        return Forge1165PositionDistancePass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.BlockPos; import net.minecraft.util.math.vector.Vector3d; class W { "+code+" }")
        return f
    }

    @Test fun distinguishesCenterFromLowCorner() {
        val f=source("boolean f(){return new BlockPos(0,0,0).withinDistance(new BlockPos(0,0,0),.5D);} boolean g(){return new BlockPos(0,0,0).withinDistance(new Vector3d(0,0,0),.5D);}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue(".closerThan(new net.minecraft.core.BlockPos(" in s)
        assertTrue(".closerToCenterThan(new net.minecraft.world.phys.Vec3(" in s)
    }

    @Test fun officialSameOldSpellingStillResolvesBothContracts() {
        val f=source("boolean f(){return new BlockPos(1,2,3).closerThan(new Vector3d(1.5,2.5,3.5),1F);}")
        val r=pass(sdk("official")).apply(root)
        assertEquals(1,r.changes.size)
        assertTrue(".closerToCenterThan(new net.minecraft.world.phys.Vec3(" in Files.readString(f))
    }

    @Test fun nullOperandAndOpenVirtualReceiverNotRewritten() {
        val f=source("boolean f(BlockPos p){return p.withinDistance((Vector3d)null,1D);}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("boolean f(){return new BlockPos(0,0,0).withinDistance(new BlockPos(0,0,0),1D);}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
