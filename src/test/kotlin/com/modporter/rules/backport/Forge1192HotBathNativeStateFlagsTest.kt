package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192HotBathNativeStateFlagsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192HotBathNativeStateFlags

    private fun source(path: String, body: String) = dir.resolve("src/main/java/$path.java").also {
        it.parent.createDirectories()
        it.writeText(body)
    }

    @Test fun ordinaryMaterialPredicatesOutsideTheAuditedCohortRemainUnchanged() {
        val other = source("example/SomeMod",
            "class SomeMod { boolean place(BlockState s){ return s.canBeReplaced() && s.isSolid(); } }")
        val original = other.readText()
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(original, other.readText())
    }

    @Test fun refusesPartialAuthoredStateFlagCohortsWithoutEmittingHelper() {
        val fluid = source("com/crabmod/hotbath/custom_fluid/DynamicCustomFluid",
            "class DynamicCustomFluid { boolean place(BlockState s) { return s.isSolid(); } }")
        val before = fluid.readText()
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "incomplete authored source set")
        assertEquals(before, fluid.readText())
        assertTrue(!dir.resolve("src/main/java/com/crabmod/hotbath/compat/NativeBlockStateFlags.java").toFile().exists())
    }
}
