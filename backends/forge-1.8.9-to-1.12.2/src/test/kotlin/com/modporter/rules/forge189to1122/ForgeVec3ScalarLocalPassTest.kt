package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeVec3ScalarLocalPassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeVec3ScalarLocalPass()

    @Test
    fun `three-double constructor and coordinate reads preserve exact lexical context`() {
        val pre = source("pine.rock", "", """
            Object read() {
                Vec3 v = new Vec3(-0.0D, 2, 3);
                String literal = "v.xCoord";
                // v.yCoord
                return v.xCoord + v.yCoord + v.zCoord;
            }
        """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "View.java", pre)
        assertEquals(6, rule.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(f))
        assertEquals(6, rule.apply(temp).changeCount)
        val expect = pre.replace("net.minecraft.util.Vec3", "net.minecraft.util.math.Vec3d")
            .replace("Vec3 v = new Vec3", "Vec3d v = new Vec3d")
            .replace("return v.xCoord + v.yCoord + v.zCoord", "return v.x + v.y + v.z")
        assertEquals(expect, Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `independent exact native getLook receiver retains interpolation and coordinate access`() {
        val pre = source("unrelated.fog", "import net.minecraft.entity.player.EntityPlayer;", """
            double read(EntityPlayer player, float t) {
                Vec3 look = player.getLook(t);
                return look.xCoord + look.yCoord + look.zCoord;
            }
        """.trimIndent())
        val f = put(temp, "View.java", pre)
        val result = rule.apply(temp)
        assertEquals(5, result.changeCount, result.toString())
        assertTrue(result.errors.isEmpty() && result.skipped.isEmpty())
        assertEquals(pre.replace("net.minecraft.util.Vec3", "net.minecraft.util.math.Vec3d")
            .replace("Vec3 look", "Vec3d look").replace("look.xCoord + look.yCoord + look.zCoord", "look.x + look.y + look.z"),
            Files.readString(f))
    }

    @Test
    fun `whole import unit refuses identity escapes mutation unknown calls and legacy head body yaw risk`() {
        val cases = listOf(
            source("another.space", "", "Object x(){Vec3 v=new Vec3(1,2,3); return v;}"),
            source("another.space", "", "Object x(){Vec3 v=new Vec3(1,2,3); return v.equals(null);}"),
            source("another.space", "", "Object x(){Vec3 v=new Vec3(1,2,3); v.xCoord=4; return v.yCoord;}"),
            source("another.space", "", "Object x(Vec3 v){return v.xCoord;}"),
            source("another.space", "", "Object x(){Vec3 v=new Vec3(1,2,3); return unknown(v);}"),
            source("another.space", "import net.minecraft.entity.EntityLivingBase;",
                "Object x(EntityLivingBase e){Vec3 v=e.getLookVec(); return v.xCoord;}"),
            source("another.space", "import vendor.EntityPlayer;",
                "Object x(EntityPlayer e){Vec3 v=e.getLook(1); return v.xCoord;}")
        )
        for ((index, pre) in cases.withIndex()) {
            val dir = temp.resolve("case$index")
            val f = put(dir, "View.java", pre)
            assertEquals(0, rule.apply(dir).changeCount, pre)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `unknown source getter override or competing target type is refused`() {
        val pre = source("another.space", "import net.minecraft.entity.player.EntityPlayer;",
            "Object x(EntityPlayer e){Vec3 v=e.getLook(1); return v.xCoord;}")
        val f = put(temp, "View.java", pre)
        put(temp, "Custom.java", "package another.space; class Custom { Object getLook(float p){return null;} }")
        assertEquals(0, rule.apply(temp).changeCount)
        assertEquals(pre, Files.readString(f))
        val fresh = temp.resolve("name")
        val second = source("another.space", "", "Object x(){Vec3 v=new Vec3(1,2,3); return v.xCoord;}")
        val g = put(fresh, "View.java", second)
        put(fresh, "Vec3d.java", "package another.space; class Vec3d {}")
        assertEquals(0, rule.apply(fresh).changeCount)
        assertEquals(second, Files.readString(g))
    }

    private fun put(dir: Path, name: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), text)
    }

    private fun source(pkg: String, imports: String, members: String) = """
        package $pkg;
        import net.minecraft.util.Vec3;
        $imports
        class View {
            $members
        }
    """.trimIndent()
}
