package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeNbtKeyViewTest {
    @TempDir lateinit var root: Path

    @Test fun `preserve a live view with a scoped removal but hold iteration`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeNbtKeyViewPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeNbtKeyViewPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.nbt.NBTTagCompound;
            import java.util.Set;
            class Probe {
              boolean f() {
                NBTTagCompound tag=new NBTTagCompound(), other=new NBTTagCompound();
                Set<String> keys=tag.getKeySet();
                tag.setInteger("Aa",1);
                return keys.contains("Aa") && keys.remove("Aa") && tag.getKeySet().equals(other.getKeySet());
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertEquals(raw.replace("net.minecraft.nbt.NBTTagCompound","NBTTagCompound")
            .replace("NBTTagCompound","net.minecraft.nbt.CompoundNBT")
            .replace("getKeySet","keySet").replace("setInteger","putInt"),Files.readString(f))
        val bad=raw.replace("return keys.contains", "keys.iterator(); return keys.contains")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
