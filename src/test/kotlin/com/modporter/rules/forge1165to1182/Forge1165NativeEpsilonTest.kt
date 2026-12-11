package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeEpsilonTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.util.math.MathHelper; class W { "

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.nativeEpsilon."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165NativeEpsilonPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165NativeEpsilonPass.profile,old,target,"").joinToString("\n"))
        return Forge1165NativeEpsilonPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,code)
        return f
    }

    @Test fun primitivePromotionAndNoAnalyzeWrite() {
        val code=header+"float h(float y){return y;} boolean f(double x,float y){return MathHelper.epsilonEquals(x, /* rhs */ h(y));} }"
        val f=source(code)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.util.Mth.equal(x, /* rhs */ h(y))" in Files.readString(f))
        assertFalse("net.minecraft.util.math.MathHelper" in Files.readString(f))
    }

    @Test fun boxedOrMixedHelperDoesNotPartiallyRewrite() {
        val code=header+"boolean f(double x,Float y){return MathHelper.epsilonEquals(x,x) && MathHelper.epsilonEquals(y,y);} }"
        val f=source(code)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }

    @Test fun officialSourceSymbolRemainsFloat() {
        val code=header+"boolean f(float x,float y){return MathHelper.equal(x,y);} }"
        val f=source(code)
        val r=pass(sdk("official")).apply(root)
        assertEquals(1,r.changes.size)
        assertTrue("net.minecraft.util.Mth.equal(x,y)" in Files.readString(f))
    }

    @Test fun reversedSdkRolesAreNotTrusted() {
        val code=header+"boolean f(double x){return MathHelper.epsilonEquals(x,x);} }"
        val f=source(code)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
