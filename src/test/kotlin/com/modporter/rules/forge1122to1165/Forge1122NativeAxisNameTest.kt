package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeAxisNameTest {
    @TempDir lateinit var root: Path

    @Test fun `nullable native axis lookup keeps null and local primitive observations`() {
        val source=System.getenv(Forge1122NativeAxisNamePass.SOURCE_ENV)
        val target=System.getenv(Forge1122NativeAxisNamePass.TARGET_ENV)
        val guava=System.getenv(Forge1122NativeAxisNamePass.GUAVA_ENV)
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val pass=Forge1122NativeAxisNamePass(source,target,guava,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.EnumFacing.Axis;
            class Probe {
              String f(String input) {
                Axis axis=Axis.byName(input);
                return axis==null ? "missing" : axis.getName();
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue(Files.readString(f).contains("if (value == null)"))
        assertTrue(Files.readString(f).contains("axis.getString()"))
        val bad=raw.replace("String f","Object f").replace("axis==null ? \"missing\" : axis.getName()","axis")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
