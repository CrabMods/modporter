package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Forge1122NativeLegacyAabbPointPassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeLegacyAabbPointPass.TARGET_ENV)
    private val original="""
        import net.minecraft.util.math.AxisAlignedBB;
        import net.minecraft.util.math.Vec3d;
        class Probe {
         boolean single(double x,double y,double z,double a,double b){
           AxisAlignedBB captured=new AxisAlignedBB(a,a,a,b,b,b);
           return captured.contains(new Vec3d(x,y,z));
         }
         boolean two(int a,int b,int c,int u,int v,int w){
           AxisAlignedBB fresh=new AxisAlignedBB(-2,-2,-2,2,2,2);
           return fresh.contains(new Vec3d(a,b,c)) && fresh.contains(new Vec3d(u,v,w));
         }
        }
    """.trimIndent()
    private fun put(dir:Path,raw:String):Path {
        val file=dir.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent);Files.writeString(file,raw);return file
    }

    @Test fun `legacy equality and unordered checks survive target attribution`() {
        assumeTrue(source!=null&&target!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativeLegacyAabbPointPass(source,target,null)
        val dry=pass.analyze(tmp)
        assertEquals(1,dry.changes.size,dry.toString());assertEquals(original,Files.readString(file))
        val changed=pass.apply(tmp)
        assertEquals(1,changed.changes.size,changed.toString())
        val after=Files.readString(file)
        assertTrue(after.contains("!((x) <= captured.minX || (x) >= captured.maxX"))
        assertTrue("Vec3d" !in after&&".contains(" !in after)
        val targetSdk=Path.of(requireNotNull(target))
        assertFailsWith<IllegalArgumentException> {
            NativeLegacyAabbPointJavacPair.inspect(listOf(targetSdk),"Probe.java",
                after.replace("(x) <= captured.minX","(x) < captured.minX"),false)
        }
    }

    @Test fun `unknown receiver point side effects null and vector escape cannot write`() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeLegacyAabbPointPass(source,target,null)
        val cases=listOf(
            original.replace("double a,double b)","double a,double b,AxisAlignedBB supplied)")
                .replace("captured=new AxisAlignedBB(a,a,a,b,b,b)","captured=supplied"),
            original.replace("captured=new AxisAlignedBB(a,a,a,b,b,b)","captured=new AxisAlignedBB(a,a,a,b,b,b) {}"),
            original.replace("new Vec3d(x,y,z)","new Vec3d(Math.sqrt(x),y,z)"),
            original.replace("return captured.contains(new Vec3d(x,y,z));","Vec3d v=new Vec3d(x,y,z);return captured.contains(v);"),
            original.replace("new Vec3d(x,y,z)","(Vec3d)null"))
        cases.forEachIndexed { i,raw ->
            val dir=Files.createDirectory(tmp.resolve("negative"+i))
            val file=put(dir,raw);val denied=pass.apply(dir)
            assertTrue(denied.changes.isEmpty(),denied.toString());assertTrue(denied.errors.isEmpty(),denied.toString())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun `default and wrong target leave bytes stable`() {
        val file=put(tmp,original)
        assertTrue(Forge1122NativeLegacyAabbPointPass(null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null)
        assertTrue(Forge1122NativeLegacyAabbPointPass(source,source,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}
