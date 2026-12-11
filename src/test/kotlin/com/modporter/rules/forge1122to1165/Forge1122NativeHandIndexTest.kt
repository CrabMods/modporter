package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeHandIndexTest {
    @TempDir lateinit var root: Path

    @Test fun `raw signed index is retained but externally escaping enum is held`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeHandIndexPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeHandIndexPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.EnumHand;
            class Probe {
              int f(byte raw) {
                EnumHand local=EnumHand.values()[raw];
                return local==EnumHand.MAIN_HAND ? 7 : local.ordinal();
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertEquals(raw.replace("net.minecraft.util.EnumHand","EnumHand")
            .replace("EnumHand","net.minecraft.util.Hand"),Files.readString(f))
        val bad=raw.replace("int f","Object f").replace("local==EnumHand.MAIN_HAND ? 7 : local.ordinal()","local")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
