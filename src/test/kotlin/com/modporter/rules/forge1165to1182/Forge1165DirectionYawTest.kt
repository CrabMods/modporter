package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DirectionYawTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.directionYaw."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165DirectionYawPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165DirectionYawPass.profile,old,target,"").joinToString("\n"))
        return Forge1165DirectionYawPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.Direction; class W { "+code+" }")
        return f
    }

    @Test fun preservesEnumConstantsAndSinglePrimitiveCondition() {
        val f=source("float f(boolean x){return (probe(x)?Direction.UP:Direction.WEST).getHorizontalAngle();} boolean probe(boolean x){return x;}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("(probe(x)?net.minecraft.core.Direction.UP:net.minecraft.core.Direction.WEST).toYRot()" in Files.readString(f))
    }

    @Test fun recognizesOfficialWithoutGuessingASecondAxis() {
        val f=source("float f(){return Direction.DOWN.toYRot();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.core.Direction.DOWN.toYRot()" in Files.readString(f))
    }

    @Test fun refusesNullableAndUnrelatedEnumReferencesAsACohort() {
        val f=source("float f(boolean b){return (b?Direction.UP:null).getHorizontalAngle();} float g(){return Direction.WEST.getHorizontalAngle();}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("float f(){return Direction.WEST.getHorizontalAngle();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
