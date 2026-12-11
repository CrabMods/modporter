package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedEntityWorldFieldPassTest {
    @TempDir lateinit var temp: Path

    @Test fun movesOnlyAttributedQualifiedNativeReference() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            abstract class A extends Entity {
                private World worldObj;
                A(World w){ super(w); }
                static World probe(A s, World w) {
                    s.worldObj = w;
                    ((Entity) s).worldObj = w;
                    return ((Entity) s).worldObj;
                }
            }
        """.trimIndent()
        val file = source(root, before)
        val expected = before.replace("((Entity) s).worldObj","((Entity) s).world")
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(2, result.acceptedMatches.size)
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun rejectsTargetShadowThatWouldOtherwiseCompile() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            abstract class A extends Entity {
                private World world;
                A(World w){ super(w); }
                World probe() { return this.worldObj; }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(1, result.refusals.size, result.toString())
        assertEquals(7, result.refusals.single().line)
        assertTrue("does not match target stock owner/descriptor" in result.refusals.single().reason)
        assertEquals(0, result.changeCount)
        assertEquals(before, Files.readString(file))
    }

    @Test fun holdsBareNativeInheritedFieldWithoutChangingEligibleNeighbour() {
        val (pass, root) = setup()
        val before = """
            package witness;
            import net.minecraft.entity.Entity;
            import net.minecraft.world.World;
            abstract class A extends Entity {
                A(World w){ super(w); }
                World probe(World w) { this.worldObj = w; return worldObj; }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(1, result.refusals.size)
        assertEquals(6, result.refusals.single().line)
        assertTrue("requires an explicit instance receiver" in result.refusals.single().reason)
        assertEquals(0, result.changeCount)
        assertEquals(before, Files.readString(file))
    }

    private fun setup(): Pair<ForgeTypedEntityWorldFieldPass,Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val inputs = temp.resolve("route-inputs")
        Files.writeString(inputs,"${ForgeTypedEntityWorldFieldPass.profile}\n$old\n$target\n")
        return ForgeTypedEntityWorldFieldPass(inputs) to temp.resolve("project").toAbsolutePath()
    }

    private fun source(root: Path, text: String): Path = root.resolve("src/main/java/witness/A.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
}
