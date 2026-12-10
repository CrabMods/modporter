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

class Forge1192HotBathSmallNativeContractsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192HotBathSmallNativeContracts

    private fun source(path: String, text: String) = dir.resolve("src/main/java/$path.java").also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    @Test fun refusesUnknownCallbackReadersAndCopyInputsAtTheAuthoredPath() {
        val crop = source("com/crabmod/hotbath/blocks/BathHerbCropBlock",
            "class BathHerbCropBlock { boolean isValidBonemealTarget(LevelReader r){ return r.isEmptyBlock(null); } }")
        val copy = source("com/crabmod/hotbath/mixin/create/GenericItemFillingMixin",
            "class GenericItemFillingMixin { Object f(ItemStack s){ return s.copyWithCount(1); } }")
        val before = listOf(crop.readText(), copy.readText())
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "Unproved HotBath old native body")
        assertEquals(before, listOf(crop.readText(), copy.readText()))
    }

    @Test fun leavesSameMethodNamesOutsideTheVerifiedProjectUntouched() {
        val other = source("unrelated/Thing",
            "class Thing { double f(Player p){ return p.getBlockReach(); } }")
        val before = other.readText()
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(before, other.readText())
    }
}
