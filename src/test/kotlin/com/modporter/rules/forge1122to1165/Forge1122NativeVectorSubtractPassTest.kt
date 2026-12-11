package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NativeVectorSubtractPassTest {
    @Test fun retainsLegacyNegationAndBothFreshOwnedOperands() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVectorSubtractPass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val raw="""
            import net.minecraft.util.math.Vec3d;
            public class Carrier {
                static double project(double a,double b){
                    Vec3d diff=new Vec3d(a,0,-0.0).subtract(new Vec3d(b,0,0.0));
                    return Math.atan2(diff.z,diff.x);
                }
            }
        """.trimIndent()
        val op=NativeVectorSubtractJavacPair.inspect(listOf(Path.of(old)),"Carrier.java",raw,true)
        val text=StringBuilder(raw)
        op.edits().sortedByDescending{it.start()}.forEach { text.replace(it.start(),it.end(),it.replacement()) }
        val generated=text.toString()
        assertTrue("a.x + -b.x" in generated)
        val final=NativeVectorSubtractJavacPair.inspect(listOf(Path.of(target)),"Carrier.java",generated,false)
        assertEquals(op.sites(),final.sites())
        assertEquals(op.surrounding(),final.surrounding())
        val altered=generated.replace("a.x + -b.x","a.x - b.x")
        assertFailsWith<IllegalArgumentException>{
            NativeVectorSubtractJavacPair.inspect(listOf(Path.of(target)),"Carrier.java",altered,false)
        }
        val escaping=raw.replace("static double project","static Object project").replace("Math.atan2(diff.z,diff.x)","diff")
        assertFailsWith<IllegalArgumentException>{
            NativeVectorSubtractJavacPair.inspect(listOf(Path.of(old)),"Carrier.java",escaping,true)
        }
    }
}
