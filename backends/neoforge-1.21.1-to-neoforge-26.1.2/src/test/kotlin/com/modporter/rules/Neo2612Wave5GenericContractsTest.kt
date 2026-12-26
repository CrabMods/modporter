package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612Wave5GenericContractsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, relative: String, source: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun migrate(sources: Map<String, String>): Pair<Path, Map<String, String>> {
        val id = temp.toFile().list()?.size ?: 0
        val work = temp.resolve("case-$id")
        val api = work.resolve("api")
        apiStubs().forEach { (k, v) -> put(api, k, v) }
        val project = work.resolve("project")
        put(project, "gradle.properties", "mod_id=example\n")
        val files = sources.mapValues { (rel, text) -> put(project, "src/main/java/$rel", text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"),
            PlatformCoordinate("neoforge", "26.1.2")
        )
        val result = Neo2612ApiTypesPass(MigrationEngine.context(route, allowExperimental = true), { config }, { solver }).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        return project to files.mapValues { (_, p) -> p.readText() }
    }

    private fun apiStubs(): Map<String, String> = mapOf(
        "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { NORTH }",
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/core/component/DataComponentMap.java" to "package net.minecraft.core.component; public interface DataComponentMap {}",
        "net/minecraft/core/component/PatchedDataComponentMap.java" to "package net.minecraft.core.component; public final class PatchedDataComponentMap implements DataComponentMap {}",
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
        "net/minecraft/world/InteractionResult.java" to "package net.minecraft.world; public enum InteractionResult { SUCCESS, PASS, FAIL }",
        "net/minecraft/world/InteractionResultHolder.java" to """
            package net.minecraft.world;
            public class InteractionResultHolder<T> {
                public InteractionResultHolder(InteractionResult r, T obj) {}
                public InteractionResult getResult() { return null; }
                public T getObject() { return null; }
            }
        """,
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; import net.minecraft.world.level.ItemLike; public class Item implements ItemLike {}",
        "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; import net.minecraft.world.item.crafting.RecipeType; import net.neoforged.neoforge.common.extensions.IItemStackExtension; public class ItemStack implements IItemStackExtension {}",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
        "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; import net.minecraft.core.BlockPos; import net.neoforged.neoforge.capabilities.BlockCapability; public class Level { public <T, C> T getCapability(BlockCapability<T, C> cap, BlockPos pos, C ctx) { return null; } }",
        "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
        "net/neoforged/neoforge/common/extensions/IItemStackExtension.java" to "package net.neoforged.neoforge.common.extensions; import net.minecraft.world.item.crafting.RecipeType; public interface IItemStackExtension { default int getBurnTime(RecipeType<?> recipeType) { return 0; } }",
        "net/neoforged/neoforge/common/crafting/ICustomIngredient.java" to "package net.neoforged.neoforge.common.crafting; import java.util.stream.Stream; import net.minecraft.world.item.ItemStack; public interface ICustomIngredient { boolean test(ItemStack s); Stream<ItemStack> getItems(); boolean isSimple(); Object getType(); }",
        "net/neoforged/neoforge/common/crafting/SizedIngredient.java" to "package net.neoforged.neoforge.common.crafting; import net.minecraft.tags.TagKey; import net.minecraft.world.item.Item; import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.ItemLike; public class SizedIngredient { public static SizedIngredient of(ItemLike i, int c) { return null; } public static SizedIngredient of(TagKey<Item> t, int c) { return null; } public ItemStack[] getItems() { return new ItemStack[0]; } }",
        "net/neoforged/neoforge/fluids/FluidStack.java" to "package net.neoforged.neoforge.fluids; import net.minecraft.core.component.PatchedDataComponentMap; public class FluidStack { public PatchedDataComponentMap getComponents() { return null; } }",
        "net/neoforged/neoforge/fluids/crafting/SizedFluidIngredient.java" to "package net.neoforged.neoforge.fluids.crafting; import net.minecraft.tags.TagKey; import net.minecraft.world.level.material.Fluid; public class SizedFluidIngredient { public static SizedFluidIngredient of(Fluid f, int a) { return null; } public static SizedFluidIngredient of(TagKey<Fluid> t, int a) { return null; } }",
        "net/neoforged/neoforge/event/level/BlockEvent.java" to "package net.neoforged.neoforge.event.level; public class BlockEvent { public static class FarmlandTrampleEvent extends BlockEvent { public float getFallDistance() { return 0f; } } }",
        "net/neoforged/neoforge/event/entity/living/LivingShieldBlockEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingShieldBlockEvent { public void setShieldDamage(float d) {} }",
        "net/neoforged/neoforge/event/entity/player/ArrowNockEvent.java" to "package net.neoforged.neoforge.event.entity.player; import net.minecraft.world.InteractionResultHolder; import net.minecraft.world.item.ItemStack; public class ArrowNockEvent { public InteractionResultHolder<ItemStack> getAction() { return null; } public void setAction(InteractionResultHolder<ItemStack> action) {} }",
        "net/neoforged/neoforge/capabilities/BlockCapability.java" to "package net.neoforged.neoforge.capabilities; public class BlockCapability<T, C> {}",
        "net/neoforged/neoforge/capabilities/BlockCapabilityCache.java" to """
            package net.neoforged.neoforge.capabilities;
            public class BlockCapabilityCache<T, C> {
                public static <T, C> BlockCapabilityCache<T, C> create(BlockCapability<T, C> cap, Object level, Object pos, C context) { return null; }
                public T getCapability() { return null; }
            }
        """,
        "net/neoforged/neoforge/capabilities/EntityCapability.java" to "package net.neoforged.neoforge.capabilities; public class EntityCapability<T, C> {}",
        "net/neoforged/neoforge/capabilities/ItemCapability.java" to "package net.neoforged.neoforge.capabilities; public class ItemCapability<T, C> {}",
        "net/neoforged/neoforge/energy/IEnergyStorage.java" to "package net.neoforged.neoforge.energy; public interface IEnergyStorage {}",
        "net/neoforged/neoforge/fluids/capability/IFluidHandler.java" to "package net.neoforged.neoforge.fluids.capability; public interface IFluidHandler {}",
        "net/neoforged/neoforge/fluids/capability/IFluidHandlerItem.java" to "package net.neoforged.neoforge.fluids.capability; public interface IFluidHandlerItem {}",
        "net/neoforged/neoforge/items/IItemHandler.java" to "package net.neoforged.neoforge.items; public interface IItemHandler {}",
        "net/neoforged/neoforge/capabilities/Capabilities.java" to """
            package net.neoforged.neoforge.capabilities;
            import net.minecraft.core.Direction;
            import net.neoforged.neoforge.energy.IEnergyStorage;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler;
            import net.neoforged.neoforge.fluids.capability.IFluidHandlerItem;
            import net.neoforged.neoforge.items.IItemHandler;
            public final class Capabilities {
                public static final class EnergyStorage {
                    public static final BlockCapability<IEnergyStorage, Direction> BLOCK = null;
                    public static final EntityCapability<IEnergyStorage, Direction> ENTITY = null;
                    public static final ItemCapability<IEnergyStorage, Void> ITEM = null;
                }
                public static final class FluidHandler {
                    public static final BlockCapability<IFluidHandler, Direction> BLOCK = null;
                    public static final EntityCapability<IFluidHandler, Direction> ENTITY = null;
                    public static final ItemCapability<IFluidHandlerItem, Void> ITEM = null;
                }
                public static final class ItemHandler {
                    public static final BlockCapability<IItemHandler, Direction> BLOCK = null;
                    public static final EntityCapability<IItemHandler, Void> ENTITY = null;
                    public static final EntityCapability<IItemHandler, Direction> ENTITY_AUTOMATION = null;
                    public static final ItemCapability<IItemHandler, Void> ITEM = null;
                }
            }
        """
    )

    @Test
    fun `Wave 5 generic adapters migrate records, sized ingredients, fluid components, burn time, events, and capabilities without reflection`() {
        val sample = """
            package example;
            import java.util.List;
            import java.util.stream.Stream;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.core.component.DataComponentMap;
            import net.minecraft.core.component.PatchedDataComponentMap;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.InteractionResultHolder;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.material.Fluid;
            import net.neoforged.neoforge.capabilities.*;
            import net.neoforged.neoforge.common.crafting.*;
            import net.neoforged.neoforge.energy.IEnergyStorage;
            import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;
            import net.neoforged.neoforge.event.entity.player.ArrowNockEvent;
            import net.neoforged.neoforge.event.level.BlockEvent;
            import net.neoforged.neoforge.fluids.FluidStack;
            import net.neoforged.neoforge.fluids.capability.*;
            import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
            import net.neoforged.neoforge.items.IItemHandler;

            public class Wave5All {
                interface GenericTag {
                    <T extends TagKey<?>> T getTagKey();
                }

                record PackagePrivateIng(List<ItemStack> list) implements ICustomIngredient {
                    @Override public boolean test(ItemStack s) { return false; }
                    @Override public Stream<ItemStack> getItems() { return list.stream(); }
                    @Override public boolean isSimple() { return true; }
                    @Override public Object getType() { return null; }
                }

                public static final BlockCapability<IEnergyStorage, Direction> E_B = Capabilities.EnergyStorage.BLOCK;
                public static final EntityCapability<IEnergyStorage, Direction> E_E = Capabilities.EnergyStorage.ENTITY;
                public static final ItemCapability<IEnergyStorage, Void> E_I = Capabilities.EnergyStorage.ITEM;
                public static final BlockCapability<IFluidHandler, Direction> F_B = Capabilities.FluidHandler.BLOCK;
                public static final EntityCapability<IFluidHandler, Direction> F_E = Capabilities.FluidHandler.ENTITY;
                public static final ItemCapability<IFluidHandlerItem, Void> F_I = Capabilities.FluidHandler.ITEM;
                public static final BlockCapability<IItemHandler, Direction> I_B = Capabilities.ItemHandler.BLOCK;
                public static final EntityCapability<IItemHandler, Void> I_E = Capabilities.ItemHandler.ENTITY;
                public static final EntityCapability<IItemHandler, Direction> I_A = Capabilities.ItemHandler.ENTITY_AUTOMATION;
                public static final ItemCapability<IItemHandler, Void> I_I = Capabilities.ItemHandler.ITEM;

                static PatchedDataComponentMap patchedComps(FluidStack fs) {
                    return fs.getComponents();
                }

                static DataComponentMap genericComps(FluidStack fs) {
                    return fs.getComponents();
                }

                static class NoLevelBurn {
                    static int burnNull(ItemStack stack) {
                        return stack.getBurnTime(null);
                    }
                }

                static int burn(ItemStack stack, RecipeType<?> rt) {
                    return stack.getBurnTime(rt);
                }

                static float trampleDist(BlockEvent.FarmlandTrampleEvent ev) {
                    return ev.getFallDistance();
                }

                static void shield(LivingShieldBlockEvent ev, float dmg) {
                    ev.setShieldDamage(dmg);
                }

                static InteractionResultHolder<ItemStack> nock(ArrowNockEvent ev, InteractionResultHolder<ItemStack> next) {
                    var res = new InteractionResultHolder<>(ev.getAction().getResult(), ev.getAction().getObject());
                    ev.setAction(new InteractionResultHolder<>(next.getResult(), next.getObject()));
                    return res;
                }

                static void ingredients(GenericTag gt, ItemLike item, SizedIngredient si, Level level, BlockPos pos) {
                    var sf = SizedFluidIngredient.of(gt.getTagKey(), 250);
                    var sTag = SizedIngredient.of(gt.<TagKey<Item>>getTagKey(), 4);
                    var sNative = SizedIngredient.of(item, 4);
                    ItemStack[] items = si.getItems();
                    var cap = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, Direction.NORTH);
                }
            }
        """
        val parameterizedRecord = """
            package example;
            import java.util.List;
            import java.util.stream.Stream;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.common.crafting.ICustomIngredient;

            record ParameterizedCustomIng<T extends Object>(T internal, List<ItemStack> list) implements ICustomIngredient {
                @Override public boolean test(ItemStack s) { return false; }
                @Override public Stream<ItemStack> getItems() { return list.stream(); }
                @Override public boolean isSimple() { return true; }
                @Override public Object getType() { return null; }
            }
        """
        val (project, migrated) = migrate(mapOf(
            "example/Wave5All.java" to sample,
            "example/ParameterizedCustomIng.java" to parameterizedRecord
        ))
        val out = migrated.getValue("example/Wave5All.java")
        val paramOut = migrated.getValue("example/ParameterizedCustomIng.java")
        val fluidHelper = "com.modporter.generated.example.v2612.fluids.LegacyFluidIngredientAdapters"
        val eventHelper = "com.modporter.generated.example.v2612.events.LegacyNeoForgeEventAdapters"
        val capHelper = "com.modporter.generated.example.v2612.transfer.LegacyCapabilityHandles"

        assertFalse("@Override\n        public Stream<ItemStack> getItems()" in out, out)
        assertContains(out, "public java.util.stream.Stream<net.minecraft.core.Holder<net.minecraft.world.item.Item>> items()")

        assertContains(out, "$capHelper.EnergyStorage.BLOCK")
        assertContains(out, "$capHelper.FluidHandler.ITEM")
        assertContains(out, "$capHelper.ItemHandler.ENTITY_AUTOMATION")
        assertFalse("$capHelper.ItemHandler.BLOCK, pos" in out, out)

        assertContains(out, "$fluidHelper.getPatchedComponents(fs)")
        assertContains(out, "DataComponentMap genericComps(FluidStack fs) {\n        return fs.getComponents();\n    }")

        assertContains(out, "$eventHelper.getBurnTime(stack, rt)")
        assertContains(out, "$eventHelper.getBurnTime(stack, null)")
        assertContains(out, "((float) (ev.getFallDistance()))")
        assertContains(out, "net.minecraft.util.Mth.floor(dmg)")
        assertContains(out, "$eventHelper.getArrowNockResult(ev)")
        assertContains(out, "$eventHelper.getArrowNockObject(ev)")
        assertContains(out, "$eventHelper.toArrowNockResult(next.getResult(), next.getObject())")

        assertContains(out, "$fluidHelper.sizedOfTag(gt.getTagKey(), 250)")
        assertContains(out, "$fluidHelper.sizedItemOfTag(gt.<TagKey<Item>>getTagKey(), 4)")
        assertContains(out, "SizedIngredient.of(item, 4)")
        assertContains(out, "$fluidHelper.getSizedItems(si)")

        assertContains(paramOut, "record ParameterizedCustomIng<T extends Object>")
        assertFalse(Regex("""@Override\s+public Stream<ItemStack> getItems\(""").containsMatchIn(paramOut), paramOut)
        assertContains(paramOut, "public Stream<ItemStack> getItems()")
        assertContains(paramOut, "public java.util.stream.Stream<net.minecraft.core.Holder<net.minecraft.world.item.Item>> items()")
        assertFalse(project.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyIngredientStacks.java").isRegularFile())

        for (rel in listOf(
            "fluids/LegacyFluidIngredientAdapters.java",
            "events/LegacyNeoForgeEventAdapters.java",
            "transfer/LegacyCapabilityHandles.java"
        )) {
            val file = project.resolve("src/main/java/com/modporter/generated/example/v2612/$rel")
            assertTrue(file.isRegularFile(), "Missing generated $file")
            assertFalse("java.lang.reflect" in file.readText(), "Reflection leaked in $file")
        }
    }

    @Test fun `unrelated calls on var enhanced-for variables over List copyOf leave source untouched without error`() {
        val sample = """
            package example;
            import java.util.List;
            import java.util.Map;

            class Effects {
                record Entry(int effectId) {}
                int stop(int id, Map<Integer, List<Entry>> active) {
                    int n = 0;
                    for (var entry : List.copyOf(active.getOrDefault(id, List.of()))) {
                        n += entry.effectId();
                    }
                    return n;
                }
            }
        """
        val (_, migrated) = migrate(mapOf("example/Effects.java" to sample))
        assertContains(migrated.getValue("example/Effects.java"), "n += entry.effectId();")
    }

    @Test fun `standalone ItemHandler handle uses LegacyCapabilityHandles without clobbering BlockCapabilityCache create`() {
        val sample = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.items.IItemHandler;

            class CapCacheOwner {
                Object standalone() {
                    return Capabilities.ItemHandler.ENTITY_AUTOMATION;
                }
                IItemHandler cached(Level level, BlockPos pos) {
                    return BlockCapabilityCache.create(Capabilities.ItemHandler.BLOCK, level, pos, Direction.NORTH).getCapability();
                }
            }
        """
        val (_, migrated) = migrate(mapOf("example/CapCacheOwner.java" to sample))
        val out = migrated.getValue("example/CapCacheOwner.java")
        val capHelper = "com.modporter.generated.example.v2612.transfer.LegacyCapabilityHandles"
        assertContains(out, "$capHelper.ItemHandler.ENTITY_AUTOMATION")
        assertContains(out, "LegacyItemHandler.wrap(")
        assertContains(out, "Capabilities.Item.BLOCK")
        assertFalse("$capHelper.ItemHandler.BLOCK" in out, out)
    }
}
