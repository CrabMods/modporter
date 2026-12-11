package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeIntPositionListPassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeIntPositionListPass.TARGET_ENV)
    private val guava=System.getenv(Forge1122NativeIntPositionListPass.GUAVA_ENV)
    private val original="""
        import net.minecraft.nbt.NBTTagList;
        import net.minecraft.nbt.NBTTagInt;
        import net.minecraft.util.math.BlockPos;
        class Probe {
          String order="";
          int fail;
          int checked(int id,int n) { order+=id; if(fail==id) throw new IllegalArgumentException("stop-"+id); return n; }
          BlockPos decode(int x,int y,int z) {
            NBTTagList pos=new NBTTagList();
            pos.appendTag(new NBTTagInt(checked(1,x)));
            pos.appendTag(new NBTTagInt(checked(2,y)));
            pos.appendTag(new NBTTagInt(checked(3,z)));
            return new BlockPos(pos.getIntAt(0),pos.getIntAt(1),pos.getIntAt(2));
          }
        }
    """.trimIndent()
    private val expected=original.replace("NBTTagList","ListNBT").replace("NBTTagInt","IntNBT")
        .replace("appendTag","add").replace("new IntNBT(","IntNBT.valueOf(").replace("getIntAt","getInt")
    private fun put(root:Path,raw:String):Path {
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,raw)
        return file
    }
    @Test fun `analyze and apply preserve source tokens and ordered native int list format`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativeIntPositionListPass(source,target,guava,null)
        val dry=pass.analyze(tmp)
        assertEquals(1,dry.changes.size,dry.toString())
        assertEquals(original,Files.readString(file))
        val changed=pass.apply(tmp)
        assertEquals(1,changed.changes.size,changed.toString())
        assertEquals(expected,Files.readString(file))
    }
    @Test fun `foreign mixed dynamic alias or reordered coordinates do not write`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val pass=Forge1122NativeIntPositionListPass(source,target,guava,null)
        val cases=listOf(
            original.replace("NBTTagList pos=new NBTTagList();","NBTTagList pos=input;").replace("int x,int y,int z","int x,int y,int z,NBTTagList input"),
            original.replace("new NBTTagInt(checked(3,z))","new net.minecraft.nbt.NBTTagString(\"x\")"),
            original.replace("getIntAt(2)","getIntAt(z)"),
            original.replace("getIntAt(1),pos.getIntAt(2)","getIntAt(2),pos.getIntAt(1)"),
            original.replace("return new BlockPos","Object alias=pos;return new BlockPos"),
            original.replace("class Probe {","class Probe { NBTTagList retained;"),
        )
        cases.forEachIndexed { i,raw ->
            val root=Files.createDirectory(tmp.resolve("negative"+i))
            val file=put(root,raw)
            val result=pass.apply(root)
            assertTrue(result.changes.isEmpty(),result.toString())
            assertTrue(result.errors.isEmpty(),result.toString())
            assertEquals(raw,Files.readString(file))
        }
    }
    @Test fun `default and wrong target pin leave bytes untouched`() {
        val file=put(tmp,original)
        assertTrue(Forge1122NativeIntPositionListPass(null,null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null&&guava!=null)
        assertTrue(Forge1122NativeIntPositionListPass(source,source,guava,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}
