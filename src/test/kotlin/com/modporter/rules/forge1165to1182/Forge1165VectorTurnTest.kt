package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165VectorTurnTest {
    @TempDir lateinit var temp: Path
    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165VectorTurnPass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeVectorTurn.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native Vector3d/Vec3 test SDKs not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165VectorTurnPass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165VectorTurnPass(marker)
    }

    private fun source(body:String):Path {
        val p=temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p,"import net.minecraft.util.math.vector.Vector3d;\nclass Proof { $body }\n")
        return p
    }

    @Test fun floatRadiansAndOriginalVectorAdditionAreRetained() {
        val p=source("double proof(){return new Vector3d(1.5,-2.25,3.75).rotateYaw(90.0F).scale(0.4D).add(new Vector3d(2,3,4)).x;}")
        val before=Files.readString(p)
        val pass=rule()
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        assertTrue(".yRot(90.0F).scale(0.4D).add(new net.minecraft.world.phys.Vec3(2,3,4)).x" in Files.readString(p))
    }

    @Test fun oldOfficialPitchUsesXRotAndBothOperandsStayOrdered() {
        val p=source("""
           int f(int v) { return v; }
           double proof(){return new Vector3d(f(1),f(2),f(3)).xRot(f(4)).add(f(5),f(6),f(7)).z;}
        """)
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("new net.minecraft.world.phys.Vec3(f(1),f(2),f(3)).xRot(f(4)).add(f(5),f(6),f(7)).z" in Files.readString(p))
    }

    @Test fun nonfiniteOrOpenReceiverPreventsEvenSiblingWrite() {
        val p=source("""
           double safe(){return new Vector3d(1,2,3).rotateYaw(1F).x;}
           double bad(){return new Vector3d(Double.NaN,0,1).rotateYaw(1F).x;}
           double unknown(Vector3d q){return q.rotatePitch(0).z;}
        """)
        val before=Files.readString(p)
        val r=rule().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(before,Files.readString(p))
    }

    @Test fun wrongRolesAndMissingAttributionCannotAuthorizeAWrite() {
        val p=source("MissingStockType other(){return null;}")
        val before=Files.readString(p)
        assertTrue(rule().analyze(temp).refusals.isNotEmpty())
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}

