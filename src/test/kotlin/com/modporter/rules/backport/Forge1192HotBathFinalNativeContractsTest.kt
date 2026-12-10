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

class Forge1192HotBathFinalNativeContractsTest {
    @TempDir lateinit var root: Path
    private val rule = Forge1192HotBathFinalNativeContracts

    private fun put(path: String, content: String) = root.resolve("src/main/java/$path.java").also {
        it.parent.createDirectories()
        it.writeText(content)
    }

    @Test fun leavesUnprovedCommandSuppliersAndFallbacksUnchanged() {
        val file = put("example/Unrelated",
            "class Unrelated { void f(C source) { source.sendSuccess(() -> sideEffect(), true); } }")
        val before = file.readText()
        val result = rule.apply(root)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(before, file.readText())
    }

    @Test fun refusesMissingAuthorScopeBeforeWritingFallbackClass() {
        val file = put("com/crabmod/hotbath/custom_fluid/DynamicFluidType",
            "class DynamicFluidType { Object name(){ return Component.translatableWithFallback(null,null); } }")
        val before = file.readText()
        val result = rule.apply(root)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "incomplete exact author source set")
        assertEquals(before, file.readText())
        assertTrue(!root.resolve("src/main/java/com/crabmod/hotbath/custom_fluid/KeyedBathTranslation.java").toFile().exists())
    }
}
