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

class Forge1165NativeZeroUuidTest {
    @TempDir lateinit var tmp:Path

    private fun apply(source:String):Pair<PassResult,String> {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.uuid.$it") }
        assumeTrue(pins.all { it!=null },"Supply the independently pinned native UUID owner roles")
        val file=tmp.resolve("src/main/java/example/Markers.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,source)
        val marker=Files.writeString(tmp.resolve("uuid.marker"),
            (listOf(Forge1165NativeNamespacePass.uuidProfile)+pins).joinToString("\n",postfix="\n"))
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectUuid=true))
        return pass.apply(tmp) to Files.readString(file)
    }

    @Test fun movesExactUuidFieldWithoutChangingTheCallerSignature() {
        val original="""
            package example;
            import java.util.UUID;
            import net.minecraft.util.Util;
            final class Markers {
                public UUID sender(){return Util.DUMMY_UUID;}
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(1,r.changeCount,r.toString())
        assertEquals(1,r.ruleOutcomes().single().accepted)
        assertTrue("public UUID sender(){return net.minecraft.Util.NIL_UUID;}" in out,out)
        assertFalse("import net.minecraft.util.Util;" in out,out)
    }

    @Test fun preservesSharedImportAndReportsOtherOwnerUse() {
        val original="""
            package example;
            import java.util.UUID;
            import net.minecraft.util.Util;
            final class Markers {
                UUID sender(){return Util.DUMMY_UUID;}
                <T> T other(Iterable<T> list,T cur){return Util.getElementBefore(list,cur);}
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(1,r.changeCount,r.toString())
        assertTrue(r.skipped.any { "Other legacy Util references" in it },r.toString())
        assertTrue("import net.minecraft.util.Util;" in out,out)
        assertTrue("return Util.getElementBefore(list,cur);" in out,out)
        assertTrue("return net.minecraft.Util.NIL_UUID;" in out,out)
    }

    @Test fun evaluatedReceiverIsNotDropped() {
        val original="""
            package example; import net.minecraft.util.Util; import java.util.UUID;
            final class Markers {
                Util called(){throw new IllegalStateException();}
                UUID sender(){return called().DUMMY_UUID;}
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount)
        assertTrue(r.refusals.any { "evaluated receiver" in it.reason },r.toString())
        assertEquals(original,out)
    }

    @Test fun staticImportIsNotImplicitlyRetargeted() {
        val original="""
            package example; import static net.minecraft.util.Util.DUMMY_UUID; import java.util.UUID;
            final class Markers { UUID sender(){return DUMMY_UUID;} }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount)
        assertTrue(r.refusals.isNotEmpty(),r.toString())
        assertEquals(original,out)
    }
}
