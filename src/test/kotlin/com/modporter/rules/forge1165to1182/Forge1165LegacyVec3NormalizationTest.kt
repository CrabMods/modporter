package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165LegacyVec3NormalizationTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.math.vector.Vector3d"
    private val target = "net.minecraft.world.phys.Vec3"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeVecNorm.$it")
        }
        assumeTrue(configured.all { it != null }, "Native vector SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165LegacyVec3NormalizationPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun freshLocalValueGetsOnePrivateExactFloatRoundTripHelper() {
        val p = source("""
            double eval(double a, double b){
                Vector3d pos = (new Vector3d(a, 0.0D, b)).normalize().scale(1.0D);
                return pos.x - pos.z;
            }
        """)
        val pre=Files.readString(p)
        val pass=Forge1165LegacyVec3NormalizationPass(profile())
        assertEquals(1, pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        val out=Files.readString(p)
        assertTrue("private static $target modPorterLegacyVectorNormalize1165(" in out)
        assertTrue("(double) (float) java.lang.Math.sqrt" in out)
        assertTrue("modPorterLegacyVectorNormalize1165((new $target(a, 0.0D, b))).scale(1.0D)" in out)
    }

    @Test fun mixedFreshAndOpenReceiverDoesNotPartiallyWrite() {
        val p = source("""
            double eval(Vector3d input){
                Vector3d good = (new Vector3d(1, 0, 2)).normalize().scale(1);
                Vector3d open = input.normalize().scale(1);
                return good.x - open.z;
            }
        """)
        val pre=Files.readString(p)
        val out=Forge1165LegacyVec3NormalizationPass(profile()).apply(temp)
        assertEquals(2,out.refusals.size)
        assertEquals(0,out.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun reachableVectorValueAndDeclarationCollisionAreHeld() {
        val p = source("""
            Vector3d eval(){
                Vector3d out = (new Vector3d(1, 0, 2)).normalize().scale(1);
                return out;
            }
            static Vector3d modPorterLegacyVectorNormalize1165(Vector3d x){return x;}
        """)
        val pre=Files.readString(p)
        val out=Forge1165LegacyVec3NormalizationPass(profile()).apply(temp)
        assertEquals(1,out.refusals.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun swappedPinnedSdkRolesFailClosed() {
        val p=source("double noWrite(){return 0.0;}")
        val pre=Files.readString(p)
        val out=Forge1165LegacyVec3NormalizationPass(profile(swap=true)).apply(temp)
        assertEquals(1,out.errors.size)
        assertEquals(pre,Files.readString(p))
    }
}
