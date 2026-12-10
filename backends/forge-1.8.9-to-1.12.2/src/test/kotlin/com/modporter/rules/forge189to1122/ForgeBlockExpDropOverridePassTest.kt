package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeBlockExpDropOverridePassTest {
    @TempDir lateinit var dir: Path
    private val prefix = "package independent;\r\nimport net.minecraft.block.Block;\r\n" +
        "import net.minecraft.block.state.IBlockState;\r\nimport net.minecraft.util.BlockPos; // kept\r\n"
    private fun sample(body: String): String = prefix +
        "abstract class Sample extends Block {\r\n" +
        "@Override public int getExpDrop(net.minecraft.world.IBlockAccess world, BlockPos pos, int fortune) { $body }\r\n}\r\n"
    @Test fun exactOverrideMovesOnlySignatureAndImport() {
        val before = sample("int modporterBlockState = 2; return modporterBlockState;")
        val file = Files.writeString(dir.resolve("Sample.java"), before)
        val p = ForgeBlockExpDropOverridePass()
        assertEquals(2, p.analyze(dir).changes.size)
        assertEquals(before, Files.readString(file))
        assertEquals(2, p.apply(dir).changes.size)
        val aft = Files.readString(file)
        assertTrue(aft.contains("import net.minecraft.util.math.BlockPos; // kept\r\n"))
        assertTrue(aft.contains("IBlockState modporterBlockState1, net.minecraft.world.IBlockAccess world"))
        assertTrue(aft.contains("{ int modporterBlockState = 2; return modporterBlockState; }\r\n"))
        assertEquals(0, p.apply(dir).changes.size)
    }
    @Test fun observedContextHeld() {
        for (body in listOf("return pos.getX();", "return fortune;", "return get(world);")) held(sample(body))
    }
    @Test fun foreignOrShadowedTypeHeld() {
        held(sample("return 2;").replace("import net.minecraft.block.Block;", "import alternate.Block;"))
        held(sample("return 2;").replace("abstract class Sample extends Block {",
            "abstract class Sample extends Block { class IBlockState {}"))
    }
    @Test fun unknownCallOrEscapedOldPositionHeld() {
        held(sample("return 2;").replace("abstract class Sample extends Block {",
            "abstract class Sample extends Block { BlockPos stored;"))
        Files.writeString(dir.resolve("Calls.java"), "class Calls { int f() { return source.getExpDrop(world, pos, 0); } }\n")
        held(sample("return 2;"))
    }
    private fun held(content: String) {
        val p = Files.writeString(dir.resolve("Sample.java"), content)
        assertEquals(0, ForgeBlockExpDropOverridePass().apply(dir).changes.size)
        assertEquals(content, Files.readString(p))
    }
}
