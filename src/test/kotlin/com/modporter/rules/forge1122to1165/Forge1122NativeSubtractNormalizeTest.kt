package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NativeSubtractNormalizeTest {
    @Test fun attributesOnlyTheDirectFreshClosedChainAndRetainsNativeNormalize() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val current=System.getenv(Forge1122NativeVectorSubtractPass.CHAIN_ENV)
        assumeTrue(old!=null&&current!=null)
        val before="""
            import net.minecraft.util.math.Vec3d;
            public class Carrier {
                static double projection(double px,double py,double pz,double cx,double radius) {
                    Vec3d vec=new Vec3d(px,py,pz).subtract(new Vec3d(0.35F,0.35F,0.35F)).normalize();
                    return cx+vec.x*radius;
                }
            }
        """.trimIndent()
        val sourceCP=listOf(Path.of(old))
        val targetCP=listOf(Path.of(current))
        val proof=NativeVectorSubtractJavacPair.inspect(sourceCP,"Carrier.java",before,true,true)
        val buf=StringBuilder(before)
        proof.edits().sortedByDescending{it.start()}.forEach{buf.replace(it.start(),it.end(),it.replacement())}
        val out=buf.toString()
        assertTrue("input.normalize()" in out)
        assertTrue("if (result == net.minecraft.util.math.vector.Vector3d.ZERO) return result;" in out)
        assertTrue("a.x + -b.x" in out)
        val result=NativeVectorSubtractJavacPair.inspect(targetCP,"Carrier.java",out,false,true)
        assertEquals(proof.sites(),result.sites())
        assertEquals(proof.surrounding(),result.surrounding())
        assertFailsWith<IllegalArgumentException>{NativeVectorSubtractJavacPair.inspect(sourceCP,"Carrier.java",before,true)}
        assertFailsWith<IllegalArgumentException>{
            NativeVectorSubtractJavacPair.inspect(targetCP,"Carrier.java",out.replace("input.normalize()","input"),false,true)
        }
        val borrowed=before.replace("double radius)","double radius,Vec3d rhs)").replace("new Vec3d(0.35F,0.35F,0.35F)","rhs")
        assertFailsWith<IllegalArgumentException>{NativeVectorSubtractJavacPair.inspect(sourceCP,"Carrier.java",borrowed,true,true)}
    }
}
