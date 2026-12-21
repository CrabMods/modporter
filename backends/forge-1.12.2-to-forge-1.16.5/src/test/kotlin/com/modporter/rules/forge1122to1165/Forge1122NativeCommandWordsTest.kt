package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeCommandWordsTest {
    @TempDir lateinit var root: Path

    @Test fun `static legacy token slice preserves inputs and rejects native method handle`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeCommandWordsPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeCommandWordsPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.command.CommandBase;
            class Probe {
              String f(String[] args,int index) {
                return CommandBase.buildString(args,index);
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        val analyzed=pass.analyze(root)
        assertEquals(1,analyzed.changes.size,analyzed.toString())
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue(out.contains("legacyPlainCommandWords(args,index)"))
        assertTrue(!out.contains("import net.minecraft.command.CommandBase;"))
        val bad=raw.replace("return CommandBase.buildString(args,index);",
            "java.util.function.BiFunction<String[],Integer,String> r=CommandBase::buildString;return r.apply(args,index);")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}
