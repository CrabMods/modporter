package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeInverseLerpPassTest {
    @TempDir lateinit var tmp: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeInverseLerpPass.TARGET_ENV)
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private val raw="""
        package fixture;
        import net.minecraft.util.math.MathHelper;
        public class Progress {
            public static double sample(double value,double low,double high) {
                return MathHelper.pct(value,low,high);
            }
        }
    """.trimIndent()
    private fun put(dir:Path,s:String):Path {
        val p=dir.resolve("src/main/java/fixture/Progress.java")
        Files.createDirectories(p.parent);Files.writeString(p,s);return p
    }
    @Test fun `named native inverse interpolation retains original call argument bytes`() {
        pins();val p=put(tmp,raw);val pass=Forge1122NativeInverseLerpPass(old,target,null)
        assertEquals(1,pass.analyze(tmp).changes.size)
        assertEquals(raw,Files.readString(p))
        assertEquals(1,pass.apply(tmp).changes.size)
        assertEquals(raw.replace("MathHelper.pct","MathHelper.func_233020_c_"),Files.readString(p))
    }

    @Test fun `foreign same name and evaluated qualifier and legacy reference stay unmodified`() {
        pins();val pass=Forge1122NativeInverseLerpPass(old,target,null)
        val negatives=listOf(raw.replace("MathHelper.pct","((MathHelper)null).pct"),
            raw.replace("public class Progress {","public class Progress { interface Op { double apply(double x,double lo,double hi); } Op mapper=MathHelper::pct;"),
            raw.replace("import net.minecraft.util.math.MathHelper;","").replace("public class Progress {","public class Progress { static class MathHelper { static double pct(double x,double lo,double hi){return 5;} }"))
        negatives.forEachIndexed { i,s ->
            val dir=tmp.resolve("negative"+i);val p=put(dir,s)
            assertTrue(pass.apply(dir).changes.isEmpty());assertEquals(s,Files.readString(p))
        }
    }

    @Test fun `wrong pinned SDK and disabled route do not write`() {
        pins();val p=put(tmp,raw)
        assertTrue(Forge1122NativeInverseLerpPass(old,old,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeInverseLerpPass(old,null,null).apply(tmp).changes.isEmpty())
        assertEquals(raw,Files.readString(p))
    }
}
