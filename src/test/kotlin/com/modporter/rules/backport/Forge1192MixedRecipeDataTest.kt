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

/** The item belongs to INGREDIENTS but the recipe is REDSTONE. A recipe
 * category guessed from the old creative tab would be silently incorrect. */
class Forge1192MixedRecipeDataTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java")
    private val items get() = java.resolve("garden/parts/Seeds.java")
    private val data get() = java.resolve("garden/book/Plans.java")
    private val entry get() = java.resolve("garden/Leaflet.java")
    private val event get() = java.resolve("garden/book/Transfer.java")
    private val recipe get() = java.resolve("garden/craft/Fold.java")
    private val original = mapOf(
        "garden/Leaflet.java" to """
            package garden;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import garden.parts.Seeds;

            @Mod(Leaflet.ID)
            public final class Leaflet {
                public static final String ID = "fernbook";

                public Leaflet() {
                    Seeds.PLANTS.register(FMLJavaModLoadingContext.get().getModEventBus());
                }

                public static ResourceLocation key(String path) {
                    return new ResourceLocation(ID, path);
                }
            }
        """.trimIndent(),
        "garden/parts/Seeds.java" to """
            package garden.parts;
            import garden.Leaflet;
            import garden.craft.Fold;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            import net.minecraftforge.registries.RegistryObject;

            @Mod.EventBusSubscriber(modid = Leaflet.ID, bus = Mod.EventBusSubscriber.Bus.MOD)
            public final class Seeds {
                public static final DeferredRegister<Item> PLANTS = DeferredRegister.create(ForgeRegistries.ITEMS, Leaflet.ID);
                public static final RegistryObject<Item> CARD = PLANTS.register("paper/card", () -> new Item(new Item.Properties()));

                @SubscribeEvent
                public static void tabs(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) event.accept(CARD);
                }

                @SubscribeEvent
                public static void recipes(RegisterEvent event) {
                    event.register(ForgeRegistries.Keys.RECIPE_SERIALIZERS, r -> r.register("paper_fold", Fold.FACTORY));
                }
            }
        """.trimIndent(),
        "garden/craft/Fold.java" to """
            package garden.craft;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.CustomRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            import net.minecraft.world.level.Level;

            public final class Fold extends CustomRecipe {
                public static final SimpleCraftingRecipeSerializer<Fold> FACTORY = new SimpleCraftingRecipeSerializer<>(Fold::new);
                public Fold(ResourceLocation id, CraftingBookCategory type) { super(id, type); }
                @Override public boolean matches(CraftingContainer table, Level level) { return !table.getItem(0).isEmpty(); }
                @Override public ItemStack assemble(CraftingContainer table, RegistryAccess reg) { return table.getItem(0).copy(); }
                @Override public boolean canCraftInDimensions(int w, int h) { return w * h >= 2; }
                @Override public RecipeSerializer<?> getSerializer() { return FACTORY; }
            }
        """.trimIndent(),
        "garden/book/Check.java" to """
            package garden.book;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.world.item.Items;
            final class Check {
                static final ItemPredicate PAPER = ItemPredicate.Builder.item().of(Items.PAPER).build();
            }
        """.trimIndent(),
        "garden/book/Plans.java" to """
            package garden.book;
            import garden.Leaflet;
            import garden.craft.Fold;
            import garden.parts.Seeds;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.FinishedRecipe;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.data.recipes.ShapedRecipeBuilder;
            import net.minecraft.data.recipes.SpecialRecipeBuilder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            import net.minecraft.world.level.ItemLike;
            import net.minecraftforge.registries.ForgeRegistries;
            import java.util.function.Consumer;

            public final class Plans extends RecipeProvider {
                public Plans(PackOutput output) { super(output); }

                @Override
                protected void buildRecipes(Consumer<FinishedRecipe> sink) {
                    layout(sink, Seeds.CARD.get());
                    variable(sink, Fold.FACTORY);
                }

                private void layout(Consumer<FinishedRecipe> target, ItemLike thing) {
                    ShapedRecipeBuilder.shaped(RecipeCategory.REDSTONE, thing)
                            .define('#', Items.PAPER)
                            .pattern("##")
                            .unlockedBy("has_paper", inventoryTrigger(Check.PAPER))
                            .save(target);
                }

                private void variable(Consumer<FinishedRecipe> target, SimpleCraftingRecipeSerializer<?> kind) {
                    ResourceLocation key = ForgeRegistries.RECIPE_SERIALIZERS.getKey(kind);
                    SpecialRecipeBuilder.special(kind).save(target, Leaflet.key("fold/" + key.getPath()).toString());
                }
            }
        """.trimIndent(),
        "garden/book/Transfer.java" to """
            package garden.book;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.data.event.GatherDataEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;

            @Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD)
            public final class Transfer {
                @SubscribeEvent
                public static void mainData(GatherDataEvent event) {
                    DataGenerator gen = event.getGenerator();
                    PackOutput output = gen.getPackOutput();
                    if (event.includeServer()) {
                        gen.addProvider(true, new Plans(output));
                    }
                }
            }
        """.trimIndent()
    )

    private fun install() {
        for ((path, text) in original) {
            val file = java.resolve(path)
            file.parent.createDirectories()
            file.writeText(text)
        }
    }

    private fun ready() {
        install()
        assertEquals(2, Forge1192CreativeTabMembership.apply(root).changes.size)
    }

    private fun held(reason: String) {
        val before = Forge1192DatagenSourcePass.readSources(root)
        val appraisal = Forge1192CustomRecipes.analyze(root)
        assertTrue(appraisal.errorCount > 0 && appraisal.changes.isEmpty(), reason + ": " + appraisal)
        assertEquals(appraisal, Forge1192CustomRecipes.apply(root))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root), reason)
    }

    private fun block(path: Path, old: String, new: String) {
        ready()
        assertContains(path.readText(), old)
        path.writeText(path.readText().replace(old, new))
        held(new)
    }

    @Test fun analyzeReprojectsTheActualTabNotItsCountAndMatchesApply() {
        install()
        val input = Forge1192DatagenSourcePass.readSources(root)
        held("The pre-conversion item has no native tab")
        val creative = Forge1192CreativeTabMembership.analyze(root)
        val changed = creative.copy(changes = creative.changes.map { it.copy(after = it.after + " ") })
        assertTrue(Forge1192CustomRecipes.analyze(root, listOf(changed)).errorCount > 0)
        val result = Forge1192CustomRecipes.analyze(root, listOf(creative))
        assertEquals(5, result.changes.size, result.toString())
        val sequence = listOf(creative, result)
        assertEquals(0, Forge1192DataProviders.analyze(root, sequence).errorCount)
        assertEquals(input, Forge1192DatagenSourcePass.readSources(root))
        val projected = Forge1192DatagenSourcePass.project(root, input, sequence)
        assertEquals(creative, Forge1192CreativeTabMembership.apply(root))
        assertEquals(result, Forge1192CustomRecipes.apply(root))
        assertEquals(projected, Forge1192DatagenSourcePass.readSources(root))
        assertTrue(Forge1192CustomRecipes.apply(root).changes.isEmpty())
        assertTrue(Forge1192DataProviders.apply(root).changes.isEmpty())
        assertContains(items.readText(), ".tab(CreativeModeTab.TAB_MATERIALS)")
        assertContains(data.readText(), """modporterShaped(target, "redstone", "redstone")""")
        assertContains(data.readText(), """data.addProperty("show_notification", true)""")
        assertContains(data.readText(), """advancement.addProperty("sends_telemetry_event", false)""")
        assertContains(data.readText(), """SpecialRecipeBuilder.special(kind).save(modporterSpecial(target), Leaflet.key("fold/" + key.getPath()).toString())""")
        assertContains(event.readText(), "gen.addProvider(true, new Plans(gen))")
        assertContains(recipe.readText(), "return table.getItem(0).copy();")
        assertFalse(data.readText().contains("org.modporter.runtime"))
    }

    @Test fun rejectedBeforeTheNativeBuilderCanDereferenceAnUnprovedTab() {
        block(items, ".tab(CreativeModeTab.TAB_MATERIALS)", "")
        block(items, "CreativeModeTab.TAB_MATERIALS", "null")
        block(items, "final DeferredRegister<Item>", "DeferredRegister<Item>")
        block(items, "final RegistryObject<Item>", "RegistryObject<Item>")
        block(items, "new Item.Properties()", "shared()")
        block(items, "TAB_MATERIALS))", "TAB_MATERIALS)) { @Override public Item asItem() { return null; } }")
        block(items, "\"paper/card\"", "\"fold/paper_fold\"")
        block(items, "\"paper/card\"", "\"a/../b\"")
        block(items, "ForgeRegistries.ITEMS, Leaflet.ID", "ForgeRegistries.ITEMS, \"other\"")
        block(items, "r.register(\"paper_fold\"", "r.register(\"unsafe/../id\"")
    }

    @Test fun rejectBuilderEscapesOrASecondCallback() {
        block(data, ".save(target);", ".showNotification(false).save(target);")
        block(data, ".save(target);", ".save(target, \"other:id\");")
        block(data, "layout(sink, Seeds.CARD.get());", "layout(sink, Seeds.CARD.get()); layout(sink, Seeds.CARD.get());")
        block(data, "Seeds.CARD.get()", "Items.DIAMOND")
        block(data, "inventoryTrigger(Check.PAPER)", "other(Check.PAPER)")
        block(data, "RecipeCategory.REDSTONE", "category()")
        block(data, "key.getPath()", "key.getNamespace()")
        block(data, "private void layout", "public void layout")
        block(data, "variable(sink, Fold.FACTORY);", "variable(sink, Fold.FACTORY); log(sink);")
        block(entry, "new ResourceLocation(ID, path)", "new ResourceLocation(ID, path.trim())")
        block(event, "event.includeServer()", "event.includeClient()")
        block(event, "if (event.includeServer())", "gen = event.getGenerator(); if (event.includeServer())")
        block(recipe, "return table.getItem(0).copy();", "reg.hashCode(); return table.getItem(0).copy();")
    }

    @Test fun inspectRealDeclarationsIncludingPeersAndNotJustFileNames() {
        ready()
        val peer = java.resolve("Peer.java")
        for (text in listOf(
            "package net.minecraft.world.item; class CreativeModeTab {}",
            "package net.minecraft.data.recipes; class ShapedRecipeBuilder {}",
            "package garden.book; class Peer { Plans make(net.minecraft.data.PackOutput out) { return new Plans(out); } }",
            "package garden.book; class Peer extends Plans { Peer(net.minecraft.data.PackOutput out){ super(out); } }",
            "package garden.book; class Peer { void take(){ System.out.println(garden.craft.Fold.FACTORY); } }"
        )) {
            peer.writeText(text)
            held(text)
        }
    }
}
