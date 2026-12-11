package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeCompoundListEmptyTest {
    @TempDir lateinit var root: Path

    @Test fun `stock compound-list fallback composes only with scalar empty consumer`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeCompoundListPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeCompoundListPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.nbt.NBTTagList;
            import net.minecraft.nbt.NBTTagCompound;
            class Probe {
              boolean f(int index) {
                NBTTagList list=new NBTTagList();
                list.appendTag(new NBTTagCompound());
                return list.tagCount() == 1 && list.getCompoundTagAt(index).hasNoTags();
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue("list.getCompound(index).isEmpty()" in Files.readString(f))
        val bad=raw.replace("boolean f","Object f").replace("list.tagCount() == 1 && ","").replace(".hasNoTags()","")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
