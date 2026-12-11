package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeWrappedBlockDistancePassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeWrappedBlockDistancePass.TARGET_ENV)
    private val header="import net.minecraft.util.math.BlockPos;\n"
    private fun write(raw:String):Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,raw)
    }
    @Test fun exactFreshAndFreshLocalKeepIntSubtractionAndArgumentOrder() {
        assumeTrue(source!=null&&target!=null)
        val raw=header+"""
            class Carrier {
                int f(int value) {return value;}
                double distance(int a,int b,int c){
                    BlockPos pos = new BlockPos(1,2,3);
                    return pos.getDistance(f(a),f(b),f(c))+new BlockPos(a,b,c).getDistance(f(c),f(a),f(b));
                }
            }
        """.trimIndent()
        val file=write(raw)
        val pass=Forge1122NativeWrappedBlockDistancePass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("Distance(pos, f(a), f(b), f(c))"))
        assertTrue(after.contains("Distance(new BlockPos(a,b,c), f(c), f(a), f(b))"))
        assertTrue(after.contains("double dx = pos.getX() - x, dy = pos.getY() - y, dz = pos.getZ() - z;"))
    }
    @Test fun unownedReassignedAndAnonymousReceiversCannotApply() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeWrappedBlockDistancePass(source,target,null)
        for(body in listOf(
            "double f(BlockPos p){return p.getDistance(1,2,3);}",
            "double f(BlockPos q){BlockPos p=new BlockPos(1,2,3);p=q;return p.getDistance(1,2,3);}",
            "double f(){return new BlockPos(1,2,3){}.getDistance(1,2,3);}",
            "double f(){return new BlockPos(1,2,3){public double getDistance(int a,int b,int c){return -1;}}.getDistance(1,2,3)+new BlockPos(0,0,0).getDistance(1,2,3);}"
        )){
            val raw=header+"class Carrier {"+body+"}"
            val f=write(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongAndAbsentTargetRemainNoWrite() {
        val raw=header+"class Carrier {double f(){return new BlockPos(1,2,3).getDistance(1,2,3);}}"
        val f=write(raw)
        assertTrue(Forge1122NativeWrappedBlockDistancePass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeWrappedBlockDistancePass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
