package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165AxisChoiceTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.axisChoice."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165AxisChoicePass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165AxisChoicePass.profile,old,target,"").joinToString("\n"))
        return Forge1165AxisChoicePass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.util.Direction; import net.minecraft.util.Direction.Axis; class W { "+code+" }")
    }
    @Test fun integerAndDoubleNativeSelectionsRetainTheChosenRole() {
        val f=source("int a(){return Axis.Y.getCoordinate(1,2,3);} double b(){return Direction.NORTH.getAxis().getCoordinate(1d,2d,-0d);}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("Axis.Y.choose(1,2,3)" in after && "getAxis().choose(1d,2d,-0d)" in after)
    }
    @Test fun exactOfficialLookupKeepsNativeName() {
        val f=source("""String f(){return Axis.byName("Z").getSerializedName();}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""net.minecraft.core.Direction.Axis.byName("Z").getSerializedName()""" in Files.readString(f))
    }
    @Test fun nullAndBorrowedRolesStayReadOnly() {
        val f=source("int f(Axis a){return a.getCoordinate(1,2,3);} int g(){return Axis.byName(null).getCoordinate(1,2,3);}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun wrongSdkNeverWrites() {
        val f=source("int f(){return Axis.X.getCoordinate(1,2,3);}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
