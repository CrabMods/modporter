// SPDX-License-Identifier: Apache-2.0
package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.core.transforms.structural.LegacyItemStrings
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class LegacyItemStringsPipelineTest {
    @TempDir lateinit var root: Path
    private fun put(path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    @Test fun `complete source stages bind registry Item strings after declaration normalization and admit only reviewed inspection`() {
        put("build.gradle", "plugins {\n    id 'net.minecraftforge.gradle' version '[6.0,6.2)'\n}\n")
        put("gradle.properties", "mod_id=example\nminecraft_version=1.20.1\nforge_version=47.2.20\nmod_version=1.0\n")
        put("src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class ModItems {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "example");
                public static final RegistryObject<Item> WIDGET = ITEMS.register("widget", () -> new Item(new Item.Properties()));
            }
        """)
        val names = put("src/main/java/example/Names.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.ItemLike;
            public class Names {
                public static ResourceLocation registered() { return new ResourceLocation("example", ModItems.WIDGET.get().toString()); }
                public static ResourceLocation union(ItemLike item) { return new ResourceLocation("example", item + "_puring"); }
            }
        """)
        val before = names.readText()
        val plan = StructuralRefactorPass().analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.joinToString("\n"))
        assertTrue(plan.changes.any { it.ruleId == LegacyItemStrings.RULE_ID })
        assertEquals(before, names.readText())

        val mappings = MappingDatabase.loadDefault()
        for (result in listOf(TextReplacementPass(mappings).apply(root), AstTransformPass(mappings).apply(root), StructuralRefactorPass().apply(root))) {
            assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
            assertTrue(result.skipped.isEmpty(), result.skipped.joinToString("\n"))
        }
        val output = names.readText()
        assertContains(output, "LegacyItemStrings.string(ModItems.WIDGET.get())")
        assertContains(output, "LegacyItemStrings.concat(item)")
        assertFalse(output.contains("WIDGET.get().toString()"))
        val build = BuildSystemPass().analyze(root)
        assertTrue(build.errors.isEmpty(), build.errors.joinToString("\n"))
        val replay = StructuralRefactorPass().apply(root)
        assertTrue(replay.errors.isEmpty(), replay.errors.joinToString("\n"))
        assertTrue(replay.changes.none { it.ruleId == LegacyItemStrings.RULE_ID })
    }
}
