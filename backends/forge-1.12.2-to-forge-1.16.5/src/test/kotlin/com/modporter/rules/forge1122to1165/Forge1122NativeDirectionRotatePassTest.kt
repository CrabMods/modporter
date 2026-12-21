package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeDirectionRotatePassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeDirectionRotatePass.TARGET_ENV)
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.util.EnumFacing;\nclass Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun exactClosedRotateLoopAndPrimitiveObservation() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("""
            static int rotations(boolean reversed, boolean vertical){
                EnumFacing start=vertical ? EnumFacing.UP : EnumFacing.NORTH;
                EnumFacing end=reversed ? EnumFacing.WEST : EnumFacing.EAST;
                while (start!=end) start=reversed ? start.rotateYCCW() : start.rotateY();
                return start.getOpposite().getHorizontalIndex();
            }
        """.trimIndent())
        val pass=Forge1122NativeDirectionRotatePass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("net.minecraft.util.Direction start"))
        assertTrue(after.contains("start=reversed ? start.rotateYCCW() : start.rotateY()"))
        assertTrue(after.contains("return start.getOpposite().getHorizontalIndex();"))
    }
    @Test fun borrowedValuesAndEnumIdentityAndOrdinalsStayUnchanged() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeDirectionRotatePass(source,target,null)
        for(body in listOf(
            "int f(EnumFacing p){return p.rotateY().getHorizontalIndex();}",
            "Object f(){EnumFacing p=EnumFacing.NORTH;return p.rotateY();}",
            "int f(){EnumFacing p=EnumFacing.NORTH;return p.rotateY().ordinal();}",
            "String f(){EnumFacing p=EnumFacing.NORTH;return p.rotateY().toString();}",
            "Object f(){EnumFacing p=EnumFacing.NORTH;java.util.function.Supplier<EnumFacing> e=p::rotateY;return e;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongAndUnconfiguredPinsCannotWrite() {
        val (f,raw)=write("int f(){EnumFacing p=EnumFacing.EAST;return p.rotateY().getHorizontalIndex();}")
        assertTrue(Forge1122NativeDirectionRotatePass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeDirectionRotatePass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
