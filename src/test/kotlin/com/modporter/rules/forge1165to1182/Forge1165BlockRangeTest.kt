package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165BlockRangeTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.math.BlockPos"
    private val target = "net.minecraft.core.BlockPos"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeBlockRange.$it")
        }
        assumeTrue(configured.all { it != null }, "Native BlockPos SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165BlockRangePass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun freshAndLocalOffsetEndpointsRebindNativeRangeAndCursor() {
        val p=source("""
            int run(int x){
                final BlockPos pos=new BlockPos(x,62,18); int acc=0;
                for(BlockPos point:BlockPos.getAllInBoxMutable(pos.add(-1,0,-2),pos.add(1,3,1))){
                    acc+=point.getX()+point.getY()+point.getZ();
                }
                return acc;
            }
        """)
        val pre=Files.readString(p)
        val pass=Forge1165BlockRangePass(profile())
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        assertTrue("$target.betweenClosed(pos.offset(-1,0,-2),pos.offset(1,3,1))" in Files.readString(p))
    }

    @Test fun cursorEscapeMakesTheMatchingCohortNoWrite() {
        val p=source("""
            BlockPos stash;
            void eval(){
                for(BlockPos p:BlockPos.getAllInBoxMutable(new BlockPos(0,0,0),new BlockPos(1,1,1))) stash=p;
            }
        """)
        val pre=Files.readString(p)
        val result=Forge1165BlockRangePass(profile()).apply(temp)
        assertEquals(1,result.refusals.size)
        assertEquals(0,result.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun wholeFileStaysIdenticalWhenOneOfTwoRangesIsOpen() {
        val p=source("""
            int run(BlockPos other) {
                int v=0;
                for(BlockPos p:BlockPos.getAllInBoxMutable(new BlockPos(0,0,0),new BlockPos(1,2,3))) v+=p.getY();
                for(BlockPos p:BlockPos.getAllInBoxMutable(other,new BlockPos(1,2,3))) v+=p.getZ();
                return v;
            }
        """)
        val pre=Files.readString(p)
        val result=Forge1165BlockRangePass(profile()).apply(temp)
        assertEquals(2,result.refusals.size)
        assertEquals(0,result.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun reversedPinsAreNotAccepted() {
        val p=source("int noWrite(){return 0;}")
        val pre=Files.readString(p)
        val result=Forge1165BlockRangePass(profile(swap=true)).apply(temp)
        assertEquals(1,result.errors.size)
        assertEquals(pre,Files.readString(p))
    }
}
