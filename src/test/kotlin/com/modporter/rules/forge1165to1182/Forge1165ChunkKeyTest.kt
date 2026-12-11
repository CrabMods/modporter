package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ChunkKeyTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.math.ChunkPos"
    private val target = "net.minecraft.world.level.ChunkPos"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeChunkKey.$it")
        }
        assumeTrue(configured.all { it != null }, "Native chunk-key SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165ChunkKeyPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun packAndBothSignedCoordinatesBindExactNativePrimitiveSignatures() {
        val p=source("""
            long pack(int a,int b){return ChunkPos.asLong(a,b);}
            int read(long key){return ChunkPos.getX(key)+ChunkPos.getZ(key);}
        """)
        val before=Files.readString(p)
        val pass=Forge1165ChunkKeyPass(profile())
        assertEquals(3,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(3,pass.apply(temp).acceptedMatches.size)
        assertTrue("$target.asLong(a,b)" in Files.readString(p))
        assertTrue("$target.getX(key)+$target.getZ(key)" in Files.readString(p))
    }

    @Test fun boxedOperandAndEvaluatedStaticReceiverKeepAllBytes() {
        val p=source("""
            ChunkPos effect(){throw new IllegalStateException();}
            long a(Integer x){return ChunkPos.asLong(1,x);}
            long b(){return effect().asLong(1,2);}
            int c(long k){return ChunkPos.getZ(k);}
        """)
        val before=Files.readString(p)
        val r=Forge1165ChunkKeyPass(profile()).apply(temp)
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(3,r.refusals.size)
        assertEquals(before,Files.readString(p))
    }

    @Test fun legacyChunkPosTypeInPublicReturnArmIsNotMigrated() {
        val p=source("public ChunkPos open(){return new ChunkPos(ChunkPos.asLong(1,2));}")
        val before=Files.readString(p)
        assertEquals(1,Forge1165ChunkKeyPass(profile()).apply(temp).refusals.size)
        assertEquals(before,Files.readString(p))
    }

    @Test fun wrongAuthenticSdkRoleDoesNotPermitAPass() {
        val p=source("long pack(){return ChunkPos.asLong(1,2);}")
        val before=Files.readString(p)
        assertEquals(1,Forge1165ChunkKeyPass(profile(swap=true)).apply(temp).errors.size)
        assertEquals(before,Files.readString(p))
    }
}
