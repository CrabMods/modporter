package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165GridVectorFactoryTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.gridVectorFactory."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165GridVectorFactoryPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165GridVectorFactoryPass.profile,old,target,"").joinToString("\n"))
        return Forge1165GridVectorFactoryPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.BlockPos; import net.minecraft.util.Direction; import net.minecraft.util.math.vector.Vector3d; class W { "+code+" }")
        return f
    }

    @Test fun copiedCenterAndLowerCornerRemainDistinct() {
        val f=source("double f(){return Vector3d.copyCentered(new BlockPos(-1,0,1)).getY();} double g(){return Vector3d.copy(new BlockPos(-1,0,1)).y;}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("Vec3.atCenterOf(new net.minecraft.core.BlockPos(-1,0,1)).y()" in s)
        assertTrue("Vec3.atLowerCornerOf(new net.minecraft.core.BlockPos(-1,0,1)).y" in s)
    }

    @Test fun keepsStockFixedNormalWithoutOpeningDirectionCalls() {
        val f=source("double f(){return Vector3d.atLowerCornerOf(Direction.SOUTH.getNormal()).z();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("Vec3.atLowerCornerOf(net.minecraft.core.Direction.SOUTH.getNormal()).z()" in Files.readString(f))
    }

    @Test fun bottomNullAndOpenedDirectionDoNotRewrite() {
        val f=source("double f(Direction d){return Vector3d.copyCenteredHorizontally(d.getDirectionVec()).y;} double g(){return Vector3d.copyCentered(null).y;}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("double f(){return Vector3d.copy(new BlockPos(0,0,0)).x;}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
