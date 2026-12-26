package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyDatagenAndLootContracts
import com.modporter.core.transforms.structural.StructuralRefactorPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class LegacyDatagenAndLootContractsTest {
    @TempDir lateinit var project: Path

    @Test
    fun `inherited model selectors retain equal property reads but never guess a missing property`() {
        val pkg = project.resolve("src/main/java/sample").createDirectories()
        pkg.resolve("Models.java").writeText("""
            package sample;
            import net.neoforged.neoforge.client.model.generators.*;
            abstract class Models extends BlockStateProvider {}
        """.trimIndent())
        val src = """
            package sample;
            class Generator extends Models {
                void emit() {
                    horizontalBlock(block, state -> state.getValue(Furnace.LIT) ? active : idle);
                    directionalBlock(block, state -> state.getValue(CUSTOM) ? active : idle);
                    unrelated(block, state -> state.getValue(Furnace.LIT) ? active : idle);
                }
            }
        """.trimIndent()
        val file = pkg.resolve("Generator.java").apply { writeText(src) }
        val unrelated = pkg.resolve("Foreign.java").apply { writeText(src.replace("Generator extends Models", "Foreign")) }
        val local = pkg.resolve("Shadow.java").apply {
            writeText(src.replace("Generator", "Shadow").replace("void emit()", "void horizontalBlock(Object b, Object f) {} void emit()"))
        }
        val pass = StructuralRefactorPass()
        val planned = LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = true)
        assertEquals(src, file.readText())
        assertEquals(planned, LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = false))
        val text = file.readText()
        assertTrue("modporterModelProperty(state, Furnace.LIT)" in text, text)
        assertTrue("modporterModelProperty(state, CUSTOM)" in text)
        assertTrue("key.equals(candidate)" in text && "return state.getValue(key);" in text)
        assertTrue("unrelated(block, state -> state.getValue(Furnace.LIT)" in text)
        assertFalse("modporterModelProperty" in unrelated.readText())
        assertTrue("horizontalBlock(block, state -> state.getValue(Furnace.LIT)" in local.readText())
        assertTrue(LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = false).isEmpty())
    }

    @Test
    fun `light functions rebind equal property keys without guessing values or changing unrelated functions`() {
        val pkg = project.resolve("src/main/java/example").createDirectories()
        val text = """
            package example;
            import java.util.function.ToIntFunction;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.block.state.properties.BlockStateProperties;
            class Emitters {
                static ToIntFunction<BlockState> brightness(int light) {
                    return (s) -> { return s.getValue(BlockStateProperties.LIT) ? light : 0; };
                }
                static ToIntFunction<Other> other() {
                    return s -> s.getValue(BlockStateProperties.LIT) ? 10 : 1;
                }
            }
        """.trimIndent()
        val file = pkg.resolve("Emitters.java").apply { writeText(text) }
        val unrelated = pkg.resolve("Shadow.java").apply {
            writeText(text.replace("class Emitters", "class Shadow").replace("net.minecraft.world.level.block.state.BlockState;", "other.BlockState;"))
        }
        val pass = StructuralRefactorPass()
        LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = false)
        val out = file.readText()
        assertTrue("modporterModelProperty(s, BlockStateProperties.LIT) ? light : 0" in out, out)
        assertTrue("s.getValue(BlockStateProperties.LIT) ? 10 : 1" in out, out)
        assertTrue("key.equals(candidate)" in out && "return state.getValue(key);" in out)
        assertFalse("modporterModelProperty" in unrelated.readText())
        assertTrue(LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = false).isEmpty())
    }

    @Test
    fun `generalized datagen loot and serializer contracts apply across arbitrary mod packages`() {
        fun put(path: String, text: String) = project.resolve(path).also {
            it.parent.createDirectories()
            it.writeText(text)
        }
        fun java(path: String, text: String) = put("src/main/java/com/example/skyrealm/$path.java", text)
        val config = put("src/main/resources/skyrealm.mixins.json", """
            {"package":"com.example.skyrealm.mixin","mixins":["common.BlockLootAccessor"]}
        """.trimIndent())
        val data = java("data/SkyDataSetup", """
            package com.example.skyrealm.data;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            public class SkyDataSetup {
                public static void setup(GatherDataEvent event) {
                    DataGenerator generator = event.getGenerator();
                    PackOutput packOutput = generator.getPackOutput();
                    CompletableFuture<HolderLookup.Provider> lookupProvider = event.getLookupProvider();
                    generator.addProvider(event.includeServer(), new SkyRegistrySets(packOutput, lookupProvider));
                    generator.addProvider(event.includeServer(), new SkyRecipeData(packOutput, lookupProvider));
                }
            }
        """.trimIndent())
        java("data/SkyRegistrySets", """
            package com.example.skyrealm.data;
            import net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider;
            public class SkyRegistrySets extends DatapackBuiltinEntriesProvider {}
        """.trimIndent())
        val accessor = java("mixin/common/BlockLootAccessor", """
            package com.example.skyrealm.mixin.common;
            import net.minecraft.data.loot.BlockLootSubProvider;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(BlockLootSubProvider.class)
            public interface BlockLootAccessor {
                @Accessor("HAS_SILK_TOUCH")
                static LootItemCondition.Builder skyrealm${'$'}hasSilkTouch() { throw new AssertionError(); }
                @Accessor("HAS_SHEARS_OR_SILK_TOUCH")
                static LootItemCondition.Builder skyrealm${'$'}hasShearsOrSilkTouch() { throw new AssertionError(); }
            }
        """.trimIndent())
        val provider = java("data/providers/SkyBlockLootProvider", """
            package com.example.skyrealm.data.providers;
            import com.example.skyrealm.mixin.common.BlockLootAccessor;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            public class SkyBlockLootProvider extends CustomBlockLootSubProvider {
                LootItemCondition.Builder condition() { return BlockLootAccessor.skyrealm${'$'}hasSilkTouch(); }
                LootItemCondition.Builder shears() { return BlockLootAccessor.skyrealm${'$'}hasShearsOrSilkTouch(); }
            }
        """.trimIndent())
        java("recipe/SkyRecipeSerializers", """
            package com.example.skyrealm.recipe;
            import com.example.skyrealm.recipe.items.SkyRepairRecipe;
            import com.example.skyrealm.recipe.items.SkyEnchantRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class SkyRecipeSerializers {
                public static final DeferredHolder<RecipeSerializer<?>, SkyRepairRecipe.Serializer> REPAIRING = REGISTRY.register("repairing", SkyRepairRecipe.Serializer::new);
                public static final DeferredHolder<RecipeSerializer<?>, CustomCookingSerializer<SkyEnchantRecipe>> ENCHANTING = REGISTRY.register("enchanting", SkyEnchantRecipe.Serializer::new);
            }
        """.trimIndent())
        java("data/SkyRecipeProvider", """
            package com.example.skyrealm.data;
            import com.example.skyrealm.recipe.SkyRecipeSerializers;
            public class SkyRecipeProvider {
                void build() { repair(SkyRecipeSerializers.REPAIRING.get()); }
            }
        """.trimIndent())
        val repair = java("recipe/items/SkyRepairRecipe", """
            package com.example.skyrealm.recipe.items;
            import com.example.skyrealm.recipe.SkyRecipeSerializers;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class SkyRepairRecipe extends AbstractSkyCookingRecipe {
                public RecipeSerializer<?> getSerializer() { return SkyRecipeSerializers.ENCHANTING.get(); }
                public static class Serializer implements RecipeSerializer<SkyRepairRecipe> {}
            }
        """.trimIndent())
        java("mixin/common/ParamSetsAccessor", """
            package com.example.skyrealm.mixin.common;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(LootContextParamSets.class)
            public interface ParamSetsAccessor {
                @Invoker
                static Object callRegister(String name, Object consumer) { throw new AssertionError(); }
            }
        """.trimIndent())
        java("loot/SkyLootContexts", """
            package com.example.skyrealm.loot;
            import com.example.skyrealm.mixin.common.ParamSetsAccessor;
            public class SkyLootContexts {
                public static final Object STRIPPING = ParamSetsAccessor.callRegister("skyrealm:stripping", b -> {});
            }
        """.trimIndent())

        val pass = StructuralRefactorPass()
        val planned = LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = true)
        assertEquals(6, planned.size)
        assertFalse("getRegistryProvider" in data.readText())

        assertEquals(planned, LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = false))
        assertContains(data.readText(), "lookupProvider = generator.addProvider")
        assertContains(data.readText(), ".getRegistryProvider();")
        assertContains(accessor.readText(), """@org.spongepowered.asm.mixin.gen.Invoker("hasSilkTouch")""")
        assertContains(accessor.readText(), """@org.spongepowered.asm.mixin.gen.Invoker("hasShearsOrSilkTouch")""")
        assertContains(provider.readText(), "((BlockLootAccessor) (Object) this).skyrealm\$hasSilkTouch()")
        assertContains(repair.readText(), "SkyRecipeSerializers.REPAIRING.get();")
        assertContains(config.readText(), "ModPorterLegacyLootContextsMixin")
        val mixin = project.resolve("src/main/java/com/example/skyrealm/mixin/ModPorterLegacyLootContextsMixin.java")
        assertContains(mixin.readText(), "name.indexOf(':') >= 0")
        assertTrue(LegacyDatagenAndLootContracts.migrate(pass, project, dryRun = false).isEmpty())
    }
}
