package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemRecipeContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `static result holder lookup scans the source graph once and keeps units separate`() {
        val (source, api) = fixture("indexed")
        val java = source.resolve("src/main/java")
        val imports = """
            package demo;
            import net.minecraft.world.InteractionResultHolder;
            import net.minecraft.world.item.ItemStack;
        """.trimIndent()
        val helper = put(java, "demo/Utility.java", """
            $imports
            class Utility {
                static InteractionResultHolder<ItemStack> box(ItemStack stack) {
                    return InteractionResultHolder.pass(stack);
                }
                static int box(int other) { return other; }
            }
        """)
        val caller = put(java, "demo/Consumer.java", """
            $imports
            class Consumer {
                void use(ItemStack value) {
                    InteractionResultHolder<ItemStack> held = Utility.box(value);
                }
            }
        """)
        val unrelated = put(java, "demo/Other.java", """
            package demo;
            class Other { int use() { return Utility.box(5); } }
        """)
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, config))
        types.add(JavaParserTypeSolver(java, config))
        types.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val files = listOf(helper, caller, unrelated).map { parser.parse(it).result.orElseThrow() }
        var scans = 0
        val sourceGraph = object : AbstractList<com.github.javaparser.ast.CompilationUnit>() {
            override val size = files.size
            override fun get(index: Int) = files[index].also { scans++ }
        }
        val results = com.modporter.rules.neoforge1211to2612.Neo2612ItemUseResults(source,
            com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins(), emptySet())
        val index = com.modporter.rules.neoforge1211to2612.Neo2612ItemContracts.retainedStaticHolders(sourceGraph, types, results)
        assertEquals(2, index.size)
        assertNull(index[files[2]])
        assertNull(index[files[0].clone()])
        for (file in files) index[file].orEmpty().forEach { it() }
        assertContains(files[0].toString(), "LegacyItemUseResults.Holder box(ItemStack stack)")
        assertContains(files[0].toString(), "InteractionResult.PASS")
        assertContains(files[1].toString(), "LegacyItemUseResults.Holder held = Utility.box(value)")
        assertContains(files[2].toString(), "Utility.box(5)")
        assertEquals(files.size * 2, scans)
    }
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }

    /** 1.21.1 declaration shapes the rules bind to; bodies are irrelevant to the source rewrite. */
    private fun fixture(label: String): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level implements LevelReader { public final boolean isClientSide = false; }")
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader {}")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }")
        put(api, "net/minecraft/world/InteractionResultHolder.java", """
            package net.minecraft.world;
            public class InteractionResultHolder<T> {
                public static <T> InteractionResultHolder<T> success(T value) { return null; }
                public static <T> InteractionResultHolder<T> consume(T value) { return null; }
                public static <T> InteractionResultHolder<T> pass(T value) { return null; }
                public static <T> InteractionResultHolder<T> fail(T value) { return null; }
                public static <T> InteractionResultHolder<T> sidedSuccess(T value, boolean client) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemUtils.java", """
            package net.minecraft.world.item;
            public class ItemUtils { public static net.minecraft.world.InteractionResultHolder<ItemStack> startUsingInstantly(net.minecraft.world.level.Level level,
                net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) { return null; } }
        """)
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level() { return null; } }")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity { public boolean isCreative() { return false; } }")
        put(api, "net/neoforged/neoforge/common/extensions/IItemStackExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemStackExtension {
                default boolean hasCraftingRemainingItem() { return false; }
                default net.minecraft.world.item.ItemStack getCraftingRemainingItem() { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/common/extensions/IItemExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemExtension {
                default boolean hasCraftingRemainingItem(net.minecraft.world.item.ItemStack stack) { return false; }
                default net.minecraft.world.item.ItemStack getCraftingRemainingItem(net.minecraft.world.item.ItemStack stack) { return null; }
                default int getBurnTime(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.crafting.RecipeType<?> type) { return 0; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension {
                public static final ItemStack EMPTY = new ItemStack();
                public void onCraftedBy(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player, int count) {}
                public ItemStack copy() { return this; }
                public Item getItem() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension, net.minecraft.world.level.ItemLike {
                public Item() {}
                public Item(Properties properties) {}
                public void onCraftedBy(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player) {}
                public boolean canAttackBlock(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.Level level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.entity.player.Player player) { return true; }
                public boolean hurtEnemy(ItemStack stack, net.minecraft.world.entity.LivingEntity target, net.minecraft.world.entity.LivingEntity attacker) { return false; }
                public net.minecraft.world.InteractionResultHolder<ItemStack> use(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player,
                    net.minecraft.world.InteractionHand hand) { return null; }
                public static class Properties { public Properties attributes(Object modifiers) { return this; } }
            }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity { public net.minecraft.world.item.ItemStack getItemInHand(net.minecraft.world.InteractionHand hand) { return null; } }
        """)
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties { public static Properties of() { return new Properties(); } } }")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/world/item/Tier.java", "package net.minecraft.world.item; public interface Tier {}")
        put(api, "net/minecraft/world/item/Tiers.java", "package net.minecraft.world.item; public enum Tiers implements Tier { IRON }")
        put(api, "net/minecraft/world/item/TieredItem.java", """
            package net.minecraft.world.item;
            public class TieredItem extends Item { public TieredItem(Tier tier, Item.Properties properties) { super(properties); } public Tier getTier() { return null; } }
        """)
        put(api, "net/minecraft/world/item/PickaxeItem.java", "package net.minecraft.world.item; public class PickaxeItem extends DiggerItem { public PickaxeItem(Tier tier, Item.Properties properties) { super(tier, null, properties); } }")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item SUGAR = new Item(); }")
        put(api, "net/minecraft/world/item/crafting/RecipeType.java", "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static final Ingredient EMPTY = new Ingredient();
                public static Ingredient of(net.minecraft.world.level.ItemLike... items) { return null; }
                public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; public static final Object BLOCK = null; }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<R> {
                public static <R> DeferredRegister<R> create(Object registry, String namespace) { return null; }
                public <I extends R> DeferredHolder<R, I> register(String name, java.util.function.Supplier<I> factory) { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/common/SimpleTier.java", """
            package net.neoforged.neoforge.common;
            public class SimpleTier implements net.minecraft.world.item.Tier {
                public SimpleTier(net.minecraft.tags.TagKey<?> incorrect, int uses, float speed, float bonus, int enchantment,
                    java.util.function.Supplier<net.minecraft.world.item.crafting.Ingredient> repair) {}
            }
        """)
        put(api, "net/minecraft/world/item/DiggerItem.java", """
            package net.minecraft.world.item;
            public class DiggerItem extends TieredItem {
                public DiggerItem(Tier tier, net.minecraft.tags.TagKey<?> blocks, Item.Properties properties) { super(tier, properties); }
                public static Object createAttributes(Tier tier, float damage, float speed) { return null; }
                @Override public boolean hurtEnemy(ItemStack stack, net.minecraft.world.entity.LivingEntity target, net.minecraft.world.entity.LivingEntity attacker) { return true; }
            }
        """)
        put(api, "net/minecraft/world/item/SwordItem.java", """
            package net.minecraft.world.item;
            public class SwordItem extends TieredItem {
                public SwordItem(Tier tier, Item.Properties properties) { super(tier, properties); }
                public static Object createAttributes(Tier tier, int damage, float speed) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/AxeItem.java", "package net.minecraft.world.item; public class AxeItem extends DiggerItem { public AxeItem(Tier tier, Item.Properties properties) { super(tier, null, properties); } }")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block implements net.minecraft.world.level.ItemLike { public Block() {} public Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties properties) {} public String getDescriptionId() { return null; } }")
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } public net.minecraft.resources.ResourceLocation getId() { return null; } }")
        put(api, "net/minecraft/world/item/BlockItem.java", """
            package net.minecraft.world.item;
            public class BlockItem extends Item {
                public BlockItem(net.minecraft.world.level.block.Block block, Item.Properties properties) { super(properties); }
                public String getDescriptionId() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemNameBlockItem.java", """
            package net.minecraft.world.item;
            public class ItemNameBlockItem extends BlockItem { public ItemNameBlockItem(net.minecraft.world.level.block.Block block, Item.Properties properties) { super(block, properties); } }
        """)
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation { public String getPath() { return null; } }")
        put(api, "net/minecraft/world/item/crafting/RecipeHolder.java", """
            package net.minecraft.world.item.crafting;
            public final class RecipeHolder<T> {
                public RecipeHolder(net.minecraft.resources.ResourceLocation id, T value) {}
                public net.minecraft.resources.ResourceLocation id() { return null; }
                public T value() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeManager.java", """
            package net.minecraft.world.item.crafting;
            public class RecipeManager { public java.util.Optional<RecipeHolder<?>> byKey(net.minecraft.resources.ResourceLocation id) { return java.util.Optional.empty(); } }
        """)
        put(api, "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java", "package net.minecraft.world.level.storage.loot.predicates; public interface LootItemCondition {}")
        put(api, "com/mojang/datafixers/Products.java", """
            package com.mojang.datafixers;
            public final class Products {
                public static final class P1<F, T1> {
                    public <R> Object apply(Object instance, java.util.function.Function<T1, R> function) { return null; }
                    public <T2> P2<F, T1, T2> and(T2 field) { return null; }
                }
                public static final class P2<F, T1, T2> { public <R> Object apply(Object instance, java.util.function.BiFunction<T1, T2, R> function) { return null; } }
            }
        """)
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            public final class RecordCodecBuilder { public static final class Instance<O> {} public static final class Mu<O> {} }
        """)
        put(api, "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java", "package net.neoforged.neoforge.common.loot; public interface IGlobalLootModifier { int DEFAULT_PRIORITY = 1000; }")
        put(api, "net/neoforged/neoforge/common/loot/LootModifier.java", """
            package net.neoforged.neoforge.common.loot;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            public abstract class LootModifier implements IGlobalLootModifier {
                protected LootModifier(LootItemCondition[] conditions) {}
                protected static <T extends LootModifier> com.mojang.datafixers.Products.P1<RecordCodecBuilder.Mu<T>, LootItemCondition[]> codecStart(RecordCodecBuilder.Instance<T> instance) { return null; }
            }
        """)
        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `crafting remainders craft notifications and recipe keys bind to their target declarations`() {
        val (source, api) = fixture("accepted")
        val machine = put(source, "src/main/java/example/Machine.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.crafting.*;
            import net.minecraft.resources.ResourceLocation;
            public class Machine {
                Player player;
                ResourceLocation last;
                void finish(ItemStack stack, RecipeManager manager, RecipeHolder<?> holder) {
                    if (!stack.hasCraftingRemainingItem()) return;
                    drop(stack.getCraftingRemainingItem().copy());
                    stack.onCraftedBy(this.player.level(), this.player, 3);
                    last = holder.id();
                    manager.byKey(last);
                    java.util.function.Function<RecipeHolder<?>, ResourceLocation> ids = RecipeHolder::id;
                    new RecipeHolder<>(last, holder.value());
                }
                void drop(ItemStack stack) {}
            }
        """)
        val tube = put(source, "src/main/java/example/Tube.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            public class Tube extends Item {
                @Override public void onCraftedBy(ItemStack stack, Level level, Player player) { level.toString(); super.onCraftedBy(stack, level, player); }
            }
        """)
        val seeds = put(source, "src/main/java/example/Seeds.java", """
            package example;
            import net.minecraft.world.item.ItemNameBlockItem;
            public class Seeds extends ItemNameBlockItem { public Seeds(net.minecraft.world.level.block.Block block, Properties properties) { super(block, properties); } }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = machine.readText()
        assertTrue(output.contains("if (!(stack.getCraftingRemainder() != null)) return;"), output)
        assertTrue(output.contains("drop(java.util.Optional.ofNullable(stack.getCraftingRemainder()).map(net.minecraft.world.item.ItemStackTemplate::create).orElse(net.minecraft.world.item.ItemStack.EMPTY).copy());"), output)
        assertTrue(output.contains("stack.onCraftedBy(this.player, 3);"), output)
        assertTrue(output.contains("last = holder.id().identifier();"), output)
        assertTrue(output.contains("manager.byKey(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, last));"), output)
        assertTrue(output.contains("modporterRecipe -> modporterRecipe.id().identifier();"), output)
        assertTrue(output.contains("new RecipeHolder<>(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, last), holder.value());"), output)
        val item = tube.readText()
        assertTrue(item.contains("public void onCraftedBy(ItemStack stack, Player player)"), item)
        assertTrue(item.contains("net.minecraft.world.level.Level level = player.level();"), item)
        assertTrue(item.contains("super.onCraftedBy(stack, player);"), item)
        val block = seeds.readText()
        assertTrue(block.contains("import net.minecraft.world.item.BlockItem;") && block.contains("extends BlockItem"), block)
    }

    @Test fun `tools move tier attribute contracts into the target tool properties`() {
        val (source, api) = fixture("tools")
        val knife = put(source, "src/main/java/example/Knife.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.core.BlockPos;
            public class Knife extends DiggerItem {
                static final net.minecraft.tags.TagKey<Object> MINEABLE = new net.minecraft.tags.TagKey<>();
                public Knife(Tier tier, float damage, float speed, Properties properties) {
                    super(tier, MINEABLE, properties.attributes(DiggerItem.createAttributes(tier, damage, speed)));
                }
                @Override public boolean canAttackBlock(BlockState state, Level level, BlockPos pos, Player player) { return !player.isCreative(); }
                @Override public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) { return true; }
            }
        """)
        val tools = put(source, "src/main/java/example/Tools.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Tools {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "example");
                static final DeferredHolder<Item, AxeItem> REGISTERED_AXE = ITEMS.register("axe", () -> new AxeItem(
                    Tiers.IRON, defaultBuilder().attributes(DiggerItem.createAttributes(Tiers.IRON, 6.0F, -3.1F))));
                static Item.Properties defaultBuilder() { return new Item.Properties(); }
                static Item sword() { return new SwordItem(Tiers.IRON, new Item.Properties().attributes(SwordItem.createAttributes(Tiers.IRON, 3, -2.4F))); }
                static Item axe() { return new AxeItem(Tiers.IRON, new Item.Properties().attributes(DiggerItem.createAttributes(Tiers.IRON, 6.0F, -3.1F))); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = knife.readText()
        // A wildcard import cannot carry the generated helper, so the rename qualifies it.
        assertTrue(output.contains("extends com.modporter.generated.example.v2612.items.LegacyDiggerItem"), output)
        assertTrue(output.contains("super(tier, properties.tool(tier, MINEABLE, damage, speed, 0.0F));"), output)
        assertTrue(output.contains("canDestroyBlock(net.minecraft.world.item.ItemStack modporterStack, BlockState state, Level level, BlockPos pos, net.minecraft.world.entity.LivingEntity modporterUser)"), output)
        assertTrue(output.contains("if (!(modporterUser instanceof net.minecraft.world.entity.player.Player))") &&
            output.contains("return super.canDestroyBlock(modporterStack, state, level, pos, modporterUser);"), output)
        assertTrue(output.contains("net.minecraft.world.entity.player.Player player = (net.minecraft.world.entity.player.Player) modporterUser;"), output)
        assertTrue(output.contains("public void hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {") && output.contains("return;"), output)
        val factories = tools.readText()
        assertTrue(factories.contains("new com.modporter.generated.example.v2612.items.LegacySwordItem(ToolMaterial.IRON, new Item.Properties().sword(ToolMaterial.IRON, 3, -2.4F))"), factories)
        assertTrue(factories.contains("new AxeItem(ToolMaterial.IRON, 6.0F, -3.1F, new Item.Properties())"), factories)
        assertContains(factories.replace(Regex("\\(\\s+"), "("),
            "new AxeItem(ToolMaterial.IRON, 6.0F, -3.1F, defaultBuilder().setId(")
        assertContains(factories, ".useItemDescriptionPrefix())")
        for (helper in listOf("LegacyTieredItem", "LegacyDiggerItem", "LegacySwordItem")) {
            assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/$helper.java").exists(), helper)
        }
    }

    @Test fun `forwarded digger properties keep caller attributes and pickaxe queries preserve the distinct subtype`() {
        val (source, api) = fixture("forwarded-digger")
        val item = put(source, "src/main/java/example/Chisel.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Chisel extends DiggerItem {
                static final net.minecraft.tags.TagKey<Object> WORK = new net.minecraft.tags.TagKey<>();
                public Chisel(Tier tier, Item.Properties settings) { super(tier, WORK, settings); }
            }
        """)
        val registry = put(source, "src/main/java/example/Tools.java", """
            package example;
            import net.minecraft.world.item.*;
            class Tools {
                static Item.Properties props(Tier material) {
                    return new Item.Properties().attributes(Chisel.createAttributes(material, 0.5F, -2.0F));
                }
                static boolean mine(ItemStack stack) {
                    return stack.getItem() instanceof PickaxeItem || stack.getItem() instanceof AxeItem;
                }
            }
            class Miner extends PickaxeItem {
                Miner(Tier tier, Item.Properties p) { super(tier, p.attributes(DiggerItem.createAttributes(tier, 2.0F, -2.5F))); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = registry.readText()
        val pkg = "com.modporter.generated.example.v2612.items"
        assertTrue("extends $pkg.LegacyDiggerItem" in item.readText() && "super(tier, WORK, settings);" in item.readText(), item.readText())
        assertTrue("extends $pkg.LegacyPickaxeItem" in output, output)
        assertTrue("$pkg.LegacyToolAttributes.createAttributes(material, 0.5F, -2.0F)" in output, output)
        assertTrue("$pkg.LegacyTieredItems.tier(stack.getItem(), $pkg.LegacyTieredItems.Kind.PICKAXE) != null ||" in output, output)
        val helpers = source.resolve("src/main/java/com/modporter/generated/example/v2612/items")
        val table = helpers.resolve("LegacyTieredItems.java").readText()
        assertTrue("table.put(Items.IRON_PICKAXE, new Entry(Kind.PICKAXE, ToolMaterial.IRON));" in table, table)
        assertTrue("item instanceof LegacyPickaxeItem" in table && "item instanceof LegacyDiggerItem" !in table, table)
        assertTrue("if (item == null) return null;" in table, table)
        val diggers = helpers.resolve("LegacyDiggerItem.java").readText()
        assertTrue("Tool.Rule.minesAndDrops" in diggers && ".attributes(" !in diggers, diggers)
    }

    @Test fun `tier tests read the 1_21_1 tier table and project axes capture their material`() {
        val (source, api) = fixture("tiers")
        val tools = put(source, "src/main/java/example/Tools.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Tools {
                static boolean has(ItemStack stack, Tier tier) {
                    Item item = stack.getItem();
                    if (item instanceof TieredItem tiered && tier.equals(tiered.getTier())) {
                        return true;
                    }
                    return item instanceof AxeItem axe && tier.equals(axe.getTier());
                }
                static boolean tiered(ItemStack stack) { return stack.getItem() instanceof TieredItem; }
                static Item axe() { return new AxeItem(Tiers.IRON, new Item.Properties().attributes(DiggerItem.createAttributes(Tiers.IRON, 6.0F, -3.1F))); }
            }
            class BigAxe extends AxeItem {
                BigAxe(Item.Properties properties) { super(Tiers.IRON, properties.attributes(DiggerItem.createAttributes(Tiers.IRON, 7.0F, -3.0F))); }
                Tier tier() { return getTier(); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = tools.readText()
        val helper = "com.modporter.generated.example.v2612.items.LegacyTieredItems"
        assertTrue("net.minecraft.world.item.ToolMaterial modporterTier = $helper.tier(item, $helper.Kind.TIERED);" in output, output)
        assertTrue("if (modporterTier != null && tier.equals(modporterTier))" in output, output)
        assertTrue("net.minecraft.world.item.ToolMaterial modporterTier1 = $helper.tier(item, $helper.Kind.AXE);" in output &&
            "return modporterTier1 != null && tier.equals(modporterTier1);" in output, output)
        assertTrue("return $helper.tier(stack.getItem(), $helper.Kind.TIERED) != null;" in output, output)
        assertTrue("$helper.capture(new AxeItem(ToolMaterial.IRON, 6.0F, -3.1F, new Item.Properties()), ToolMaterial.IRON)" in output, output)
        assertTrue("super(ToolMaterial.IRON, 7.0F, -3.0F, properties);" in output && "$helper.capture(this, ToolMaterial.IRON);" in output, output)
        assertTrue("return $helper.tierOf(this);" in output, output)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyTieredItems.java").readText()
        assertTrue("table.put(Items.WOODEN_SWORD, new Entry(Kind.SWORD, ToolMaterial.WOOD));" in generated, generated)
        assertTrue("table.put(Items.NETHERITE_HOE, new Entry(Kind.HOE, ToolMaterial.NETHERITE));" in generated, generated)
        // 26.1.2-new vanilla tools answer their 26.1.2 material; nothing else stops a held-item query.
        assertTrue("table.put(Items.COPPER_AXE, new Entry(Kind.AXE, ToolMaterial.COPPER));" in generated &&
            "table.put(Items.NETHERITE_SPEAR, new Entry(Kind.SPEAR, ToolMaterial.NETHERITE));" in generated, generated)
        assertFalse("throw new IllegalStateException(\"1.21.1 had no TieredItem answer" in generated, generated)
        assertEquals(3, result.notes.count { "a 1.21.1 TieredItem query answers from LegacyTieredItems" in it.text }, result.notes.joinToString())
    }

    @Test fun `a cooking recipe's first ingredient is its 26_1_2 input and an override refuses`() {
        val (source, api) = fixture("cooking")
        put(api, "net/minecraft/core/NonNullList.java", "package net.minecraft.core; public class NonNullList<E> extends java.util.AbstractList<E> { public E get(int i) { return null; } public int size() { return 0; } }")
        put(api, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class AbstractCookingRecipe { public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } }
        """)
        val serializer = put(source, "src/main/java/example/CookingSerializer.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            public class CookingSerializer<T extends ModCooking> {
                Ingredient first(T recipe) { return recipe.getIngredients().get(0); }
            }
            abstract class ModCooking extends AbstractCookingRecipe {}
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("Ingredient first(T recipe) { return recipe.input(); }" in serializer.readText(), serializer.readText())
        val (refused, refusedApi) = fixture("cookingOverride")
        put(refusedApi, "net/minecraft/core/NonNullList.java", "package net.minecraft.core; public class NonNullList<E> extends java.util.AbstractList<E> { public E get(int i) { return null; } public int size() { return 0; } }")
        put(refusedApi, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class AbstractCookingRecipe { public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } }
        """)
        put(refused, "src/main/java/example/CookingSerializer.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            public class CookingSerializer<T extends ModCooking> {
                Ingredient first(T recipe) { return recipe.getIngredients().get(0); }
            }
            abstract class ModCooking extends AbstractCookingRecipe {}
            abstract class Special extends ModCooking { @Override public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } }
        """)
        assertTrue(apply(refused, refusedApi).errors.any { "may answer for this receiver" in it })
    }

    /**
     * Aether AetherCookingSerializer: the getter lambda of a record codec on a 26.1.2-shaped AbstractCookingRecipe (no
     * getIngredients); JavaParser leaves the lambda parameter at forGetter's unbound O, javac fixes O from the codec field.
     */
    @Test fun `a record codec getter lambda types its cooking recipe from the built codec`() {
        val (source, api) = fixture("cookingGetter")
        put(api, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class AbstractCookingRecipe { public Ingredient input() { return null; } }
        """)
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static final com.mojang.serialization.Codec<Ingredient> CODEC_NONEMPTY = null; }
        """)
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public class Codec<A> { public MapCodec<A> fieldOf(String name) { return null; } }")
        put(api, "com/mojang/serialization/MapCodec.java", """
            package com.mojang.serialization;
            public class MapCodec<A> { public <O> com.mojang.serialization.codecs.RecordCodecBuilder<O, A> forGetter(java.util.function.Function<O, A> getter) { return null; } }
        """)
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            public final class RecordCodecBuilder<O, F> {
                public static <O> com.mojang.serialization.MapCodec<O> mapCodec(java.util.function.Function<Instance<O>, Object> builder) { return null; }
                public static final class Instance<O> { public <T1> P1<O, T1> group(RecordCodecBuilder<O, T1> t1) { return null; } }
                public static final class P1<O, T1> { public Object apply(Instance<O> instance, java.util.function.Function<T1, O> function) { return null; } }
            }
        """)
        val serializer = put(source, "src/main/java/example/CookingSerializer.java", """
            package example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.crafting.*;
            public class CookingSerializer<T extends ModCooking> {
                private final MapCodec<T> codec;
                public CookingSerializer(java.util.function.Function<Ingredient, T> factory) {
                    this.codec = RecordCodecBuilder.mapCodec((instance) -> instance.group(
                        Ingredient.CODEC_NONEMPTY.fieldOf("ingredient").forGetter((recipe) -> recipe.getIngredients().get(0))
                    ).apply(instance, factory));
                }
                Ingredient first(T recipe) { return recipe.getIngredients().get(0); }
            }
            abstract class ModCooking extends AbstractCookingRecipe {}
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = serializer.readText()
        assertTrue(".forGetter((recipe) -> recipe.input())" in text, text)
        assertTrue("Ingredient first(T recipe) { return recipe.input(); }" in text, text)
    }

    @Test fun `item particle stacks become item templates and an empty stack still throws`() {
        val (source, api) = fixture("particles")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension {
                public static final ItemStack EMPTY = new ItemStack(null, 0);
                public ItemStack(net.minecraft.world.level.ItemLike item) { }
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) { }
                public void onCraftedBy(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player, int count) {}
                public ItemStack copy() { return this; }
                public Item getItem() { return null; }
            }
        """)
        put(api, "net/minecraft/core/particles/ParticleType.java", "package net.minecraft.core.particles; public class ParticleType<T> {}")
        put(api, "net/minecraft/core/particles/ItemParticleOption.java", """
            package net.minecraft.core.particles;
            public class ItemParticleOption { public ItemParticleOption(ParticleType<ItemParticleOption> type, net.minecraft.world.item.ItemStack stack) {} }
        """)
        val effects = put(source, "src/main/java/example/Effects.java", """
            package example;
            import net.minecraft.core.particles.*;
            import net.minecraft.world.item.*;
            public class Effects {
                static ParticleType<ItemParticleOption> ITEM;
                static Object held(ItemStack stack) { return new ItemParticleOption(ITEM, stack); }
                static Object sugar() { return new ItemParticleOption(ITEM, new ItemStack(Items.SUGAR)); }
                static Object two() { return new ItemParticleOption(ITEM, new ItemStack(Items.SUGAR, 2)); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val helper = "com.modporter.generated.example.v2612.items.LegacyItemParticles"
        val output = effects.readText()
        assertTrue("return new ItemParticleOption(ITEM, $helper.template(stack));" in output, output)
        assertTrue("return new ItemParticleOption(ITEM, $helper.template(Items.SUGAR, 1));" in output, output)
        assertTrue("return new ItemParticleOption(ITEM, $helper.template(Items.SUGAR, 2));" in output, output)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyItemParticles.java").readText()
        assertTrue("throw new IllegalArgumentException(\"Empty stacks are not allowed\");" in generated, generated)
        assertEquals(3, result.notes.count { "keeps the stack's item, count and components as an ItemStackTemplate" in it.text })

        // Preserves live receiver AST nodes inside @OnlyIn(Dist.CLIENT) methods relocated by ClientBoundaries.
        val (clientSrc, clientApi) = fixture("particles-onlyin")
        put(clientApi, "net/minecraft/world/item/ItemStack.java", api.resolve("net/minecraft/world/item/ItemStack.java").readText())
        put(clientApi, "net/minecraft/core/particles/ParticleType.java", "package net.minecraft.core.particles; public class ParticleType<T> {}")
        put(clientApi, "net/minecraft/core/particles/ItemParticleOption.java",
            "package net.minecraft.core.particles; public class ItemParticleOption { public ItemParticleOption(ParticleType<ItemParticleOption> type, net.minecraft.world.item.ItemStack stack) {} }")
        put(clientApi, "net/neoforged/api/distmarker/Dist.java", "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }")
        put(clientApi, "net/neoforged/api/distmarker/OnlyIn.java", "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }")
        val egg = put(clientSrc, "src/main/java/example/Tossed.java", """
            package example;
            import net.minecraft.core.particles.*;
            import net.minecraft.world.item.*;
            import net.neoforged.api.distmarker.*;
            public class Tossed {
                static ParticleType<ItemParticleOption> ITEM;
                public ItemStack getItem() { return ItemStack.EMPTY; }
                @OnlyIn(Dist.CLIENT)
                public Object spark() {
                    return new ItemParticleOption(ITEM, this.getItem());
                }
            }
        """)
        val clientRes = apply(clientSrc, clientApi)
        assertTrue(clientRes.errors.isEmpty(), clientRes.errors.joinToString())
        val eggText = egg.readText()
        assertTrue("LegacyItemParticles.template(" in eggText && "this.getItem()" !in eggText, eggText)
    }

    @Test fun `fire resistant marker reads become the 26_1_2 damage resistance of the fire tag and writes refuse`() {
        fun api(label: String): Pair<Path, Path> {
            val (source, api) = fixture(label)
            put(api, "net/minecraft/core/component/DataComponentType.java", "package net.minecraft.core.component; public class DataComponentType<T> {}")
            put(api, "net/minecraft/core/component/DataComponentHolder.java", """
                package net.minecraft.core.component;
                public interface DataComponentHolder { default boolean has(DataComponentType<?> type) { return false; } default <T> T set(DataComponentType<T> type, T value) { return null; } }
            """)
            put(api, "net/minecraft/core/component/DataComponents.java", """
                package net.minecraft.core.component;
                public class DataComponents { public static final DataComponentType<Object> FIRE_RESISTANT = new DataComponentType<>(); }
            """)
            put(api, "net/minecraft/world/item/ItemStack.java", """
                package net.minecraft.world.item;
                public final class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension, net.minecraft.core.component.DataComponentHolder {
                    public static final ItemStack EMPTY = new ItemStack();
                    public ItemStack copy() { return this; }
                    public Item getItem() { return null; }
                }
            """)
            return source to api
        }
        val (source, api) = api("fire")
        val reader = put(source, "src/main/java/example/Lava.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            class Lava {
                static boolean safe(ItemStack stack) { return stack.has(net.minecraft.core.component.DataComponents.FIRE_RESISTANT); }
                static boolean unsafe(java.util.List<ItemStack> stacks) {
                    return stacks.stream().noneMatch(stack -> stack.has(net.minecraft.core.component.DataComponents.FIRE_RESISTANT));
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("return com.modporter.generated.example.v2612.items.LegacyFireResistance.has(stack);" in reader.readText(), reader.readText())
        assertTrue(".noneMatch(stack -> com.modporter.generated.example.v2612.items.LegacyFireResistance.has(stack))" in reader.readText(), reader.readText())
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyFireResistance.java").readText()
        assertTrue("named.key().equals(DamageTypeTags.IS_FIRE)" in helper, helper)
        val (written, writtenApi) = api("fireWrite")
        put(written, "src/main/java/example/Lava.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            class Lava { static void mark(ItemStack stack) { stack.set(net.minecraft.core.component.DataComponents.FIRE_RESISTANT, new Object()); } }
        """)
        assertTrue(apply(written, writtenApi).errors.any { "only carried as a read" in it })
    }

    @Test fun `tier comparisons need materials that only reference equality told apart`() {
        val (source, api) = fixture("tierEquality")
        put(source, "src/main/java/example/Materials.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.neoforged.neoforge.common.SimpleTier;
            public class Materials {
                static final Tier A = new SimpleTier(null, 250, 6.0F, 2.0F, 14, () -> net.minecraft.world.item.crafting.Ingredient.of(Items.SUGAR));
                static boolean same(Tier tier) { return tier.equals(A); }
            }
        """)
        val before = snapshot(source)
        val result = apply(source, api)
        assertTrue(result.errors.any { "Materials.A and vanilla ToolMaterial.IRON may be equal by value" in it }, result.errors.joinToString())
        assertEquals(before, snapshot(source))
    }

    @Test fun `a used tier without a proven positive enchantment value refuses and an unused one converts`() {
        fun materials(label: String, value: String, use: String): Pair<Path, Path> {
            val (source, api) = fixture(label)
            put(source, "src/main/java/example/Materials.java", """
                package example;
                import net.minecraft.world.item.*;
                import net.neoforged.neoforge.common.SimpleTier;
                public class Materials {
                    static final Tier DULL = new SimpleTier(null, 77, 3.5F, 1.5F, $value, () -> net.minecraft.world.item.crafting.Ingredient.of(Items.SUGAR));
                    $use
                }
            """)
            return source to api
        }
        for ((label, value) in listOf("enchantZero" to "0", "enchantField" to "Materials.VALUE")) {
            val (source, api) = materials(label, value, "static final int VALUE = 3; static Tier dull() { return DULL; }")
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { "1.21.1 tier Materials.DULL has enchantment value $value, which is not a proven positive literal" in it }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
        val (unused, unusedApi) = materials("enchantUnused", "0", "")
        val result = apply(unused, unusedApi)
        assertTrue(result.errors.none { "enchantment value" in it }, result.errors.joinToString())
    }

    @Test fun `extended tool attributes keep the 1_21_1 modifier list after the 26_1_2 tool properties`() {
        val (source, api) = fixture("tool-extended")
        put(api, "net/minecraft/world/item/component/ItemAttributeModifiers.java", """
            package net.minecraft.world.item.component;
            public final class ItemAttributeModifiers {
                public ItemAttributeModifiers withModifierAdded(Object attribute, Object modifier, Object slot) { return this; }
                public ItemAttributeModifiers withTooltip(boolean show) { return this; }
            }
        """)
        put(api, "net/minecraft/world/item/Tier.java", "package net.minecraft.world.item; public interface Tier { float getSpeed(); }")
        put(api, "net/minecraft/world/item/Tiers.java", "package net.minecraft.world.item; public enum Tiers implements Tier { IRON; public float getSpeed() { return 6.0F; } }")
        put(api, "net/minecraft/world/item/DiggerItem.java", """
            package net.minecraft.world.item;
            public class DiggerItem extends TieredItem {
                public DiggerItem(Tier tier, net.minecraft.tags.TagKey<?> blocks, Item.Properties properties) { super(tier, properties); }
                public static net.minecraft.world.item.component.ItemAttributeModifiers createAttributes(Tier tier, float damage, float speed) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/SwordItem.java", """
            package net.minecraft.world.item;
            public class SwordItem extends TieredItem {
                public SwordItem(Tier tier, Item.Properties properties) { super(tier, properties); }
                public static net.minecraft.world.item.component.ItemAttributeModifiers createAttributes(Tier tier, int damage, float speed) { return null; }
            }
        """)
        val giant = put(source, "src/main/java/example/Giant.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class Giant extends SwordItem {
                public static ItemAttributeModifiers giantAttributes(Tier tier, int damage, float speed) {
                    return SwordItem.createAttributes(tier, damage, speed).withModifierAdded("reach", "modifier", "hand");
                }
                public Giant(Tier tier, Item.Properties properties) { super(tier, properties.attributes(giantAttributes(tier, 10, -3.5F))); }
            }
        """)
        val lance = put(source, "src/main/java/example/Lance.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Lance extends SwordItem {
                public Lance(Item.Properties properties) {
                    super(Tiers.IRON, properties.attributes(SwordItem.createAttributes(Tiers.IRON, 3, -2.7F).withModifierAdded("a", "b", "c").withModifierAdded("d", "e", "f")));
                }
            }
        """)
        val speedy = put(source, "src/main/java/example/Speedy.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Speedy extends AxeItem {
                public Speedy(Tier material, Item.Properties properties) {
                    super(material, properties.attributes(DiggerItem.createAttributes(material, 6F, material.getSpeed() * 0.05f - 3.4f)));
                }
            }
        """)
        val training = put(source, "src/main/java/example/TrainingSword.java", """
            package example;
            import net.minecraft.world.item.*;
            public class TrainingSword extends SwordItem {
                public TrainingSword(Item.Properties properties) {
                    super(Tiers.IRON, properties.attributes((SwordItem.createAttributes(Tiers.IRON, 3, 1.0F)).withTooltip(false)));
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val helper = "com.modporter.generated.example.v2612.items.LegacyToolAttributes"
        val giants = giant.readText()
        assertTrue(giants.contains("super(tier, properties.sword(tier, 10, -3.5F).attributes(giantAttributes(tier, 10, -3.5F)));"), giants)
        assertTrue(giants.contains("return $helper.createAttributes(tier, damage, speed).withModifierAdded(\"reach\", \"modifier\", \"hand\");"), giants)
        val lances = lance.readText()
        assertTrue(lances.contains("properties.sword(ToolMaterial.IRON, 3, -2.7F).attributes($helper.createAttributes(ToolMaterial.IRON, 3, -2.7F)" +
            ".withModifierAdded(\"a\", \"b\", \"c\").withModifierAdded(\"d\", \"e\", \"f\"))"), lances)
        val axes = speedy.readText()
        assertTrue(axes.contains("super(material, 6F, material.speed() * 0.05f - 3.4f, properties);"), axes)
        assertContains(training.readText(), "LegacyToolTooltip.apply(properties.sword(ToolMaterial.IRON, 3, 1.0F), false)")
        assertContains(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyToolTooltip.java").readText(),
            "display.withHidden(DataComponents.ATTRIBUTE_MODIFIERS, !show)")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyToolAttributes.java").exists())
    }

    @Test fun `caller supplied PickaxeItem and custom attribute SwordItem subclasses preserve attributes while bare properties refuse`() {
        val (source, api) = fixture("tool-caller-supplied")
        put(api, "net/minecraft/world/item/component/ItemAttributeModifiers.java", """
            package net.minecraft.world.item.component;
            public final class ItemAttributeModifiers { public static ItemAttributeModifiers empty() { return new ItemAttributeModifiers(); } }
        """)
        put(api, "net/minecraft/world/item/DiggerItem.java", """
            package net.minecraft.world.item;
            public class DiggerItem extends TieredItem {
                public DiggerItem(Tier tier, net.minecraft.tags.TagKey<?> blocks, Item.Properties properties) { super(tier, properties); }
                public static net.minecraft.world.item.component.ItemAttributeModifiers createAttributes(Tier tier, float damage, float speed) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/PickaxeItem.java", """
            package net.minecraft.world.item;
            public class PickaxeItem extends DiggerItem {
                public PickaxeItem(Tier tier, Item.Properties properties) { super(tier, null, properties); }
            }
        """)
        put(api, "net/minecraft/world/item/SwordItem.java", """
            package net.minecraft.world.item;
            public class SwordItem extends TieredItem {
                public SwordItem(Tier tier, Item.Properties properties) { super(tier, properties); }
                public static net.minecraft.world.item.component.ItemAttributeModifiers createAttributes(Tier tier, int damage, float speed) { return null; }
            }
        """)
        val pick = put(source, "src/main/java/example/GhostPick.java", """
            package example;
            import net.minecraft.world.item.*;
            public class GhostPick extends PickaxeItem {
                public GhostPick(Item.Properties props) { super(Tiers.IRON, props); }
            }
        """)
        val blade = put(source, "src/main/java/example/CustomBlade.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class CustomBlade extends SwordItem {
                public CustomBlade(Item.Properties props) { super(Tiers.IRON, props.attributes(custom())); }
                private static ItemAttributeModifiers custom() { return ItemAttributeModifiers.empty(); }
            }
        """)
        val accepted = apply(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertContains(pick.readText(), "super(ToolMaterial.IRON, props, com.modporter.generated.example.v2612.items.LegacyTieredItem.TieredProperties.APPLY);")
        assertContains(blade.readText(), "LegacySwordProperties.apply(ToolMaterial.IRON, props.attributes(custom()))")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacySwordProperties.java").exists())

        val (badSrc, badApi) = fixture("tool-bare-refused")
        put(badApi, "net/minecraft/world/item/DiggerItem.java", api.resolve("net/minecraft/world/item/DiggerItem.java").readText())
        put(badApi, "net/minecraft/world/item/PickaxeItem.java", api.resolve("net/minecraft/world/item/PickaxeItem.java").readText())
        put(badSrc, "src/main/java/example/BarePick.java", """
            package example;
            import net.minecraft.world.item.*;
            public class BarePick extends PickaxeItem {
                public BarePick() { super(Tiers.IRON, new Item.Properties()); }
            }
        """)
        val refused = apply(badSrc, badApi)
        assertTrue(refused.errors.any { "createAttributes contract" in it }, refused.errors.joinToString())
    }

    @Test fun `extended attributes on an unregistered 26_1_2 axe refuse atomically`() {
        val (source, api) = fixture("tool-extended-axe")
        put(api, "net/minecraft/world/item/component/ItemAttributeModifiers.java", """
            package net.minecraft.world.item.component;
            public final class ItemAttributeModifiers { public ItemAttributeModifiers withModifierAdded(Object attribute, Object modifier, Object slot) { return this; } }
        """)
        put(api, "net/minecraft/world/item/DiggerItem.java", """
            package net.minecraft.world.item;
            public class DiggerItem extends TieredItem {
                public DiggerItem(Tier tier, net.minecraft.tags.TagKey<?> blocks, Item.Properties properties) { super(tier, properties); }
                public static net.minecraft.world.item.component.ItemAttributeModifiers createAttributes(Tier tier, float damage, float speed) { return null; }
            }
        """)
        put(source, "src/main/java/example/Reach.java", """
            package example;
            import net.minecraft.world.item.*;
            class Reach { static Item axe() { return new AxeItem(Tiers.IRON, new Item.Properties().attributes(DiggerItem.createAttributes(Tiers.IRON, 6.0F, -3.1F).withModifierAdded("a", "b", "c"))); } }
        """)
        val before = snapshot(source)
        val result = apply(source, api)
        assertTrue(result.errors.any { "need the item's registry key" in it }, result.errors.joinToString())
        assertEquals(before, snapshot(source))
    }

    @Test fun `tool identity loose attribute factories and partial hit callbacks refuse atomically`() {
        val cases = listOf(
            "Probe.java" to "package example; class Probe { Object sword(Object item) { return (net.minecraft.world.item.SwordItem) item; } }" to "runtime identity",
            "Loose.java" to "package example; class Loose { Object modifiers() { return net.minecraft.world.item.SwordItem.createAttributes(net.minecraft.world.item.Tiers.IRON, 3, -2.4F); } }" to "outside a tool constructor",
            "Miss.java" to """
                package example;
                import net.minecraft.world.item.*;
                public class Miss extends SwordItem {
                    public Miss(Tier tier, Item.Properties properties) { super(tier, properties.attributes(SwordItem.createAttributes(tier, 3, -2.4F))); }
                    @Override public boolean hurtEnemy(ItemStack stack, net.minecraft.world.entity.LivingEntity target, net.minecraft.world.entity.LivingEntity attacker) { return false; }
                }
            """ to "post-hit damage",
            "Plain.java" to "package example; class Plain { Object sword() { return new net.minecraft.world.item.SwordItem(net.minecraft.world.item.Tiers.IRON, new net.minecraft.world.item.Item.Properties()); } }" to "createAttributes contract")
        for ((index, case) in cases.withIndex()) {
            val (file, expected) = case
            val (source, api) = fixture("tool-refused-$index")
            put(source, "src/main/java/example/${file.first}", file.second)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains(expected, ignoreCase = true) }, "${file.first}: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `block item and overridden descriptions become fixed property descriptions`() {
        val (source, api) = fixture("descriptions")
        val itemApi = api.resolve("net/minecraft/world/item/Item.java")
        put(api, "net/minecraft/world/item/Item.java", itemApi.readText().replace("public Item() {}", """
            public Item() {}
            protected String getOrCreateDescriptionId() { return "item.example"; }
            public String getDescriptionId() { return getOrCreateDescriptionId(); }
            public net.minecraft.network.chat.Component getDescription() { return net.minecraft.network.chat.Component.translatable(getDescriptionId()); }
        """.trimIndent()))
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public class Component {public static Component translatable(String key){return new Component();}}")
        val blocks = put(source, "src/main/java/example/Blocks.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class Blocks {
                static final String MOD = "example";
                static DeferredHolder<Block, Block> STONE;
                static Item plain() { return new BlockItem(STONE.get(), new Item.Properties()); }
                static net.minecraft.network.chat.Component description(Item item) { return item.getDescription(); }
            }
            class Herb extends BlockItem {
                Herb(Item.Properties properties) { super(Blocks.STONE.get(), properties); }
                @Override public String getDescriptionId() { return "item." + Blocks.MOD + ".herb"; }
            }
            class Rock extends BlockItem {
                Rock(Block block, Item.Properties properties) { super(block, properties); }
            }
            class Link extends BlockItem {
                Link(Block block, Item.Properties properties) { super(block, properties); }
                @Override public String getDescriptionId() { return this.getOrCreateDescriptionId(); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = blocks.readText()
        assertTrue(output.contains("new BlockItem(STONE.get(), new Item.Properties().overrideDescription(STONE.get().getDescriptionId()))"), output)
        assertTrue(output.contains("super(Blocks.STONE.get(), properties.overrideDescription(\"item.\" + Blocks.MOD + \".herb\"));"), output)
        assertTrue(!output.contains("getDescriptionId() {"), output)
        assertTrue(output.contains("super(block, properties.overrideDescription(block.getDescriptionId()));"), output)
        assertTrue(output.contains("super(block, properties.useItemDescriptionPrefix());"), output)
        assertTrue(output.contains("LegacyItemBaseDescriptions.description(item)"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/item/LegacyItemBaseDescriptions.java").exists())
    }

    @Test fun `null-block BlockItem superclass and overriding subclass preserve block vs item description prefixes`() {
        val (source, api) = fixture("superclass-blockitem-description")
        val itemApi = api.resolve("net/minecraft/world/item/Item.java")
        put(api, "net/minecraft/world/item/Item.java", itemApi.readText().replace("public Item() {}", """
            public Item() {}
            protected String getOrCreateDescriptionId() { return "item.example"; }
            public String getDescriptionId() { return getOrCreateDescriptionId(); }
        """.trimIndent()))
        val base = put(source, "src/main/java/example/DeferredBlockItem.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class DeferredBlockItem extends BlockItem {
                private final DeferredHolder<Block, Block> holder;
                public DeferredBlockItem(DeferredHolder<Block, Block> holder, Item.Properties props) {
                    super((Block) null, props);
                    this.holder = holder;
                }
            }
        """)
        val child = put(source, "src/main/java/example/BottleBlockItem.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class BottleBlockItem extends DeferredBlockItem {
                public BottleBlockItem(DeferredHolder<Block, Block> holder, Item.Properties props) {
                    super(holder, props);
                }
                @Override public String getDescriptionId() {
                    return this.getOrCreateDescriptionId();
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val baseText = base.readText()
        val childText = child.readText()
        assertTrue(baseText.contains("this(holder, props, true);"), baseText)
        assertTrue(baseText.contains("protected DeferredBlockItem(") && baseText.contains("boolean modporterApplyBlockDescription"), baseText)
        assertTrue(baseText.contains("modporterApplyBlockDescription ? props.useBlockDescriptionPrefix() : props"), baseText)
        assertFalse(baseText.contains("null).getDescriptionId()"), baseText)
        assertTrue(childText.contains("super(holder, props.useItemDescriptionPrefix(), false);"), childText)
        assertFalse(childText.contains("getDescriptionId()"), childText)

        // Negative: source superclass that constructs fresh Properties without forwarding still fails closed.
        val (badSource, badApi) = fixture("superclass-blockitem-description-neg")
        put(badApi, "net/minecraft/world/item/Item.java", badApi.resolve("net/minecraft/world/item/Item.java").readText().replace("public Item() {}", """
            public Item() {}
            protected String getOrCreateDescriptionId() { return "item.example"; }
            public String getDescriptionId() { return getOrCreateDescriptionId(); }
        """.trimIndent()))
        put(badSource, "src/main/java/example/OpaqueParent.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            public class OpaqueParent extends BlockItem {
                public OpaqueParent(Block block, Item.Properties props) {
                    super(block, new Item.Properties());
                }
            }
        """)
        put(badSource, "src/main/java/example/OpaqueChild.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            public class OpaqueChild extends OpaqueParent {
                public OpaqueChild(Block block, Item.Properties props) { super(block, props); }
                @Override public String getDescriptionId() { return this.getOrCreateDescriptionId(); }
            }
        """)
        val badResult = apply(badSource, badApi)
        assertTrue(badResult.errors.any { "source superclass constructor" in it }, badResult.errors.joinToString())
    }

    @Test fun `constructor-initialized non-final item description fields transport through constructor and dynamic mixin`() {
        val (source, api) = fixture("dynamic-nonfinal-description")
        val itemApi = api.resolve("net/minecraft/world/item/Item.java")
        put(api, "net/minecraft/world/item/Item.java", itemApi.readText().replace("public Item() {}", """
            public Item() {}
            protected String getOrCreateDescriptionId() { return "item.example"; }
            public String getDescriptionId() { return getOrCreateDescriptionId(); }
            public net.minecraft.network.chat.Component getDescription() { return net.minecraft.network.chat.Component.translatable(getDescriptionId()); }
        """.trimIndent()))
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public class Component {public static Component translatable(String key){return new Component();}}")
        val boxes = put(source, "src/main/java/example/BoxItem.java", """
            package example;
            import net.minecraft.world.item.Item;
            public class BoxItem extends Item {
                static final String MOD = "example";
                public record Style(boolean rare) {}
                public Style style;
                public BoxItem(Item.Properties properties, Style style) {
                    super(properties);
                    this.style = style;
                }
                @Override public String getDescriptionId() {
                    return "item." + MOD + (style.rare() ? ".rare_box" : ".box");
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = boxes.readText()
        assertTrue(output.contains("implements LegacyDynamicItemName") || output.contains("implements com.modporter.generated.example.v2612.items.LegacyDynamicItemName"), output)
        assertTrue(output.contains("overrideDescription(\"item.\" + MOD + (style.rare() ? \".rare_box\" : \".box\"))"), output)
        assertTrue(output.contains("public String modporter\$example\$legacyDescriptionId()"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyDynamicItemName.java").exists())
    }

    @Test fun `block item operand factory retains the two original evaluations`() {
        val (source, api) = fixture("description-once")
        val file = put(source, "src/main/java/example/Factory.java", """
            package example;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;

            class Factory {
                Block nextBlock() { return new Block(); }
                Item.Properties nextProperties() { return new Item.Properties(); }
                BlockItem item() { return new BlockItem(nextBlock(), nextProperties()); }
                java.util.function.Supplier<BlockItem> supplier() {
                    return () -> new BlockItem(nextBlock(), nextProperties()) {
                        @Override public String toString() { return "anonymous"; }
                    };
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "LegacyBlockItemDescriptions.create(nextBlock(), nextProperties())")
        assertContains(output, "final net.minecraft.world.level.block.Block modporterBlock = nextBlock();")
        assertContains(output, "return new BlockItem(modporterBlock, nextProperties().overrideDescription(modporterBlock.getDescriptionId()))")
        assertContains(output, "return \"anonymous\";")
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyBlockItemDescriptions.java")
        assertContains(generated.readText(), "new BlockItem(block, properties.overrideDescription(block.getDescriptionId()))")
    }

    @Test fun `anonymous block operands and dynamic descriptions refuse atomically`() {
        val cases = listOf(
            "Fresh.java" to """
                package example;
                class Fresh { Object item() { return new net.minecraft.world.item.BlockItem(new net.minecraft.world.level.block.Block(), new net.minecraft.world.item.Item.Properties()) {}; } }
            """ to "block operand twice",
            "Dynamic.java" to """
                package example;
                class Dynamic extends net.minecraft.world.item.Item {
                    Dynamic(net.minecraft.world.item.Item.Properties properties) { super(properties); }
                    @Override public String getDescriptionId() { return String.valueOf(hashCode()); }
                }
            """ to "does not have a proven translation-key transport")
        for ((index, case) in cases.withIndex()) {
            val (file, expected) = case
            val (source, api) = fixture("description-refused-$index")
            put(source, "src/main/java/example/${file.first}", file.second)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains(expected, ignoreCase = true) }, "${file.first}: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `holder constructions are their factories and container access levels become the crafter's`() {
        val (source, api) = fixture("holder-new")
        put(api, "net/minecraft/world/InteractionResult.java", "package net.minecraft.world; public enum InteractionResult { SUCCESS, CONSUME, PASS, FAIL }")
        put(api, "net/minecraft/world/InteractionResultHolder.java", """
            package net.minecraft.world;
            public class InteractionResultHolder<T> {
                public InteractionResultHolder(InteractionResult result, T value) {}
                public static <T> InteractionResultHolder<T> pass(T value) { return null; }
            }
        """)
        put(api, "net/minecraft/world/inventory/ContainerLevelAccess.java", """
            package net.minecraft.world.inventory;
            public interface ContainerLevelAccess { void execute(java.util.function.BiConsumer<net.minecraft.world.level.Level, Object> action); }
        """)
        val items = put(source, "src/main/java/example/Horn.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.InteractionResultHolder;
            public class Horn extends Item {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    ItemStack stack = player.getItemInHand(hand);
                    if (player.isCreative()) return new InteractionResultHolder<>(InteractionResult.PASS, stack);
                    return new InteractionResultHolder<>(InteractionResult.CONSUME, player.getItemInHand(hand));
                }
            }
            class Table {
                void take(net.minecraft.world.inventory.ContainerLevelAccess access, ItemStack stack, Player player) {
                    access.execute((world, pos) -> stack.onCraftedBy(world, player, 1));
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = items.readText().replace(Regex("\\s+"), " ")
        val target = "net.minecraft.world.InteractionResult"
        assertTrue(output.contains("if (player.isCreative()) return com.modporter.generated.example.v2612.world.LegacyItemUseResults.held($target.PASS, stack);"), output)
        assertTrue(output.contains("return $target.CONSUME.heldItemTransformedTo(player.getItemInHand(hand));"), output)
        assertTrue(output.contains("access.execute((world, pos) -> stack.onCraftedBy(player, 1));"), output)
        assertEquals(1, result.notes.count { "the container's level becomes the crafting player's level" in it.text }, result.notes.joinToString())
        // A computed result: a Success carries the object as its transformed stack, any other result records it.
        val (refused, refusedApi) = fixture("holder-dynamic")
        put(refusedApi, "net/minecraft/world/InteractionResult.java", "package net.minecraft.world; public enum InteractionResult { SUCCESS, CONSUME, PASS, FAIL }")
        put(refusedApi, "net/minecraft/world/InteractionResultHolder.java", """
            package net.minecraft.world;
            public class InteractionResultHolder<T> { public InteractionResultHolder(InteractionResult result, T value) {} }
        """)
        val computed = put(refused, "src/main/java/example/Horn.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.InteractionResultHolder;
            public class Horn extends Item {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    InteractionResult result = InteractionResult.PASS;
                    return new InteractionResultHolder<>(result, player.getItemInHand(hand));
                }
            }
        """)
        val computedResult = apply(refused, refusedApi)
        assertTrue(computedResult.errors.isEmpty(), computedResult.errors.joinToString())
        assertTrue(computed.readText().contains("return com.modporter.generated.example.v2612.world.LegacyItemUseResults.holder(result, player.getItemInHand(hand));"), computed.readText())
    }

    @Test fun `item use holders take the interaction side and helper producers convert with their callers`() {
        val (source, api) = fixture("item-use")
        val wand = put(source, "src/main/java/example/Wand.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResultHolder;
            public class Wand extends Item {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    if (player.isCreative()) return InteractionResultHolder.success(player.getItemInHand(hand));
                    return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide);
                }
            }
            class Tub extends Item {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) { return Materials.open(level, player, hand); }
            }
            class Materials {
                static InteractionResultHolder<ItemStack> open(Level level, Player player, InteractionHand hand) {
                    return InteractionResultHolder.consume(player.getItemInHand(hand));
                }
                static void discard(Level level, Player player, InteractionHand hand) { open(level, player, hand); }
            }
            class Base extends Item {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    ItemStack stack = player.getItemInHand(hand);
                    return InteractionResultHolder.pass(stack);
                }
            }
            class Mirror extends Base {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) { return super.use(level, player, hand); }
            }
            class Drink extends Item {
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) { return ItemUtils.startUsingInstantly(level, player, hand); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = wand.readText().replace(Regex("\\s+"), " ")
        val target = "net.minecraft.world.InteractionResult"
        // Unknown side: the interaction level decides between the client and server swing sources.
        assertTrue(output.contains("(level.isClientSide() ? $target.SUCCESS : $target.SUCCESS_SERVER).heldItemTransformedTo(player.getItemInHand(hand))"), output)
        assertTrue(output.contains("(level.isClientSide() ? $target.SUCCESS : $target.CONSUME).heldItemTransformedTo(player.getItemInHand(hand))"), output)
        assertTrue(output.contains("public $target use(Level level, Player player, InteractionHand hand) { return Materials.open(level, player, hand); }"), output)
        assertTrue(output.contains("static $target open(Level level, Player player, InteractionHand hand) { return $target.CONSUME.heldItemTransformedTo(player.getItemInHand(hand)); }"), output)
        assertTrue(output.contains("return com.modporter.generated.example.v2612.world.LegacyItemUseResults.held($target.PASS, stack);"), output)
        // A source superclass use is converted by the same contract, so the inherited result is already a target result.
        assertTrue(output.contains("public $target use(Level level, Player player, InteractionHand hand) { return super.use(level, player, hand); }"), output)
        assertTrue(output.contains("public $target use(Level level, Player player, InteractionHand hand) { return ItemUtils.startUsingInstantly(level, player, hand); }"), output)
    }

    @Test fun `escaping holder producers and reordered sided flags refuse atomically`() {
        val cases = listOf(
            """
                package example;
                public class Leak extends net.minecraft.world.item.Item {
                    @Override public net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack> use(net.minecraft.world.level.Level level,
                            net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) { return open(level, player, hand); }
                    private static net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack> open(net.minecraft.world.level.Level level,
                            net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) { return net.minecraft.world.InteractionResultHolder.consume(player.getItemInHand(hand)); }
                    static Object kept(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) {
                        Object held = open(level, player, hand); return held; }
                }
            """ to "explicit holder transport contract",
            """
                package example;
                public class Flag extends net.minecraft.world.item.Item {
                    boolean client() { return true; }
                    @Override public net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack> use(net.minecraft.world.level.Level level,
                            net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) {
                        return net.minecraft.world.InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), client()); }
                }
            """ to "cannot move ahead")
        for ((index, case) in cases.withIndex()) {
            val (text, expected) = case
            val (source, api) = fixture("use-refused-$index")
            put(source, "src/main/java/example/Case.java", text)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains(expected, ignoreCase = true) }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `custom tiers become tool materials with exact repair tags`() {
        val (source, api) = fixture("tiers")
        val tiers = put(source, "src/main/java/example/ModTiers.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.common.SimpleTier;
            import net.neoforged.neoforge.registries.*;
            public class ModTiers {
                static final String MODID = "example";
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, MODID);
                static final DeferredHolder<Item, Item> RUBY = ITEMS.register("ruby", () -> new Item(new Item.Properties()));
                static final net.minecraft.tags.TagKey<Item> GEMS = new net.minecraft.tags.TagKey<>();
                public static final Tier RUBY_TIER = new SimpleTier(null, 100, 2F, 1F, 5, () -> Ingredient.of(RUBY.get()));
                public static final Tier SWEET = new SimpleTier(null, 50, 4F, 1F, 10, () -> Ingredient.of(Items.SUGAR));
                public static final Tier NONE = new SimpleTier(null, 50, 4F, 1F, 10, () -> Ingredient.EMPTY);
                public static final Tier TAGGED = new SimpleTier(null, 50, 4F, 1F, 10, () -> Ingredient.of(GEMS));
                static final DeferredRegister<net.minecraft.world.level.block.Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, MODID);
                static final DeferredHolder<net.minecraft.world.level.block.Block, net.minecraft.world.level.block.Block> HEART = BLOCKS.register("heart", () -> new net.minecraft.world.level.block.Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()));
                static final DeferredHolder<Item, BlockItem> HEART_ITEM = fromBlock(HEART);
                static DeferredHolder<Item, BlockItem> fromBlock(DeferredHolder<net.minecraft.world.level.block.Block, net.minecraft.world.level.block.Block> block) {
                    return ITEMS.register(block.getId().getPath(), () -> new BlockItem(block.get(), new Item.Properties()));
                }
                public static final Tier HEARTY = new SimpleTier(null, 1, 1F, 1F, 1, () -> Ingredient.of(HEART.get()));
            }
            class Miner extends PickaxeItem {
                Miner(Item.Properties properties) { super(new MinerTier(), properties.attributes(DiggerItem.createAttributes(new MinerTier(), 1, -2.8F))); }
                private static class MinerTier implements Tier {
                    @Override public int getUses() { return 240; }
                    @Override public float getSpeed() { return 8.0F; }
                    @Override public float getAttackDamageBonus() { return 3.0F; }
                    @Override public net.minecraft.tags.TagKey<Object> getIncorrectBlocksForDrops() { return null; }
                    @Override public int getEnchantmentValue() { return 10; }
                    @Override public Ingredient getRepairIngredient() { return Ingredient.of(ModTiers.RUBY.get()); }
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = tiers.readText().replace(Regex("\\s+"), " ")
        fun key(path: String) = "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"modporter/repair/$path\"))"
        assertTrue(output.contains("RUBY_TIER = new net.minecraft.world.item.ToolMaterial(null, 100, 2F, 1F, 5, ${key("modtiers/ruby_tier")});"), output)
        assertTrue(output.contains("TAGGED = new net.minecraft.world.item.ToolMaterial(null, 50, 4F, 1F, 10, GEMS);"), output)
        assertTrue(output.contains("static final net.minecraft.world.item.ToolMaterial MODPORTER_MATERIAL = new net.minecraft.world.item.ToolMaterial(null, 240, 8.0F, 3.0F, 10, ${key("minertier")});"), output)
        assertTrue(output.contains("super(MinerTier.MODPORTER_MATERIAL, properties.pickaxe(MinerTier.MODPORTER_MATERIAL, 1, -2.8F));"), output)
        assertFalse(output.contains("implements Tier"), output)
        fun tag(path: String) = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/tags/item/modporter/repair/$path.json").readText()).jsonObject
        assertEquals(buildJsonArray { add("example:ruby") }, tag("modtiers/ruby_tier")["values"])
        assertEquals(buildJsonArray { add("minecraft:sugar") }, tag("modtiers/sweet")["values"])
        assertEquals(buildJsonArray { }, tag("modtiers/none")["values"])
        assertEquals(buildJsonArray { add("example:ruby") }, tag("minertier")["values"])
        assertEquals(buildJsonArray { add("example:heart") }, tag("modtiers/hearty")["values"])
        val exclusions = Json.parseToJsonElement(
            source.resolve("src/main/resources/assets/emi/tag/exclusions/modporter_repair_example.json").readText()
        ).jsonObject
        assertEquals(
            buildJsonArray {
                add("example:modporter/repair/minertier")
                add("example:modporter/repair/modtiers/hearty")
                add("example:modporter/repair/modtiers/none")
                add("example:modporter/repair/modtiers/ruby_tier")
                add("example:modporter/repair/modtiers/sweet")
            },
            exclusions["item"]
        )
    }

    @Test fun `enum tiers expose asToolMaterial and rewrite Tier consumers`() {
        val (source, api) = fixture("enum-tiers")
        val enumFile = put(source, "src/main/java/example/ExampleTiers.java", """
            package example;
            import java.util.function.Supplier;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.crafting.Ingredient;
            public enum ExampleTiers implements Tier {
                FIRST(null, 59, 2.0F, 0.0F, 15, () -> Ingredient.of(TAG)),
                SECOND(null, 250, 6.0F, 2.0F, 14, () -> Ingredient.of(Items.SUGAR));
                public static final TagKey<Item> TAG = new TagKey<>();
                private final TagKey<Object> incorrect;
                private final int uses;
                private final float speed;
                private final float damage;
                private final int enchant;
                private final Supplier<Ingredient> repair;
                ExampleTiers(TagKey<Object> incorrect, int uses, float speed, float damage, int enchant, Supplier<Ingredient> repair) {
                    this.incorrect = incorrect;
                    this.uses = uses;
                    this.speed = speed;
                    this.damage = damage;
                    this.enchant = enchant;
                    this.repair = repair;
                }
                @Override public int getUses() { return this.uses; }
                @Override public float getSpeed() { return this.speed; }
                @Override public float getAttackDamageBonus() { return this.damage; }
                @Override public TagKey<Object> getIncorrectBlocksForDrops() { return this.incorrect; }
                @Override public int getEnchantmentValue() { return this.enchant; }
                @Override public Ingredient getRepairIngredient() { return this.repair.get(); }
            }
        """)
        val usersFile = put(source, "src/main/java/example/TierUsers.java", """
            package example;
            import net.minecraft.world.item.*;
            public class TierUsers extends SwordItem {
                private final Tier fieldTier = ExampleTiers.FIRST;
                public TierUsers(boolean flag, Item.Properties properties) {
                    super(ExampleTiers.FIRST, properties.attributes(SwordItem.createAttributes(ExampleTiers.FIRST, 3, -2.4F)));
                    ExampleTiers local = ExampleTiers.SECOND;
                    AxeItem axe = new AxeItem(local, new Item.Properties().attributes(DiggerItem.createAttributes(local, 6.0F, -3.1F)));
                    Tier picked = flag ? ExampleTiers.FIRST : Tiers.IRON;
                    acceptTier(ExampleTiers.SECOND);
                    acceptEnum(ExampleTiers.SECOND);
                }
                static Tier returnTier() { return ExampleTiers.FIRST; }
                static void acceptTier(Tier t) {}
                static void acceptEnum(ExampleTiers t) {}
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val enumOut = enumFile.readText().replace(Regex("\\s+"), " ")
        val usersOut = usersFile.readText().replace(Regex("\\s+"), " ")
        assertFalse(enumOut.contains("implements Tier"), enumOut)
        assertFalse(enumOut.contains("getRepairIngredient"), enumOut)
        assertFalse(enumOut.contains("Supplier"), enumOut)
        assertFalse(enumOut.contains("Ingredient"), enumOut)
        assertTrue(enumOut.contains("FIRST(null, 59, 2.0F, 0.0F, 15, TAG)"), enumOut)
        fun key(path: String) = "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"modporter/repair/$path\"))"
        assertTrue(enumOut.contains("SECOND(null, 250, 6.0F, 2.0F, 14, ${key("exampletiers/second")})"), enumOut)
        assertTrue(enumOut.contains("public net.minecraft.world.item.ToolMaterial asToolMaterial() { return this.modporterMaterial; }"), enumOut)
        assertTrue(enumOut.contains("this.modporterMaterial = new net.minecraft.world.item.ToolMaterial(this.incorrect, this.uses, this.speed, this.damage, this.enchant, repair);"), enumOut)
        assertTrue(usersOut.contains("private final ToolMaterial fieldTier = ExampleTiers.FIRST.asToolMaterial();"), usersOut)
        assertTrue(usersOut.contains("properties.sword(ExampleTiers.FIRST.asToolMaterial(), 3, -2.4F)"), usersOut)
        assertTrue(usersOut.contains("ExampleTiers local = ExampleTiers.SECOND;"), usersOut)
        assertTrue(usersOut.contains("new AxeItem(local.asToolMaterial(), 6.0F, -3.1F, new Item.Properties())"), usersOut)
        assertTrue(usersOut.contains("ToolMaterial picked = flag ? ExampleTiers.FIRST.asToolMaterial() : ToolMaterial.IRON;"), usersOut)
        assertTrue(usersOut.contains("acceptTier(ExampleTiers.SECOND.asToolMaterial());"), usersOut)
        assertTrue(usersOut.contains("acceptEnum(ExampleTiers.SECOND);"), usersOut)
        assertTrue(usersOut.contains("return ExampleTiers.FIRST.asToolMaterial();"), usersOut)
        val tag = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/tags/item/modporter/repair/exampletiers/second.json").readText()).jsonObject
        assertEquals(buildJsonArray { add("minecraft:sugar") }, tag["values"])
    }

    @Test fun `standalone stateful Tier value class drops Tier and adds asToolMaterial while refusing Tier consumers and subclasses`() {
        val (source, api) = fixture("standalone-stateful-tier")
        val valueClass = """
            package example;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.crafting.Ingredient;
            public class MutableToolSpec implements Tier {
                private final int uses;
                private final float speed;
                private final float damage;
                private final int enchantability;
                private final TagKey<Object> incorrect;
                private Ingredient repair = null;
                public MutableToolSpec(int uses, float speed, float damage, int enchantability, TagKey<Object> incorrect) {
                    this.uses = uses;
                    this.speed = speed;
                    this.damage = damage;
                    this.enchantability = enchantability;
                    this.incorrect = incorrect;
                }
                @Override public int getUses() { return uses; }
                @Override public float getSpeed() { return speed; }
                @Override public float getAttackDamageBonus() { return damage; }
                @Override public TagKey<Object> getIncorrectBlocksForDrops() { return incorrect; }
                @Override public int getEnchantmentValue() { return enchantability; }
                @Override public Ingredient getRepairIngredient() { return repair == null ? Ingredient.EMPTY : repair; }
                public void setRepair(Ingredient ingredient) { this.repair = ingredient; }
            }
        """
        val file = put(source, "src/main/java/example/MutableToolSpec.java", valueClass)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = file.readText().replace(Regex("\\s+"), " ")
        assertFalse(out.contains("implements Tier") || out.contains("implements ToolMaterial"), out)
        assertFalse(out.contains("@Override public int getUses"), out)
        assertTrue(out.contains("public net.minecraft.world.item.ToolMaterial asToolMaterial(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> repairItems)"), out)
        assertTrue(out.contains("LegacyEmptyIngredient.EMPTY"), out)

        val (consumedSrc, consumedApi) = fixture("consumed-stateful-tier")
        put(consumedSrc, "src/main/java/example/MutableToolSpec.java", valueClass)
        put(consumedSrc, "src/main/java/example/Consumer.java", """
            package example;
            import net.minecraft.world.item.Tier;
            public class Consumer {
                Tier make() { return new MutableToolSpec(100, 4F, 2F, 10, null); }
            }
        """)
        val consumedResult = apply(consumedSrc, consumedApi)
        assertTrue(consumedResult.errors.any { it.contains("Tier implementation has state or inheritance without a ToolMaterial contract") }, consumedResult.errors.joinToString())

        val (subSrc, subApi) = fixture("subclassed-stateful-tier")
        put(subSrc, "src/main/java/example/MutableToolSpec.java", valueClass)
        put(subSrc, "src/main/java/example/ChildToolSpec.java", """
            package example;
            public class ChildToolSpec extends MutableToolSpec {
                public ChildToolSpec() { super(100, 4F, 2F, 10, null); }
            }
        """)
        val subResult = apply(subSrc, subApi)
        assertTrue(subResult.errors.any { it.contains("Tier implementation has state or inheritance without a ToolMaterial contract") }, subResult.errors.joinToString())
    }

    @Test fun `sword identities hit callbacks remainders and burn times keep their 1_21_1 behaviour`() {
        val (source, api) = fixture("item-hooks")
        val file = put(source, "src/main/java/example/Hooks.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.LivingEntity;
            public class Hooks {
                static void use(Item item) {}
                static boolean test(Object value, Item held, ItemStack stack) {
                    if (held instanceof SwordItem sword && sword != null) use(sword);
                    if (stack.getItem() instanceof SwordItem blade) use(blade);
                    else if (value instanceof SwordItem other) use(other);
                    return value instanceof SwordItem;
                }
            }
            class Blade extends SwordItem {
                Blade(Tier tier, Item.Properties properties) { super(tier, properties.attributes(SwordItem.createAttributes(tier, 3, -2.4F))); }
                @Override public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
                    boolean result = super.hurtEnemy(stack, target, attacker);
                    if (result) target.toString();
                    return result;
                }
            }
            class Fuel extends Item {
                Fuel(Item.Properties properties) { super(properties); }
                public int getBurnTime(ItemStack stack, net.minecraft.world.item.crafting.RecipeType<?> type) { return 1600; }
                @Override public boolean hasCraftingRemainingItem(ItemStack stack) { return true; }
                @Override public ItemStack getCraftingRemainingItem(ItemStack stack) { return stack.copy(); }
            }
        """)
        put(api, "net/minecraft/world/item/SwordItem.java", """
            package net.minecraft.world.item;
            public class SwordItem extends TieredItem {
                public SwordItem(Tier tier, Item.Properties properties) { super(tier, properties); }
                public static Object createAttributes(Tier tier, int damage, float speed) { return null; }
                @Override public boolean hurtEnemy(ItemStack stack, net.minecraft.world.entity.LivingEntity target, net.minecraft.world.entity.LivingEntity attacker) { return true; }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText().replace(Regex("\\s+"), " ")
        val helper = "com.modporter.generated.example.v2612.items.LegacySwordItem"
        assertTrue(output.contains("if ($helper.isSword(held) && held != null) use(held);"), output)
        assertTrue(output.contains("net.minecraft.world.item.Item modporterSword = stack.getItem(); if ($helper.isSword(modporterSword)) use(modporterSword);"), output)
        assertTrue(output.contains("else if ($helper.isSword(value)) use(((net.minecraft.world.item.Item) value));"), output)
        assertTrue(output.contains("return $helper.isSword(value);"), output)
        assertTrue(output.contains("super.hurtEnemy(stack, target, attacker); boolean result = true;"), output)
        assertTrue(output.contains("public void hurtEnemy("), output)
        val activation = "com.modporter.generated.example.v2612.items.LegacyItemHitFrames.activate(stack, this);"
        assertTrue(output.contains("public void hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) { $activation"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyItemHitFrames.java").exists())
        val hitMixins = source.resolve("src/main/java").toFile().walk().filter { it.name == "LegacyItemHitMixin.java" }.toList()
        assertEquals(1, hitMixins.size, "A tool-only project must generate the one shared runtime without a plain Item callback")
        assertTrue(output.contains("getBurnTime(ItemStack stack, net.minecraft.world.item.crafting.RecipeType<?> type, net.minecraft.world.level.block.entity.FuelValues modporterFuelValues)"), output)
        assertTrue(output.contains("public net.minecraft.world.item.ItemStackTemplate getCraftingRemainder(net.minecraft.world.item.ItemInstance modporterInstance)"), output)
        assertTrue(output.contains("public boolean hasCraftingRemainingItem(ItemStack stack)") && !output.contains("@Override public boolean hasCraftingRemainingItem"), output)
    }

    @Test fun `sword bindings beyond Item and partial remainder overrides refuse atomically`() {
        val cases = listOf(
            "package example; class Tiered { Object tier(Object value) { return value instanceof net.minecraft.world.item.SwordItem sword ? sword.getTier() : null; } }" to "tier test on a non-Item operand",
            """
                package example;
                class Half extends net.minecraft.world.item.Item {
                    @Override public boolean hasCraftingRemainingItem(net.minecraft.world.item.ItemStack stack) { return true; }
                }
            """ to "needs both stack-sensitive methods",
            """
                package example;
                class Odd {
                    public static final net.minecraft.world.item.Tier T = new net.neoforged.neoforge.common.SimpleTier(null, 1, 1F, 1F, 1, () -> net.minecraft.world.item.crafting.Ingredient.of(make()));
                    static net.minecraft.world.item.Item make() { return null; }
                }
            """ to "no statically known registry id")
        for ((index, case) in cases.withIndex()) {
            val (text, expected) = case
            val (source, api) = fixture("hook-refused-$index")
            put(source, "src/main/java/example/Case.java", text)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains(expected, ignoreCase = true) }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `loot modifiers receive the codec priority at every construction`() {
        val (source, api) = fixture("loot")
        val modifier = put(source, "src/main/java/example/Drops.java", """
            package example;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.LootModifier;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            public class Drops extends LootModifier {
                static Object codec(RecordCodecBuilder.Instance<Drops> inst) { return codecStart(inst).and("item").apply(inst, Drops::new); }
                public Drops(LootItemCondition[] conditions, String item) { super(conditions); }
            }
        """)
        val provider = put(source, "src/main/java/example/Provider.java", """
            package example;
            class Provider { Object create() { return new Drops(new net.minecraft.world.level.storage.loot.predicates.LootItemCondition[0], "x"); } }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = modifier.readText()
        assertTrue(output.contains("public Drops(LootItemCondition[] conditions, int modporterPriority, String item) { super(conditions, modporterPriority); }"), output)
        assertTrue(output.contains("apply(inst, Drops::new)"), output)
        assertTrue(provider.readText().contains("new Drops(new net.minecraft.world.level.storage.loot.predicates.LootItemCondition[0], net.neoforged.neoforge.common.loot.IGlobalLootModifier.DEFAULT_PRIORITY, \"x\")"), provider.readText())
    }

    @Test fun `loot modifiers with inline LOOT_CONDITIONS_CODEC group rewrite to codecStart and non-conditions group refuses`() {
        val (source, api) = fixture("loot-inline-conditions")
        put(api, "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java", """
            package net.neoforged.neoforge.common.loot;
            public interface IGlobalLootModifier {
                int DEFAULT_PRIORITY = 1000;
                FieldCodec LOOT_CONDITIONS_CODEC = new FieldCodec();
                final class FieldCodec {
                    public FieldCodec fieldOf(String name) { return this; }
                    public FieldCodec forGetter(java.util.function.Function<?, ?> fn) { return this; }
                }
            }
        """)
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            public final class RecordCodecBuilder {
                public static final class Instance<O> {
                    public Group group(Object... fields) { return new Group(); }
                }
                public static final class Group {
                    public Object apply(Object inst, Object fn) { return null; }
                }
                public static final class Mu<O> {}
            }
        """)
        val modifier = put(source, "src/main/java/example/InlineDrops.java", """
            package example;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
            import net.neoforged.neoforge.common.loot.LootModifier;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            public class InlineDrops extends LootModifier {
                static Object codec(RecordCodecBuilder.Instance<InlineDrops> inst) {
                    return inst.group(
                        IGlobalLootModifier.LOOT_CONDITIONS_CODEC.fieldOf("conditions").forGetter(m -> m.conditions),
                        "additions",
                        "removals"
                    ).apply(inst, InlineDrops::new);
                }
                protected InlineDrops(LootItemCondition[] conditions, String additions, String removals) { super(conditions); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = modifier.readText()
        assertTrue(output.contains("codecStart(inst).and(\"additions\").and(\"removals\").apply(inst, InlineDrops::new)"), output)
        assertTrue(output.contains("protected InlineDrops(LootItemCondition[] conditions, int modporterPriority, String additions, String removals) { super(conditions, modporterPriority); }"), output)

        // Negative: inline group with wrong field name must still fail closed
        val (badSource, badApi) = fixture("loot-inline-bad")
        put(badApi, "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java", """
            package net.neoforged.neoforge.common.loot;
            public interface IGlobalLootModifier {
                int DEFAULT_PRIORITY = 1000;
                FieldCodec LOOT_CONDITIONS_CODEC = new FieldCodec();
                final class FieldCodec {
                    public FieldCodec fieldOf(String name) { return this; }
                    public FieldCodec forGetter(java.util.function.Function<?, ?> fn) { return this; }
                }
            }
        """)
        put(badSource, "src/main/java/example/BadDrops.java", """
            package example;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
            import net.neoforged.neoforge.common.loot.LootModifier;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            public class BadDrops extends LootModifier {
                static Object codec(RecordCodecBuilder.Instance<BadDrops> inst) {
                    return inst.group(
                        IGlobalLootModifier.LOOT_CONDITIONS_CODEC.fieldOf("other").forGetter(m -> m.conditions)
                    ).apply(inst, BadDrops::new);
                }
                protected BadDrops(LootItemCondition[] conditions) { super(conditions); }
            }
        """)
        val badResult = apply(badSource, badApi)
        assertTrue(badResult.errors.any { "not bound to the base codec fields" in it }, badResult.errors.joinToString())
    }

    @Test fun `repair cooking constructors leave item component loading until native template materialization`() {
        val sources = temp.resolve("cooking-repair").createDirectories()
        put(sources, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {}
        """)
        put(sources, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class Ingredient { public ItemStack[] getItems() { return new ItemStack[0]; } }
        """)
        put(sources, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public abstract class AbstractCookingRecipe {
                protected AbstractCookingRecipe(Object type, String group, Object book, Ingredient ingredient, ItemStack result, float experience, int ticks) {}
            }
        """)
        val parentFile = put(sources, "example/recipe/AbstractCustomCookingRecipe.java", """
            package example.recipe;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.AbstractCookingRecipe;
            import net.minecraft.world.item.crafting.Ingredient;
            public abstract class AbstractCustomCookingRecipe extends AbstractCookingRecipe {
                public AbstractCustomCookingRecipe(Object type, String group, Object category, Ingredient ingredient, ItemStack result, float experience, int ticks) {
                    super(type, group, category, ingredient, result, experience, ticks);
                    this.category = category;
                }
            }
        """)
        val repairFile = put(sources, "example/recipe/CustomRepairRecipe.java", """
            package example.recipe;
            import net.minecraft.world.item.crafting.Ingredient;
            public class CustomRepairRecipe extends AbstractCustomCookingRecipe {
                public CustomRepairRecipe(String group, Object category, Ingredient ingredient, int ticks) {
                    super(TYPE, group, category, ingredient, ingredient.getItems()[0], 0.0F, ticks);
                }
            }
        """)
        val solver = CombinedTypeSolver(JavaParserTypeSolver(sources), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val parent = parser.parse(parentFile).result.orElseThrow()
        val repair = parser.parse(repairFile).result.orElseThrow()
        val rule = com.modporter.rules.neoforge1211to2612.Neo2612CookingAndIngredientTemplates
        val late = rule.plan(parent, solver) + rule.plan(repair, solver)
        assertTrue(late.isNotEmpty(), "Expected cooking template actions")
        val constructor = parent.types.single().asClassOrInterfaceDeclaration().constructors.single()
        val invocation = constructor.body.statements.first().asExplicitConstructorInvocationStmt()
        val nativeArguments = listOf(
            "info", "book", "ingredient", "LegacyRecipeCompat.templateFromStack(result)", "experience", "ticks"
        ).map { com.github.javaparser.StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(it) }
        invocation.arguments = com.github.javaparser.ast.NodeList(nativeArguments)
        late.forEach { it() }
        val migrated = parent.toString()
        assertContains(migrated, "ItemStackTemplate result")
        assertContains(migrated, "this(type, group, category, ingredient, LegacyRecipeCompat.templateFromStack(result), experience, ticks);")
        assertContains(migrated, "super(info, book, ingredient, result, experience, ticks);")
        assertContains(repair.toString(), "new net.minecraft.world.item.ItemStackTemplate(ingredient.items().findFirst().orElseThrow())")
        assertFalse("getItems()" in repair.toString())
    }

    @Test fun `loot codecs store stack templates and materialize only during loot application`() {
        val (source, api) = fixture("loot-stack")
        put(api, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> {}")
        put(api, "net/minecraft/world/item/ArmorMaterial.java", "package net.minecraft.world.item; public record ArmorMaterial() {}")
        val stack = api.resolve("net/minecraft/world/item/ItemStack.java")
        stack.writeText(stack.readText().replace("public static final ItemStack EMPTY",
            "public static final com.mojang.serialization.Codec<ItemStack> CODEC = null; public static final ItemStack EMPTY"))
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public class Codec<A> { public MapCodec<A> fieldOf(String name) { return null; } }")
        put(api, "com/mojang/serialization/MapCodec.java", """
            package com.mojang.serialization;
            public class MapCodec<A> { public <O> Object forGetter(java.util.function.Function<O, A> getter) { return null; } }
        """)
        val modifier = put(source, "src/main/java/example/Drops.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.LootModifier;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            public class Drops extends LootModifier {
                static Object codec(RecordCodecBuilder.Instance<Drops> inst) {
                    return codecStart(inst).and(ItemStack.CODEC.fieldOf("item").forGetter((Drops m) -> m.item)).and("material").apply(inst, Drops::new);
                }
                public final ItemStack item;
                public Drops(LootItemCondition[] conditions, ItemStack item, Holder<ArmorMaterial> material) {
                    super(conditions);
                    this.item = item;
                }
                public ItemStack drop() { return this.item.copy(); }
                public Item identity() { return this.item.getItem(); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = modifier.readText()
        assertContains(output, "ItemStackTemplate.CODEC.fieldOf(\"item\")")
        assertContains(output, "ItemStackTemplate item, com.modporter.generated.example.v2612.items.LegacyArmorMaterial material")
        assertContains(output, "ItemStack item, com.modporter.generated.example.v2612.items.LegacyArmorMaterial material")
        assertFalse("Holder<ArmorMaterial>" in output, output)
        assertContains(output, "this.item.create()")
        assertContains(output, "this.item.item().value()")
        assertContains(output, "this(conditions, modporterPriority, net.minecraft.world.item.ItemStackTemplate.fromNonEmptyStack(item), material)")
    }

    @Test fun `unproven item and recipe shapes refuse atomically`() {
        val cases = listOf(
            "Craft.java" to """
                package example;
                public class Craft { void run(net.minecraft.world.item.ItemStack stack, net.minecraft.world.level.Level other, net.minecraft.world.entity.player.Player player) { stack.onCraftedBy(other, player, 1); } }
            """ to "level other than",
            "Remainder.java" to """
                package example;
                public class Remainder extends net.minecraft.world.item.Item { @Override public boolean hasCraftingRemainingItem(net.minecraft.world.item.ItemStack stack) { return true; } }
            """ to "crafting remainder override",
            "Probe.java" to """
                package example;
                public class Probe { boolean seeds(Object item) { return item instanceof net.minecraft.world.item.ItemNameBlockItem; } }
            """ to "runtime identity",
            "Loose.java" to """
                package example;
                public class Loose extends net.neoforged.neoforge.common.loot.LootModifier {
                    static final java.util.function.Function<net.minecraft.world.level.storage.loot.predicates.LootItemCondition[], Loose> FACTORY = Loose::new;
                    Loose(net.minecraft.world.level.storage.loot.predicates.LootItemCondition[] conditions) { super(conditions); }
                }
            """ to "not bound to the base codec fields")
        for ((index, case) in cases.withIndex()) {
            val (file, expected) = case
            val (source, api) = fixture("refused-$index")
            put(source, "src/main/java/example/${file.first}", file.second)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains(expected, ignoreCase = true) }, "${file.first}: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `anonymous Tier constant becomes ToolMaterial with generated repair tag`() {
        val (source, api) = fixture("anonymous-tier")
        val mats = put(source, "src/main/java/example/ModMaterials.java", """
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.block.Block;
            public class ModMaterials {
                public static final Tier FLINT = new Tier() {
                    @Override public int getUses() { return 131; }
                    @Override public float getSpeed() { return 4.0F; }
                    @Override public float getAttackDamageBonus() { return 1.0F; }
                    @Override public TagKey<Block> getIncorrectBlocksForDrops() { return BlockTags.INCORRECT_FOR_STONE_TOOL; }
                    @Override public int getEnchantmentValue() { return 5; }
                    @Override public Ingredient getRepairIngredient() { return Ingredient.of(Items.SUGAR); }
                };
            }
        """.trimIndent())
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = mats.readText()
        assertFalse("new Tier()" in out, out)
        assertFalse("new ToolMaterial()" in out, out)
        assertTrue("new ToolMaterial(BlockTags.INCORRECT_FOR_STONE_TOOL, 131, 4.0F, 1.0F, 5," in out ||
            "new net.minecraft.world.item.ToolMaterial(BlockTags.INCORRECT_FOR_STONE_TOOL, 131, 4.0F, 1.0F, 5," in out, out)
        assertTrue("modporter/repair/modmaterials/flint" in out, out)
        val exclusions = Json.parseToJsonElement(
            source.resolve("src/main/resources/assets/emi/tag/exclusions/modporter_repair_example.json").readText()
        ).jsonObject
        assertEquals(buildJsonArray { add("example:modporter/repair/modmaterials/flint") }, exclusions["item"])
    }

    @Test fun `repair tags already backed by source TagKey do not emit EMI repair exclusions`() {
        val (source, api) = fixture("tagged-tier-no-emi-exclusion")
        put(source, "src/main/java/example/TaggedTier.java", """
            package example;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.common.SimpleTier;
            public class TaggedTier {
                static final TagKey<Item> GEMS = new TagKey<>();
                public static final Tier COPPER = new SimpleTier(null, 150, 5.0F, 1.5F, 12, () -> Ingredient.of(GEMS));
            }
        """.trimIndent())
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(source.resolve("src/main/resources/assets/emi/tag/exclusions/modporter_repair_example.json").toFile().exists())
    }
}
