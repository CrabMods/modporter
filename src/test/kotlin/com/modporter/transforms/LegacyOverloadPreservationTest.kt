package com.modporter.transforms

import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class LegacyOverloadPreservationTest {
    @TempDir lateinit var root: Path

    @Test fun `a wider public plant overload survives alongside the actual override`() {
        val file = root.resolve("src/main/java/example").createDirectories().resolve("Flower.java")
        file.writeText("""
            package example;
            class Flower implements BonemealableBlock {
                public boolean isValidBonemealTarget(BlockGetter level, BlockPos p, BlockState state, boolean remote) {
                    return remote;
                }
                @Override public boolean isValidBonemealTarget(LevelReader level, BlockPos p, BlockState state, boolean client) {
                    return false;
                }
            }
            class Second implements BonemealableBlock {
                public boolean isValidBonemealTarget(BlockGetter level, BlockPos p, BlockState state, boolean remote) {
                    return true;
                }
            }
        """.trimIndent())
        val pass = TextReplacementPass(MappingDatabase.loadDefault())
        pass.apply(root)
        val text = file.readText()
        assertEquals(2, text.split("isValidBonemealTarget(LevelReader level, BlockPos p, BlockState state)").size - 1, text)
        assertContains(text.substringBefore("class Second"), "BlockGetter level, BlockPos p, BlockState state, boolean remote")
        assertContains(text, "return remote;")
        pass.apply(root)
        assertEquals(text, file.readText())
    }

    @Test fun `only absent container accessors are generated and custom bodies are retained`() {
        val dir = root.resolve("src/main/java/example").createDirectories()
        val getter = "public NonNullList<ItemStack> getItems() { auditRead(); return items; }"
        val setter = "public void setItems(NonNullList<ItemStack> next) { auditWrite(); this.items = next; }"
        val files = listOf(getter, setter, getter + "\n" + setter).mapIndexed { i, existing ->
            dir.resolve("Storage$i.java").apply {
                writeText("""
                    package example;
                    import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
                    import net.minecraft.core.NonNullList;
                    import net.minecraft.world.item.ItemStack;
                    class Storage$i extends BaseContainerBlockEntity {
                        private NonNullList<ItemStack> items;
                        $existing
                        public static void setItems(String label) {}
                    }
                """.trimIndent())
            }
        }
        val pass = StructuralRefactorPass()
        pass.apply(root)
        val once = files.map { it.readText() }
        for ((i, text) in once.withIndex()) {
            assertEquals(1, text.split("NonNullList<ItemStack> getItems()").size - 1, text)
            assertEquals(1, text.split("void setItems(NonNullList<ItemStack>").size - 1, text)
            assertEquals(i != 1, "auditRead();" in text)
            assertEquals(i != 0, "auditWrite();" in text)
            assertContains(text, "setItems(String label)")
        }
        pass.apply(root)
        assertEquals(once, files.map { it.readText() })
    }
}
