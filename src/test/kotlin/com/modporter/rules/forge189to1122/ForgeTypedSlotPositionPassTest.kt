package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedSlotPositionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun movesOnlyAttributedQualifiedStockCoordinates() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.inventory.Slot;
            final class A extends Slot {
                private int xDisplayPosition = 33;
                A(){ super(null, 5, 7, 11); }
                static int probe(A s) {
                    s.xDisplayPosition++;
                    ((Slot) s).xDisplayPosition += 2;
                    int nativeY = s.yDisplayPosition++;
                    return s.xDisplayPosition + ((Slot) s).xDisplayPosition + nativeY;
                }
            }
        """.trimIndent()
        val file = source(root, before)
        val expected = before.replace("((Slot) s).xDisplayPosition","((Slot) s).xPos")
            .replace("s.yDisplayPosition","s.yPos")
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
            import net.minecraft.inventory.Slot;
            final class A extends Slot {
                private int xPos = 999;
                A(){ super(null, 5, 7, 11); }
                int probe() { return this.xDisplayPosition; }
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
            import net.minecraft.inventory.Slot;
            final class A extends Slot {
                A(){ super(null, 5, 7, 11); }
                int probe() { return this.yDisplayPosition + xDisplayPosition; }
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

    private fun setup(): Pair<ForgeTypedSlotPositionPass,Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val inputs = temp.resolve("route-inputs")
        Files.writeString(inputs,"${ForgeTypedSlotPositionPass.profile}\n$old\n$target\n")
        return ForgeTypedSlotPositionPass(inputs) to temp.resolve("project").toAbsolutePath()
    }

    private fun source(root: Path, text: String): Path = root.resolve("src/main/java/witness/A.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
}
