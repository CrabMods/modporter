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

class Forge1192HotBathRuntimeBindingsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192HotBathRuntimeBindings

    @Test fun leavesUnrelatedCreateMixinsAndPacketsAlone() {
        val file = dir.resolve("src/main/java/example/Create.java")
        file.parent.createDirectories()
        val text = "class Create { void mixin() { somebody.provideFluidToSpace(null,true); } }"
        file.writeText(text)
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(text, file.readText())
    }

    @Test fun leavesOtherLiquidBlockConstructorOwnersAlone() {
        val file = dir.resolve("src/main/java/example/ComputedLiquid.java")
        file.parent.createDirectories()
        val text = """
            package example;
            class ComputedLiquid extends LiquidBlock {
                ComputedLiquid(Supplier<? extends FlowingFluid> supplier, Properties properties) {
                    super(supplier.get(), properties);
                }
            }
        """.trimIndent()
        file.writeText(text)
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(text, file.readText())
    }

    @Test fun doesNotGuessPartialActualRuntimeResourceSets() {
        val file = dir.resolve("src/main/resources/hotbath.create.mixins.json")
        file.parent.createDirectories()
        val text = "{\"refmap\":\"hotbath.create.refmap.json\"}"
        file.writeText(text)
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "incomplete exact author source/resource set")
        assertEquals(text, file.readText())
    }
}
