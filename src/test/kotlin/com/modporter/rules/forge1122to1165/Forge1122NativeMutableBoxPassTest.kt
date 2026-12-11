package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeMutableBoxPassTest {
    @TempDir lateinit var root: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeMutableBoxPass.TARGET_ENV)
    private val header="import net.minecraft.util.math.BlockPos;\n"
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private fun put(raw:String):Path{
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,raw)
    }

    @Test fun bothPinnedOverloadsKeepOneMutableIteratorAndOnlyScalarConsumers() {
        pins()
        val raw=header+"""
            class Carrier {
                int f(BlockPos a,BlockPos b) {
                    int sum=0;
                    for(BlockPos p:BlockPos.getAllInBoxMutable(a,b)){sum+=p.getX()+p.getY();}
                    for(BlockPos p:BlockPos.getAllInBoxMutable(0,0,0,3,2,1)){sum+=p.getZ();}
                    return sum;
                }
            }
        """.trimIndent()
        val f=put(raw)
        val pass=Forge1122NativeMutableBoxPass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val text=Files.readString(f)
        assertTrue(text.contains("modporter\$legacyMutableBox(a,b)"))
        assertTrue(text.contains("modporter\$legacyMutableBox(0,0,0,3,2,1)"))
        assertTrue(text.contains("current.setPos(a + 1, b, c)"))
        assertTrue(text.contains("if (!hasNext()) throw new java.util.NoSuchElementException()"))
        assertFalse(text.contains("BlockPos.getAllInBoxMutable"))
    }

    @Test fun cursorEscapeLambdaReflectionAndExternalIteratorAreHeld() {
        pins()
        val pass=Forge1122NativeMutableBoxPass(old,target,null)
        for(body in listOf(
            "class Carrier { java.util.List<BlockPos> f(BlockPos a,BlockPos b){java.util.ArrayList<BlockPos> l=new java.util.ArrayList<BlockPos>();for(BlockPos p:BlockPos.getAllInBoxMutable(a,b)){l.add(p);}return l;}}",
            "class Carrier { java.util.function.IntSupplier f(BlockPos a,BlockPos b){for(BlockPos p:BlockPos.getAllInBoxMutable(a,b)){return () -> p.getX();}return null;}}",
            "class Carrier { String f(BlockPos a,BlockPos b){for(BlockPos p:BlockPos.getAllInBoxMutable(a,b)){return p.getClass().getName();}return null;}}",
            "class Carrier { Iterable<? extends BlockPos> f(BlockPos a,BlockPos b){return BlockPos.getAllInBoxMutable(a,b);}}"
        )){
            val raw=header+body
            val f=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }

    @Test fun defaultAndWrongPinCannotWrite() {
        val raw=header+"class Carrier {int f(BlockPos a,BlockPos b){int s=0;for(BlockPos p:BlockPos.getAllInBoxMutable(a,b)){s+=p.getX();}return s;}}"
        val f=put(raw)
        assertTrue(Forge1122NativeMutableBoxPass(old,null,null).apply(root).changes.isEmpty())
        if(old!=null)assertTrue(Forge1122NativeMutableBoxPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
