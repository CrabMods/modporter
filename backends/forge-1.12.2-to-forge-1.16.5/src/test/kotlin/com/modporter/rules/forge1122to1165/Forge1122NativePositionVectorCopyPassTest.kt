package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativePositionVectorCopyPassTest {
    @TempDir lateinit var root: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativePositionVectorCopyPass.TARGET_ENV)
    private val header="import net.minecraft.util.math.Vec3d;\nimport net.minecraft.util.math.BlockPos;\n"
    private fun write(raw:String):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,raw)
    }

    @Test fun copiesWithNativeGetterOrderAndClosedOffsetsWithoutLeakingVectorType() {
        assumeTrue(old!=null&&target!=null)
        val raw=header+"""
            class Carrier {
                double run(BlockPos pos) {
                    Vec3d from = new Vec3d(pos);
                    Vec3d to = new Vec3d(pos).addVector(1, 1, 1);
                    return to.x-from.x + to.y-from.y + to.z-from.z;
                }
            }
        """.trimIndent()
        val f=write(raw)
        val pass=Forge1122NativePositionVectorCopyPass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue(Files.readString(f).contains("Vector3d.copy(pos).add(1, 1, 1)"))
    }

    @Test fun objectLeakAndEffectfulArgumentAndUnknownOffsetStayUnchanged() {
        assumeTrue(old!=null&&target!=null)
        val pass=Forge1122NativePositionVectorCopyPass(old,target,null)
        for(raw in listOf(
            "class Carrier {Object run(BlockPos pos){ Vec3d v = new Vec3d(pos);return v;}}",
            "class Carrier {BlockPos get(){return null;} double run(BlockPos pos){Vec3d v = new Vec3d(pos);Vec3d w = new Vec3d(get());return v.x+w.x;}}",
            "class Carrier {double run(BlockPos pos,double x){ Vec3d v = new Vec3d(pos).addVector(x,0,0); return v.x;}}",
            "class Carrier {double run(BlockPos pos){ Vec3d v = new Vec3d(pos);return ((Vec3d)(Object)v).x;}}"
        )){
            val f=write(header+raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(header+raw,Files.readString(f))
        }
    }

    @Test fun disabledAndWrongTargetDoNotWrite() {
        val raw=header+"class Carrier {double f(BlockPos pos){Vec3d v = new Vec3d(pos);return v.z;}}"
        val f=write(raw)
        assertTrue(Forge1122NativePositionVectorCopyPass(old,null,null).apply(root).changes.isEmpty())
        if(old!=null)assertTrue(Forge1122NativePositionVectorCopyPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
