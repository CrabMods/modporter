package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeNamespaceNestedTest {
    @TempDir lateinit var root: Path

    @Test fun independentGeometryUsesExactNestedNativeTypesAndDoesNotTouchForeignSameNames() {
        val files=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(files.all { it!=null },"Supply the four pinned Forge namespace inputs to run native verification")
        val src=root.resolve("src/main/java")
        val positive=src.resolve("geometry/LegacyHabitat.java")
        val foreign=src.resolve("thirdparty/ForeignHabitat.java")
        Files.createDirectories(positive.parent); Files.createDirectories(foreign.parent)
        val habitat="""
            package geometry;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.Explosion;
            final class LegacyHabitat {
                BlockPos.Mutable coordinate = new BlockPos.Mutable(3, -42, 8);
                Heightmap.Type terrain = Heightmap.Type.WORLD_SURFACE;
                Explosion.Mode setting = Explosion.Mode.NONE;
                String literal = "BlockPos.Mutable Heightmap.Type Explosion.Mode";
            }
        """.trimIndent()+"\n"
        val other="""
            package thirdparty;
            final class ForeignHabitat {
                static class BlockPos { static class Mutable {} }
                static class Heightmap { enum Type { WORLD_SURFACE } }
                static class Explosion { enum Mode { NONE } }
                BlockPos.Mutable position = new BlockPos.Mutable();
                Heightmap.Type terrain = Heightmap.Type.WORLD_SURFACE;
                Explosion.Mode setting = Explosion.Mode.NONE;
            }
        """.trimIndent()+"\n"
        Files.writeString(positive,habitat); Files.writeString(foreign,other)
        val marker=Files.writeString(root.resolve("native.marker"),(listOf(Forge1165NativeNamespacePass.profile)+files)
            .joinToString("\n",postfix="\n")).toRealPath()
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker))
        val plan=pass.analyze(root)
        assertTrue(plan.errors.isEmpty(),plan.errors.toString())
        assertTrue(plan.skipped.isEmpty(),plan.skipped.toString())
        assertEquals(1,plan.changes.size)
        assertEquals(habitat,Files.readString(positive)); assertEquals(other,Files.readString(foreign))
        val result=pass.apply(root)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertTrue(result.skipped.isEmpty(),result.skipped.toString())
        assertEquals(1,result.changes.size)
        val emitted=Files.readString(positive)
        assertTrue("net.minecraft.core.BlockPos.MutableBlockPos coordinate" in emitted)
        assertTrue("net.minecraft.world.level.levelgen.Heightmap.Types terrain" in emitted)
        assertTrue("net.minecraft.world.level.Explosion.BlockInteraction setting" in emitted)
        assertTrue("\"BlockPos.Mutable Heightmap.Type Explosion.Mode\"" in emitted)
        assertEquals(other,Files.readString(foreign))
    }
}
