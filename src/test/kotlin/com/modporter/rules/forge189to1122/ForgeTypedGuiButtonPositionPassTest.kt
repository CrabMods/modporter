package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedGuiButtonPositionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun movesOnlyAttributedQualifiedStockCoordinates() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.client.gui.GuiButton;
            final class A extends GuiButton {
                private int xPosition = 33;
                A(){ super(5, 7, 11, "test"); }
                static int probe(A s) {
                    s.xPosition++;
                    ((GuiButton) s).xPosition += 2;
                    int nativeY = s.yPosition++;
                    return s.xPosition + ((GuiButton) s).xPosition + nativeY;
                }
            }
        """.trimIndent()
        val file = source(root, before)
        val expected = before.replace("((GuiButton) s).xPosition","((GuiButton) s).x")
            .replace("s.yPosition","s.y")
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(3, result.acceptedMatches.size)
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun rejectsTargetShadowThatWouldOtherwiseCompile() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.client.gui.GuiButton;
            final class A extends GuiButton {
                private int x = 999;
                A(){ super(5, 7, 11, "test"); }
                int probe() { return this.xPosition; }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(1, result.refusals.size, result.toString())
        assertEquals(6, result.refusals.single().line)
        assertTrue("does not match target stock owner/descriptor" in result.refusals.single().reason)
        assertEquals(0, result.changeCount)
        assertEquals(before, Files.readString(file))
    }

    @Test fun holdsBareNativeInheritedFieldWithoutChangingEligibleNeighbour() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.client.gui.GuiButton;
            final class A extends GuiButton {
                A(){ super(5, 7, 11, "test"); }
                int probe() { return this.yPosition + xPosition; }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(1, result.refusals.size)
        assertEquals(5, result.refusals.single().line)
        assertTrue("requires an explicit instance receiver" in result.refusals.single().reason)
        assertEquals(0, result.changeCount)
        assertEquals(before, Files.readString(file))
    }

    @Test fun holdsStaleRenderOverrideEvenWithoutOverrideAnnotation() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            final class A extends GuiButton {
                A(){ super(5, 7, 11, "test"); }
                public void drawButton(Minecraft mc, int mx, int my) {}
                int probe() { return this.xPosition; }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(1, result.refusals.size, result.toString())
        assertEquals(6, result.refusals.single().line)
        assertTrue("drawButton requires its separate callback migration" in result.refusals.single().reason)
        assertEquals(before, Files.readString(file))
    }

    private fun setup(): Pair<ForgeTypedGuiButtonPositionPass,Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val inputs = temp.resolve("route-inputs")
        Files.writeString(inputs,"${ForgeTypedGuiButtonPositionPass.profile}\n$old\n$target\n")
        return ForgeTypedGuiButtonPositionPass(inputs) to temp.resolve("project").toAbsolutePath()
    }

    private fun source(root: Path, text: String): Path = root.resolve("src/main/java/witness/A.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
}
