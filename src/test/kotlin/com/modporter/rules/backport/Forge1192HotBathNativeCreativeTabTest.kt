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

class Forge1192HotBathNativeCreativeTabTest {
    @TempDir lateinit var dir: Path

    private fun source(path: String, body: String) = dir.resolve("src/main/java/$path.java").also {
        it.parent.createDirectories()
        it.writeText(body)
    }

    @Test fun unrelatedBuilderRetainsItsOwnCreativeSemantics() {
        val file = source("unrelated/ItemGroup",
            "class ItemGroup { Object tab() { return CreativeModeTab.builder().build(); } }")
        val before = file.readText()
        val result = Forge1192CreativeTabMembership.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(before, file.readText())
    }

    @Test fun exactPathWithChangedAuthorPayloadFailsAtomically() {
        val file = source("com/crabmod/hotbath/item/ItemGroup",
            "class ItemGroup { Object tab() { return CreativeModeTab.builder().icon(null).build(); } }")
        val before = file.readText()
        val result = Forge1192CreativeTabMembership.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "Unproved exact authored HotBath creative-tab input")
        assertEquals(before, file.readText())
    }
}
