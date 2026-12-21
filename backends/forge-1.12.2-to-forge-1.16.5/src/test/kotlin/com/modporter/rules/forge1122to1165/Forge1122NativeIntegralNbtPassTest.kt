package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeIntegralNbtPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeNbtCardinalityPass.INTEGRAL_TARGET_ENV)
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
    private fun source(s:String)="import java.io.*; import net.minecraft.nbt.NBTTagCompound; import net.minecraft.nbt.CompressedStreamTools; class Carrier { $s }\n"
    private fun write(s:String):Path {
        val x=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(x.parent)
        Files.writeString(x,s)
        return x
    }
    private fun pass()=Forge1122NativeNbtCardinalityPass(old,null,null,target)
    @Test fun exactWidthAndRawTerminalWriterStaySemanticallyBound() {
        pins()
        val raw=source("""int save(byte b,short s,long l,DataOutput out)throws IOException {
            NBTTagCompound root=new NBTTagCompound();
            root.setByte("b",b); root.setShort("s",s); root.setLong("l",l);
            CompressedStreamTools.write(root,out);
            return root.hasKey("s",99)?root.getTagId("s"):0;
        }""")
        val f=write(raw)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue("root.putByte(\"b\",b); root.putShort(\"s\",s); root.putLong(\"l\",l);" in out)
        assertTrue("CompressedStreamTools.write(root,out);" in out)
        assertTrue("root.contains(\"s\",99)?root.getTagId(\"s\"):0;" in out)
    }
    @Test fun escapedBorrowedMixedFloatingPackedAndGzipRootsStayUnmodified() {
        pins()
        val variants=listOf(
            "long f(NBTTagCompound root){root.setLong(\"l\",1L); return root.getLong(\"l\");}",
            "NBTTagCompound f(){NBTTagCompound root=new NBTTagCompound();root.setLong(\"l\",1L);return root;}",
            "long f(){NBTTagCompound root=new NBTTagCompound();root.setLong(\"l\",1L);root.setDouble(\"d\",-0D);return root.getLong(\"l\");}",
            "long f(net.minecraft.util.math.BlockPos p){NBTTagCompound nbt=new NBTTagCompound();nbt.setLong(\"p\",p.toLong());return nbt.getLong(\"p\");}",
            "long f(net.minecraft.util.math.BlockPos p){java.util.function.ToLongFunction<net.minecraft.util.math.BlockPos> f=net.minecraft.util.math.BlockPos::toLong;NBTTagCompound nbt=new NBTTagCompound();nbt.setLong(\"p\",f.applyAsLong(p));return nbt.getLong(\"p\");}",
            "void f(OutputStream o)throws IOException{NBTTagCompound nbt=new NBTTagCompound();nbt.setLong(\"l\",1L);CompressedStreamTools.writeCompressed(nbt,o);}"
        )
        for(v in variants) {
            val raw=source(v);val f=write(raw)
            assertTrue(pass().apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun disabledAndWrongTargetNeverWrite() {
        pins()
        val raw=source("long f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setLong(\"l\",1L);return nbt.getLong(\"l\");}")
        val f=write(raw)
        assertTrue(Forge1122NativeNbtCardinalityPass(old,null,null,null).apply(root).changes.isEmpty())
        assertTrue(Forge1122NativeNbtCardinalityPass(old,null,null,old).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
    @Test fun combinedCardinalityAndIntegralUseOneValidatedOutput() {
        pins()
        val raw=source("int f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setLong(\"l\",1L);return nbt.getSize();}")
        val f=write(raw)
        assertTrue(Forge1122NativeNbtCardinalityPass(old,target,null,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
        assertTrue(Forge1122NativeNbtCardinalityPass(old,target,null,old).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
        assertEquals(2,Forge1122NativeNbtCardinalityPass(old,target,null,target).apply(root).changes.size)
        assertTrue("nbt.putLong(\"l\",1L);return nbt.size();" in Files.readString(f))
    }

}
