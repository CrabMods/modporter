package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeFixedBlockOffsetTest {
    @TempDir lateinit var root: Path

    @Test fun `offset is limited to owned native BlockPos and retains zero identity`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeFixedBlockOffsetPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeFixedBlockOffsetPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.BlockPos;
            class Probe {
              boolean f(int x,int n) {
                BlockPos p=new BlockPos(x,2,3);
                return p==p.offset(EnumFacing.NORTH,n);
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue(Files.readString(f).contains("if (n == 0) return p;"))
        val bad=raw.replace("f(int x,int n)", "f(BlockPos p,int n)").replace("BlockPos p=new BlockPos(x,2,3);","")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
