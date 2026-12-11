package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeVec2ScalarTest {
    @TempDir lateinit var root: Path

    @Test fun `nullable locals keep null check and scalar consumers but not equality`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVec2ScalarPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeVec2ScalarPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.math.Vec2f;
            class Probe {
              float f(boolean valid,float u,float v) {
                Vec2f p=null;
                if(valid)p=new Vec2f(u,v);
                if(p==null)return 0F;
                return p.x+p.y;
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertEquals(raw.replace("net.minecraft.util.math.Vec2f","Vec2f")
            .replace("Vec2f","net.minecraft.util.math.vector.Vector2f"),Files.readString(f))
        val invalid=raw.replace("return p.x+p.y;","return p.equals(new Vec2f(u,v)) ? p.x : p.y;")
        Files.writeString(f,invalid)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(invalid,Files.readString(f))
    }
}
