package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeStringListWirePassTest {
    @TempDir lateinit var root: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeStringListWirePass.TARGET_ENV)
    private val header="""
        import java.io.*;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.nbt.NBTTagList;
        import net.minecraft.nbt.NBTTagString;
        import net.minecraft.nbt.CompressedStreamTools;
    """.trimIndent()+"\n"
    private val body="""
        class Carrier {
            void emit(String[] lines,DataOutput out)throws IOException{
                NBTTagCompound root=new NBTTagCompound();
                NBTTagList tags=new NBTTagList();
                for(String line:lines)tags.appendTag(new NBTTagString(line));
                root.setTag("Lore",tags);
                CompressedStreamTools.write(root,out);
            }
        }
    """.trimIndent()
    private fun put(s:String):Path{
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,s)
    }
    private fun pins()=assumeTrue(old!=null && target!=null)

    @Test fun onlyWireIsObservableAndLegacyNullMessageIsPreserved() {
        pins()
        val raw=header+body
        val f=put(raw)
        val pass=Forge1122NativeStringListWirePass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val text=Files.readString(f)
        assertTrue(text.contains("StringNBT.valueOf(java.util.Objects.requireNonNull(line, \"Null string not allowed\"))"))
        assertTrue(text.contains("root.put(\"Lore\",tags)"))
        assertTrue(text.contains("CompressedStreamTools.write(root,out)"))
        assertFalse(text.contains("NBTTagString"))
    }

    @Test fun mixedBorrowedOrInspectedTagsCannotChange() {
        pins()
        val pass=Forge1122NativeStringListWirePass(old,target,null)
        for(s in listOf(
            body.replace("root.setTag(\"Lore\",tags);","tags.appendTag(new NBTTagCompound());root.setTag(\"Lore\",tags);"),
            body.replace("root.setTag(\"Lore\",tags);","System.out.println(tags.get(0));root.setTag(\"Lore\",tags);"),
            body.replace("emit(String[] lines,DataOutput out)", "emit(NBTTagList alias,String[] lines,DataOutput out)").replace("new NBTTagList()", "alias"),
            body.replace("CompressedStreamTools.write(root,out);","new CompressedStreamTools().write(root,out);")
        )){
            val raw=header+s
            val f=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }

    @Test fun wrongOrAbsentTargetPinCannotWrite() {
        val raw=header+body
        val f=put(raw)
        assertTrue(Forge1122NativeStringListWirePass(old,null,null).apply(root).changes.isEmpty())
        if(old!=null)assertTrue(Forge1122NativeStringListWirePass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
