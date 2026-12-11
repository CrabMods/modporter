package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165VoxelUnionTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165VoxelUnionPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeVoxelUnion.$it") }
        assumeTrue(pins.all { it != null }, "Pinned native voxel union SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("union-proof")
        Files.writeString(marker, (listOf(Forge1165VoxelUnionPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165VoxelUnionPass(marker)
    }

    private fun source(end: String = ".getBoundingBox().maxX", first: String = "VoxelShapes.create(0,0,0,8/16D,1,1)",
                       second: String = "VoxelShapes.empty()", op: String = "IBooleanFunction.OR",
                       join: String = "combine"): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.util.math.shapes.VoxelShapes;
            |import net.minecraft.util.math.shapes.IBooleanFunction;
            |class Proof {
            | static Object x(){return VoxelShapes.$join($first,$second,$op)$end;}
            |}
            |""".trimMargin())
        return p
    }

    @Test fun exactGridBoundUsesNativeUnoptimizedUnion() {
        val p=source();val before=Files.readString(p);val pass=rule()
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        val out=Files.readString(p)
        assertTrue(".Shapes.joinUnoptimized(" in out)
        assertTrue(".Shapes.box(0,0,0,8/16D,1,1)" in out)
        assertTrue(".BooleanOp.OR).bounds().maxX" in out)
    }

    @Test fun emptyPairOnlyForEmptinessAndAuthoritativeOfficialSpelling() {
        val p=source(end=".isEmpty()",first="VoxelShapes.empty()",join="joinUnoptimized")
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("BooleanOp.OR).isEmpty()" in Files.readString(p))
    }

    @Test fun observedDifferentDecompositionsAndEpsilonNeverMove() {
        val pass=rule()
        for (p in listOf(
            source(end=".toBoundingBoxList().size()")
        )) {
            val before=Files.readString(p)
            assertTrue(pass.apply(temp).refusals.isNotEmpty())
            assertEquals(before,Files.readString(p))
        }
        val q=source(first="VoxelShapes.create(1e-8,0,0,0.5,1,1)")
        val before=Files.readString(q)
        assertTrue(pass.apply(temp).refusals.isNotEmpty())
        assertEquals(before,Files.readString(q))
    }

    @Test fun holdsOpenGeometryEmptyBoundsAndOtherBooleanOperations() {
        val pass=rule()
        for (inputs in listOf(
            listOf("", "VoxelShapes.empty()", "IBooleanFunction.OR"),
            listOf(".getBoundingBox().maxX", "VoxelShapes.empty()", "IBooleanFunction.OR"),
            listOf(".isEmpty()", "VoxelShapes.create(0,0,0,0.5,1,1)", "IBooleanFunction.ONLY_FIRST")
        )) {
            val p=source(end=inputs[0],first=inputs[1],op=inputs[2]);val before=Files.readString(p)
            assertTrue(pass.apply(temp).refusals.isNotEmpty())
            assertEquals(before,Files.readString(p))
        }
        val p=source();val before=Files.readString(p)
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
