package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ChunkBoundsTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.math.ChunkPos"
    private val target = "net.minecraft.world.level.ChunkPos"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeChunkBounds.$it")
        }
        assumeTrue(configured.all { it != null }, "Native chunk-bounds SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165ChunkBoundsPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import net.minecraft.util.math.BlockPos;\nimport $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun nativeChunkAndBlockConstructorsKeepSeparateOverloads() {
        val p=source("""
            int k(int x,int y,int z) {
                final BlockPos corner=new BlockPos(x,y,z);
                ChunkPos a=new ChunkPos(corner);
                ChunkPos b=new ChunkPos(x,z);
                return a.getXStart()+a.getZEnd()+b.getXEnd()+b.getZStart();
            }
        """)
        val pre=Files.readString(p)
        val run=Forge1165ChunkBoundsPass(profile())
        assertEquals(2,run.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(2,run.apply(temp).acceptedMatches.size)
        val post=Files.readString(p)
        assertTrue("new $target(corner)" in post)
        assertTrue("new $target(x,z)" in post)
        assertTrue("a.getMinBlockX()+a.getMaxBlockZ()+b.getMaxBlockX()+b.getMinBlockZ()" in post)
    }

    @Test fun openAndNullPositionsRefuseBothAlongWithValidNeighbor() {
        val p=source("""
            int k(BlockPos pos) {
                ChunkPos good=new ChunkPos(1,2);
                ChunkPos open=new ChunkPos(pos);
                ChunkPos bad=new ChunkPos((BlockPos)null);
                return good.getXStart()+open.getZStart()+bad.getZEnd();
            }
        """)
        val pre=Files.readString(p)
        val r=Forge1165ChunkBoundsPass(profile()).apply(temp)
        assertEquals(3,r.refusals.size)
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun unrelatedUseOfBlockOriginMakesItsMigrationUnsafe() {
        val p=source("""
            int k() {
                final BlockPos pos=new BlockPos(1,2,3);
                ChunkPos c=new ChunkPos(pos);
                return pos.getX()+c.getXStart();
            }
        """)
        val pre=Files.readString(p)
        assertEquals(1,Forge1165ChunkBoundsPass(profile()).apply(temp).refusals.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun reversedSdkRoleNeverAuthorizesWrite() {
        val p=source("int k(){return 0;}")
        val pre=Files.readString(p)
        assertEquals(1,Forge1165ChunkBoundsPass(profile(swap=true)).apply(temp).errors.size)
        assertEquals(pre,Files.readString(p))
    }
}
