package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedClientFieldUnionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun jointlyAttributesMultipleOwnersIncludingNestedReceiverAndUneditedHelper() {
        val (p, root) = fixture()
        val helper = unit(root, "Helper", "package ex; import net.minecraft.client.gui.GuiButton; class Helper { static GuiButton of(Object x){return null;} }")
        val a = unit(root, "A", """
            package ex;
            import net.minecraft.client.Minecraft;
            import net.minecraft.inventory.Slot;
            final class A {
                static int use(Minecraft m, Slot s) { return Helper.of(m.theWorld).xPosition + s.xDisplayPosition; }
            }
        """.trimIndent())
        val b = unit(root, "B", """
            package ex;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            final class B {
                private int yPosition;
                Object player(Minecraft m) { return m.thePlayer; }
                int use(GuiButton b) { return yPosition + b.yPosition; }
            }
        """.trimIndent())
        val before = listOf(a, b, helper).associateWith { Files.readString(it) }
        val proposal = p.analyze(root)
        assertEquals(0, proposal.errorCount, proposal.toString())
        assertEquals(2, proposal.changeCount)
        assertEquals(5, proposal.acceptedMatches.size)
        assertEquals(0, p.apply(root).changeCount)
        assertEquals(1, p.apply(root).errorCount)
        assertEquals(before, before.keys.associateWith { Files.readString(it) })
    }

    @Test fun holdsUnannotatedLegacyCallbackDespiteOtherEligibleFields() {
        val (p, root) = fixture()
        val before = """
            package ex;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            class A extends GuiButton {
                A() { super(0, 0, 0, ""); }
                public void drawButton(Minecraft m, int x, int y) {
                    if (m.theWorld != null) this.xPosition = x;
                }
            }
        """.trimIndent()
        val a = unit(root, "A", before)
        val proposal = p.analyze(root)
        assertEquals(0, proposal.changeCount, proposal.toString())
        assertEquals(0, proposal.acceptedMatches.size)
        assertEquals(1, proposal.refusals.size)
        assertEquals(before, Files.readString(a))
    }

    @Test fun holdsWhenTargetCannotAttributeAnUnchangedOldCall() {
        val (p, root) = fixture()
        val before = """
            package ex;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            class A {
                void use(Minecraft m, GuiButton b) {
                    if (m.theWorld != null) b.drawButton(m, b.xPosition, 0);
                }
            }
        """.trimIndent()
        val a = unit(root, "A", before)
        val proposal = p.analyze(root)
        assertEquals(0, proposal.changeCount)
        assertTrue(proposal.errors.any { "target javac attribution rejected" in it }, proposal.toString())
        assertEquals(before, Files.readString(a))
    }

    private fun fixture(): Pair<ForgeTypedClientFieldUnionPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named client SDKs not configured")
        val input = temp.resolve("rule-input")
        Files.writeString(input, "${ForgeTypedClientFieldUnionPass.profile}\n$old\n$target\n")
        return ForgeTypedClientFieldUnionPass(input) to temp.resolve("tree").toAbsolutePath()
    }

    private fun unit(root: Path, name: String, source: String): Path =
        root.resolve("src/main/java/ex/$name.java").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, source)
        }
}
