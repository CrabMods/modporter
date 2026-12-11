package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122NativeNbtLegacyGzipPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeNbtCardinalityPass.GZIP_TARGET_ENV)
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
    private fun source(s:String)="import java.io.*; import net.minecraft.nbt.NBTTagCompound; import net.minecraft.nbt.CompressedStreamTools; class Carrier { $s }\n"
    private fun write(input:String):Path {
        val x=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(x.parent);Files.writeString(x,input);return x
    }
    private fun pass()=Forge1122NativeNbtCardinalityPass(old,null,null,null,null,target)
    @Test fun fileOutputExpressionAndLegacyFinallyKeepOrder() {
        pins()
        val raw=source("""void f(File p)throws IOException {
            NBTTagCompound nbt=new NBTTagCompound(); nbt.setInteger("k",1);
            CompressedStreamTools.writeCompressed(nbt,new FileOutputStream(p));
        }""")
        val f=write(raw)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue(out.indexOf("gzipRoot = nbt;")<out.indexOf("gzipOut = new FileOutputStream(p)"))
        assertEquals(1,Regex("new FileOutputStream").findAll(out).count())
        assertTrue("finally { modporter\$gzipData.close(); }" in out)
        assertFalse("try (" in out)
        assertFalse("writeCompressed(" in out)
    }
    @Test fun unsupportedGzipIdentityAndReadScopesDoNotWrite() {
        pins()
        val variants=listOf(
            "void f(NBTTagCompound nbt,OutputStream o)throws IOException{CompressedStreamTools.writeCompressed(nbt,o);}",
            "void f(InputStream i,OutputStream o)throws IOException{NBTTagCompound nbt=CompressedStreamTools.readCompressed(i);CompressedStreamTools.writeCompressed(nbt,o);}",
            "void f(OutputStream o)throws IOException{NBTTagCompound nbt=new NBTTagCompound();((CompressedStreamTools)null).writeCompressed(nbt,o);}",
            "interface Writer{void run(NBTTagCompound nbt,OutputStream o)throws IOException;} Writer f(){return CompressedStreamTools::writeCompressed;}",
            "void f(OutputStream modporter\$gzipOut)throws IOException{NBTTagCompound nbt=new NBTTagCompound();CompressedStreamTools.writeCompressed(nbt,modporter\$gzipOut);}"
        )
        for(v in variants) {
            val input=source(v);val f=write(input)
            assertTrue(pass().apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
    }
    @Test fun textAndGzipEachNeedTheirRequestedProof() {
        pins()
        val input=source("void f(OutputStream o)throws IOException{NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"k\",\"\");CompressedStreamTools.writeCompressed(nbt,o);}")
        val f=write(input)
        assertTrue(pass().apply(root).changes.isEmpty())
        assertEquals(input,Files.readString(f))
        assertTrue(Forge1122NativeNbtCardinalityPass(old,null,null,null,target,null).apply(root).changes.isEmpty())
        assertEquals(input,Files.readString(f))
        assertEquals(2,Forge1122NativeNbtCardinalityPass(old,null,null,null,target,target).apply(root).changes.size)
        assertTrue("nbt.putString(\"k\",\"\")" in Files.readString(f))
    }
}
