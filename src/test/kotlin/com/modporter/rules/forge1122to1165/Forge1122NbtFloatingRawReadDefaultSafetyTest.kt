package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122NbtFloatingRawReadDefaultSafetyTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private fun write(code:String): Pair<Path,String> {
        val file=root.resolve("src/main/java/Carrier.java")
        val text="import java.io.*; import net.minecraft.nbt.*;\nclass Carrier { $code }\n"
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return file to text
    }

    @Test fun directAndAliasedNativeRawResultsHoldWithEitherFloatingGetter() {
        assumeTrue(!old.isNullOrBlank())
        val samples=listOf(
            """int f(DataInputStream in)throws IOException {NBTTagCompound tag=CompressedStreamTools.read(in);return tag.getInteger("delay") / (int)tag.getFloat("rotation");}""",
            """double f(DataInputStream in)throws IOException {return CompressedStreamTools.read(in).getDouble("rotation");}""",
            """double f(DataInputStream in)throws IOException {NBTTagCompound tag=CompressedStreamTools.read(in,NBTSizeTracker.INFINITE); NBTTagCompound alias=tag; return (alias).getDouble("depth");}""",
        )
        for(code in samples){
            val (file,before)=write(code)
            val result=Forge1122NbtCompoundPass(sdk=old,targetAbi=null).apply(root)
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.any { it.contains("native floating NBT read held") })
            assertEquals(before,Files.readString(file))
        }
    }

    @Test fun leavesIntegralReaderIndependentFromTheUnrelatedAuthorReaderAndHolder() {
        assumeTrue(!old.isNullOrBlank())
        val (file,_)=write("""
            static NBTTagCompound read(DataInput in){return new NBTTagCompound();}
            double f(DataInputStream in)throws IOException {
              NBTTagCompound raw=CompressedStreamTools.read(in);
              NBTTagCompound other=read(in);
              return raw.getInteger("delay")+other.getDouble("rotation");
            }
        """.trimIndent())
        val result=Forge1122NbtCompoundPass(sdk=old,targetAbi=null).apply(root)
        assertFalse(result.skipped.any { it.contains("native floating NBT read held") })
        assertTrue("""raw.getInt("delay")""" in Files.readString(file))
    }
}
