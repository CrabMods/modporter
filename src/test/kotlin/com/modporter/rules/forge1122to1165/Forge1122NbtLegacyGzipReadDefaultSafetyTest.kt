package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122NbtLegacyGzipReadDefaultSafetyTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private fun source(body:String,imports:String="") =
        "import java.io.*; import net.minecraft.nbt.NBTTagCompound; import net.minecraft.nbt.CompressedStreamTools; $imports\nclass Carrier { $body }\n"
    private fun write(input:String):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent);Files.writeString(f,input);return f
    }
    private fun base()=Forge1122NbtCompoundPass(sdk=old,targetAbi=null)
    @Test fun exactNativeReaderWithholdsTheEntireFileIncludingStaticImport() {
        assumeTrue(!old.isNullOrBlank())
        val calls=listOf(
            "CompressedStreamTools.readCompressed(input)" to "",
            "readCompressed(input)" to "import static net.minecraft.nbt.CompressedStreamTools.readCompressed;"
        )
        for((read,imports) in calls) {
            val input=source("int f(InputStream input)throws IOException { NBTTagCompound nbt=$read; return nbt.getInteger(\"x\"); }",imports)
            val f=write(input);val result=base().apply(root)
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.any{it.contains("native gzip read held")})
            assertEquals(input,Files.readString(f))
        }
    }

    @Test fun rawReaderAndAuthorSameNameKeepExistingBehavior() {
        assumeTrue(!old.isNullOrBlank())
        val sources=listOf(
            source("int f(DataInputStream input)throws IOException { NBTTagCompound tag=CompressedStreamTools.read(input); return tag.getInteger(\"x\"); }"),
            source("static NBTTagCompound readCompressed(InputStream in){return null;} int f(InputStream in){NBTTagCompound tag=readCompressed(in);return tag.getInteger(\"x\");}")
        )
        for(input in sources) {
            val f=write(input);val result=base().apply(root)
            assertFalse(result.skipped.any{it.contains("native gzip read held")})
            assertTrue("getInt(" in Files.readString(f))
        }
    }
}
