package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165BoxExpansionTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.math.AxisAlignedBB"
    private val target = "net.minecraft.world.phys.AABB"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeBoxExpansion.$it")
        }
        assumeTrue(configured.all { it != null }, "Native AABB SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165BoxExpansionPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun oneSidedAndSymmetricTransformsKeepTheOriginalObservation() {
        val p=source("""
            double k(){
                AxisAlignedBB b=new AxisAlignedBB(0,0,0,1,1,1);
                b.expand(1,-2,3);
                return b.maxZ+b.grow(-1).minZ+b.expand(1,-2,3).minY;
            }
        """)
        val pre=Files.readString(p)
        val run=Forge1165BoxExpansionPass(profile())
        assertEquals(1,run.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(1,run.apply(temp).acceptedMatches.size)
        val post=Files.readString(p)
        assertTrue("new $target(0,0,0,1,1,1)" in post)
        assertTrue("b.expandTowards(1,-2,3);" in post)
        assertTrue("b.maxZ+b.inflate(-1).minZ+b.expandTowards(1,-2,3).minY" in post)
    }

    @Test fun boxedSizeAndEscapingObjectDoNotPartiallyWrite() {
        val p=source("""
            double ok(){AxisAlignedBB a=new AxisAlignedBB(0,0,0,1,1,1);return a.expand(1,2,3).minZ;}
            public AxisAlignedBB open(Double d){
                AxisAlignedBB b=new AxisAlignedBB(0,0,0,1,1,1);
                return b.grow(d);
            }
        """)
        val pre=Files.readString(p)
        val r=Forge1165BoxExpansionPass(profile()).apply(temp)
        assertEquals(0,r.acceptedMatches.size)
        assertTrue(r.refusals.size>=2)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun externallySuppliedBoxNeverTransforms() {
        val p=source("double k(AxisAlignedBB x){return x.grow(0.5D).minX;}")
        val pre=Files.readString(p)
        assertEquals(1,Forge1165BoxExpansionPass(profile()).apply(temp).refusals.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun reversedSdkRoleIsRejected() {
        val p=source("int noWrite(){return 0;}")
        val pre=Files.readString(p)
        assertEquals(1,Forge1165BoxExpansionPass(profile(swap=true)).apply(temp).errors.size)
        assertEquals(pre,Files.readString(p))
    }
}
