package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192SpecialRecipeConsumersTest {
    @TempDir lateinit var root: Path
    private val folder get() = root.resolve("src/main/java/family").createDirectories()
    private val declaration get() = folder.resolve("DyeSet.java")
    private val leaf get() = folder.resolve("Sets.java")
    private val collector get() = folder.resolve("Register.java")

    private val owner = """
        package family;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraft.world.item.crafting.CraftingBookCategory;
        import net.minecraft.world.item.crafting.CustomRecipe;
        import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
        import net.minecraft.world.item.crafting.RecipeSerializer;
        import net.minecraft.world.level.Level;

        final class DyeSet extends CustomRecipe {
            static final SimpleCraftingRecipeSerializer<DyeSet> ID = new SimpleCraftingRecipeSerializer<>(DyeSet::new);
            DyeSet(ResourceLocation name, CraftingBookCategory category) {
                super(name, category);
            }
            @Override public boolean matches(CraftingContainer input, Level world) {
                return input != null && world != null;
            }
            @Override public ItemStack assemble(CraftingContainer input, RegistryAccess registries) {
                return new ItemStack(Items.PAPER, 2);
            }
            @Override public boolean canCraftInDimensions(int width, int height) { return width * height >= 2; }
            @Override public RecipeSerializer<?> getSerializer() { return ID; }
        }
    """.trimIndent()
    private val provider = """
        package family;
        import java.util.function.Consumer;
        import net.minecraft.data.PackOutput;
        import net.minecraft.data.recipes.FinishedRecipe;
        import net.minecraft.data.recipes.RecipeProvider;
        import net.minecraft.data.recipes.SpecialRecipeBuilder;
        import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;

        final class Sets extends RecipeProvider {
            Sets(PackOutput output) { super(output); }

            @Override
            protected void buildRecipes(Consumer<FinishedRecipe> consumer) {
                addRecipe(consumer, DyeSet.ID);
            }

            private void addRecipe(Consumer<FinishedRecipe> sink, SimpleCraftingRecipeSerializer<?> serializer) {
                SpecialRecipeBuilder.special(serializer).save(sink, "example:dynamic/dye_set");
            }
        }
    """.trimIndent()
    private val launcher = """
        package family;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Register {
            static void gather(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput output = gen.getPackOutput();
                if (event.includeServer()) gen.addProvider(true, new Sets(output));
            }
        }
    """.trimIndent()

    private fun install(source: String = owner, data: String = provider, event: String = launcher) {
        declaration.writeText(source)
        leaf.writeText(data)
        collector.writeText(event)
    }

    @Test fun bindsOnlyTheActualSerializerAndNativeEventFromOneCompletePlan() {
        install()
        val originals = Forge1192DatagenSourcePass.readSources(root)
        val first = Forge1192CustomRecipes.analyze(root)
        assertEquals(0, first.errorCount, first.toString())
        assertEquals(5, first.changes.size)
        assertEquals(originals, Forge1192DatagenSourcePass.readSources(root))
        val gate = Forge1192DataProviders.analyze(root, listOf(first))
        assertTrue(gate.changes.isEmpty() && gate.errorCount == 0, gate.toString())
        val madeUp = first.copy(changes = first.changes.map { it.copy(after = it.after + " ") })
        assertTrue(Forge1192DataProviders.analyze(root, listOf(madeUp)).errorCount > 0)
        assertEquals(first, Forge1192CustomRecipes.apply(root))
        val post = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(Forge1192DatagenSourcePass.project(root, originals, listOf(first)), post)
        assertTrue(Forge1192DataProviders.apply(root).changes.isEmpty())
        assertTrue(Forge1192CustomRecipes.apply(root).changes.isEmpty())
        assertContains(declaration.readText(), "new SimpleRecipeSerializer<>(DyeSet::new)")
        assertContains(declaration.readText(), "return new ItemStack(Items.PAPER, 2);")
        assertContains(leaf.readText(), "addRecipe(consumer, DyeSet.ID);")
        assertContains(leaf.readText(), "SimpleRecipeSerializer<?> serializer")
        assertContains(leaf.readText(), "SpecialRecipeBuilder.special(serializer).save(modporterSpecial(sink)")
        assertContains(leaf.readText(), """data.addProperty("category", "misc");""")
        assertContains(collector.readText(), "new Sets(gen)")
        for (text in post.values) for (token in listOf("Class.forName", "java.lang.reflect", "org.modporter.runtime",
                "PackOutput", "SimpleCraftingRecipeSerializer", "CraftingBookCategory"))
            assertFalse(token in text)
    }

    @Test fun noPartialConstructorOrProviderWhenAnyObservedContractIsOpen() {
        val sources = listOf(
            owner.replace("return ID;", "return Other.ID;"),
            owner.replace("static final", "static"),
            owner.replace("return input !=", "audit(super.category()); return input !="),
            owner.replace("return input !=", "audit(this::category); return input !="),
            owner.replace("return input !=", "audit(assemble(input, null)); return input !="),
            owner.replace("final class", "public final class"),
            owner.replace("return new ItemStack", "audit(registries); return new ItemStack"))
        val providers = listOf(
            provider.replace("final class", "class"),
            provider.replace("private void", "public void"),
            provider.replace("DyeSet.ID", "DyeSet.OTHER"),
            provider.replace("DyeSet.ID", "replacement()"),
            provider.replace("example:dynamic/dye_set", "example:../escape"),
            provider.replace("net.minecraft.data.recipes.SpecialRecipeBuilder", "foreign.SpecialRecipeBuilder"),
            provider.replace("SpecialRecipeBuilder.special(serializer)", "SpecialRecipeBuilder.special(other)"),
            provider.replace(".save(sink,", ".save(this::observe,"),
            provider.replace("addRecipe(consumer, DyeSet.ID);", "addRecipe(consumer, DyeSet.ID); addRecipe(consumer, DyeSet.ID);"))
        val events = listOf(launcher.replace("includeServer()", "includeClient()"),
            launcher.replace("if (event", "gen = event.getGenerator(); if (event"))
        for ((src, data, event) in sources.map { Triple(it, provider, launcher) } +
            providers.map { Triple(owner, it, launcher) } + events.map { Triple(owner, provider, it) }) {
            install(src, data, event)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val result = Forge1192CustomRecipes.apply(root)
            assertTrue(result.errorCount > 0 && result.changes.isEmpty(), "$src\n$data\n$event\n$result")
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        }
    }

    @Test fun noUnreviewedAdditionalWriterOrAlias() {
        install()
        folder.resolve("Other.java").writeText("package family; class Other { Object escaped = DyeSet.ID; }")
        val before = Forge1192DatagenSourcePass.readSources(root)
        val result = Forge1192CustomRecipes.apply(root)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun retainsTheExactNativeSerializerRegistrationButRejectsTheWrongRegistry() {
        install()
        val source = """
            package family;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;

            public final class Recipes {
                @SubscribeEvent
                public static void add(RegisterEvent event) {
                    event.register(ForgeRegistries.Keys.RECIPE_SERIALIZERS, helper -> {
                        helper.register("dye_set", DyeSet.ID);
                    });
                }
            }
        """.trimIndent()
        val registry = folder.resolve("Recipes.java")
        registry.writeText(source.replace("Keys.RECIPE_SERIALIZERS", "Keys.ITEMS"))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val invalid = Forge1192CustomRecipes.apply(root)
        assertTrue(invalid.errorCount > 0 && invalid.changes.isEmpty())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        registry.writeText(source)
        val verified = Forge1192CustomRecipes.apply(root)
        assertEquals(5, verified.changes.size, verified.toString())
        assertEquals(source, registry.readText())
    }
}
