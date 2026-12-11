package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165DirectionPlaneTest {
    @TempDir lateinit var temp: Path

    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165DirectionPlanePass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeDirectionPlane.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native Direction plane test SDKs not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165DirectionPlanePass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165DirectionPlanePass(marker)
    }

    private fun source(body:String):Path {
        val p=temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, "import net.minecraft.util.Direction;\nclass Proof { $body }\n")
        return p
    }

    @Test fun nativeTraversalAndTwoDirectionsKeepEnumObservations() {
        val p=source("""
            String proof(){
                String s="";
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    s+=d.name()+d.rotateY().name()+d.rotateYCCW().name();
                }
                return s + Direction.DOWN.rotateY().name();
            }
        """)
        val pre=Files.readString(p)
        val pass=rule()
        assertEquals(4,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(4,pass.apply(temp).acceptedMatches.size)
        assertTrue("d.getClockWise().name()" in Files.readString(p))
        assertTrue("d.getCounterClockWise().name()" in Files.readString(p))
    }

    @Test fun officialOldDialectPreservesItsClockwiseSpelling() {
        val p=source("""String proof(){return Direction.EAST.getClockWise().name();}""")
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.core.Direction.EAST.getClockWise().name()" in Files.readString(p))
    }

    @Test fun mutationsAndUnknownReceiverCannotBarelyPass() {
        val p=source("""
            String proof(Direction x){
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    d=x;
                    return d.rotateY().name();
                }
                return x.rotateYCCW().name();
            }
        """)
        val pre=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }

    @Test fun anExplicitOldNativeImportWithoutAttributionCannotLookGreen() {
        val p=source("java.util.MissingType proof(){return null;}")
        val pre=Files.readString(p)
        val r=rule().analyze(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun wrongRolesRejectWithoutWrites() {
        val p=source("String proof(){return Direction.EAST.rotateY().name();}")
        val pre=Files.readString(p)
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }
}

