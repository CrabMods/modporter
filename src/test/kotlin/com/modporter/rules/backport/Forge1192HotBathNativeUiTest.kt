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

class Forge1192HotBathNativeUiTest {
    @TempDir lateinit var root: Path
    private val rule = Forge1192ScreenWidgets

    private fun put(name: String, source: String) = root.resolve("src/main/java/$name.java").also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    @Test fun doesNotGuessUnrelatedScreenAndTooltipOwners() {
        val file = put("example/Screen", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            class Screen { void render(GuiGraphics g) { g.drawCenteredString(null,null,0,0,0); } }
        """)
        val before = file.readText()
        val result = rule.apply(root)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(before, file.readText())
    }

    @Test fun refusesPartialAuthoredComponentWithoutWritingAnything() {
        val file = put("com/crabmod/hotbath/client/HotBathSettingsScreen",
            "package com.crabmod.hotbath.client; class HotBathSettingsScreen {}")
        val before = file.readText()
        val result = rule.apply(root)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "incomplete author file set")
        assertEquals(before, file.readText())
    }

    @Test fun exactPathAloneNeverAuthorizesConversion() {
        val files = listOf(
            put("com/crabmod/hotbath/client/HotBathSettingsScreen", "class HotBathSettingsScreen {}"),
            put("com/crabmod/hotbath/compat/LSOClientHandler", "class LSOClientHandler {}"),
            put("com/crabmod/hotbath/compat/ToughAsNailsClientHandler", "class ToughAsNailsClientHandler {}"),
        )
        val before = files.map { it.readText() }
        val result = rule.analyze(root)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "mixed or changed author source")
        assertEquals(result, rule.apply(root))
        assertEquals(before, files.map { it.readText() })
    }
}
