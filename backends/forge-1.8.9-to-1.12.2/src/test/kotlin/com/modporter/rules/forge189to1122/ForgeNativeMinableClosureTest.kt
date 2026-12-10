package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeNativeMinableClosureTest {
    @TempDir lateinit var dir: Path
    private val stock = """
        package sample;
        import java.util.Random;
        import net.minecraft.block.Block;
        import net.minecraft.block.state.pattern.BlockHelper;
        import net.minecraft.init.Blocks;
        import net.minecraft.util.BlockPos;
        import net.minecraft.world.World;
        import net.minecraft.world.gen.feature.WorldGenMinable;
        class OreGenerator {
            void mine(Block newOre, World w, Random r) {
                int x = r.nextInt(16);
                int z = r.nextInt(16);
                WorldGenMinable g = new WorldGenMinable(newOre.getDefaultState(), 8, BlockHelper.forBlock(Blocks.NETHERRACK));
                g.generate(w, r, new BlockPos(x, 62, z));
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    @Test fun exactScopeMovesOnlyOwnersAndKeepsAllBytesElsewhere() {
        val f = Files.writeString(dir.resolve("OreGenerator.java"), stock)
        val p = ForgeNativeMinableClosurePass()
        assertEquals(3, p.analyze(dir).changes.size)
        assertEquals(stock,Files.readString(f))
        assertEquals(3, p.apply(dir).changes.size)
        assertEquals(stock.replace("BlockHelper", "BlockMatcher")
            .replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos"),Files.readString(f))
        assertTrue(p.apply(dir).changes.isEmpty())
    }

    @Test fun freshTypedBlockFormalAlsoWorks() {
        val src = stock.replace("Block newOre, World", "Block newOre, Block naturalBlock, World")
            .replace("Blocks.NETHERRACK","naturalBlock")
        val f = Files.writeString(dir.resolve("OreGenerator.java"),src)
        assertEquals(3,ForgeNativeMinableClosurePass().apply(dir).changes.size)
        assertTrue(Files.readString(f).contains("BlockMatcher.forBlock(naturalBlock)"))
    }

    @Test fun unrelatedAndEscapingGeneratorAreNotGuessed() {
        val p = ForgeNativeMinableClosurePass()
        for (variant in listOf(stock.replace("net.minecraft.world.gen.feature.WorldGenMinable","foreign.WorldGenMinable"),
             stock.replace("g.generate(w, r,","handler(g); g.generate(w, r,"),
             stock.replace("class OreGenerator {", "class OreGenerator { static class BlockPos {}"))) {
            val f = Files.writeString(dir.resolve("OreGenerator.java"),variant)
            assertTrue(p.apply(dir).changes.isEmpty())
            assertEquals(variant,Files.readString(f))
        }
    }

    @Test fun independentlyHoldsUnprovedCoordinateAndForeignMatcher() {
        val p = ForgeNativeMinableClosurePass()
        val coords = stock.replace("new BlockPos(x, 62, z)","new BlockPos(x, 62.5D, z)")
        val f = Files.writeString(dir.resolve("OreGenerator.java"),coords)
        assertEquals(2,p.apply(dir).changes.size)
        assertTrue(Files.readString(f).contains("import net.minecraft.util.BlockPos;"))
        val matcher = stock.replace("net.minecraft.block.state.pattern.BlockHelper","foreign.BlockHelper")
        Files.writeString(f,matcher)
        assertEquals(1,p.apply(dir).changes.size)
        assertTrue(Files.readString(f).contains("import foreign.BlockHelper;"))
    }
    @Test fun changedRegularFileAfterSnapshotIsNotOverwritten() {
        val path = Files.writeString(dir.resolve("OreGenerator.java"), stock)
        val editor = stock.replace("(), 8,", "(), 9,")
        assertTrue(editor != stock && editor.toByteArray().size == stock.toByteArray().size)
        val pass = ForgeNativeMinableClosurePass { p ->
            assertEquals(path, p)
            Files.writeString(p, editor)
        }
        assertTrue(pass.analyze(dir).changes.isNotEmpty())
        val actual = pass.apply(dir)
        assertTrue(actual.changes.isEmpty() && actual.errors.isNotEmpty())
        assertTrue(actual.errors.any { it.contains("Source bytes changed since analysis") })
        assertTrue(Files.readAllBytes(path).contentEquals(editor.toByteArray()))
    }
    @Test fun replacementSymlinkAfterSnapshotIsNotFollowedOrReplaced() {
        val path = Files.writeString(dir.resolve("OreGenerator.java"), stock)
        val outside = Files.writeString(dir.resolve("sentinel.txt"), stock)
        val pass = ForgeNativeMinableClosurePass { p ->
            assertEquals(path, p)
            Files.delete(p)
            Files.createSymbolicLink(p, outside.fileName)
        }
        assertTrue(pass.analyze(dir).changes.isNotEmpty())
        val actual = pass.apply(dir)
        assertTrue(actual.changes.isEmpty() && actual.errors.isNotEmpty())
        assertTrue(Files.isSymbolicLink(path))
        assertEquals(outside.fileName, Files.readSymbolicLink(path))
        assertTrue(Files.readAllBytes(outside).contentEquals(stock.toByteArray()))
    }
    @Test fun replacementRegularInodeEvenWithSameBytesIsNotOverwritten() {
        val path = Files.writeString(dir.resolve("OreGenerator.java"), stock)
        val replacement = Files.writeString(dir.resolve("same-bytes.txt"), stock)
        val pass = ForgeNativeMinableClosurePass { p ->
            Files.move(replacement, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        assertTrue(pass.analyze(dir).changes.isNotEmpty())
        val actual = pass.apply(dir)
        assertTrue(actual.changes.isEmpty() && actual.errors.isNotEmpty())
        assertTrue(actual.errors.any { it.contains("identity changed") })
        assertEquals(stock, Files.readString(path))
    }
}
