package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NativeTriangleCrossTest {
    @Test fun preservesOrderedNativeTwoSubtractionCross() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVectorSubtractPass.TRIANGLE_ENV)
        assumeTrue(old!=null&&target!=null)
        val source="""
            import net.minecraft.util.math.Vec3d;
            public class Carrier {
                static double scalar(double x) {
                    Vec3d a=new Vec3d(0,1,0);
                    Vec3d b=new Vec3d(x,1,0);
                    Vec3d c=new Vec3d(1,1,x);
                    Vec3d n=b.subtract(a).crossProduct(c.subtract(a));
                    return n.x+n.y+n.z;
                }
            }
        """.trimIndent()
        val oldCp=listOf(Path.of(old))
        val targetCp=listOf(Path.of(target))
        val proof=NativeVectorSubtractJavacPair.inspect(oldCp,"Carrier.java",source,true,false,true)
        val builder=StringBuilder(source)
        proof.edits().sortedByDescending{it.start()}.forEach{builder.replace(it.start(),it.end(),it.replacement())}
        val after=builder.toString()
        assertTrue("a.y * b.z - a.z * b.y" in after)
        val rebound=NativeVectorSubtractJavacPair.inspect(targetCp,"Carrier.java",after,false,false,true)
        assertEquals(proof.sites(),rebound.sites())
        assertEquals(proof.surrounding(),rebound.surrounding())
        assertFailsWith<IllegalArgumentException>{
            NativeVectorSubtractJavacPair.inspect(targetCp,"Carrier.java",after.replace("a.y * b.z - a.z * b.y","a.z * b.y - a.y * b.z"),false,false,true)
        }
        assertFailsWith<IllegalArgumentException>{
            NativeVectorSubtractJavacPair.inspect(oldCp,"Carrier.java",source,true,false,false)
        }
    }
}
