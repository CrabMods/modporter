package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeDecodedNbtIntegerKeysPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeDecodedNbtIntegerKeysPass.TARGET_ENV)
    private val raw="""
        import java.io.*;
        import java.util.*;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.nbt.CompressedStreamTools;
        class Carrier {
            void run(File file,Map<String,Integer> ordered)throws IOException{
                try(InputStream in=new FileInputStream(file)){
                    NBTTagCompound nbt=CompressedStreamTools.readCompressed(in);
                    for(String k:nbt.getKeySet()) {
                        ordered.put(k,nbt.getInteger(k));
                    }
                }
            }
        }
    """.trimIndent()
    private fun write(body:String):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,body)
    }
    @Test fun usesNativeKeyOrderAndOneScalarReadForCurrentKey() {
        assumeTrue(source!=null&&target!=null)
        val file=write(raw)
        val pass=Forge1122NativeDecodedNbtIntegerKeysPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("for(String k:nbt.keySet())"))
        assertTrue(after.contains("ordered.put(k,nbt.getInt(k))"))
        assertTrue(after.contains("CompoundNBT nbt=CompressedStreamTools.readCompressed(in);"))
    }
    @Test fun escapedViewNonOwnedResourceReassignmentOrMutationStayUnchanged() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeDecodedNbtIntegerKeysPass(source,target,null)
        for(body in listOf(
            raw.replace("for(String k:nbt.getKeySet())","Set<String> alias=nbt.getKeySet(); for(String k:alias)"),
            raw.replace("nbt.getInteger(k)","nbt.getInteger(\"foreign\")"),
            raw.replace("ordered.put","k=\"altered\"; ordered.put"),
            raw.replace("ordered.put","nbt.removeTag(k); ordered.put"),
            raw.replace("NBTTagCompound nbt=","if(in.available()<0)throw new IOException(); NBTTagCompound nbt="),
            raw.replace("new FileInputStream(file)","new FileInputStream(file){}")
        )){
            val f=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(body,Files.readString(f))
        }
    }
    @Test fun absentAndIncorrectProfileDoNotWrite() {
        val f=write(raw)
        assertTrue(Forge1122NativeDecodedNbtIntegerKeysPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeDecodedNbtIntegerKeysPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
