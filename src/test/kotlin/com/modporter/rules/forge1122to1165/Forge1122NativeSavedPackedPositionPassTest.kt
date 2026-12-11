package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeSavedPackedPositionPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeSavedPackedPositionPass.TARGET_ENV)
    private val raw="""
        import java.io.*;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.nbt.CompressedStreamTools;
        import net.minecraft.util.math.BlockPos;
        class Carrier {
            void save(DataOutput out, int x,int y,int z)throws IOException{
                NBTTagCompound nbt = new NBTTagCompound();
                nbt.setLong("pos",new BlockPos(x,y,z).toLong());
                nbt.setString("unrelated", "copy unchanged");
                CompressedStreamTools.write(nbt,out);
            }
            BlockPos read(DataInputStream in)throws IOException{
                NBTTagCompound nbt = CompressedStreamTools.read(in);
                return BlockPos.fromLong(nbt.getLong("pos"));
            }
        }
    """.trimIndent()
    private fun write(body:String):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,body)
    }
    @Test fun rewritesTwoTypedOperationsOnTheirActualDurableStreams() {
        assumeTrue(source!=null&&target!=null)
        val f=write(raw)
        val pass=Forge1122NativeSavedPackedPositionPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("nbt.putLong(\"pos\",modporter\$packSavedPosition(new BlockPos(x,y,z)))"))
        assertTrue(after.contains("modporter\$unpackSavedPosition(nbt.getLong(\"pos\"))"))
        assertTrue(after.contains("nbt.putString(\"unrelated\", \"copy unchanged\")"))
    }
    @Test fun mismatchedKeysBorrowedPositionsAndOtherStreamRootsHold() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeSavedPackedPositionPass(source,target,null)
        for(body in listOf(
            raw.replace("getLong(\"pos\")","getLong(\"other\")"),
            raw.replace("new BlockPos(x,y,z).toLong()","BlockPos.ORIGIN.toLong()"),
            raw.replace("CompressedStreamTools.write(nbt,out);","NBTTagCompound other=new NBTTagCompound(); CompressedStreamTools.write(other,out);"),
            raw.replace("NBTTagCompound nbt = CompressedStreamTools.read(in);","NBTTagCompound nbt = new NBTTagCompound();"),
            raw.replace("nbt.setLong","CompressedStreamTools.write(nbt,out); nbt.setLong").replace("\n        CompressedStreamTools.write(nbt,out);","")
        )){
            val f=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(body,Files.readString(f))
        }
    }
    @Test fun absentAndWrongPinStayUnchanged() {
        val f=write(raw)
        assertTrue(Forge1122NativeSavedPackedPositionPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeSavedPackedPositionPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
