package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeMaskedRgbPassTest {
    @TempDir lateinit var tmp:Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeMaskedRgbPass.TARGET_ENV)
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private val raw="""
        package fixture;
        import net.minecraft.util.math.MathHelper;
        public class Shade {
            public static int shade(int a,int b) { return MathHelper.multiplyColor(a,b)&0xFFFFFF; }
        }
    """.trimIndent()
    private fun put(dir:Path,source:String):Path {
        val p=dir.resolve("src/main/java/fixture/Shade.java")
        Files.createDirectories(p.parent);Files.writeString(p,source)
        return p
    }

    @Test fun `immediate RGB mask preserves surrounding expression and only changes exact selector`() {
        pins()
        val file=put(tmp,raw)
        val p=Forge1122NativeMaskedRgbPass(old,target,null)
        assertEquals(1,p.analyze(tmp).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,p.apply(tmp).changes.size)
        assertEquals(raw.replace("MathHelper.multiplyColor","net.minecraft.util.ColorHelper.PackedColor.blendColors"),Files.readString(file))
    }

    @Test fun `whole ARGB different mask and value receiver are never accepted`() {
        pins()
        val p=Forge1122NativeMaskedRgbPass(old,target,null)
        listOf(raw.replace("&0xFFFFFF",""),raw.replace("0xFFFFFF","0x7FFFFFFF"),
            raw.replace("MathHelper.multiplyColor","((MathHelper)null).multiplyColor"),
            raw.replace("public class Shade {","public class Shade { java.util.function.IntBinaryOperator fn=MathHelper::multiplyColor;")
        ).forEachIndexed { i,s ->
            val dir=tmp.resolve("case"+i)
            val file=put(dir,s)
            assertTrue(p.apply(dir).changes.isEmpty())
            assertEquals(s,Files.readString(file))
        }
    }

    @Test fun `unset profile and incorrect target leave original intact`() {
        pins()
        val file=put(tmp,raw)
        assertTrue(Forge1122NativeMaskedRgbPass(old,null,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeMaskedRgbPass(old,old,null).apply(tmp).changes.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}
