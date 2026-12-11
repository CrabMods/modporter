package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165MutablePositionTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165MutablePositionPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeMutablePosition.$it") }
        assumeTrue(pins.all { it != null }, "Pinned native mutable position SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("mutable-proof")
        Files.writeString(marker, (listOf(Forge1165MutablePositionPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165MutablePositionPass(marker)
    }

    private fun source(update: String = "p.setPos(first(),2,p.getZ());", extra: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.util.math.BlockPos;
            |class Proof {
            | static int first(){return 1;}
            | static int run(){
            |  BlockPos.Mutable p = new BlockPos.Mutable(11,22,33);
            |  $update
            |  return p.getX();
            | }
            | $extra
            |}
            |""".trimMargin())
        return p
    }

    @Test fun preservesExactLocalOperationAndOperandOrder() {
        val p=source(); val before=Files.readString(p); val pass=rule()
        assertEquals(4,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(4,pass.apply(temp).acceptedMatches.size)
        assertTrue("new net.minecraft.core.BlockPos.MutableBlockPos(11,22,33)" in Files.readString(p))
        assertTrue("p.set(first(),2,p.getZ());" in Files.readString(p))
    }

    @Test fun recognizesAuthenticOfficialOldSpelling() {
        val p=source("p.set(first(),2,p.getZ());")
        assertEquals(4,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("p.set(first(),2,p.getZ());" in Files.readString(p))
        assertTrue("net.minecraft.util.math.BlockPos" !in Files.readString(p))
    }

    @Test fun holdsOverloadsEscapeAliasesAndSubclassDispatch() {
        val pass=rule()
        for (update in listOf(
            "p.setPos(first(),2.0,p.getZ());",
            "BlockPos.Mutable alias = p.setPos(first(),2,p.getZ());",
            "p = new BlockPos.Mutable(); p.setPos(first(),2,p.getZ());",
            "Runnable r=()->p.setPos(first(),2,p.getZ());r.run();",
            "Integer i=2;p.setPos(first(),i,p.getZ());"
        )) {
            val p=source(update); val before=Files.readString(p)
            val r=pass.apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertTrue(r.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
        val p=source(extra="static class Open extends BlockPos.Mutable { @Override public void setX(int n){super.setX(n+77);} }")
        val before=Files.readString(p)
        assertTrue(pass.apply(temp).refusals.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }

    @Test fun holdsPublicBoundaryAndWrongSdkRoles() {
        val p=source(extra="public static BlockPos.Mutable outside(BlockPos.Mutable p){return p;}")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
