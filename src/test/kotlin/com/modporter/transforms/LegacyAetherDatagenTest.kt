package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyAetherDatagen
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class LegacyAetherDatagenTest {
    @TempDir lateinit var project: Path

    @Test fun `Aether datagen uses registered biomes loot predicates and repair serializer`() {
        fun put(path: String, text: String) = project.resolve(path).also {
            it.parent.createDirectories()
            it.writeText(text)
        }
        fun java(path: String, text: String) = put("src/main/java/com/aetherteam/aether/$path.java", text)
        val config = put("src/main/resources/aether.mixins.json", """
            {"package":"com.aetherteam.aether.mixin.mixins","mixins":["common.accessor.BlockLootAccessor"]}
        """.trimIndent())
        val data = java("data/AetherData",
            "generator.addProvider(event.includeServer(), new AetherRegistrySets(packOutput, lookupProvider));")
        java("data/generators/AetherRegistrySets", "class AetherRegistrySets extends DatapackBuiltinEntriesProvider {}")
        val accessor = java("mixin/mixins/common/accessor/BlockLootAccessor", """
            @Accessor("HAS_SILK_TOUCH")
            static LootItemCondition.Builder aether${'$'}hasSilkTouch() { throw new AssertionError(); }
            @Accessor("HAS_SHEARS_OR_SILK_TOUCH")
            static LootItemCondition.Builder aether${'$'}hasShearsOrSilkTouch() { throw new AssertionError(); }
        """.trimIndent())
        val provider = java("data/providers/AetherBlockLootSubProvider", """
            class AetherBlockLootSubProvider extends NitrogenBlockLootSubProvider {
                Builder condition() { return BlockLootAccessor.aether${'$'}hasSilkTouch(); }
                Builder shears() { return BlockLootAccessor.aether${'$'}hasShearsOrSilkTouch(); }
            }
        """.trimIndent())
        java("recipe/AetherRecipeSerializers", "RECIPE_SERIALIZERS.register(\"repairing\", AltarRepairRecipe.Serializer::new);")
        java("data/providers/AetherRecipeProvider", "repair(AetherRecipeSerializers.REPAIRING.get());")
        val repair = java("recipe/recipes/item/AltarRepairRecipe",
            "RecipeSerializer<?> getSerializer() { return AetherRecipeSerializers.ENCHANTING.get(); }")
        java("loot/AetherLootContexts", """LootContextParamSetsAccessor.callRegister("aether:stripping", builder -> {});""")

        val planned = LegacyAetherDatagen.migrate(project, dryRun = true)
        assertEquals(6, planned.size)
        assertFalse("getRegistryProvider" in data.readText())

        assertEquals(planned, LegacyAetherDatagen.migrate(project, dryRun = false))
        assertContains(data.readText(), "lookupProvider = generator.addProvider")
        assertContains(data.readText(), ".getRegistryProvider();")
        assertContains(accessor.readText(), """@org.spongepowered.asm.mixin.gen.Invoker("hasSilkTouch")""")
        assertContains(accessor.readText(), """@org.spongepowered.asm.mixin.gen.Invoker("hasShearsOrSilkTouch")""")
        assertContains(provider.readText(), "((BlockLootAccessor) (Object) this).aether\$hasSilkTouch()")
        assertContains(repair.readText(), "AetherRecipeSerializers.REPAIRING.get();")
        assertContains(config.readText(), "ModPorterLegacyAetherLootContextsMixin")
        val mixin = project.resolve("src/main/java/com/aetherteam/aether/mixin/mixins/ModPorterLegacyAetherLootContextsMixin.java")
        assertContains(mixin.readText(), """name.equals("aether:stripping")""")
        assertTrue(LegacyAetherDatagen.migrate(project, dryRun = false).isEmpty())
    }
}
