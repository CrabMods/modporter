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

class Forge1192HotBathAlexMobsNativeCallsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192HotBathAlexMobsNativeCalls

    private fun source(path: String, body: String) = dir.resolve("src/main/java/$path.java").also {
        it.parent.createDirectories()
        it.writeText(body)
    }

    @Test fun neverChangesOtherOptionalModsOrUnprovedNames() {
        val file = source("example/Other", "class Other { Object f(ItemEntity i) { return i.getOwner(); } }")
        val before = file.readText()
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(before, file.readText())
    }

    @Test fun keepsPartialOptionalCohortUntouched() {
        val file = source("com/crabmod/hotbath/mixin/alexsmobs/CapuchinTamingMixin",
            "class CapuchinTamingMixin { Object f(ItemEntity i) { return i.getOwner(); } }")
        val before = file.readText()
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "incomplete audited author source set")
        assertEquals(before, file.readText())
    }
}
