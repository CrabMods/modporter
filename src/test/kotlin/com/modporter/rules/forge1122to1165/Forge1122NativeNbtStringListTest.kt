package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeNbtStringListTest {
    @TempDir lateinit var root: Path

    @Test fun `raw string access only follows stock homogeneous string producers`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeNbtStringListPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeNbtStringListPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.nbt.NBTTagList;
            import net.minecraft.nbt.NBTTagString;
            class Probe {
              String f(int index) {
                NBTTagList list=new NBTTagList();
                list.appendTag(new NBTTagString("portly"));
                return list.getStringTagAt(index);
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        val analyzed=pass.analyze(root); assertEquals(1,analyzed.changes.size,analyzed.toString())
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue(Files.readString(f).contains("StringNBT.valueOf(\"portly\")"))
        val bad=raw.replace("\"portly\"","null")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
