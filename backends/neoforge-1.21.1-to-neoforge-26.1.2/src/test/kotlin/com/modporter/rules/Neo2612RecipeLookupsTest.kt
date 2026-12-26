package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeLookupsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }

    /** 1.21.1 declaration shapes the lookups bind to. */
    private fun fixture(label: String, synced: Boolean = true): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        if (synced) put(source, "src/main/java/example/Registrations.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Registrations { public static final DeferredRegister<net.minecraft.world.item.Item> ITEMS = DeferredRegister.create(Registries.ITEM, "example"); }
        """)
        put(source, "src/main/java/example/Input.java", "package example; public class Input implements net.minecraft.world.item.crafting.RecipeInput {}")
        put(source, "src/main/java/example/Base.java", """
            package example;
            public abstract class Base implements net.minecraft.world.item.crafting.Recipe<Input> {
                @Override public abstract net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries);
            }
        """)
        put(source, "src/main/java/example/Cooking.java", """
            package example;
            public class Cooking extends Base {
                @Override public boolean matches(Input input, net.minecraft.world.level.Level level) { return true; }
                @Override public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        put(source, "src/main/java/example/Types.java", """
            package example;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraft.world.item.crafting.RecipeType;
            public class Types {
                public static final DeferredHolder<RecipeType<?>, RecipeType<Cooking>> COOKING = null;
                public static final DeferredHolder<RecipeType<?>, RecipeType<net.minecraft.world.item.crafting.CraftingRecipe>> CRAFTING = null;
            }
        """)
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader {}")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public abstract class Level implements LevelReader {
                public final boolean isClientSide = false;
                public abstract net.minecraft.world.item.crafting.RecipeManager getRecipeManager();
            }
        """)
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", """
            package net.minecraft.client.multiplayer;
            public class ClientLevel extends net.minecraft.world.level.Level { @Override public net.minecraft.world.item.crafting.RecipeManager getRecipeManager() { return null; } }
        """)
        put(api, "net/minecraft/client/multiplayer/ClientPacketListener.java", """
            package net.minecraft.client.multiplayer;
            public class ClientPacketListener {
                public net.minecraft.world.item.crafting.RecipeManager getRecipeManager() { return null; }
            }
        """)
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public net.minecraft.client.multiplayer.ClientLevel level;
                public static Minecraft getInstance() { return null; }
                public net.minecraft.client.multiplayer.ClientPacketListener getConnection() { return null; }
            }
        """)
        put(api, "net/minecraft/server/MinecraftServer.java", """
            package net.minecraft.server;
            public class MinecraftServer { public net.minecraft.world.item.crafting.RecipeManager getRecipeManager() { return null; } }
        """)
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/world/item/crafting/RecipeInput.java", "package net.minecraft.world.item.crafting; public interface RecipeInput { default boolean isEmpty() { return false; } }")
        put(api, "net/minecraft/world/item/crafting/Recipe.java", """
            package net.minecraft.world.item.crafting;
            public interface Recipe<I extends RecipeInput> {
                boolean matches(I input, net.minecraft.world.level.Level level);
                net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries);
            }
        """)
        put(api, "net/minecraft/world/item/crafting/CraftingRecipe.java", "package net.minecraft.world.item.crafting; public interface CraftingRecipe extends Recipe<RecipeInput> {}")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipe.java", """
            package net.minecraft.world.item.crafting;
            public class ShapedRecipe implements CraftingRecipe {
                @Override public boolean matches(RecipeInput input, net.minecraft.world.level.Level level) { return false; }
                @Override public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeType.java", "package net.minecraft.world.item.crafting; public interface RecipeType<T extends Recipe<?>> {}")
        put(api, "net/minecraft/world/item/crafting/RecipeHolder.java", """
            package net.minecraft.world.item.crafting;
            public final class RecipeHolder<T extends Recipe<?>> {
                public net.minecraft.resources.ResourceLocation id() { return null; }
                public T value() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeManager.java", """
            package net.minecraft.world.item.crafting;
            import java.util.*;
            import net.minecraft.world.level.Level;
            public class RecipeManager {
                public <I extends RecipeInput, T extends Recipe<I>> Optional<RecipeHolder<T>> getRecipeFor(RecipeType<T> type, I input, Level level) { return null; }
                public <I extends RecipeInput, T extends Recipe<I>> List<RecipeHolder<T>> getAllRecipesFor(RecipeType<T> type) { return null; }
                public <I extends RecipeInput, T extends Recipe<I>> List<RecipeHolder<T>> getRecipesFor(RecipeType<T> type, I input, Level level) { return null; }
                public Optional<RecipeHolder<?>> byKey(net.minecraft.resources.ResourceLocation id) { return null; }
                public Collection<RecipeHolder<?>> getRecipes() { return null; }
                public java.util.stream.Stream<net.minecraft.resources.ResourceLocation> getRecipeIds() { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<T>> key, String namespace) { return null; }
            }
        """)
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public final class ResourceKey<T> {}")
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries { public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.item.Item>> ITEM = null; }
        """)
        put(api, "net/neoforged/neoforge/common/ItemAbility.java", "package net.neoforged.neoforge.common; public final class ItemAbility {}")
        put(api, "net/neoforged/neoforge/common/ItemAbilities.java", "package net.neoforged.neoforge.common; public class ItemAbilities { public static final ItemAbility AXE_DIG = null; }")
        put(api, "net/neoforged/neoforge/common/extensions/IItemStackExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemStackExtension { default boolean canPerformAction(net.neoforged.neoforge.common.ItemAbility ability) { return false; } }
        """)
        put(api, "net/neoforged/neoforge/common/extensions/IItemExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemExtension { default boolean canPerformAction(net.minecraft.world.item.ItemStack stack, net.neoforged.neoforge.common.ItemAbility ability) { return false; } }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public final class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension {}")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension { public Item(Properties properties) {} public static class Properties {} }
        """)
        put(api, "net/minecraft/world/item/AxeItem.java", "package net.minecraft.world.item; public class AxeItem extends Item { public AxeItem(Item.Properties properties) { super(properties); } }")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity { public net.minecraft.world.item.ItemStack getMainHandItem() { return null; } }")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private val lookup = "com.modporter.generated.example.v2612.recipes.LegacyRecipeLookup"

    @Test fun `client search indexes keep typed recipe holders when the recipe book switches to display entries`() {
        val (source, api) = fixture("clientIndex")
        put(api, "net/minecraft/world/inventory/ResultContainer.java", """
            package net.minecraft.world.inventory;
            public class ResultContainer {
                public net.minecraft.world.item.crafting.RecipeHolder<?> getRecipeUsed() { return null; }
            }
        """)
        val menu = put(source, "src/main/java/example/Menu.java", """
            package example;
            import net.minecraft.world.item.crafting.RecipeHolder;
            class Menu {
                net.minecraft.world.inventory.ResultContainer slot;
                Object display(net.minecraft.core.HolderLookup.Provider access) {
                    RecipeHolder<?> selected = this.slot.getRecipeUsed();
                    return selected.value().getResultItem(access);
                }
            }
        """)
        put(api, "com/google/common/collect/ImmutableList.java", """
            package com.google.common.collect;
            public class ImmutableList {
                public static <E> java.util.List<E> of(E value) { return java.util.List.of(value); }
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RecipesUpdatedEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RecipesUpdatedEvent {
                public net.minecraft.world.item.crafting.RecipeManager getRecipeManager() { return null; }
            }
        """)
        put(api, "net/minecraft/client/gui/screens/recipebook/RecipeCollection.java", """
            package net.minecraft.client.gui.screens.recipebook;
            public class RecipeCollection {
                public RecipeCollection(net.minecraft.core.RegistryAccess access,
                    java.util.List<net.minecraft.world.item.crafting.RecipeHolder<?>> entries) {}
            }
        """)
        put(api, "net/minecraft/core/RegistryAccess.java",
            "package net.minecraft.core; public interface RegistryAccess extends HolderLookup.Provider {}")
        put(api, "net/minecraft/client/gui/components/ImageButton.java",
            "package net.minecraft.client.gui.components; public class ImageButton { public void setTooltip(String tooltip) {} }")
        val level = api.resolve("net/minecraft/world/level/Level.java")
        level.writeText(level.readText().trimEnd().dropLast(1) +
            " public net.minecraft.core.RegistryAccess registryAccess() { return null; } }")
        val reader = put(source, "src/main/java/example/Index.java", """
            package example;
            import com.google.common.collect.ImmutableList;
            import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
            import net.neoforged.neoforge.client.event.RecipesUpdatedEvent;
            public class Index {
                static void update(RecipesUpdatedEvent event) {
                    var all = event.getRecipeManager().getAllRecipesFor(Types.COOKING.get());
                    all.stream().map(holder -> new RecipeCollection(null, ImmutableList.of(holder))).toList();
                }
            }
        """)
        val button = put(source, "src/main/java/example/Button.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeHolder;
            public class Button extends net.minecraft.client.gui.components.ImageButton {
                private Recipe<?> value;
                private net.minecraft.world.item.ItemStack icon;
                public void select(Recipe<?> value) {
                    this.value = value;
                    this.icon = value.getResultItem(Minecraft.getInstance().level.registryAccess());
                    setTooltip(icon.toString());
                }
                public void selectFromHolder(RecipeHolder<?> selected) {
                    this.value = selected.value();
                    this.icon = value.getResultItem(Minecraft.getInstance().level.registryAccess());
                    setTooltip(icon.toString());
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(reader.readText(), "RecipesReceivedEvent")
        assertContains(menu.readText(), "LegacyRecipeResults.getResultItem(selected, access)")
        assertContains(reader.readText(), "LegacyClientRecipeLookup.of(")
        assertEquals(2, button.readText().split("getResultItemInLevel(").size - 1)
        val pkg = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes")
        assertContains(pkg.resolve("RecipeCollection.java").readText(), "List<RecipeHolder<example.Cooking>>")
        assertContains(pkg.resolve("LegacyRecipeLookup.java").readText(), "sendRecipes(")
    }

    @Test fun `a virtual level keeps looking up the recipes of its final backing level`() {
        val (source, api) = fixture("virtual-recipe-level")
        val virtual = put(source, "src/main/java/example/VirtualLevel.java", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.item.crafting.RecipeManager;
            public class VirtualLevel extends Level {
                private final Level backing;
                public VirtualLevel(Level backing) { this.backing = backing; }
                @Override public RecipeManager getRecipeManager() { return backing.getRecipeManager(); }
                public Object query() { return this.getRecipeManager().getAllRecipesFor(Types.COOKING.get()); }
            }
        """ )
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = virtual.readText()
        assertContains(migrated, "implements com.modporter.generated.example.v2612.recipes.LegacyRecipeLevel")
        assertContains(migrated, "modporter\$recipeLevel() { return backing; }")
        assertContains(migrated, "$lookup.of(this).getAllRecipesFor(Types.COOKING.get())")
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeLookup.java").readText()
        assertContains(generated, "if (level instanceof LegacyRecipeLevel delegate) return of(delegate.modporter\$recipeLevel());")
    }

    @Test fun `level recipe lookups read the side's recipe map through the generated helper`() {
        val (source, api) = fixture("accepted")
        val machine = put(source, "src/main/java/example/Machine.java", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.item.crafting.*;
            import net.minecraft.resources.ResourceLocation;
            import java.util.*;
            public class Machine {
                Level level;
                ResourceLocation last;
                Optional<Cooking> find(Input input) {
                    RecipeHolder<?> previous = level.getRecipeManager().getAllRecipesFor(Types.COOKING.get()).stream().filter(now -> now.id().equals(last)).findFirst().get();
                    List<RecipeHolder<Cooking>> recipes = level.getRecipeManager().getRecipesFor(Types.COOKING.get(), input, level);
                    Optional<RecipeHolder<Cooking>> first = level.getRecipeManager().getRecipeFor(Types.COOKING.get(), input, level);
                    level.getRecipeManager().byKey(last).ifPresent(holder -> holder.value());
                    level.getRecipeManager().byKey(undeclared.Tracker.key());
                    return first.map(RecipeHolder::value);
                }
            }
        """)
        val jei = put(source, "src/main/java/example/Jei.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.item.crafting.*;
            import java.util.List;
            class Jei {
                private static final Minecraft MC = Minecraft.getInstance();
                private static <C extends RecipeInput, T extends Recipe<C>> List<T> find(RecipeType<T> type) {
                    return MC.level.getRecipeManager().getAllRecipesFor(type).stream().map(RecipeHolder::value).toList();
                }
            }
        """)
        val server = put(source, "src/main/java/example/Server.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            import java.util.*;
            class Server {
                List<RecipeHolder<Cooking>> all(net.minecraft.server.MinecraftServer server) { return server.getRecipeManager().getAllRecipesFor(Types.COOKING.get()); }
                Optional<RecipeHolder<Cooking>> one(net.minecraft.server.MinecraftServer server, Input input, net.minecraft.world.level.Level level) {
                    return server.getRecipeManager().getRecipeFor(Types.COOKING.get(), input, level);
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = machine.readText()
        assertTrue(output.contains("$lookup.of(level).getAllRecipesFor(Types.COOKING.get()).stream().filter(now -> now.id().identifier().equals(last))"), output)
        // The printer pads implicitly typed lambda parameters; only the tokens matter.
        assertTrue(output.replace(" ", "").contains("$lookup.of(level).getRecipesFor(Types.COOKING.get(),input,level,(modporterRecipe,modporterRegistries)->modporterRecipe.value().getResultItem(modporterRegistries));"), output)
        assertTrue(output.contains("$lookup.of(level).getRecipeFor(Types.COOKING.get(), input, level);"), output)
        assertTrue(output.contains("$lookup.of(level).byKey(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, last))"), output)
        // An argument the 1.21.1 classpath cannot type binds through the receiver's single byKey declaration.
        assertTrue(output.contains("$lookup.of(level).byKey(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, undeclared.Tracker.key()));"), output)
        assertTrue(jei.readText().contains("$lookup.of(net.minecraft.client.Minecraft.getInstance().level).getAllRecipesFor(type)"), jei.readText())
        val servers = server.readText()
        assertTrue(servers.contains("return $lookup.of(server).getAllRecipesFor(Types.COOKING.get());"), servers)
        assertTrue(servers.contains("return server.getRecipeManager().getRecipeFor(Types.COOKING.get(), input, level);"), servers)
        val helpers = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes")
        val common = helpers.resolve("LegacyRecipeLookup.java").readText()
        assertTrue(common.contains("package com.modporter.generated.example.v2612.recipes;") && common.contains("@EventBusSubscriber(modid = \"example\")"), common)
        assertTrue(common.contains("event.sendRecipes(BuiltInRegistries.RECIPE_TYPE);") &&
            common.contains("Identifier.fromNamespaceAndPath(\"example\", \"modporter_recipe_order\")"), common)
        assertTrue(common.contains("if (BuiltInRegistries.RECIPE_TYPE.getKey(type) == null)") &&
            common.contains("RecipeHolder.STREAM_CODEC.apply(ByteBufCodecs.list())") &&
            common.contains("if (this.unregisteredSynced && BuiltInRegistries.RECIPE_TYPE.getKey(type) == null)"), common)
        val client = helpers.resolve("LegacyClientRecipeLookup.java").readText()
        assertTrue(client.contains("@EventBusSubscriber(modid = \"example\", value = Dist.CLIENT)") &&
            client.contains("@SubscribeEvent(priority = EventPriority.HIGHEST)") &&
            client.contains("order.unregisteredRecipes()") &&
            client.contains("snapshot.unregisteredSynced()"), client)
        // Level-typed receivers can reach the runtime refusal; ClientLevel and server receivers cannot.
        val notes = result.notes.map { it.text }
        assertEquals(5, notes.count { it.startsWith("src/main/java/example/Machine.java:") || it.startsWith("example.Machine:") }, notes.joinToString("\n"))
        assertTrue(notes.none { "Jei.java" in it || "Server.java" in it }, notes.joinToString("\n"))
        assertTrue(result.notes.all { it.section.startsWith("Recipe lookups on Level implementations") })
    }

    @Test fun `crafting recipe results read the generated 1_21_1 result table`() {
        val (source, api) = fixture("results")
        put(api, "net/minecraft/core/NonNullList.java", "package net.minecraft.core; public class NonNullList<E> extends java.util.AbstractList<E> { public E get(int i) { return null; } public int size() { return 0; } }")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipe.java", """
            package net.minecraft.world.item.crafting;
            public class ShapedRecipe implements CraftingRecipe {
                @Override public boolean matches(RecipeInput input, net.minecraft.world.level.Level level) { return false; }
                @Override public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeManager.java", """
            package net.minecraft.world.item.crafting;
            import java.util.*;
            import net.minecraft.world.level.Level;
            public class RecipeManager {
                public <I extends RecipeInput, T extends Recipe<I>> Optional<RecipeHolder<T>> getRecipeFor(RecipeType<T> type, I input, Level level) { return null; }
                public <I extends RecipeInput, T extends Recipe<I>> List<RecipeHolder<T>> getRecipesFor(RecipeType<T> type, I input, Level level) { return null; }
                public <I extends RecipeInput, T extends Recipe<I>> net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getRemainingItemsFor(RecipeType<T> type, I input, Level level) { return null; }
            }
        """)
        put(source, "src/main/java/example/Own.java", """
            package example;
            public class Own implements net.minecraft.world.item.crafting.CraftingRecipe {
                @Override public boolean matches(net.minecraft.world.item.crafting.RecipeInput input, net.minecraft.world.level.Level level) { return true; }
                @Override public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        put(source, "src/main/java/example/Pattern.java", "package example; public class Pattern extends net.minecraft.world.item.crafting.ShapedRecipe {}")
        val slot = put(source, "src/main/java/example/Slot.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            class Slot {
                Object take(net.minecraft.world.level.Level level, RecipeInput input) {
                    for (RecipeHolder<CraftingRecipe> holder : level.getRecipeManager().getRecipesFor(Types.CRAFTING.get(), input, level)) {
                        if (holder.value().getResultItem(null) == null) return holder;
                    }
                    return level.getRecipeManager().getRemainingItemsFor(Types.CRAFTING.get(), input, level);
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val table = "com.modporter.generated.example.v2612.recipes.LegacyRecipeResults"
        val output = slot.readText().replace(" ", "")
        assertTrue(output.contains("$lookup.of(level).getRecipesFor(Types.CRAFTING.get(),input,level,(modporterRecipe,modporterRegistries)->$table.getResultItem(modporterRecipe,modporterRegistries))"), output)
        // The holder the recipe came from carries the id the TransmuteRecipe entry needs.
        assertTrue(output.contains("if($table.getResultItem(holder,null)==null)"), output)
        assertTrue(output.contains("$lookup.of(level).getRemainingItemsFor(Types.CRAFTING.get(),input,level,(modporterRecipe,modporterInput)->modporterRecipe.getRemainingItems(modporterInput))"), output)
        val helpers = source.resolve("src/main/java/com/modporter/generated/example/v2612")
        val results = helpers.resolve("recipes/LegacyRecipeResults.java").readText()
        assertTrue(results.contains("if (recipe instanceof example.Own source) {") && results.contains("return source.getResultItem(registries);"), results)
        assertTrue(results.contains("if (type == example.Pattern.class) {\n            return ((com.modporter.generated.example.v2612.mixin.LegacyShapedRecipeResult) (Object) recipe).modporter\$result().create();"), results)
        assertTrue(results.contains("if (type == net.minecraft.world.item.crafting.MapExtendingRecipe.class) {\n            return new ItemStack(Items.MAP);"), results)
        assertTrue(results.contains("if (type == net.minecraft.world.item.crafting.FireworkRocketRecipe.class) {\n            return new ItemStack(Items.FIREWORK_ROCKET);"), results)
        assertTrue(results.contains("if (type == net.minecraft.world.item.crafting.RepairItemRecipe.class) {\n            return ItemStack.EMPTY;"), results)
        assertTrue(results.contains("throw new IllegalStateException(\"1.21.1 Recipe#getResultItem has no 26.1.2 result for recipe class \" + type.getName());"), results)
        assertTrue(results.contains("public static ItemStack getResultItem(RecipeHolder<?> holder, HolderLookup.Provider registries) {\n        return result(holder.value(), holder.id(), registries);"), results)
        assertTrue(results.contains("if (type == net.minecraft.world.item.crafting.DyeRecipe.class) {\n            return ItemStack.EMPTY;") &&
            results.contains("if (type == net.minecraft.world.item.crafting.ImbueRecipe.class) {\n            return ItemStack.EMPTY;"), results)
        assertTrue(results.contains("return SPECIAL_1211.contains(id.identifier()) ? ItemStack.EMPTY") && results.contains("Identifier.withDefaultNamespace(\"map_cloning\")") &&
            results.contains("LegacyTransmuteRecipeResult) (Object) recipe).modporter\$result().create();"), results)
        assertTrue(results.contains("if (type == net.minecraft.world.item.crafting.SmeltingRecipe.class) {\n            return ((com.modporter.generated.example.v2612.mixin.LegacySingleItemRecipeResult) (Object) recipe).modporter\$result().create();"), results)
        assertTrue(results.contains("return smithingTrimPreview(registries);"), results)
        for (accessor in listOf("LegacyShapedRecipeResult", "LegacyShapelessRecipeResult", "LegacySingleItemRecipeResult",
            "LegacyTransmuteRecipeResult", "LegacySmithingTransformRecipeResult")) {
            val mixin = helpers.resolve("mixin/$accessor.java").readText()
            assertTrue(mixin.contains("@Accessor(\"result\")") && mixin.contains("ItemStackTemplate modporter\$result();"), mixin)
        }
    }

    @Test fun `a wildcard cooking recipe result uses its declared upper bound`() {
        val (source, api) = fixture("cooking-result-bound")
        put(api, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class AbstractCookingRecipe implements Recipe<RecipeInput> {
                public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        val reader = put(source, "src/main/java/example/CookingResult.java", """
            package example;
            import java.util.Optional;
            import net.minecraft.world.item.crafting.AbstractCookingRecipe;
            public class CookingResult {
                Object result(Optional<? extends AbstractCookingRecipe> recipe, net.minecraft.core.HolderLookup.Provider registries) {
                    return recipe.get().getResultItem(registries);
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(reader.readText(), "LegacyRecipeResults.getResultItem(recipe.get(), registries)")
    }

    @Test fun `a recipe parameter fed only by its recipe type's queries reads the result table`() {
        val (source, api) = fixture("passed")
        val furnace = put(source, "src/main/java/example/Furnace.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            class Furnace {
                void tick(net.minecraft.world.level.Level level, RecipeInput input) {
                    Recipe<?> recipe = level.getRecipeManager().getRecipeFor(Types.CRAFTING.get(), input, level).map(RecipeHolder::value).orElse(null);
                    if (canBurn(recipe)) smelt(recipe);
                }
                protected boolean canBurn(Recipe<?> recipe) { return recipe.getResultItem(null) != null; }
                public void smelt(Recipe<?> recipe) { if (canBurn(recipe)) recipe.getResultItem(null); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = furnace.readText().replace(" ", "")
        assertEquals(2, Regex("""recipes\.LegacyRecipeResults\.getResultItem\(recipe,null\)""").findAll(output).count(), output)
        // A caller passing a recipe of unknown type keeps the refusal.
        val (other, otherApi) = fixture("unknown")
        put(other, "src/main/java/example/Furnace.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            class Furnace {
                protected boolean canBurn(Recipe<?> recipe) { return recipe.getResultItem(null) != null; }
                public boolean check(Recipe<?> any) { return canBurn(any); }
            }
        """)
        val failed = apply(other, otherApi)
        assertTrue(failed.errors.any { "has no 26.1.2 result table" in it }, failed.errors.joinToString())
    }

    @Test fun `a recipe guarded or collected as a crafting recipe reads the result table and an unproven one refuses`() {
        val (source, api) = fixture("guarded")
        val menu = put(source, "src/main/java/example/Menu.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.crafting.*;
            class Menu {
                static boolean shapeless;
                void slotsChanged(java.util.Collection<RecipeHolder<?>> all) {
                    Recipe<?>[] recipes = recipesFor(all);
                    Recipe<?> recipe = recipes[0];
                    int count = recipe.getResultItem(null) == null ? 0 : 1;
                }
                private static Recipe<?>[] recipesFor(java.util.Collection<RecipeHolder<?>> all) {
                    List<Recipe<?>> recipes = new ArrayList<>();
                    for (RecipeHolder<?> holder : all) {
                        Recipe<?> recipe = holder.value();
                        if (supported(recipe) && recipe.getResultItem(null) != null) {
                            recipes.add(recipe);
                        }
                    }
                    return recipes.toArray(new Recipe<?>[0]);
                }
                private static boolean supported(Recipe<?> recipe) {
                    return shapeless ? recipe instanceof CraftingRecipe : recipe instanceof ShapedRecipe;
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = menu.readText().replace(" ", "")
        assertEquals(2, Regex("""recipes\.LegacyRecipeResults\.getResultItem\(recipe,null\)""").findAll(output).count(), output)
        // Without the guard the collected recipes may be any recipe: the read refuses.
        val (other, otherApi) = fixture("unguarded")
        put(other, "src/main/java/example/Menu.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.crafting.*;
            class Menu {
                void slotsChanged(java.util.Collection<RecipeHolder<?>> all) {
                    Recipe<?>[] recipes = recipesFor(all);
                    Recipe<?> recipe = recipes[0];
                    int count = recipe.getResultItem(null) == null ? 0 : 1;
                }
                private static Recipe<?>[] recipesFor(java.util.Collection<RecipeHolder<?>> all) {
                    List<Recipe<?>> recipes = new ArrayList<>();
                    for (RecipeHolder<?> holder : all) recipes.add(holder.value());
                    return recipes.toArray(new Recipe<?>[0]);
                }
            }
        """)
        val failed = apply(other, otherApi)
        assertTrue(failed.errors.any { "has no 26.1.2 result table" in it }, failed.errors.joinToString())
    }

    @Test fun `a recipe flowing through fields, constructors, local maps, switch results and sort keys reads the result table`() {
        // The shapes of a recipe GUI (Beyond the Veil CraftingRegistryGui and ResearchPageGui): crafting and project recipes
        // grouped into a local map's lists, kept in private fields, passed to a constructor, chosen by a switch.
        val registry = """
            package example;
            import java.util.*;
            import net.minecraft.world.item.crafting.*;
            class Registry {
                private final List<List<CraftingRecipe>> crafting = new ArrayList<>();
                private final List<List<Cooking>> cooking = new ArrayList<>();
                private final List<CraftingRecipe> craftingFlat = new ArrayList<>();
                private final List<Cooking> cookingFlat = new ArrayList<>();
                private List<? extends Recipe<?>> selection = new ArrayList<>();
                private int mode;
                List<Entry> entries() {
                    List<Entry> entries = new ArrayList<>();
                    Map<String, List<Recipe<?>>> map = new HashMap<>();
                    for (List<CraftingRecipe> group : this.crafting) map.computeIfAbsent("a", k -> new ArrayList<>()).addAll(group);
                    for (List<Cooking> group : this.cooking) map.computeIfAbsent("b", k -> new ArrayList<>()).addAll(group);
                    for (Map.Entry<String, List<Recipe<?>>> entry : map.entrySet()) entries.add(new Entry(entry.getKey(), entry.getValue()));
                    craftingFlat.sort(Comparator.comparing(r -> r.getResultItem(null).toString()));
                    return entries;
                }
                private void select(List<? extends Recipe<?>> recipes) {
                    selection = recipes;
                    Grid first = new Grid(recipes.get(0));
                }
                void next(int index) { Grid grid = new Grid(selection.get(index)); }
                private List<? extends Recipe<?>> current() {
                    return switch (mode) { case 0 -> craftingFlat; case 1 -> cookingFlat; default -> null; };
                }
                void page(int index) { Recipe<?> recipe = current().get(index); Grid grid = new Grid(recipe); }
                private class Entry {
                    private final String key;
                    private final List<? extends Recipe<?>> recipes;
                    Entry(String key, List<? extends Recipe<?>> recipes) { this.key = key; this.recipes = recipes; }
                    void click() { select(recipes); }
                }
                static class Grid {
                    private final Recipe<?> recipe;
                    private final net.minecraft.world.item.ItemStack output;
                    Grid(Recipe<?> recipe) { this.recipe = recipe; this.output = recipe.getResultItem(null); }
                }
                /*EXTRA*/
            }
        """
        val (source, api) = fixture("flows")
        val file = put(source, "src/main/java/example/Registry.java", registry)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText().replace(" ", "")
        assertTrue("this.output=com.modporter.generated.example.v2612.recipes.LegacyRecipeResults.getResultItem(recipe,null);" in output, output)
        assertTrue("Comparator.comparing(r->com.modporter.generated.example.v2612.recipes.LegacyRecipeResults.getResultItem(r,null).toString())" in output, output)
        // Any source the flow cannot follow refuses the read.
        val unproven = mapOf(
            "an unproven list put into the map" to registry.replace("for (Map.Entry", "map.computeIfAbsent(\"c\", k -> new ArrayList<>()).add(any);\n                    for (Map.Entry")
                .replace("List<Entry> entries() {", "Recipe<?> any; List<Entry> entries() {"),
            "a field other classes may assign" to registry.replace("private List<? extends Recipe<?>> selection", "List<? extends Recipe<?>> selection"),
            "a map list escaping into a list that takes any recipe" to registry.replace("/*EXTRA*/", "static void leak(List<Recipe<?>> recipes) {}")
                .replace("entries.add(new Entry(entry.getKey(), entry.getValue()));", "{ entries.add(new Entry(entry.getKey(), entry.getValue())); leak(entry.getValue()); }"),
            "a construction with an unproven recipe" to registry.replace("/*EXTRA*/", "Grid other(Recipe<?> recipe) { return new Grid(recipe); }"))
        for ((label, text) in unproven) {
            val (other, otherApi) = fixture("flows-" + label.replace(' ', '-'))
            val otherFile = put(other, "src/main/java/example/Registry.java", text)
            val failed = apply(other, otherApi)
            assertTrue(failed.errors.any { "has no 26.1.2 result table" in it }, "$label: " + failed.errors.joinToString())
            assertEquals(text.trimIndent(), otherFile.readText(), label)
        }
    }

    @Test fun `a project recipe class declaring its own result is in the table's domain`() {
        val (source, api) = fixture("project-result")
        val menu = put(source, "src/main/java/example/Menu.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            class Menu {
                int read(Recipe<?> recipe) { return recipe instanceof Cooking && recipe.getResultItem(null) != null ? 1 : 0; }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("LegacyRecipeResults.getResultItem(recipe, null)" in menu.readText(), menu.readText())
        val table = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeResults.java").readText()
        assertTrue("if (recipe instanceof example.Cooking source) {\n            return source.getResultItem(registries);" in table, table)
    }

    @Test fun `a guard or provenance proof never reasons about a value other code may change`() {
        val cases = mapOf(
            // A field may change between the guard and the read.
            "field" to """
                class Menu {
                    Recipe<?> recipe;
                    int count() { return recipe instanceof CraftingRecipe && recipe.getResultItem(null) != null ? 1 : 0; }
                }
            """,
            // The guard tests the field; the read is of a local declared after it.
            "shadow" to """
                class Menu {
                    Recipe<?> recipe;
                    void read(Recipe<?> other) { if (recipe instanceof CraftingRecipe) { Recipe<?> recipe = other; recipe.getResultItem(null); } }
                }
            """,
            // The array escapes to code that may store any recipe in it.
            "escaping" to """
                class Menu {
                    void slotsChanged(java.util.Collection<RecipeHolder<?>> all) {
                        Recipe<?>[] recipes = recipesFor();
                        fill(recipes, all);
                        Recipe<?> recipe = recipes[0];
                        recipe.getResultItem(null);
                    }
                    static void fill(Recipe<?>[] recipes, java.util.Collection<RecipeHolder<?>> all) { recipes[0] = all.iterator().next().value(); }
                    private static Recipe<?>[] recipesFor() { List<Recipe<?>> recipes = new ArrayList<>(); return recipes.toArray(new Recipe<?>[0]); }
                }
            """,
            // toArray into a longer array returns that array with its own elements after the list's.
            "reused" to """
                class Menu {
                    static Recipe<?>[] cache = new Recipe<?>[9];
                    void slotsChanged() { Recipe<?>[] recipes = recipesFor(); Recipe<?> recipe = recipes[1]; recipe.getResultItem(null); }
                    private static Recipe<?>[] recipesFor() { List<Recipe<?>> recipes = new ArrayList<>(); return recipes.toArray(cache); }
                }
            """,
        )
        for ((label, body) in cases) {
            val (source, api) = fixture("unproven-$label")
            put(source, "src/main/java/example/Menu.java", "package example;\nimport java.util.ArrayList;\nimport java.util.List;\n" +
                "import net.minecraft.world.item.crafting.*;\n" + body.trimIndent())
            val failed = apply(source, api)
            assertTrue(failed.errors.any { "has no 26.1.2 result table" in it }, "$label: " + failed.errors.joinToString())
        }
    }

    @Test fun `a local manager used only as a query receiver keeps the level and asks it on every query`() {
        val (source, api) = fixture("held")
        val jei = put(source, "src/main/java/example/Jei.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.item.crafting.*;
            import java.util.*;
            class Jei {
                List<Object> register() {
                    RecipeManager manager = Objects.requireNonNull(Minecraft.getInstance().level).getRecipeManager();
                    List<Object> all = new ArrayList<>(manager.getAllRecipesFor(Types.COOKING.get()));
                    Runnable later = () -> all.addAll(manager.getAllRecipesFor(Types.COOKING.get()));
                    later.run();
                    return all;
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = jei.readText()
        assertTrue(output.contains("net.minecraft.client.multiplayer.ClientLevel manager = Objects.requireNonNull(Minecraft.getInstance().level);"), output)
        assertEquals(2, Regex(Regex.escape("$lookup.of(manager).getAllRecipesFor(Types.COOKING.get())")).findAll(output).count(), output)
        // A reassigned local, or one used other than as a query receiver, stays refused.
        val (reassigned, reassignedApi) = fixture("held-reassigned")
        put(reassigned, "src/main/java/example/Probe.java", "package example; class Probe { Object m(net.minecraft.world.level.Level level) { " +
            "net.minecraft.world.item.crafting.RecipeManager manager = level.getRecipeManager(); manager = level.getRecipeManager(); return manager.getAllRecipesFor(Types.COOKING.get()); } }")
        val before = snapshot(reassigned)
        assertTrue(apply(reassigned, reassignedApi).errors.any { "escapes the supported recipe lookups" in it })
        assertEquals(before, snapshot(reassigned))
    }

    @Test fun `connection queries use the client recipe snapshot before a level exists`() {
        val (source, api) = fixture("connection-recipes")
        val probe = put(source, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraft.client.Minecraft;
            class Probe {
                Object all() {
                    return Minecraft.getInstance()
                        .getConnection()
                        .getRecipeManager()
                        .getRecipes();
                }

                Object typed() {
                    return Minecraft.getInstance()
                        .getConnection()
                        .getRecipeManager()
                        .getAllRecipesFor(Types.COOKING.get());
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = probe.readText().replace(Regex("\\s+"), "")
        val connection = "com.modporter.generated.example.v2612.recipes.LegacyClientRecipeLookup.of(Minecraft.getInstance().getConnection())"
        assertContains(output, "$connection.getRecipes()")
        assertContains(output, "$connection.getAllRecipesFor(Types.COOKING.get())")
    }

    @Test fun `client recipe lookups refuse a project without synced registry content`() {
        val (source, api) = fixture("unsynced", synced = false)
        put(source, "src/main/java/example/Probe.java", "package example; class Probe { Object m(net.minecraft.world.level.Level level) { return level.getRecipeManager().getAllRecipesFor(Types.COOKING.get()); } }")
        val before = snapshot(source)
        val result = apply(source, api)
        assertTrue(result.errors.any { "registers no synced registry content" in it }, result.errors.joinToString())
        assertEquals(before, snapshot(source))
    }

    @Test fun `recipe lookups without an exact recipe-map form refuse atomically`() {
        val cases = listOf(
            "package example; class Probe { Object m(net.minecraft.world.level.Level level) { net.minecraft.world.item.crafting.RecipeManager manager = level.getRecipeManager(); return manager; } }" to "escapes the supported recipe lookups",
            "package example; class Probe { Object m(net.minecraft.world.level.Level level) { return level.getRecipeManager().getRecipeIds(); } }" to "has no exact recipe-map lookup",
            "package example; class Probe { Object m(net.minecraft.world.level.Level level, Input input, net.minecraft.world.item.crafting.RecipeType<net.minecraft.world.item.crafting.Recipe<Input>> type) { return level.getRecipeManager().getRecipesFor(type, input, level); } }" to "does not declare in source",
        )
        for ((index, case) in cases.withIndex()) {
            val (source, api) = fixture("refused$index")
            put(source, "src/main/java/example/Probe.java", case.first)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { case.second in it }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
        val (source, api) = fixture("virtual")
        put(source, "src/main/java/example/Virtual.java", """
            package example;
            public class Virtual extends net.minecraft.world.level.Level { @Override public net.minecraft.world.item.crafting.RecipeManager getRecipeManager() { return null; } }
        """)
        put(source, "src/main/java/example/Probe.java", "package example; class Probe { Object m(net.minecraft.world.level.Level level) { return level.getRecipeManager().getAllRecipesFor(Types.COOKING.get()); } }")
        val before = snapshot(source)
        val result = apply(source, api)
        assertTrue(result.errors.any { "answer getRecipeManager themselves" in it }, result.errors.joinToString())
        assertEquals(before, snapshot(source))
    }

    @Test fun `every recipe of a side iterates in 26_1_2 recipe-id order with a platform note`() {
        val (source, api) = fixture("all-recipes")
        val probe = put(source, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            class Probe {
                int count(net.minecraft.world.level.Level level) {
                    int count = 0;
                    for (RecipeHolder<?> holder : level.getRecipeManager().getRecipes()) count++;
                    return count;
                }
                Object server(net.minecraft.server.MinecraftServer server) { return server.getRecipeManager().getRecipes(); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = probe.readText()
        assertTrue(output.contains("for (RecipeHolder<?> holder : $lookup.of(level).getRecipes()) count++;"), output)
        // 26.1.2 RecipeManager#getRecipes keeps the server query: the same recipe-id order.
        assertTrue(output.contains("return server.getRecipeManager().getRecipes();"), output)
        val notes = result.notes.filter { it.section == "Platform semantics" && "26.1.2 recipe-id order" in it.text }
        assertEquals(2, notes.size, result.notes.joinToString("\n"))
        assertTrue(notes.all { "SimpleJsonResourceReloadListener#prepare" in it.text &&
            (it.text.startsWith("src/main/java/example/Probe.java:") || it.text.startsWith("example.Probe:")) }, notes.joinToString("\n"))
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeLookup.java").readText()
        assertTrue(helper.contains("public Collection<RecipeHolder<?>> getRecipes() {") && helper.contains("return this.values;"), helper)
        val client = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyClientRecipeLookup.java").readText()
        assertTrue(client.contains("Collection<RecipeHolder<?>> values = event.getRecipeMap().values();") &&
            client.contains("combined.sort(Comparator.comparing(holder -> holder.id().identifier()));"), client)
    }

    @Test fun `axe dig queries keep the axe class and the interned ability name`() {
        val (source, api) = fixture("axe")
        val bamboo = put(source, "src/main/java/example/Bamboo.java", """
            package example;
            import net.neoforged.neoforge.common.ItemAbilities;
            class Bamboo { float progress(net.minecraft.world.entity.player.Player player) { return player.getMainHandItem().canPerformAction(ItemAbilities.AXE_DIG) ? 1.0F : 0.5F; } }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(bamboo.readText().contains("return com.modporter.generated.example.v2612.items.LegacyItemAbilities.axeDig(player.getMainHandItem()) ? 1.0F : 0.5F;"), bamboo.readText())
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyItemAbilities.java").readText()
        assertTrue(helper.contains("stack.getItem() instanceof AxeItem || stack.canPerformAction(AXE_DIG)") && helper.contains("ItemAbility.get(\"axe_dig\")"), helper)
    }

    @Test fun `villager pickup additions keep the tag and the remaining native inventory checks`() {
        val (source, api) = fixture("pickup")
        put(api, "net/minecraft/world/entity/npc/Villager.java", """
            package net.minecraft.world.entity.npc;
            import net.minecraft.world.item.Item;
            public class Villager {
                public static java.util.Set<Item> WANTED_ITEMS;
                public static java.util.Map<Item, Integer> FOOD_POINTS;
            }
        """)
        put(api, "com/google/common/collect/Sets.java", """
            package com.google.common.collect;
            public class Sets { public static <E> java.util.HashSet<E> newHashSet(E... elements) { return null; } }
        """)
        put(api, "com/google/common/collect/ImmutableSet.java", """
            package com.google.common.collect;
            public class ImmutableSet { public static <E> java.util.Set<E> copyOf(java.util.Set<E> entries) { return entries; } }
        """)
        val input = """
            package example;
            import net.minecraft.world.entity.npc.Villager;
            import net.minecraft.world.item.Item;
            import com.google.common.collect.ImmutableSet;
            import com.google.common.collect.Sets;
            class Setup {
                static void register(Item first, Item second) {
                    java.util.Set<Item> items = Sets.newHashSet(first, second);
                    items.addAll(Villager.WANTED_ITEMS);
                    Villager.WANTED_ITEMS = ImmutableSet.copyOf(items);
                    Villager.FOOD_POINTS.put(first, 3);
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Setup.java", input)
        for (bad in listOf(input.replace("items.addAll", "items.removeAll"),
            input.replace("Villager.FOOD_POINTS.put", "items.clear(); Villager.FOOD_POINTS.put"))) {
            file.writeText(bad)
            val rejected = apply(source, api)
            assertTrue(rejected.errors.any { "non-escaping set union" in it }, rejected.errors.joinToString())
            assertEquals(bad, file.readText())
        }
        file.writeText(input)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue("WANTED_ITEMS" !in output && "Villager.FOOD_POINTS.put(first, 3)" in output, output)
        assertEquals(2, Regex("LegacyVillagerPickup\\.additions").findAll(output).count(), output)
        val runtime = source.resolve("src/main/java/com/modporter/generated/example/v2612")
        assertTrue(runtime.resolve("items/LegacyVillagerPickup.java").isRegularFile())
        val mixin = runtime.resolve("mixin/LegacyVillagerPickupMixin.java").readText()
        assertTrue("original.call(stack, tag)" in mixin && "tag == ItemTags.VILLAGER_PICKS_UP" in mixin, mixin)
        assertTrue("require = 1, allow = 1" in mixin && "setReturnValue" !in mixin, mixin)
    }

    @Test fun `recipe helper arguments keep their digging identity for later dynamic item queries`() {
        val (source, api) = fixture("stored-ability")
        val probe = put(source, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.common.ItemAbilities;
            import net.neoforged.neoforge.common.ItemAbility;
            class Probe {
                static final ItemAbility SAVED = remember(ItemAbilities.AXE_DIG, 1);
                static ItemAbility remember(ItemAbility action, int count) { return action; }
                boolean check(ItemStack stack, ItemAbility requested) { return stack.canPerformAction(requested); }
                boolean viaField(ItemStack stack) { return stack.canPerformAction(SAVED); }
                boolean unrelated(Foreign stack, ItemAbility requested) { return stack.canPerformAction(requested); }
            }
            class Foreign { boolean canPerformAction(ItemAbility action) { return false; } }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = probe.readText()
        assertTrue("LegacyItemAbilities.AXE_DIG, 1)" in output, output)
        assertTrue("LegacyDigActions.canPerform(stack, requested)" in output, output)
        assertTrue("LegacyDigActions.canPerform(stack, SAVED)" in output, output)
        assertTrue("return stack.canPerformAction(requested);" in output, output)
        val helpers = source.resolve("src/main/java/com/modporter/generated/example/v2612/items")
        val dispatch = helpers.resolve("LegacyDigActions.java").readText()
        assertTrue("stack.canPerformAction(ability)" in dispatch && "vanillaKind(stack.getItem(), kind)" in dispatch, dispatch)
        assertTrue("Items.IRON_AXE" in helpers.resolve("LegacyTieredItems.java").readText())
    }

    @Test fun `axe dig outside a stack query or with axe ability overrides refuses atomically`() {
        val cases = listOf(
            listOf("package example; class Probe { Object m() { return net.neoforged.neoforge.common.ItemAbilities.AXE_DIG; } }") to "outside an ItemStack#canPerformAction query",
            listOf(
                "package example; class Probe { boolean m(net.minecraft.world.item.ItemStack stack) { return stack.canPerformAction(net.neoforged.neoforge.common.ItemAbilities.AXE_DIG); } }",
                """
                package example;
                public class Paxel extends net.minecraft.world.item.AxeItem {
                    public Paxel(Properties properties) { super(properties); }
                    @Override public boolean canPerformAction(net.minecraft.world.item.ItemStack stack, net.neoforged.neoforge.common.ItemAbility ability) { return false; }
                }
                """,
            ) to "canPerformAction overrides",
        )
        for ((index, case) in cases.withIndex()) {
            val (source, api) = fixture("axe-refused$index")
            case.first.forEachIndexed { file, text -> put(source, "src/main/java/example/${if (file == 0) "Probe" else "Paxel"}.java", text) }
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { case.second in it }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `private recipe-manager helpers and single-source private fields dispatch through Level`() {
        val (source, api) = fixture("carriers")
        val carriers = put(source, "src/main/java/example/Carriers.java", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.item.crafting.*;
            import net.minecraft.resources.ResourceLocation;
            import java.util.*;
            class Carriers {
                private final RecipeManager manager;
                Carriers(Level level) {
                    this.manager = level.getRecipeManager();
                }
                List<RecipeHolder<Cooking>> all() {
                    return manager.getAllRecipesFor(Types.COOKING.get());
                }
                Optional<RecipeHolder<?>> viaLocalHelper(Level level, ResourceLocation a, ResourceLocation b) {
                    RecipeManager rm = level.getRecipeManager();
                    load(rm, a);
                    return load(rm, b);
                }
                private Optional<RecipeHolder<?>> load(RecipeManager recipeManager, ResourceLocation id) {
                    return recipeManager.byKey(id);
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = carriers.readText()
        assertTrue(out.contains("private final net.minecraft.world.level.Level manager;"), out)
        assertTrue(out.contains("this.manager = level;"), out)
        assertTrue(out.contains("return $lookup.of(manager).getAllRecipesFor(Types.COOKING.get());"), out)
        assertTrue(out.contains("net.minecraft.world.level.Level rm = level;"), out)
        assertTrue(out.contains("private Optional<RecipeHolder<?>> load(net.minecraft.world.level.Level recipeManager, Identifier id)"), out)
        assertTrue(out.contains("return $lookup.of(recipeManager).byKey("), out)

        val (badSource, badApi) = fixture("carriers-escape")
        put(badSource, "src/main/java/example/BadCarriers.java", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.item.crafting.*;
            import net.minecraft.resources.ResourceLocation;
            import java.util.*;
            class BadCarriers {
                Optional<RecipeHolder<?>> mixed(Level level, RecipeManager unknown, ResourceLocation id) {
                    RecipeManager rm = level.getRecipeManager();
                    load(unknown, id);
                    return load(rm, id);
                }
                private Optional<RecipeHolder<?>> load(RecipeManager recipeManager, ResourceLocation id) {
                    return recipeManager.byKey(id);
                }
            }
        """)
        val before = snapshot(badSource)
        val badResult = apply(badSource, badApi)
        assertTrue(badResult.errors.any { "escapes the supported recipe lookups" in it }, badResult.errors.joinToString())
        assertEquals(before, snapshot(badSource))
    }

    @Test fun `switch-pattern guarded recipe list and null-only getResultItem check pass while unguarded value reads refuse`() {
        val (source, api) = fixture("switch-crawl")
        put(api, "net/minecraft/world/item/crafting/ShapelessRecipe.java", """
            package net.minecraft.world.item.crafting;
            public class ShapelessRecipe implements CraftingRecipe {
                @Override public boolean matches(RecipeInput input, net.minecraft.world.level.Level level) { return false; }
                @Override public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/CustomRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class CustomRecipe implements CraftingRecipe {
                public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class AbstractCookingRecipe implements Recipe<RecipeInput> {
                public net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider registries) { return null; }
            }
        """)
        val crawler = put(source, "src/main/java/example/Crawler.java", """
            package example;
            import java.util.*;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            public class Crawler {
                private static final List<Recipe<?>> toDigest = new ArrayList<>();
                public static void scan(Collection<RecipeHolder<?>> holders, HolderLookup.Provider access) {
                    for (RecipeHolder<?> holder : holders) {
                        Recipe<?> recipe = holder.value();
                        if (recipe.getResultItem(access) == null) throw new IllegalStateException();
                        boolean isMisc = false;
                        switch (recipe) {
                            case ShapedRecipe sr -> {}
                            case ShapelessRecipe sr -> {}
                            case CustomRecipe cr -> {}
                            case AbstractCookingRecipe acr -> {}
                            default -> isMisc = true;
                        }
                        if (!isMisc) toDigest.add(recipe);
                    }
                    for (Recipe<?> r : toDigest) digest(r, access);
                }
                private static void digest(Recipe<?> recipe, HolderLookup.Provider access) {
                    ItemStack out = recipe.getResultItem(access);
                    if (out == null) throw new IllegalStateException();
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val table = "com.modporter.generated.example.v2612.recipes.LegacyRecipeResults"
        val out = crawler.readText()
        assertTrue(out.contains("$table.getResultItemOrEmpty(recipe, access) == null") ||
            out.contains("$table.getResultItemOrEmpty(holder, access) == null"), out)
        assertTrue(out.contains("$table.getResultItem(recipe, access)"), out)
        val resultsSrc = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeResults.java").readText()
        assertTrue(resultsSrc.contains("public static ItemStack getResultItemOrEmpty(RecipeHolder<?> holder, HolderLookup.Provider registries)"), resultsSrc)
        val lenientBody = resultsSrc.substringAfter("private static ItemStack resultOrEmpty(").substringBefore("private static ItemStack smithingTrimPreview(")
        assertTrue(lenientBody.contains("if (id == null) {\n                return ItemStack.EMPTY;\n            }"), lenientBody)
        assertFalse(lenientBody.contains("26.1.2 TransmuteRecipe needs its recipe id"), lenientBody)
        val strictBody = resultsSrc.substringAfter("private static ItemStack result(")
        assertTrue(strictBody.contains("throw new IllegalStateException(\"26.1.2 TransmuteRecipe needs its recipe id for a 1.21.1 result\");"), strictBody)
        assertTrue(resultsSrc.contains("throw new IllegalStateException(\"1.21.1 Recipe#getResultItem has no 26.1.2 result for recipe class \" + type.getName());"), resultsSrc)

        // Negative: reading the ItemStack value from an arbitrary holder (not just null-checking) must still refuse.
        val (badSource, badApi) = fixture("switch-crawl-refuse")
        put(badSource, "src/main/java/example/BadCrawler.java", """
            package example;
            import java.util.*;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            public class BadCrawler {
                public static ItemStack readAny(Collection<RecipeHolder<?>> holders, HolderLookup.Provider access) {
                    for (RecipeHolder<?> holder : holders) {
                        return holder.value().getResultItem(access);
                    }
                    return null;
                }
            }
        """)
        val beforeBad = snapshot(badSource)
        val badRes = apply(badSource, badApi)
        assertTrue(badRes.errors.any { "has no 26.1.2 result table" in it }, badRes.errors.joinToString())
        assertEquals(beforeBad, snapshot(badSource))
    }

    @Test fun `EmiRegistry getRecipeManager rewrites to LegacyRecipeLookup of getRecipeMap`() {
        val (source, api) = fixture("emi-recipe-manager")
        put(api, "dev/emi/emi/api/EmiRegistry.java", """
            package dev.emi.emi.api;
            import net.minecraft.world.item.crafting.RecipeManager;
            public interface EmiRegistry { RecipeManager getRecipeManager(); }
        """)
        val plugin = put(source, "src/main/java/example/EmiPlugin.java", """
            package example;
            import dev.emi.emi.api.EmiRegistry;
            import net.minecraft.world.item.crafting.RecipeManager;
            import net.minecraft.world.item.crafting.RecipeType;
            public class EmiPlugin {
                void register(EmiRegistry registry, RecipeType<?> type) {
                    RecipeManager manager = registry.getRecipeManager();
                    manager.getAllRecipesFor(type);
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = plugin.readText()
        val helper = "com.modporter.generated.example.v2612.recipes.LegacyRecipeLookup"
        assertTrue(out.contains("$helper manager = $helper.of(registry.getRecipeMap());"), out)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeLookup.java").readText()
        assertTrue(generated.contains("public static LegacyRecipeLookup of(RecipeMap recipes)"), generated)
    }

    @Test fun `RecipeBookComponent setupGhostRecipe getResultItem resolves cleanly via getResultItemOrEmpty`() {
        val (source, api) = fixture("ghost-recipe-result")
        put(api, "net/minecraft/client/gui/screens/recipebook/RecipeBookComponent.java", """
            package net.minecraft.client.gui.screens.recipebook;
            import java.util.List;
            import net.minecraft.world.inventory.Slot;
            import net.minecraft.world.item.crafting.RecipeHolder;
            public class RecipeBookComponent {
                public void setupGhostRecipe(RecipeHolder<?> recipe, List<Slot> slots) {}
            }
        """)
        put(api, "net/minecraft/world/inventory/Slot.java", "package net.minecraft.world.inventory; public class Slot {}")
        val comp = put(source, "src/main/java/example/CustomBookComponent.java", """
            package example;
            import java.util.List;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
            import net.minecraft.world.inventory.Slot;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeHolder;
            public class CustomBookComponent extends RecipeBookComponent {
                @Override
                public void setupGhostRecipe(RecipeHolder<?> recipe, List<Slot> slots) {
                    ItemStack result = recipe.value().getResultItem(Minecraft.getInstance().level.registryAccess());
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = comp.readText()
        val table = "com.modporter.generated.example.v2612.recipes.LegacyRecipeResults"
        assertTrue(out.contains("$table.getResultItemOrEmpty(recipe, "), out)
    }

    @Test fun `Optional of and ofNullable getRecipeManager flatMap rewrite while escaping map refuses`() {
        val (source, api) = fixture("optional-flatmap-recipe-manager")
        val helper = "com.modporter.generated.example.v2612.recipes.LegacyRecipeLookup"
        val user = put(source, "src/main/java/example/OptionalLookup.java", """
            package example;
            import java.util.Optional;
            import net.minecraft.world.item.crafting.RecipeHolder;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.Level;
            public class OptionalLookup {
                Optional<RecipeHolder<Cooking>> ofQuery(Level level, RecipeType<Cooking> type, Input input) {
                    return Optional.of(level.getRecipeManager())
                        .flatMap(manager -> manager.getRecipeFor(type, input, level));
                }
                Optional<Cooking> ofNullableQuery(Level level, RecipeType<Cooking> type, Input input) {
                    return Optional.ofNullable(level.getRecipeManager())
                        .flatMap(manager -> manager.getRecipeFor(type, input, level)).map(RecipeHolder::value);
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = user.readText()
        val normalized = out.replace(Regex("\\s+"), " ").replace(" .", ".")
        assertTrue(normalized.contains("Optional.of(level).flatMap(manager -> $helper.of(manager).getRecipeFor(type, input, level))"), out)
        assertFalse(out.contains("ofNullable("), out)
        assertFalse(out.contains("getRecipeManager"), out)

        val (badSource, badApi) = fixture("optional-escape-recipe-manager")
        val escaping = put(badSource, "src/main/java/example/EscapingLookup.java", """
            package example;
            import java.util.Optional;
            import net.minecraft.world.item.crafting.RecipeManager;
            import net.minecraft.world.level.Level;
            public class EscapingLookup {
                Optional<RecipeManager> escape(Level level) {
                    return Optional.of(level.getRecipeManager()).map(manager -> manager);
                }
            }
        """)
        val beforeBad = escaping.readText()
        val badResult = apply(badSource, badApi)
        assertTrue(badResult.errors.any { "escapes the supported recipe lookups" in it }, badResult.errors.joinToString())
        assertEquals(beforeBad, escaping.readText())
    }
}
