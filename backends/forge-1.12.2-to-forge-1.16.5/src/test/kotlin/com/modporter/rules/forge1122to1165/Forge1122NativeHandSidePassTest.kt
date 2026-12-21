package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeHandSidePassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeHandSidePass.TARGET_ENV)
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.util.EnumHandSide;\nimport net.minecraft.util.EnumHand;\nclass Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun exactSideAndHandLocalChoiceKeepOnlyScalarObservations() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("""
            boolean f(boolean left,boolean dominant) {
                EnumHandSide side = left ? EnumHandSide.LEFT : null;
                EnumHand hand = dominant ? EnumHand.MAIN_HAND : EnumHand.OFF_HAND;
                EnumHandSide view = hand == EnumHand.MAIN_HAND ? side : side.opposite();
                try {return view == EnumHandSide.RIGHT;}catch(NullPointerException e){return e.getClass().getName().isEmpty();}
            }
        """.trimIndent())
        val pass=Forge1122NativeHandSidePass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("net.minecraft.util.HandSide side"))
        assertTrue(after.contains("hand == net.minecraft.util.Hand.MAIN_HAND ? side : side.opposite()"))
        assertTrue(after.contains("return view == net.minecraft.util.HandSide.RIGHT;"))
    }
    @Test fun borrowedLocalizedOrdinalAndEscapingValuesRemainHeld() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeHandSidePass(source,target,null)
        for(body in listOf(
            "boolean f(EnumHandSide side){return side==EnumHandSide.LEFT;}",
            "String f(){EnumHandSide side=EnumHandSide.LEFT;boolean flag=side==EnumHandSide.LEFT;return side.toString();}",
            "int f(){EnumHandSide side=EnumHandSide.LEFT;boolean flag=side==EnumHandSide.LEFT;return side.ordinal();}",
            "Object f(){EnumHandSide side=EnumHandSide.LEFT;boolean flag=side==EnumHandSide.LEFT;return side;}",
            "boolean f(Object obj){EnumHandSide side=EnumHandSide.LEFT;return side==obj;}",
            "boolean f(){EnumHandSide side=EnumHandSide.LEFT;side=EnumHandSide.RIGHT;return side==EnumHandSide.LEFT;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongAndUnconfiguredTargetStayUnchanged() {
        val (f,raw)=write("boolean f(){EnumHandSide s=EnumHandSide.LEFT;return s==EnumHandSide.LEFT;}")
        assertTrue(Forge1122NativeHandSidePass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeHandSidePass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
