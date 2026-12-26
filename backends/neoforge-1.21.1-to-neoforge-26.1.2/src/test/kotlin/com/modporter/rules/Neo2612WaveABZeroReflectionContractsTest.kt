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
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612WaveABZeroReflectionContractsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, name: String, text: String): Path =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(
        project: Path,
        api: Map<String, String>,
        mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()
    ) {
        put(
            project,
            "src/main/resources/META-INF/neoforge.mods.toml",
            """
            modLoader="javafml"
            [[mods]]
            modId="sample"
            version="1.0"
            """
        )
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
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
    }

    private fun baseApi(): Map<String, String> = mapOf(
        "net/neoforged/bus/api/Event.java" to "package net.neoforged.bus.api; public abstract class Event {}",
        "net/neoforged/bus/api/ICancellableEvent.java" to "package net.neoforged.bus.api; public interface ICancellableEvent { boolean isCanceled(); void setCanceled(boolean c); }",
        "net/neoforged/fml/loading/FMLEnvironment.java" to "package net.neoforged.fml.loading; public class FMLEnvironment { public static final boolean production = false; }",
        "net/neoforged/neoforge/client/event/GatherSkippedAttributeTooltipsEvent.java" to "package net.neoforged.neoforge.client.event; public class GatherSkippedAttributeTooltipsEvent extends net.neoforged.bus.api.Event { public void setSkipAll(boolean b) {} }",
        "net/neoforged/neoforge/event/AnvilUpdateEvent.java" to "package net.neoforged.neoforge.event; public class AnvilUpdateEvent extends net.neoforged.bus.api.Event { public long getCost() { return 0L; } public void setCost(long c) {} }",
        "net/neoforged/neoforge/event/entity/player/AnvilRepairEvent.java" to "package net.neoforged.neoforge.event.entity.player; public class AnvilRepairEvent extends net.neoforged.bus.api.Event { public float getBreakChance() { return 0.12F; } public void setBreakChance(float f) {} }",
        "net/neoforged/neoforge/event/entity/living/LivingFallEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingFallEvent extends net.neoforged.bus.api.Event { public float getDistance() { return 0f; } }",
        "net/minecraft/core/HolderOwner.java" to "package net.minecraft.core; public interface HolderOwner<T> { default boolean canSerializeIn(HolderOwner<T> o) { return true; } }",
        "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> { HolderOwner<T> holderOwner(); }",
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { T value(); class Direct<T> implements Holder<T> { public Direct(T v) {} public T value() { return null; } } }",
        "net/minecraft/world/item/component/DyedItemColor.java" to "package net.minecraft.world.item.component; public record DyedItemColor(int rgb, boolean showInTooltip) {}",
        "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
        "net/minecraft/advancements/critereon/EntityTypePredicate.java" to "package net.minecraft.advancements.critereon; import net.minecraft.world.entity.EntityType; public class EntityTypePredicate { public static EntityTypePredicate of(EntityType<?> t) { return null; } }",
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties { public Properties stacksTo(int n) { return this; } } public Item(Properties p) {} public int getEnchantmentValue(ItemStack s) { return 0; } }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; import net.minecraft.world.entity.player.Player; import net.minecraft.world.entity.monster.EnderMan; public class ItemStack { public Item getItem() { return null; } public boolean isEnderMask(Player p, EnderMan e) { return false; } }",
        "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { DOWN }",
        "net/minecraft/world/item/SignItem.java" to "package net.minecraft.world.item; import net.minecraft.world.level.block.Block; public class SignItem extends Item { public SignItem(Properties p, Block s, Block w) { super(p); } }",
        "net/minecraft/world/item/StandingAndWallBlockItem.java" to "package net.minecraft.world.item; import net.minecraft.core.Direction; import net.minecraft.world.level.block.Block; public class StandingAndWallBlockItem extends Item { public StandingAndWallBlockItem(Block s, Block w, Properties p, Direction d) { super(p); } }",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player {}",
        "net/minecraft/world/entity/monster/EnderMan.java" to "package net.minecraft.world.entity.monster; public class EnderMan {}",
        "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
        "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader extends BlockGetter {}",
        "net/minecraft/world/level/BlockAndTintGetter.java" to "package net.minecraft.world.level; public interface BlockAndTintGetter extends BlockGetter {}",
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; import net.minecraft.core.BlockPos; import net.minecraft.world.level.BlockAndTintGetter; import net.minecraft.world.level.material.FluidState; public class BlockState { public boolean shouldDisplayFluidOverlay(BlockAndTintGetter g, BlockPos p, FluidState f) { return false; } }",
        "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState {}",
        "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}",
        "net/neoforged/neoforge/common/extensions/IBlockExtension.java" to "package net.neoforged.neoforge.common.extensions; import net.minecraft.core.BlockPos; import net.minecraft.world.level.LevelReader; import net.minecraft.world.level.block.state.BlockState; public interface IBlockExtension { default float getEnchantPowerBonus(BlockState s, LevelReader l, BlockPos p) { return 0f; } }",
        "net/neoforged/neoforge/common/extensions/IItemExtension.java" to "package net.neoforged.neoforge.common.extensions; import net.minecraft.world.item.ItemStack; import net.minecraft.world.item.crafting.RecipeType; import net.minecraft.world.entity.player.Player; import net.minecraft.world.entity.monster.EnderMan; public interface IItemExtension { default int getBurnTime(ItemStack s, RecipeType<?> t) { return -1; } default boolean isEnderMask(ItemStack s, Player p, EnderMan e) { return false; } default int getEnchantmentValue(ItemStack s) { return 0; } default boolean isBookEnchantable(ItemStack s, ItemStack b) { return true; } }",
        "net/minecraft/world/entity/MobCategory.java" to "package net.minecraft.world.entity; public enum MobCategory { MONSTER }",
        "net/minecraft/world/level/biome/MobSpawnSettings.java" to "package net.minecraft.world.level.biome; import net.minecraft.world.entity.EntityType; public class MobSpawnSettings { public static class SpawnerData { public final EntityType<?> type = null; public SpawnerData(EntityType<?> t, int w, int min, int max) {} } }",
        "net/neoforged/neoforge/common/world/MobSpawnSettingsBuilder.java" to "package net.neoforged.neoforge.common.world; import java.util.List; import net.minecraft.world.entity.MobCategory; import net.minecraft.world.level.biome.MobSpawnSettings; public class MobSpawnSettingsBuilder { public List<MobSpawnSettings.SpawnerData> getSpawner(MobCategory c) { return null; } }",
        "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; import net.minecraft.client.Minecraft; import net.minecraft.client.renderer.MultiBufferSource; public class GuiGraphics { public GuiGraphics(Minecraft mc, MultiBufferSource.BufferSource buf) {} }",
        "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; import net.minecraft.client.renderer.MultiBufferSource; public class Minecraft { public static Minecraft getInstance() { return null; } public static class RenderBuffers { public MultiBufferSource.BufferSource bufferSource() { return null; } } public RenderBuffers renderBuffers() { return null; } }",
        "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { interface BufferSource extends MultiBufferSource {} }",
        "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java" to "package net.minecraft.client.gui.screens.inventory; public class AbstractContainerScreen<T> {}",
        "net/neoforged/neoforge/client/event/ContainerScreenEvent.java" to "package net.neoforged.neoforge.client.event; import net.minecraft.client.gui.GuiGraphics; import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen; public abstract class ContainerScreenEvent extends net.neoforged.bus.api.Event { public static abstract class Render extends ContainerScreenEvent { public static class Background extends Render {} public static class Foreground extends Render {} } }",
        "net/neoforged/neoforge/client/event/RenderHighlightEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class RenderHighlightEvent extends net.neoforged.bus.api.Event implements net.neoforged.bus.api.ICancellableEvent { public static class Block extends RenderHighlightEvent {} }",
        "net/neoforged/neoforge/client/event/ScreenEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class ScreenEvent extends net.neoforged.bus.api.Event { public static abstract class CharacterTyped extends ScreenEvent { public char getCodePoint() { return 0; } public int getModifiers() { return 0; } } }",
        "net/minecraft/client/KeyMapping.java" to "package net.minecraft.client; public class KeyMapping { public KeyMapping(String name, int key, String cat) {} }",
        "net/minecraft/client/gui/components/AbstractScrollArea.java" to "package net.minecraft.client.gui.components; public abstract class AbstractScrollArea { public double getScrollAmount() { return 0; } }",
        "net/minecraft/client/gui/components/AbstractSelectionList.java" to "package net.minecraft.client.gui.components; import net.minecraft.client.gui.GuiGraphics; public abstract class AbstractSelectionList<E extends AbstractSelectionList.Entry<E>> extends AbstractScrollArea { protected int itemHeight; public abstract static class Entry<E extends Entry<E>> { public abstract void render(GuiGraphics g, int i, int top, int left, int w, int h, int mx, int my, boolean hov, float pt); public void renderBack(GuiGraphics g, int i, int top, int left, int w, int h, int mx, int my, boolean hov, float pt) {} } }",
        "net/minecraft/client/gui/components/ObjectSelectionList.java" to "package net.minecraft.client.gui.components; public abstract class ObjectSelectionList<E extends ObjectSelectionList.Entry<E>> extends AbstractSelectionList<E> { public abstract static class Entry<E extends Entry<E>> extends AbstractSelectionList.Entry<E> {} }",
        "net/minecraft/world/entity/npc/VillagerProfession.java" to "package net.minecraft.world.entity.npc; public class VillagerProfession {}",
        "net/minecraft/world/entity/npc/VillagerTrades.java" to "package net.minecraft.world.entity.npc; public class VillagerTrades { public interface ItemListing {} }",
        "net/neoforged/neoforge/event/village/VillagerTradesEvent.java" to "package net.neoforged.neoforge.event.village; import net.minecraft.world.entity.npc.VillagerProfession; public class VillagerTradesEvent extends net.neoforged.bus.api.Event { public VillagerProfession getType() { return null; } }",
        "net/neoforged/neoforge/event/village/WandererTradesEvent.java" to "package net.neoforged.neoforge.event.village; public class WandererTradesEvent extends net.neoforged.bus.api.Event {}",
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
        "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }",
        "net/minecraft/client/color/block/BlockColor.java" to "package net.minecraft.client.color.block; public interface BlockColor {}",
        "net/minecraft/client/color/block/BlockColors.java" to "package net.minecraft.client.color.block; public class BlockColors {}",
        "net/minecraft/client/color/item/ItemColor.java" to "package net.minecraft.client.color.item; public interface ItemColor {}",
        "net/minecraft/client/color/item/ItemColors.java" to "package net.minecraft.client.color.item; public class ItemColors {}",
        "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java" to "package net.neoforged.neoforge.client.event; import net.minecraft.client.color.block.BlockColor; import net.minecraft.client.color.block.BlockColors; import net.minecraft.world.level.block.Block; public abstract class RegisterColorHandlersEvent extends net.neoforged.bus.api.Event { public static class Block extends RegisterColorHandlersEvent { public void register(BlockColor c, net.minecraft.world.level.block.Block... b) {} public BlockColors getBlockColors() { return null; } } }"
    )

    @Test
    fun `wave A and B generic zero-reflection contracts migrate cleanly without reflection`() {
        val project = temp.resolve("wave-ab-pos")
        val server = put(
            project,
            "src/main/java/sample/ServerCases.java",
            """
            package sample;
            import java.util.List;
            import net.minecraft.advancements.critereon.EntityTypePredicate;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Holder;
            import net.minecraft.core.HolderOwner;
            import net.minecraft.core.Registry;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.MobCategory;
            import net.minecraft.world.entity.monster.EnderMan;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.core.Direction;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.SignItem;
            import net.minecraft.world.item.StandingAndWallBlockItem;
            import net.minecraft.world.item.component.DyedItemColor;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.biome.MobSpawnSettings;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.FluidState;
            import net.neoforged.fml.loading.FMLEnvironment;
            import net.neoforged.neoforge.client.event.GatherSkippedAttributeTooltipsEvent;
            import net.neoforged.neoforge.common.extensions.IBlockExtension;
            import net.neoforged.neoforge.common.extensions.IItemExtension;
            import net.neoforged.neoforge.common.world.MobSpawnSettingsBuilder;
            import net.neoforged.neoforge.event.AnvilUpdateEvent;
            import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
            import net.neoforged.neoforge.event.entity.player.AnvilRepairEvent;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            import net.neoforged.neoforge.event.village.WandererTradesEvent;

            public class ServerCases {
                static boolean prod() { return FMLEnvironment.production; }
                static void skip(GatherSkippedAttributeTooltipsEvent e) { e.setSkipAll(true); }
                static long anvilCost(AnvilUpdateEvent e, int n) { e.setCost(n); e.setCost(e.getCost() + 1L); return e.getCost(); }
                static float fallDist(LivingFallEvent e) { return e.getDistance(); }
                static void repairChance(AnvilRepairEvent e) { e.setBreakChance(e.getBreakChance() * 0.5F); }
                static Holder<String> direct() { return new Holder.Direct<>("x"); }
                static DyedItemColor dye(DyedItemColor old) { boolean s = old.showInTooltip(); return new DyedItemColor(0xFFFFFF, s); }
                static EntityTypePredicate pred(EntityType<?> t) { return EntityTypePredicate.of(t); }
                static int enchVal(ItemStack s) { return s.getItem().getEnchantmentValue(s); }
                static boolean mask(ItemStack s, Player p, EnderMan e) { return s.isEnderMask(p, e); }
                static boolean overlay(BlockState st, BlockAndTintGetter lvl, BlockPos pos, FluidState fl) { return st.shouldDisplayFluidOverlay(lvl, pos, fl); }
                static List<MobSpawnSettings.SpawnerData> spawns(MobSpawnSettingsBuilder b) { return b.getSpawner(MobCategory.MONSTER); }
                static class CustomHolder<T> implements Holder<T> {
                    Registry<T> reg;
                    public T value() { return null; }
                    public boolean can(HolderOwner<T> o) { return reg.holderOwner().canSerializeIn(o); }
                }
                static class CustomSign extends SignItem {
                    CustomSign(Block s, Block w) { super(new Item.Properties().stacksTo(16), s, w); }
                }
                static class CustomWallItem extends StandingAndWallBlockItem {
                    CustomWallItem(Block s, Block w, Item.Properties props) { super(s, w, props, Direction.DOWN); }
                }
                static class CustomFuelItem extends Item implements IItemExtension {
                    CustomFuelItem(Item.Properties p) { super(p); }
                    @Override public int getBurnTime(ItemStack s, RecipeType<?> t) { return 200; }
                }
                static class TradeWrapper {
                    private final VillagerTradesEvent v;
                    private final WandererTradesEvent w;
                    TradeWrapper(VillagerTradesEvent v, WandererTradesEvent w) { this.v = v; this.w = w; }
                }
                interface BlockExtMixin extends IBlockExtension {
                    float enchantDelegate(BlockState s, LevelReader l, BlockPos p);
                    @Override default float getEnchantPowerBonus(BlockState s, LevelReader l, BlockPos p) { return enchantDelegate(s, l, p); }
                }
                interface ItemExtMixin extends IItemExtension {
                    @Override default int getBurnTime(ItemStack s, RecipeType<?> t) { return 100; }
                    @Override default boolean isEnderMask(ItemStack s, Player p, EnderMan e) { return e != null; }
                    @Override default int getEnchantmentValue(ItemStack s) { return 5; }
                    @Override default boolean isBookEnchantable(ItemStack s, ItemStack b) { return true; }
                }
            }
            """
        )
        val client = put(
            project,
            "src/main/java/sample/ClientCases.java",
            """
            package sample;
            import java.util.Map;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.color.block.BlockColor;
            import net.minecraft.client.color.block.BlockColors;
            import net.minecraft.client.color.item.ItemColor;
            import net.minecraft.client.color.item.ItemColors;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.client.event.ContainerScreenEvent;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            import net.neoforged.neoforge.client.event.RenderHighlightEvent;
            import net.neoforged.neoforge.client.event.ScreenEvent;

            public class ClientCases {
                static class SubKey extends KeyMapping {
                    SubKey(String n, int k, String c) { super(n, k, c); }
                }
                static GuiGraphics gfx() { return new GuiGraphics(Minecraft.getInstance(), Minecraft.getInstance().renderBuffers().bufferSource()); }
                static char typedChar(ScreenEvent.CharacterTyped e) { return e.getCodePoint(); }
                static int typedMods(ScreenEvent.CharacterTyped e) { return e.getModifiers(); }
                static double scroll(CustomList list) { return list.getScrollAmount(); }
                static class CustomList extends ObjectSelectionList<CustomList.MyEntry> {
                    int h() { return this.itemHeight; }
                    static class BaseEntry extends ObjectSelectionList.Entry<MyEntry> {
                        @Override public void render(GuiGraphics g, int i, int top, int left, int w, int h, int mx, int my, boolean hov, float pt) {}
                    }
                    static class MyEntry extends BaseEntry {
                        @Override public void renderBack(GuiGraphics g, int i, int top, int left, int w, int h, int mx, int my, boolean hov, float pt) {}
                    }
                }
                static class BlockColorWrapper {
                    private final RegisterColorHandlersEvent.Block e;
                    BlockColorWrapper(RegisterColorHandlersEvent.Block e) { this.e = e; }
                    void reg(BlockColor c, Block... b) { e.register(c, b); }
                    BlockColors colors() { return e.getBlockColors(); }
                }
                static class BgWrapper {
                    BgWrapper(ContainerScreenEvent.Render.Background e) {}
                }
                record HighlightWrapper(RenderHighlightEvent.Block e) {}
                static BlockColor getBc(BlockColors bcs, Block b) { return ((BlockColorsAcc) bcs).accGet().get(b); }
                static ItemColor getIc(ItemColors ics, Object item) { return ((ItemColorsAcc) ics).accGet().get(item); }
            }
            """
        )
        val bcAcc = put(
            project,
            "src/main/java/sample/BlockColorsAcc.java",
            """
            package sample;
            import java.util.Map;
            import net.minecraft.client.color.block.BlockColor;
            import net.minecraft.client.color.block.BlockColors;
            import net.minecraft.world.level.block.Block;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(BlockColors.class)
            public interface BlockColorsAcc {
                @Accessor("blockColors")
                Map<Block, BlockColor> accGet();
            }
            """
        )
        val icAcc = put(
            project,
            "src/main/java/sample/ItemColorsAcc.java",
            """
            package sample;
            import java.util.Map;
            import net.minecraft.client.color.item.ItemColor;
            import net.minecraft.client.color.item.ItemColors;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(ItemColors.class)
            public interface ItemColorsAcc {
                @Accessor("itemColors")
                Map<Item, ItemColor> accGet();
            }
            """
        )
        val mixins = Neo2612GeneratedMixins()
        runPass(project, baseApi(), mixins)

        val serverOut = server.readText()
        assertContains(serverOut, "FMLEnvironment.isProduction()")
        assertContains(serverOut, "net.neoforged.neoforge.event.GatherSkippedAttributeTooltipsEvent")
        assertContains(serverOut, "e.setXpCost(n);")
        assertContains(serverOut, "e.setXpCost((int) (e.getXpCost() + 1L));")
        assertContains(serverOut, "(float) (e.getDistance())")
        assertContains(serverOut, "LegacyAnvilRepairEvent")
        assertContains(serverOut, "new Holder.Direct<>(\"x\", net.minecraft.core.component.DataComponentMap.EMPTY)")
        assertContains(serverOut, "DataComponentMap components()")
        assertContains(serverOut, "boolean areComponentsBound()")
        assertContains(serverOut, "return reg.canSerializeIn(o);")
        assertContains(serverOut, "new DyedItemColor(0xFFFFFF)")
        assertContains(serverOut, "boolean s = true;")
        assertContains(serverOut, "EntityTypePredicate.of(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE, t)")
        assertContains(serverOut, "DataComponents.ENCHANTABLE")
        assertContains(serverOut, "s.isGazeDisguise(p, e)")
        assertContains(serverOut, "instanceof net.minecraft.world.level.BlockAndLightGetter")
        assertContains(serverOut, "LegacySpawnerData.spawnerList(b.getSpawner(MobCategory.MONSTER))")
        assertContains(serverOut, "super(s, w, new Item.Properties().stacksTo(16))")
        assertContains(serverOut, "super(s, w, Direction.DOWN, props)")
        val fuelLine = serverOut.lines().single { "public int getBurnTime(" in it }
        assertTrue(fuelLine.split("net.minecraft.world.level.block.entity.FuelValues").size - 1 == 1, "getBurnTime must add FuelValues once, got: $fuelLine")
        assertContains(serverOut, "LegacyVillagerTrades.VillagerTradesEvent")
        assertContains(serverOut, "LegacyVillagerTrades.WandererTradesEvent")
        assertContains(serverOut, "instanceof net.minecraft.world.level.LevelReader")
        assertContains(serverOut, "net.minecraft.world.level.block.entity.FuelValues")
        assertContains(serverOut, "boolean isGazeDisguise(")
        assertContains(serverOut, "LegacyBookEnchantable")

        val clientOut = client.readText()
        assertContains(clientOut, "LegacyClientUiCompat.keyCategory(\"sample\", c)")
        assertContains(clientOut, "new net.minecraft.client.renderer.state.gui.GuiRenderState(), 0, 0")
        assertContains(clientOut, "(char) (e.getCodePoint())")
        assertContains(clientOut, "return 0;")
        assertContains(clientOut, "list.scrollAmount()")
        assertContains(clientOut, "this.defaultEntryHeight")
        assertContains(clientOut, "super.extractContent(g, x, y, hovered, partial);")
        assertContains(clientOut, "RegisterColorHandlersEvent.BlockTintSources")
        assertContains(clientOut, "LegacyBlockTints.layers(c)")
        assertContains(clientOut, "LegacyContainerScreenBackgroundEvent")
        assertContains(clientOut, "LegacyBlockOutlineEvent")
        assertContains(clientOut, "LegacyBlockTints.blockColorsView(bcs)")
        assertContains(clientOut, "ics.entries()")
        assertFalse(bcAcc.exists(), "BlockColorsAcc should be retired")
        assertFalse(icAcc.exists(), "ItemColorsAcc should be retired")

        // Verify zero reflection in every generated Java file
        val generatedDir = project.resolve("src/main/java/com/modporter/generated/sample/v2612")
        assertTrue(generatedDir.exists())
        generatedDir.toFile().walkTopDown().filter { it.extension == "java" }.forEach { f ->
            val src = f.readText()
            assertFalse("java.lang.reflect" in src, "Reflection forbidden in ${f.name}")
            assertFalse("setAccessible" in src, "Reflection forbidden in ${f.name}")
            assertFalse("getDeclared" in src, "Reflection forbidden in ${f.name}")
            assertFalse("Class.forName" in src, "Reflection forbidden in ${f.name}")
        }
        val mixinNames = mixins.registered(project).map { it.name }.toSet()
        assertTrue("LegacyContainerScreenBackgroundMixin" in mixinNames, mixinNames.toString())
        assertTrue("LegacyAnvilRepairMixin" in mixinNames, mixinNames.toString())
        assertTrue("LegacyVillagerTradesMixin" in mixinNames, mixinNames.toString())
        assertTrue("LegacyWanderingTraderTradesMixin" in mixinNames, mixinNames.toString())
    }

    @Test
    fun `negative guards keep native AnvilCraftEvent Post when break chance is unused and avoid false rewrites`() {
        val project = temp.resolve("wave-ab-neg").createDirectories()
        val file = put(
            project,
            "src/main/java/sample/PlainListeners.java",
            """
            package sample;
            import net.neoforged.neoforge.event.entity.player.AnvilRepairEvent;
            public class PlainListeners {
                public static void onRepair(AnvilRepairEvent event) {
                    event.toString();
                }
            }
            """
        )
        val mixins = Neo2612GeneratedMixins()
        runPass(project, baseApi(), mixins)
        val out = file.readText()
        assertContains(out, "AnvilCraftEvent.Post")
        assertFalse("LegacyAnvilRepairEvent" in out, out)
        val mixinNames = mixins.registered(project).map { it.name }.toSet()
        assertFalse("LegacyAnvilRepairMixin" in mixinNames, mixinNames.toString())
        assertFalse("LegacyContainerScreenBackgroundMixin" in mixinNames, mixinNames.toString())
        assertFalse("LegacyVillagerTradesMixin" in mixinNames, mixinNames.toString())
    }

    @Test
    fun `dynamic subscribed VillagerTradesEvent listener falls back to zero-reflection runtime transport`() {
        val project = temp.resolve("wave-ab-dyn-villager").createDirectories()
        val api = baseApi() + mapOf(
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/minecraft/world/entity/npc/VillagerTrades.java" to "package net.minecraft.world.entity.npc; public class VillagerTrades { public interface ItemListing {} }",
            "it/unimi/dsi/fastutil/ints/Int2ObjectMap.java" to "package it.unimi.dsi.fastutil.ints; public interface Int2ObjectMap<V> extends java.util.Map<Integer, V> {}",
            "net/neoforged/neoforge/event/village/VillagerTradesEvent.java" to """
                package net.neoforged.neoforge.event.village;
                import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
                import java.util.List;
                import net.minecraft.world.entity.npc.VillagerProfession;
                import net.minecraft.world.entity.npc.VillagerTrades;
                public class VillagerTradesEvent extends net.neoforged.bus.api.Event {
                    public VillagerProfession getType() { return null; }
                    public Int2ObjectMap<List<VillagerTrades.ItemListing>> getTrades() { return null; }
                }
            """.trimIndent()
        )
        val file = put(
            project,
            "src/main/java/sample/DynamicTrades.java",
            """
            package sample;
            import java.util.ArrayList;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            public class DynamicTrades {
                @SubscribeEvent
                public static void onTrades(VillagerTradesEvent e) {
                    e.getTrades().computeIfAbsent(1, k -> new ArrayList<>());
                }
            }
            """
        )
        val mixins = Neo2612GeneratedMixins()
        runPass(project, api, mixins)
        val out = file.readText()
        assertContains(out, "LegacyVillagerTrades.VillagerTradesEvent")
        val mixinNames = mixins.registered(project).map { it.name }.toSet()
        assertTrue("LegacyVillagerTradesMixin" in mixinNames, mixinNames.toString())
        assertTrue("LegacyWanderingTraderTradesMixin" in mixinNames, mixinNames.toString())
    }

    @Test
    fun `Level getFreeMapId routes through client-safe LegacyServerCompat without unchecked ServerLevel cast`() {
        val project = temp.resolve("wave-ab-free-map-id").createDirectories()
        val api = baseApi() + mapOf(
            "net/minecraft/world/level/saveddata/maps/MapId.java" to "package net.minecraft.world.level.saveddata.maps; public record MapId(int id) {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; import net.minecraft.world.level.saveddata.maps.MapId; public abstract class Level { public abstract MapId getFreeMapId(); }"
        )
        val file = put(
            project,
            "src/main/java/sample/MapHelper.java",
            """
            package sample;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.saveddata.maps.MapId;
            public class MapHelper {
                public static MapId allocate(Level level) {
                    return level.getFreeMapId();
                }
            }
            """
        )
        runPass(project, api)
        val out = file.readText()
        assertContains(out, "LegacyServerCompat.getFreeMapId(level)")
        assertFalse("(net.minecraft.server.level.ServerLevel) level" in out, out)
        val helper = project.resolve("src/main/java/com/modporter/generated/sample/v2612/server/LegacyServerCompat.java").readText()
        assertContains(helper, "public static net.minecraft.world.level.saveddata.maps.MapId getFreeMapId(Level level)")
        assertFalse("java.lang.reflect" in helper, helper)
    }
}
