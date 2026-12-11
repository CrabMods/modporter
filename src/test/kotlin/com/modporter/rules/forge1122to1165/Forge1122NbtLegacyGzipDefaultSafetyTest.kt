package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122NbtLegacyGzipDefaultSafetyTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeNbtCardinalityPass.GZIP_TARGET_ENV)
    private fun source(body:String,imports:String="") =
        "import java.io.*; import net.minecraft.nbt.NBTTagCompound; import net.minecraft.nbt.CompressedStreamTools; $imports\nclass Carrier { $body }\n"
    private fun write(input:String):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent);Files.writeString(f,input);return f
    }
    private fun base()=Forge1122NbtCompoundPass(sdk=old,targetAbi=null)
    @Test fun exactNativeDefaultWithholdsTheEntireFileForBothCallSpellings() {
        assumeTrue(!old.isNullOrBlank())
        val prefix="void f(String key,OutputStream out)throws IOException{NBTTagCompound nbt=new NBTTagCompound();nbt.setInteger(key,1);"
        val inputs=listOf(
            source(prefix+"CompressedStreamTools.writeCompressed(nbt,out);}"),
            source(prefix+"writeCompressed(nbt,out);}","import static net.minecraft.nbt.CompressedStreamTools.writeCompressed;")
        )
        for(input in inputs) {
            val f=write(input);val result=base().apply(root)
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.any{it.contains("native gzip write held")})
            assertEquals(input,Files.readString(f))
        }
    }
    @Test fun rawWriterAndAuthorSameNameDoNotReceiveNativeHold() {
        assumeTrue(!old.isNullOrBlank())
        val prefix="void f(OutputStream out)throws IOException{NBTTagCompound nbt=new NBTTagCompound();nbt.setInteger(\"k\",1);"
        val inputs=listOf(
            source(prefix+"CompressedStreamTools.write(nbt,new DataOutputStream(out));}"),
            source("static void writeCompressed(NBTTagCompound nbt,OutputStream out){} "+prefix+"writeCompressed(nbt,out);}")
        )
        for(input in inputs){
            val f=write(input);val result=base().apply(root)
            assertFalse(result.skipped.any{it.contains("native gzip write held")})
            assertTrue("putInt" in Files.readString(f))
        }
    }
    @Test fun validatedOwnGzipExpansionNoLongerFallsThroughToNativeDefault() {
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
        val input=source("void f(OutputStream out)throws IOException{NBTTagCompound nbt=new NBTTagCompound();nbt.setInteger(\"k\",1);CompressedStreamTools.writeCompressed(nbt,out);}")
        val f=write(input)
        val gzip=Forge1122NativeNbtCardinalityPass(old,null,null,null,null,target)
        assertEquals(1,gzip.apply(root).changes.size)
        val written=Files.readString(f)
        assertTrue("finally { modporter\$gzipData.close(); }" in written)
        assertFalse(base().apply(root).skipped.any{it.contains("native gzip write held")})
        assertEquals(written,Files.readString(f))
    }
}
