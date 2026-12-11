package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165BlockOrientationTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165BlockOrientationPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeBlockOrientation.$it") }
        assumeTrue(pins.all { it != null }, "Pinned native orientation SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("orientation-proof")
        Files.writeString(marker, (listOf(Forge1165BlockOrientationPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165BlockOrientationPass(marker)
    }

    private fun source(method: String = "toRotation", extra: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.util.Rotation;
            |import net.minecraft.util.Mirror;
            |import net.minecraft.util.Direction;
            |class Proof {
            | static String rotate(){return Rotation.CLOCKWISE_90.rotate(Direction.NORTH).name();}
            | static String vertical(){return Rotation.CLOCKWISE_180.rotate(Direction.DOWN).name();}
            | static String mirror(){return Mirror.LEFT_RIGHT.$method(Direction.NORTH).name();}
            | $extra
            |}
            |""".trimMargin())
        return p
    }

    @Test fun migratesStockDirectionAndMirrorNamesWithoutSideEffects() {
        val p=source(); val before=Files.readString(p); val pass=rule()
        assertEquals(3,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(3,pass.apply(temp).acceptedMatches.size)
        val after=Files.readString(p)
        assertTrue("net.minecraft.world.level.block.Rotation.CLOCKWISE_90.rotate(net.minecraft.core.Direction.NORTH).name()" in after)
        assertTrue("net.minecraft.world.level.block.Mirror.LEFT_RIGHT.getRotation(net.minecraft.core.Direction.NORTH).name()" in after)
    }

    @Test fun officialOldMirrorUsesExactMethodWithoutMcpRename() {
        val p=source("getRotation")
        assertEquals(3,rule("official").apply(temp).acceptedMatches.size)
        assertTrue(".getRotation(net.minecraft.core.Direction.NORTH)" in Files.readString(p))
    }

    @Test fun refusesOpaqueInputsAndDifferentNativeOperations() {
        val pass=rule()
        for (extra in listOf(
            "static String a(){return Rotation.NONE.rotate((Direction)null).name();}",
            "static String a(Rotation r,Direction d){return r.rotate(d).name();}",
            "static int a(){return Rotation.CLOCKWISE_90.rotate(2,16);}",
            "static String a(){return Mirror.FRONT_BACK.mirror(Direction.EAST).name();}",
            "static Object a(){return Rotation.NONE.rotate(Direction.NORTH);}"
        )) {
            val p=source(extra=extra); val before=Files.readString(p)
            val r=pass.apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertTrue(r.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun refusesEvenPrivateMethodReferencesAndWrongSdkRole() {
        val p=source(extra="private static java.util.function.Function<Direction,Direction> out(){return Rotation.NONE::rotate;}")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
