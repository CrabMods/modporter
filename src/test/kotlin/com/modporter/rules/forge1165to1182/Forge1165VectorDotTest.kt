package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165VectorDotTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.vectorDot."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165VectorLengthPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165VectorLengthPass.dotProfile,old,target,"").joinToString("\n"))
        return Forge1165VectorLengthPass(marker,dot=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.vector.Vector3d; class W { "+code+" }")
        return f
    }

    @Test fun preservesOrderedTwoOperandEvaluationSites() {
        val f=source("int n(int i){return i;} double a(){return new Vector3d(n(1),n(2),n(3)).dotProduct(new Vector3d(n(4),n(5),n(6)));}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("new net.minecraft.world.phys.Vec3(n(1),n(2),n(3)).dot(new net.minecraft.world.phys.Vec3(n(4),n(5),n(6)))" in Files.readString(f))
    }

    @Test fun bothClosedLocalsRebindOnOfficialSource() {
        val f=source("double f(){Vector3d a=new Vector3d(1e-138,0,-0.0); Vector3d b=new Vector3d(1e138,2,3); return a.dot(b);}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("return a.dot(b)" in Files.readString(f))
    }

    @Test fun openOperandAndNaNRemainUnchanged() {
        val f=source("double f(Vector3d q){return new Vector3d(1,2,3).dotProduct(q)+new Vector3d(Double.NaN,2,3).dotProduct(new Vector3d(1,2,3));}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("double f(){return new Vector3d(1,2,3).dotProduct(new Vector3d(3,2,1));}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
