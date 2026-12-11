package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeFacingNamePassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeFacingNamePass.TARGET_ENV)
    private val prefix="import net.minecraft.util.EnumFacing;\nclass Carrier {"
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw=prefix+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun parserNullFallbackAndOwnedDirectionsKeepOnlyScalarReads() {
        assumeTrue(source!=null&&target!=null)
        val (file,raw)=write("""
            int face(String raw) {
                EnumFacing side=EnumFacing.SOUTH;
                EnumFacing parsed=EnumFacing.byName(raw);
                if(parsed!=null)side=parsed;
                return (side==EnumFacing.SOUTH?10:0)+side.getIndex()+side.getFrontOffsetZ();
            }
        """.trimIndent())
        val pass=Forge1122NativeFacingNamePass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("Direction parsed=Direction.byName(raw)"))
        assertTrue(after.contains("side.getIndex()+side.getZOffset()"))
        assertTrue(after.contains("if(parsed!=null)side=parsed;"))
    }
    @Test fun enumEscapesOrdinalsArraysAndEvaluatedStaticQualifiersAreHeld() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeFacingNamePass(source,target,null)
        for(body in listOf(
            "Object f(String s){return EnumFacing.byName(s);}",
            "int f(String s){return EnumFacing.byName(s).ordinal();}",
            "int f(String s){EnumFacing d=EnumFacing.byName(s);return d.getIndex()+EnumFacing.VALUES.length;}",
            "int f(String s){return ((EnumFacing)null).byName(s).getIndex();}",
            "boolean f(String s,EnumFacing input){return EnumFacing.byName(s)==input;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun disabledAndWrongPinStayUnchanged() {
        val (f,raw)=write("int f(String s){return EnumFacing.byName(s).getIndex();}")
        assertTrue(Forge1122NativeFacingNamePass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeFacingNamePass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
