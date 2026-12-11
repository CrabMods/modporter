package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165LegacyDoubleSqrtTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.legacyDoubleSqrt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165LegacyDoubleSqrtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165LegacyDoubleSqrtPass.profile,old,target,"").joinToString("\n"))
        return Forge1165LegacyDoubleSqrtPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,code)
        return f
    }

    @Test fun retainedPrimitiveCastAndNoAnalyzeWrite() {
        val code="import net.minecraft.util.math.MathHelper; class W { double h(double x){return x;} float f(double x){return MathHelper.sqrt( /* argument */ h(x));} }"
        val f=source(code)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("((float) java.lang.Math.sqrt( /* argument */ h(x)))" in Files.readString(f))
        assertFalse("net.minecraft.util.math.MathHelper" in Files.readString(f))
    }

    @Test fun mixedFloatAndDoubleDoesNotPartiallyRewrite() {
        val code="import net.minecraft.util.math.MathHelper; class W { float f(double x){return MathHelper.sqrt(x) + MathHelper.sqrt(9F);} }"
        val f=source(code)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }

    @Test fun generatedJavaLangSelectorMustRemainPlatformBinding() {
        val code="import net.minecraft.util.math.MathHelper; class W { Stage java; static class Stage { Next lang; } static class Next { Fake Math; } static class Fake { double sqrt(double x){return 3;} } float f(double x){return MathHelper.sqrt(x);} }"
        val f=source(code)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.any { it.contains("did not rebind") })
        assertEquals(code,Files.readString(f))
    }

    @Test fun reversedRolesAreNotTrusted() {
        val code="class W { float f(double x){return net.minecraft.util.math.MathHelper.sqrt(x);} }"
        val f=source(code)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
