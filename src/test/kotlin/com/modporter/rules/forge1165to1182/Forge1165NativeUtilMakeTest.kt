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

class Forge1165NativeUtilMakeTest {
    @TempDir lateinit var tmp:Path
    private fun put(relative:String, source:String):Path {
        val p=tmp.resolve("src/main/java").resolve(relative)
        Files.createDirectories(p.parent)
        return Files.writeString(p,source)
    }

    private fun apply(source:String, wrongGuava:Boolean=false):Pair<PassResult,String> {
        val keys=listOf("old","target","tsrg","moj","guava.old","guava.target")
        val pins=keys.map { System.getProperty("modporter.native.util.$it") }.toMutableList()
        assumeTrue(pins.all { it!=null },"Provide independently pinned Forge Util role and official Guava inputs")
        if(wrongGuava) { val old=pins[4]; pins[4]=pins[5]; pins[5]=old }
        val file=put("casework/Wrappers.java",source)
        val marker=Files.writeString(tmp.resolve("util.marker"),
            (listOf(Forge1165NativeNamespacePass.utilProfile)+pins).joinToString("\n",postfix="\n"))
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectUtil=true))
        return pass.apply(tmp) to Files.readString(file)
    }

    @Test fun typeWitnessAndDirectLambdasSurviveBothNativeGenerics() {
        val input="""
            package casework;
            import java.util.Map;
            import com.google.common.collect.Maps;
            import net.minecraft.util.Util;
            final class Wrappers {
                public Map<String,String> init(){return Util.make(Maps.newHashMap(), m -> { m.put("a","b"); });}
                public String value(){return Util.make(() -> "ok");}
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.errorCount,r.toString())
        assertEquals(1,r.changeCount,r.toString())
        assertEquals(2,r.ruleOutcomes().single().accepted)
        assertTrue("public Map<String,String> init(){return net.minecraft.Util.make(Maps.newHashMap(), m -> { m.put(\"a\",\"b\"); });}" in out,out)
        assertTrue("public String value(){return net.minecraft.Util.make(() -> \"ok\");}" in out,out)
        assertFalse("import net.minecraft.util.Util;" in out,out)
    }

    @Test fun maybeNullCallbackBlocksWholeFileRatherThanChangingItsFailure() {
        val input="""
            package casework; import net.minecraft.util.Util;
            import java.util.function.Supplier;
            final class Wrappers {
                String a(){return Util.make(() -> "ok");}
                String b(){return Util.make((Supplier<String>)null);}
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount)
        assertEquals(2,r.refusals.size,r.toString())
        assertTrue(r.refusals.any { "direct non-null lambda" in it.reason },r.toString())
        assertEquals(input,out)
    }

    @Test fun methodReferenceCannotRideWithSupportedCall() {
        val input="""
            package casework; import net.minecraft.util.Util;
            import java.util.function.Supplier;
            import java.util.function.Function;
            final class Wrappers {
                final Function<Supplier<String>,String> fn=Util::make;
                String a(){return Util.make(() -> "ok");}
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount)
        assertEquals(2,r.refusals.size,r.toString())
        assertEquals(input,out)
    }

    @Test fun wrongGuavaRoleCannotChangeSources() {
        val input="package casework; final class Wrappers {}"
        val (r,out)=apply(input,wrongGuava=true)
        assertEquals(0,r.changeCount)
        assertTrue(r.errors.any { "Not the expected physical named Forge producer artifact" in it },r.toString())
        assertEquals(input,out)
    }
}
