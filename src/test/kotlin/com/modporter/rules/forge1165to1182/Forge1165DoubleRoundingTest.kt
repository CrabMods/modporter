package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DoubleRoundingTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.doubleRounding."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165DoubleRoundingPass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165DoubleRoundingPass.profile,old,target,"").joinToString("\n"))
        return Forge1165DoubleRoundingPass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.util.math.MathHelper; class W { "+code+" }")
    }
    @Test fun operationsKeepNativeDoubleDescriptorsAndOverflow() {
        val f=source("int f(double x){return MathHelper.floor(x)+MathHelper.ceil(x);}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.util.Mth.floor(x)+net.minecraft.util.Mth.ceil(x)" in Files.readString(f))
    }
    @Test fun exactOfficialSourceUsesTheSamePair() {
        val f=source("int f(double x){return MathHelper.floor(x);}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.util.Mth.floor(x)" in Files.readString(f))
    }
    @Test fun floatAndBoxedOperandsKeepTheEntireCohortReadOnly() {
        val f=source("int f(float x,Double y){return MathHelper.floor(x)+MathHelper.ceil(y);}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inverseRolesNeverWrite() {
        val f=source("int f(double x){return MathHelper.floor(x);}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
