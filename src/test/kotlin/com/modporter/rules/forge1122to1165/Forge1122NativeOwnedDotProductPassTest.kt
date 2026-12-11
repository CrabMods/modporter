package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeOwnedDotProductPassTest {
    @TempDir lateinit var tmp:Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeOwnedDotProductPass.TARGET_ENV)
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private val raw="""
        package fixture;
        import net.minecraft.util.math.Vec3d;
        public class LocalDot {
         public static double compute(double a,double b,double c) {
          Vec3d left = new Vec3d(a,b,c);
          Vec3d right = new Vec3d(-0.0D,1,-1);
          return left.dotProduct(right);
         }
        }
    """.trimIndent()
    private fun put(root:Path,text:String):Path {
        val p=root.resolve("src/main/java/fixture/LocalDot.java")
        Files.createDirectories(p.parent);Files.writeString(p,text);return p
    }
    @Test fun `normalization and constructor evaluation remain staged without public vector ABI`() {
        pins();val p=put(tmp,raw);val rule=Forge1122NativeOwnedDotProductPass(old,target,null)
        assertEquals(1,rule.analyze(tmp).changes.size)
        assertEquals(raw,Files.readString(p))
        assertEquals(1,rule.apply(tmp).changes.size)
        val out=Files.readString(p)
        assertTrue("Vector3d left" in out && "== -0.0D ? 0.0D" in out && "left.dotProduct(right)" in out)
    }
    @Test fun `open vectors and changed identity and target mismatch do not write`() {
        pins();val rule=Forge1122NativeOwnedDotProductPass(old,target,null)
        listOf(raw.replace("double c)","double c,Vec3d borrowed)").replace("left.dotProduct(right)","left.dotProduct(borrowed)"),
            raw.replace("return left.dotProduct","Object leak=left;return left.dotProduct"),
            raw.replace("new Vec3d(a,b,c);","new Vec3d(a,b,c) {};")).forEachIndexed { i,s ->
            val p=put(tmp.resolve("case"+i),s)
            assertTrue(rule.apply(tmp.resolve("case"+i)).changes.isEmpty());assertEquals(s,Files.readString(p))
        }
        val p=put(tmp,raw)
        assertTrue(Forge1122NativeOwnedDotProductPass(old,old,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeOwnedDotProductPass(old,null,null).apply(tmp).changes.isEmpty())
        assertEquals(raw,Files.readString(p))
    }
}
