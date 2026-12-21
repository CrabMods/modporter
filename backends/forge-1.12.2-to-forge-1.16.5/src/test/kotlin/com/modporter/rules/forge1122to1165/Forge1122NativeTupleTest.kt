package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeTupleTest {
    @TempDir lateinit var root: Path
    @Test fun `owned stock Tuple calls hold a borrowed list`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeTuplePass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeTuplePass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val txt="""
            import net.minecraft.util.Tuple;
            import java.util.List;
            import java.util.ArrayList;
            class Probe {
              int f(int a,int b) {
                List<Tuple<Integer,Integer>> items=new ArrayList<>();
                items.add(new Tuple<>(a,b));
                for (Tuple<Integer,Integer> item:items) return item.getFirst()+item.getSecond();
                return 0;
              }
            }
        """.trimIndent()
        Files.writeString(f,txt)
        val dry=pass.analyze(root)
        assertEquals(1,dry.changes.size,dry.toString())
        assertEquals(txt,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue("item.getA()+item.getB()" in Files.readString(f))
        val no=txt.replace("int a,int b", "int a,int b,List<Tuple<Integer,Integer>> external").replace("item:items", "item:external")
        Files.writeString(f,no)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(no,Files.readString(f))
    }
}
