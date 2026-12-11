package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165VectorLengthTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165VectorLengthPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeVectorLength.$it") }
        assumeTrue(pins.all { it != null }, "Pinned vector squared length SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("vector-length-proof")
        Files.writeString(marker, (listOf(Forge1165VectorLengthPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165VectorLengthPass(marker)
    }

    private fun source(method: String = "lengthSquared", direct: String = "(new Vector3d(-0.0D,1e-140D,1e140D)).$method()",
                       before: String = "", extra: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.util.math.vector.Vector3d;
            |class Proof {
            | static double row(long x,long y,long z) {
            |  final Vector3d diff=new Vector3d(x,y,z);
            |  $before
            |  return diff.$method()+$direct;
            | }
            | $extra
            |}
            |""".trimMargin())
        return p
    }

    @Test fun bindsFreshLocalAndDirectStockConstructorWithoutReordering() {
        val p=source();val before=Files.readString(p);val pass=rule()
        assertEquals(3,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(3,pass.apply(temp).acceptedMatches.size)
        val after=Files.readString(p)
        assertTrue("final net.minecraft.world.phys.Vec3 diff=new net.minecraft.world.phys.Vec3(x,y,z);" in after)
        assertTrue("(new net.minecraft.world.phys.Vec3(-0.0D,1e-140D,1e140D)).lengthSqr()" in after)
    }

    @Test fun officialStockNameStillNeedsExactOwnerMove() {
        val p=source("lengthSqr")
        assertEquals(3,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("Vector3d" !in Files.readString(p))
    }

    @Test fun holdsNullNonfiniteOutsideBoundAndNativeSubclasses() {
        val pass=rule()
        for (expr in listOf(
            "((Vector3d)null).lengthSquared()",
            "new Vector3d(Double.NaN,0,0).lengthSquared()",
            "new Vector3d(1e-230D,0,0).lengthSquared()",
            "new Vector3d(1e200D,0,0).lengthSquared()",
            "new Vector3d(1,2,3){ @Override public double lengthSquared(){return -77.125;} }.lengthSquared()"
        )) {
            val p=source(direct=expr);val before=Files.readString(p);val result=pass.apply(temp)
            assertTrue(result.refusals.isNotEmpty())
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun refusesLocalEscapePublicTypeAndWrongSdkRole() {
        val p=source(before="java.util.Objects.requireNonNull(diff);",extra="public static double out(Vector3d v){return v.lengthSquared();}")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
