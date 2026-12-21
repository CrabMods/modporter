package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NativeDirectionCrossTest {
    @Test fun attributesNativeDirectionVectorsWithoutChangingAuthorDescriptors(){
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeDirectionCrossPass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val input="""
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.math.Vec3i;
            public class Carrier {
                public static int project(boolean choose,int sign) {
                    EnumFacing facing=choose ? (EnumFacing.NORTH) : EnumFacing.EAST;
                    Vec3i horDir=facing.getDirectionVec().crossProduct(EnumFacing.UP.getDirectionVec());
                    return horDir.getX()*sign+horDir.getZ();
                }
            }
        """.trimIndent()
        val a=NativeDirectionCrossJavacPair.inspect(listOf(Path.of(old)),"Carrier.java",input,true)
        val out=StringBuilder(input)
        a.edits().sortedByDescending{it.start()}.forEach{out.replace(it.start(),it.end(),it.replacement())}
        val post=out.toString()
        assertTrue("net.minecraft.util.math.vector.Vector3i" in post)
        assertTrue(".crossProduct(" in post)
        assertTrue("modporter\$legacyStableDirectionVector" in post)
        assertTrue("case NORTH: return new net.minecraft.util.math.vector.Vector3i(0, 0, -1)" in post)
        assertFailsWith<IllegalArgumentException>{
            NativeDirectionCrossJavacPair.inspect(listOf(Path.of(target)),"Carrier.java",
                post.replace("Vector3i(0, 0, -1)","Vector3i(0, 0, 1)"),false)
        }
        val b=NativeDirectionCrossJavacPair.inspect(listOf(Path.of(target)),"Carrier.java",post,false)
        assertEquals(a.surrounding(),b.surrounding())
        assertEquals(a.sites(),b.sites())
        val open=input.replace("boolean choose,int sign","EnumFacing direction,int sign")
            .replace("choose ? (EnumFacing.NORTH) : EnumFacing.EAST","direction")
        assertFailsWith<IllegalArgumentException>{
            NativeDirectionCrossJavacPair.inspect(listOf(Path.of(old)),"Carrier.java",open,true)
        }
    }
}
