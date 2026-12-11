package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeHsvTest {
    @TempDir lateinit var tmp: Path

    private fun put(relative:String, source:String):Path {
        val p=tmp.resolve("src/main/java").resolve(relative)
        Files.createDirectories(p.parent)
        return Files.writeString(p,source)
    }

    private fun apply(source:String, wrongRoles:Boolean=false):Pair<PassResult,String> {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.hsv.$it") }.toMutableList()
        assumeTrue(pins.all { it!=null },"Supply independently pinned native HSV inputs")
        if(wrongRoles) { val old=pins[0]; pins[0]=pins[1]; pins[1]=old }
        val file=put("example/ColorMode.java",source)
        val marker=Files.writeString(tmp.resolve("hsv.marker"),
            (listOf(Forge1165NativeNamespacePass.hsvProfile)+pins).joinToString("\n",postfix="\n"))
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectHsv=true))
        return pass.apply(tmp) to Files.readString(file)
    }

    @Test fun retainsBothNativeDescriptorsAndExactOrderedArgumentExpressions() {
        val original="""
            package example;
            import net.minecraft.util.math.MathHelper;
            final class ColorMode {
                float mark(float value){return value;}
                int sky(float t) {
                    float f=MathHelper.clamp(t/3f,-1f,1f);
                    return MathHelper.hsvToRGB(mark(f),mark(.5f),mark(1f));
                }
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.errorCount,r.toString())
        assertEquals(1,r.changeCount,r.toString())
        assertEquals(2,r.ruleOutcomes().single().accepted)
        assertTrue("net.minecraft.util.Mth.clamp(t/3f,-1f,1f)" in out,out)
        assertTrue("net.minecraft.util.Mth.hsvToRgb(mark(f),mark(.5f),mark(1f))" in out,out)
        assertFalse("import net.minecraft.util.math.MathHelper;" in out,out)
    }

    @Test fun unrelatedIntClampPreventsDeletingSharedImport() {
        val original="""
            package example; import net.minecraft.util.math.MathHelper;
            final class ColorMode {
                int f(){return MathHelper.hsvToRGB(.25f,.5f,1f);}
                int unrelated(int x){return MathHelper.clamp(x,-1,1);}
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount,r.toString())
        assertEquals(2,r.refusals.size,r.toString())
        assertEquals(original,out)
    }

    @Test fun sameFqnAuthoredTargetClassFailsClosed() {
        val original="""
            package example; import net.minecraft.util.math.MathHelper;
            final class ColorMode { int f(){return MathHelper.hsvToRGB(.25f,.5f,1f);} }
        """.trimIndent()
        put("net/minecraft/util/Mth.java","package net.minecraft.util; public class Mth { public static int hsvToRgb(float a,float b,float c){return 0;} }")
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount)
        assertTrue(r.skipped.any { "Source-declared native namespace symbols: net.minecraft.util.Mth" in it },r.toString())
        assertEquals(original,out)
    }

    @Test fun separateRawRolesMustNotBeSwapped() {
        val original="package example; final class ColorMode {}"
        val (r,out)=apply(original,wrongRoles=true)
        assertEquals(0,r.changeCount)
        assertTrue(r.errors.any { it.contains("Not the expected physical named Forge producer artifact") },r.toString())
        assertEquals(original,out)
    }
}
