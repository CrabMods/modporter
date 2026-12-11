package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeCoordinateSeedPassTest {
    @TempDir lateinit var tmp:Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeCoordinateSeedPass.TARGET_ENV)
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private val raw="""
        package fixture;
        import net.minecraft.util.math.MathHelper;
        import java.util.Random;
        public class Draw {
            public static void set(Random rng,int x,int y,int z) {
                rng.setSeed(MathHelper.getCoordinateRandom(x,y,z));
            }
        }
    """.trimIndent()
    private fun put(root:Path,text:String):Path {
        val p=root.resolve("src/main/java/fixture/Draw.java")
        Files.createDirectories(p.parent);Files.writeString(p,text);return p
    }
    @Test fun `pure authored seed sink preserves exact signed arithmetic without helper dependency`() {
        pins()
        val f=put(tmp,raw)
        val pass=Forge1122NativeCoordinateSeedPass(old,target,null)
        assertEquals(1,pass.analyze(tmp).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(tmp).changes.size)
        val out=Files.readString(f)
        assertTrue("(long)(__modporterCoordX * 3129871)" in out)
        assertTrue("__modporterCoordReceiver.setSeed" in out && ">> 16" !in out)
    }
    @Test fun `inherited native BlockPos accessors retain their typed coordinate roles across namespace`() {
        pins()
        val sample=raw.replace("import java.util.Random;","import java.util.Random; import net.minecraft.util.math.BlockPos;")
            .replace("int x,int y,int z","BlockPos site").replace("(x,y,z)","(site.getX(),0,site.getZ())")
        val file=put(tmp,sample)
        assertEquals(1,Forge1122NativeCoordinateSeedPass(old,target,null).apply(tmp).changes.size)
        assertTrue("site.getX()" in Files.readString(file) && "site.getZ()" in Files.readString(file))
    }

    @Test fun `unbound data or ambiguous qualifiers stay unmodified`() {
        pins()
        val pass=Forge1122NativeCoordinateSeedPass(old,target,null)
        val variants=listOf(raw.replace("rng.setSeed(MathHelper.getCoordinateRandom(x,y,z));","long raw=MathHelper.getCoordinateRandom(x,y,z);"),
            raw.replace("MathHelper.getCoordinateRandom","((MathHelper)null).getCoordinateRandom"),
            raw.replace("rng.setSeed(MathHelper.getCoordinateRandom(x,y,z))","rng.setSeed(1L ^ MathHelper.getCoordinateRandom(x,y,z))"))
        variants.forEachIndexed { i,text ->
            val p=tmp.resolve("case"+i);val f=put(p,text)
            assertTrue(pass.apply(p).changes.isEmpty()); assertEquals(text,Files.readString(f))
        }
        val f=put(tmp,raw)
        assertTrue(Forge1122NativeCoordinateSeedPass(old,old,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeCoordinateSeedPass(old,null,null).apply(tmp).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
