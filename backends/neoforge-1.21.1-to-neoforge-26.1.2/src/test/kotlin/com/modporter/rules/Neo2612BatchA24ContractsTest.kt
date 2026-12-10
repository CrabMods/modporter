package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA24ContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(project: Path, api: Map<String, String>, widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()) {
        val stubs = temp.resolve("stubs-${project.fileName}").createDirectories()
        api.forEach { (k, v) -> put(stubs, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, widenings = widenings).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }

    private fun stubs(): Map<String, String> = mapOf(
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return new ResourceLocation(); } }",
        "net/minecraft/resources/Identifier.java" to "package net.minecraft.resources; public class Identifier { public static Identifier parse(String s) { return new Identifier(); } }",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties { public Properties stacksTo(int n) { return this; } public Properties setId(Object k) { return this; } } public Item(Properties p) {} }",
        "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item AIR = new Item(new Item.Properties()); }",
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
        "net/minecraft/world/item/SignItem.java" to "package net.minecraft.world.item; import net.minecraft.world.level.block.Block; public class SignItem extends Item { public SignItem(Properties p, Block s, Block w) { super(p); } }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient { public boolean hasNoItems() { return false; } }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public float getScale() { return 1.0f; } }",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player {}",
        "net/minecraft/world/entity/player/Inventory.java" to "package net.minecraft.world.entity.player; public class Inventory { public Inventory(Player p) {} public net.minecraft.world.item.ItemStack getSelected() { return null; } }",
        "net/minecraft/world/entity/monster/Husk.java" to "package net.minecraft.world.entity.monster; public class Husk {}",
        "net/minecraft/world/entity/monster/Drowned.java" to "package net.minecraft.world.entity.monster; public class Drowned {}",
        "net/minecraft/world/entity/npc/VillagerTrades.java" to "package net.minecraft.world.entity.npc; public class VillagerTrades { public interface ItemListing { Object getOffer(Object e, Object r); } }",
        "net/minecraft/data/recipes/RecipeOutput.java" to "package net.minecraft.data.recipes; import net.minecraft.resources.ResourceLocation; public interface RecipeOutput { void accept(ResourceLocation id, Object r, Object adv); }",
        "net/minecraft/data/recipes/RecipeBuilder.java" to "package net.minecraft.data.recipes; import net.minecraft.resources.ResourceLocation; import net.minecraft.world.item.Item; public interface RecipeBuilder { RecipeBuilder group(String g); Item getResult(); void save(RecipeOutput out, ResourceLocation id); static ResourceLocation getDefaultRecipeId(Item item) { return null; } }",
        "net/minecraft/data/loot/BlockLootSubProvider.java" to "package net.minecraft.data.loot; public abstract class BlockLootSubProvider { protected static Object createShearsOnlyDrop(Object b) { return null; } protected void add(Object b, Object t) {} }",
        "net/minecraft/world/level/LevelSimulatedReader.java" to "package net.minecraft.world.level; public interface LevelSimulatedReader {}",
        "net/minecraft/world/level/WorldGenLevel.java" to "package net.minecraft.world.level; public interface WorldGenLevel extends LevelSimulatedReader {}",
        "net/minecraft/world/level/levelgen/feature/foliageplacers/FoliagePlacer.java" to "package net.minecraft.world.level.levelgen.feature.foliageplacers; import net.minecraft.world.level.LevelSimulatedReader; public abstract class FoliagePlacer { protected void placeLeavesRow(LevelSimulatedReader l, Object s, Object r, Object c, Object p, int rad, int y, boolean b) {} }",
        "net/minecraft/world/level/levelgen/feature/treedecorators/TreeDecorator.java" to "package net.minecraft.world.level.levelgen.feature.treedecorators; import net.minecraft.world.level.LevelSimulatedReader; public abstract class TreeDecorator { public static final class Context { public LevelSimulatedReader level() { return null; } } protected abstract void place(Context ctx); }",
        "net/neoforged/neoforge/registries/DeferredRegister.java" to "package net.neoforged.neoforge.registries; import java.util.function.Function; import java.util.function.Supplier; public class DeferredRegister<T> { public static class Items extends DeferredRegister<net.minecraft.world.item.Item> { public <I extends net.minecraft.world.item.Item> Supplier<I> register(String name, Function<net.minecraft.resources.ResourceLocation, ? extends I> sup) { return null; } public <I extends net.minecraft.world.item.Item> Supplier<I> register(String name, Supplier<? extends I> sup) { return null; } } }",
        "net/minecraft/client/resources/model/Material.java" to "package net.minecraft.client.resources.model; public class Material {}",
        "net/neoforged/neoforge/client/ClientHooks.java" to "package net.neoforged.neoforge.client; import net.minecraft.client.resources.model.Material; import net.minecraft.resources.ResourceLocation; public class ClientHooks { public static Material getBlockMaterial(ResourceLocation id) { return new Material(); } }",
        "net/neoforged/neoforge/client/model/geometry/IGeometryLoader.java" to "package net.neoforged.neoforge.client.model.geometry; public interface IGeometryLoader<T> {}",
        "com/aetherteam/nitrogen/entity/BossRoomTracker.java" to "package com.aetherteam.nitrogen.entity; public class BossRoomTracker<T> {}"
    )

    @Test fun `batch A24 migrates VillagerTrades, SignItem with setId, RecipeBuilder hierarchy, Inventory, WorldGenLevel, ClientHooks in baked loader, getScale, and BossRoomTracker`() {
        val project = temp.resolve("proj-a24").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/test/ItemReg.java", """
            package test;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.SignItem;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import java.util.function.Supplier;
            public class ItemReg {
                public static final DeferredRegister.Items ITEMS = new DeferredRegister.Items();
                public static final Supplier<Item> SIGN = ITEMS.register("my_sign", () -> new SignItem(new Item.Properties().stacksTo(16), new Block(), new Block()));
            }
        """)
        put(project, "src/main/java/test/BaseBanBuilder.java", """
            package test;
            import net.minecraft.data.recipes.RecipeBuilder;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.Items;
            public abstract class BaseBanBuilder implements RecipeBuilder {
                @Override public RecipeBuilder group(String g) { return this; }
                @Override public Item getResult() { return Items.AIR; }
            }
        """)
        put(project, "src/main/java/test/SubBanBuilder.java", """
            package test;
            import net.minecraft.data.recipes.RecipeBuilder;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            public class SubBanBuilder extends BaseBanBuilder {
                @Override public void save(RecipeOutput out, ResourceLocation id) {
                    out.accept(id, null, null);
                }
                void helper() {
                    Object k = RecipeBuilder.getDefaultRecipeId(this.getResult());
                }
            }
        """)
        put(project, "src/main/java/test/CustomTraderAndMisc.java", """
            package test;
            import com.aetherteam.nitrogen.entity.BossRoomTracker;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.monster.Drowned;
            import net.minecraft.world.entity.monster.Husk;
            import net.minecraft.world.entity.npc.VillagerTrades;
            import net.minecraft.world.entity.player.Inventory;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.crafting.Ingredient;
            public class CustomTraderAndMisc extends LivingEntity {
                private BossRoomTracker<CustomTraderAndMisc> tracker;
                static class Listing implements VillagerTrades.ItemListing {
                    @Override public Object getOffer(Object e, Object r) { return null; }
                }
                @Override public float getScale() { return 0.5f; }
                void use(Player p, Ingredient ing, Husk h, Drowned d) {
                    Inventory inv = new Inventory(p);
                    Object sel = inv.getSelected();
                    boolean empty = ing.hasNoItems();
                }
            }
        """)
        put(project, "src/main/java/test/LootStatic.java", """
            package test;
            import net.minecraft.data.loot.BlockLootSubProvider;
            public class LootStatic extends BlockLootSubProvider {
                void gen(Object b) { add(b, createShearsOnlyDrop(b)); }
                protected static Object createShearsOnlyDrop(Object b) { return null; }
            }
        """)
        put(project, "src/main/java/test/WorldgenAether.java", """
            package test;
            import net.minecraft.world.level.LevelSimulatedReader;
            import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
            import net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator;
            public abstract class WorldgenAether extends FoliagePlacer {
                private void diamond(LevelSimulatedReader level, Object s, Object r, Object c, Object p, int rad, int y) {
                    this.placeLeavesRow(level, s, r, c, p, rad, y, false);
                }
            }
            abstract class Dec extends TreeDecorator {
                @Override protected void place(Context ctx) {
                    LevelSimulatedReader level = ctx.level();
                    helper(level);
                }
                private void helper(LevelSimulatedReader level) {}
            }
        """)
        put(project, "src/main/java/test/BakedLoader.java", """
            package test;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.ClientHooks;
            import net.neoforged.neoforge.client.model.geometry.IGeometryLoader;
            public class BakedLoader implements IGeometryLoader<Object> {
                public static final Material MAT = ClientHooks.getBlockMaterial(ResourceLocation.parse("example:block/x"));
            }
        """)

        runPass(project, stubs())

        val itemReg = project.resolve("src/main/java/test/ItemReg.java").readText()
        assertTrue("setId(" in itemReg, itemReg)
        assertFalse("new Block().setId(" in itemReg, itemReg)
        assertTrue(".stacksTo(16).setId(" in itemReg, itemReg)

        val baseBan = project.resolve("src/main/java/test/BaseBanBuilder.java").readText()
        assertTrue("defaultId()" in baseBan, baseBan)
        val subBan = project.resolve("src/main/java/test/SubBanBuilder.java").readText()
        assertTrue("ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>" in subBan, subBan)
        assertTrue("out.accept(modporterRecipeKey" in subBan, subBan)
        assertTrue("LegacyRecipeCompat.defaultRecipeId(this.getResult())" in subBan, subBan)

        val misc = project.resolve("src/main/java/test/CustomTraderAndMisc.java").readText()
        assertTrue("LegacyVillagerTrades.ItemListing" in misc, misc)
        assertTrue("new Inventory(p, new net.minecraft.world.entity.EntityEquipment())" in misc, misc)
        assertTrue("inv.getSelectedItem()" in misc, misc)
        assertTrue("ing.isEmpty()" in misc, misc)
        assertTrue("zombie.Husk" in misc && "zombie.Drowned" in misc, misc)
        assertTrue("protected float sanitizeScale(float modporterScale)" in misc, misc)
        assertTrue("private BossRoomTracker tracker;" in misc, misc)

        val loot = project.resolve("src/main/java/test/LootStatic.java").readText()
        assertTrue("modporter\$createShearsOnlyDrop" in loot, loot)

        val wg = project.resolve("src/main/java/test/WorldgenAether.java").readText()
        assertTrue("diamond(net.minecraft.world.level.WorldGenLevel level" in wg, wg)
        assertTrue("net.minecraft.world.level.WorldGenLevel level = ctx.level()" in wg, wg)

        val baked = project.resolve("src/main/java/test/BakedLoader.java").readText()
        assertTrue("LegacyMaterials.Material(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS" in baked, baked)
        assertFalse("ClientHooks" in baked, baked)
    }

    @Test fun `RecipeBuilder save forwards ResourceKey to RecipeUnlockedTrigger and AdvancementRewards without unused Identifier`() {
        val project = temp.resolve("proj-recipe-unlocked").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = stubs() + mapOf(
            "net/minecraft/advancements/Advancement.java" to "package net.minecraft.advancements; public class Advancement { public static class Builder { public Builder rewards(AdvancementRewards.Builder b) { return this; } } }",
            "net/minecraft/advancements/AdvancementRewards.java" to "package net.minecraft.advancements; import net.minecraft.resources.ResourceLocation; public class AdvancementRewards { public static class Builder { public static Builder recipe(ResourceLocation id) { return new Builder(); } public Builder addRecipe(ResourceLocation id) { return this; } } }",
            "net/minecraft/advancements/critereon/RecipeUnlockedTrigger.java" to "package net.minecraft.advancements.critereon; import net.minecraft.resources.ResourceLocation; public class RecipeUnlockedTrigger { public static Object unlocked(ResourceLocation id) { return null; } }"
        )
        put(project, "src/main/java/test/CustomRecipeBuilder.java", """
            package test;
            import net.minecraft.advancements.AdvancementRewards;
            import net.minecraft.advancements.critereon.RecipeUnlockedTrigger;
            import net.minecraft.data.recipes.RecipeBuilder;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.Items;
            public class CustomRecipeBuilder implements RecipeBuilder {
                @Override public RecipeBuilder group(String g) { return this; }
                @Override public Item getResult() { return Items.AIR; }
                @Override public void save(RecipeOutput out, ResourceLocation id) {
                    Object t = RecipeUnlockedTrigger.unlocked(id);
                    AdvancementRewards.Builder r = AdvancementRewards.Builder.recipe(id).addRecipe(id);
                    out.accept(id, null, null);
                }
            }
        """)
        runPass(project, api)
        val out = project.resolve("src/main/java/test/CustomRecipeBuilder.java").readText()
        assertTrue("RecipeUnlockedTrigger.unlocked(modporterRecipeKey" in out, out)
        assertTrue("AdvancementRewards.Builder.recipe(modporterRecipeKey" in out, out)
        assertTrue(".addRecipe(modporterRecipeKey" in out, out)
        assertFalse("Identifier id =" in out, out)
    }
}
