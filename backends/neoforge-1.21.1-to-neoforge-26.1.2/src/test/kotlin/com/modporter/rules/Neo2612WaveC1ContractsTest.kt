package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612WaveC1ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, path: String, value: String) =
        root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun setupProject(name: String): Pair<Path, Path> {
        val project = temp.resolve("$name-project")
        val api = temp.resolve("$name-api")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            [[mods]]
            modId="examplemod"
            version="1.0.0"
        """)
        return project to api
    }

    private fun run(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test
    fun `prunes unused removed single imports including nashorn while preserving used imports`() {
        val (project, api) = setupProject("unused-imports")
        put(api, "net/minecraft/client/renderer/ItemModelShaper.java", "package net.minecraft.client.renderer; public class ItemModelShaper {}")
        put(api, "net/minecraft/world/item/UseAnim.java", "package net.minecraft.world.item; public enum UseAnim { NONE }")
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 { public static final Vec3 ZERO = null; }")
        val file = put(project, "src/main/java/example/DeadImports.java", """
            package example;
            import net.minecraft.client.renderer.ItemModelShaper;
            import net.minecraft.world.item.UseAnim;
            import net.minecraft.world.phys.Vec3;
            import org.openjdk.nashorn.internal.parser.JSONParser;
            public class DeadImports {
                public Vec3 keep() { return Vec3.ZERO; }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = file.readText()
        assertFalse(out.contains("ItemModelShaper"), out)
        assertFalse(out.contains("UseAnim"), out)
        assertFalse(out.contains("org.openjdk.nashorn"), out)
        assertContains(out, "import net.minecraft.world.phys.Vec3;")
    }

    @Test
    fun `migrates intermediate special recipe interface, abstract base, and concrete subclass`() {
        val (project, api) = setupProject("iface-recipe")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY = null; }")
        put(api, "net/minecraft/world/item/crafting/RecipeInput.java", "package net.minecraft.world.item.crafting; public interface RecipeInput {}")
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        put(api, "net/minecraft/world/item/crafting/RecipeType.java", "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}")
        put(api, "net/minecraft/world/item/crafting/Recipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public interface Recipe<I extends RecipeInput> {
                boolean matches(I input, Level level);
                ItemStack assemble(I input, HolderLookup.Provider registries);
                boolean canCraftInDimensions(int w, int h);
                ItemStack getResultItem(HolderLookup.Provider registries);
                default boolean isSpecial() { return false; }
                default ItemStack getToastSymbol() { return ItemStack.EMPTY; }
                RecipeSerializer<?> getSerializer();
                RecipeType<?> getType();
            }
        """)
        val iface = put(project, "src/main/java/example/IBaseRecipe.java", """
            package example;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeInput;
            public interface IBaseRecipe extends Recipe<RecipeInput> {
                @Override default boolean canCraftInDimensions(int w, int h) { return true; }
                @Override default boolean isSpecial() { return true; }
            }
        """)
        val base = put(project, "src/main/java/example/AbstractBaseRecipe.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeInput;
            import net.minecraft.world.level.Level;
            public abstract class AbstractBaseRecipe implements IBaseRecipe {
                @Override public boolean matches(RecipeInput in, Level lvl) { return false; }
                @Override public ItemStack assemble(RecipeInput in, HolderLookup.Provider p) { return ItemStack.EMPTY; }
                @Override public ItemStack getResultItem(HolderLookup.Provider p) { return ItemStack.EMPTY; }
            }
        """)
        val impl = put(project, "src/main/java/example/ConcreteRecipe.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.RecipeType;
            public class ConcreteRecipe extends AbstractBaseRecipe {
                static final RecipeSerializer<?> SER = null;
                static final RecipeType<?> TYP = null;
                @Override public RecipeSerializer<?> getSerializer() { return SER; }
                @Override public RecipeType<?> getType() { return TYP; }
                @Override public ItemStack getToastSymbol() { return ItemStack.EMPTY; }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(iface.readText(), "LegacySpecialRecipe<RecipeInput>")
        assertFalse(iface.readText().contains("@Override default boolean canCraftInDimensions"), iface.readText())
        assertContains(base.readText(), "public ItemStack assemble(RecipeInput in)")
        assertContains(impl.readText(), "RecipeSerializer<? extends net.minecraft.world.item.crafting.Recipe<net.minecraft.world.item.crafting.RecipeInput>> getSerializer()")
        assertFalse(impl.readText().contains("@Override public ItemStack getToastSymbol()"), impl.readText())
    }

    @Test
    fun `migrates FallingBlock, BubbleColumnBlock, LightEngine, VanillaInventoryCodeHooks, AttributeMap, SoundEvents, and CommandSourceStack`() {
        val (project, api) = setupProject("vanilla-adapters")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { UP }")
        put(api, "net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter {}")
        put(api, "net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor extends BlockGetter {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level implements LevelAccessor {}")
        put(api, "net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/world/level/block/FallingBlock.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.state.BlockState;
            public abstract class FallingBlock {
                public int getDustColor(BlockState s, BlockGetter g, BlockPos p) { return -16777216; }
            }
        """)
        put(api, "net/minecraft/world/level/block/BubbleColumnBlock.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.state.BlockState;
            public class BubbleColumnBlock {
                public static void updateColumn(LevelAccessor l, BlockPos p, BlockState s) {}
            }
        """)
        put(api, "net/minecraft/world/level/lighting/LightEngine.java", """
            package net.minecraft.world.level.lighting;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.state.BlockState;
            public class LightEngine {
                public static int getLightBlockInto(BlockGetter g, BlockState a, BlockPos pa, BlockState b, BlockPos pb, Direction d, int o) { return o; }
            }
        """)
        put(api, "net/minecraft/world/level/block/entity/Hopper.java", "package net.minecraft.world.level.block.entity; public interface Hopper {}")
        put(api, "net/neoforged/neoforge/items/VanillaInventoryCodeHooks.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.Hopper;
            public class VanillaInventoryCodeHooks {
                public static Boolean extractHook(Level l, Hopper h) { return null; }
            }
        """)
        put(api, "net/minecraft/world/entity/ai/attributes/AttributeMap.java", "package net.minecraft.world.entity.ai.attributes; public class AttributeMap { public Object save() { return null; } }")
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(api, "net/minecraft/sounds/SoundEvents.java", "package net.minecraft.sounds; public class SoundEvents { public static final SoundEvent PUFFER_FISH_AMBIENT = null; }")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity implements net.minecraft.commands.CommandSource {}")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity {}")
        put(api, "net/minecraft/commands/CommandSource.java", "package net.minecraft.commands; public interface CommandSource { CommandSource NULL = null; }")
        put(api, "net/minecraft/commands/CommandSourceStack.java", """
            package net.minecraft.commands;
            public class CommandSourceStack {
                public CommandSourceStack(CommandSource src, Object pos, Object rot, net.minecraft.server.level.ServerLevel lvl, int perm, String name, Object disp, Object srv, net.minecraft.world.entity.Entity ent) {}
            }
        """)
        val fall = put(project, "src/main/java/example/MyFallingBlock.java", """
            package example;
            import net.minecraft.world.level.block.FallingBlock;
            public class MyFallingBlock extends FallingBlock {}
        """)
        val calls = put(project, "src/main/java/example/Caller.java", """
            package example;
            import net.minecraft.commands.CommandSourceStack;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.entity.ai.attributes.AttributeMap;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.BubbleColumnBlock;
            import net.minecraft.world.level.block.entity.Hopper;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.lighting.LightEngine;
            import net.neoforged.neoforge.items.VanillaInventoryCodeHooks;
            public class Caller {
                void run(ServerLevel sl, Level l, BlockGetter g, BlockPos p, BlockState s, Hopper h, AttributeMap attrs, Player pl) {
                    BubbleColumnBlock.updateColumn(sl, p, s);
                    int i = LightEngine.getLightBlockInto(g, s, p, s, p, Direction.UP, 0);
                    Boolean b = VanillaInventoryCodeHooks.extractHook(l, h);
                    attrs.save();
                    SoundEvent snd = SoundEvents.PUFFER_FISH_AMBIENT;
                    CommandSourceStack css = new CommandSourceStack(pl, null, null, sl, 4, "n", null, null, pl);
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(fall.readText(), "public int getDustColor(")
        assertContains(fall.readText(), "return -16777216;")
        val out = calls.readText()
        assertContains(out, "BubbleColumnBlock.updateColumn(net.minecraft.world.level.block.Blocks.BUBBLE_COLUMN, sl, p, s)")
        assertContains(out, "LegacyVanillaAdapters.getLightBlockInto(g, s, p, s, p, Direction.UP, 0)")
        assertContains(out, "LegacyNeoForgeEventAdapters.extractHook(l, h)")
        assertContains(out, "attrs.pack();")
        assertContains(out, "SoundEvents.EMPTY")
        assertContains(out, "LegacyServerApis.commandSource(pl)")
        assertContains(out, "PermissionLevel.OWNERS")
    }

    @Test
    fun `migrates QuickPlay, FocusableTextWidget, Narrator, and PanoramaRenderer with Screen CUBE_MAP`() {
        val (project, api) = setupProject("ui-fixes")
        put(api, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft {}")
        put(api, "com/mojang/realmsclient/client/RealmsClient.java", "package com.mojang.realmsclient.client; public class RealmsClient {}")
        put(api, "net/minecraft/client/main/GameConfig.java", "package net.minecraft.client.main; public class GameConfig { public static class QuickPlayData {} }")
        put(api, "net/minecraft/client/quickplay/QuickPlay.java", """
            package net.minecraft.client.quickplay;
            import com.mojang.realmsclient.client.RealmsClient;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.main.GameConfig;
            public class QuickPlay {
                public static void connect(Minecraft mc, GameConfig.QuickPlayData data, RealmsClient realms) {}
            }
        """)
        put(api, "net/minecraft/client/gui/Font.java", "package net.minecraft.client.gui; public class Font {}")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component {}")
        put(api, "net/minecraft/client/gui/components/FocusableTextWidget.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.gui.Font;
            import net.minecraft.network.chat.Component;
            public class FocusableTextWidget {
                public FocusableTextWidget(int maxWidth, Component message, Font font) {}
            }
        """)
        put(api, "com/mojang/text2speech/Narrator.java", """
            package com.mojang.text2speech;
            public interface Narrator {
                static Narrator getNarrator() { return null; }
                void say(String msg, boolean interrupt);
            }
        """)
        put(api, "net/minecraft/client/renderer/CubeMap.java", "package net.minecraft.client.renderer; public class CubeMap {}")
        put(api, "net/minecraft/client/renderer/PanoramaRenderer.java", "package net.minecraft.client.renderer; public class PanoramaRenderer { public PanoramaRenderer(CubeMap c) {} }")
        put(api, "net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; public class Screen { protected static final net.minecraft.client.renderer.CubeMap CUBE_MAP = null; }")
        val ui = put(project, "src/main/java/example/UiUser.java", """
            package example;
            import com.mojang.realmsclient.client.RealmsClient;
            import com.mojang.text2speech.Narrator;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.components.FocusableTextWidget;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.main.GameConfig;
            import net.minecraft.client.quickplay.QuickPlay;
            import net.minecraft.client.renderer.PanoramaRenderer;
            import net.minecraft.network.chat.Component;
            public class UiUser extends Screen {
                private final PanoramaRenderer pan = new PanoramaRenderer(Screen.CUBE_MAP);
                void run(Minecraft mc, GameConfig.QuickPlayData data, RealmsClient realms, Component msg, Font font) {
                    QuickPlay.connect(mc, data, realms);
                    FocusableTextWidget w = new FocusableTextWidget(100, msg, font);
                    Narrator.getNarrator().say("hi", true);
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = ui.readText()
        assertContains(out, "new Panorama()")
        assertContains(out, "QuickPlay.connect(mc, data.variant(), realms)")
        assertContains(out, "FocusableTextWidget.builder(msg, font).maxWidth(100).build()")
        assertContains(out, "SoundSource.VOICE")
    }

    @Test
    fun `migrates Entity makeBoundingBox, Mob shouldDespawnInPeaceful, AbstractVillager, and TreeConfiguration`() {
        val (project, api) = setupProject("entity-worldgen")
        put(api, "net/minecraft/world/phys/AABB.java", "package net.minecraft.world.phys; public class AABB {}")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { protected net.minecraft.world.phys.AABB makeBoundingBox() { return null; } }")
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends Entity { protected boolean shouldDespawnInPeaceful() { return false; } }")
        put(api, "net/minecraft/world/item/trading/MerchantOffers.java", "package net.minecraft.world.item.trading; public class MerchantOffers {}")
        put(api, "net/minecraft/world/entity/npc/VillagerTrades.java", "package net.minecraft.world.entity.npc; public class VillagerTrades { public interface ItemListing {} }")
        put(api, "net/minecraft/world/entity/npc/AbstractVillager.java", """
            package net.minecraft.world.entity.npc;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.item.trading.MerchantOffers;
            public abstract class AbstractVillager extends Mob {
                protected abstract void updateTrades();
                protected void addOffersFromItemListings(MerchantOffers o, VillagerTrades.ItemListing[] l, int max) {}
            }
        """)
        put(api, "net/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration.java", """
            package net.minecraft.world.level.levelgen.feature.configurations;
            public class TreeConfiguration {
                protected TreeConfiguration(Object a, Object b, Object c, Object d, Object e, Object dirt, Object g, Object h, boolean i, boolean forceDirt) {}
            }
        """)
        val ent = put(project, "src/main/java/example/MyMob.java", """
            package example;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.phys.AABB;
            public class MyMob extends Mob {
                @Override protected AABB makeBoundingBox() { return super.makeBoundingBox(); }
                void check() { boolean x = this.shouldDespawnInPeaceful(); }
            }
        """)
        val vil = put(project, "src/main/java/example/MyVillager.java", """
            package example;
            import net.minecraft.world.entity.npc.AbstractVillager;
            import net.minecraft.world.entity.npc.VillagerTrades;
            import net.minecraft.world.item.trading.MerchantOffers;
            public class MyVillager extends AbstractVillager {
                @Override protected void updateTrades() { this.addOffersFromItemListings(new MerchantOffers(), new VillagerTrades.ItemListing[0], 2); }
            }
        """)
        val tree = put(project, "src/main/java/example/MyTree.java", """
            package example;
            import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
            public class MyTree extends TreeConfiguration {
                protected MyTree(Object a, Object b, Object c, Object d, Object e, Object dirt, Object g, Object h, boolean i, boolean forceDirt) {
                    super(a, b, c, d, e, dirt, g, h, i, forceDirt);
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val entOut = ent.readText()
        assertContains(entOut, "makeBoundingBox(net.minecraft.world.phys.Vec3 modporter\$pos)")
        assertContains(entOut, "return super.makeBoundingBox(modporter\$pos);")
        assertContains(entOut, "(!this.getType().isAllowedInPeaceful())")
        val vilOut = vil.readText()
        assertContains(vilOut, "updateTrades(net.minecraft.server.level.ServerLevel modporter\$level)")
        assertContains(vilOut, "LegacyVillagerTrades.addOffersFromItemListings(this,")
        val treeOut = tree.readText()
        assertContains(treeOut, "CAN_PLACE_BELOW_OVERWORLD_TRUNKS")
        assertTrue(StaticJavaParser.parse(treeOut).types.isNotEmpty())
    }

    @Test
    fun `skips extra Optional arg inside hop-1 LegacyPotionUtils and rewrites LegacyRecipeCodecs STRICT_CODEC`() {
        val (project, api) = setupProject("hop1-compat")
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public interface Codec<T> {}")
        put(api, "net/minecraft/world/item/crafting/RecipeHolder.java", "package net.minecraft.world.item.crafting; public class RecipeHolder<T> {}")
        put(api, "net/minecraft/world/item/crafting/RecipeManager.java", "package net.minecraft.world.item.crafting; public class RecipeManager { public java.util.Collection<RecipeHolder<?>> getRecipes() { return java.util.List.of(); } }")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation tryParse(String s) { return null; } }")
        put(api, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> { T value(); }")
        put(api, "net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; public class DataComponents { public static final Object POTION_CONTENTS = null; }")
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", "package net.minecraft.core.registries; public class BuiltInRegistries { public static final Object POTION = null; public static final Object MOB_EFFECT = null; }")
        put(api, "net/minecraft/nbt/Tag.java", "package net.minecraft.nbt; public interface Tag { int TAG_COMPOUND = 10; int TAG_ANY_NUMERIC = 99; int TAG_STRING = 8; int TAG_BYTE = 1; }")
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag implements Tag { public String getString(String k) { return \"\"; } public ListTag getList(String k, int t) { return null; } public boolean contains(String k, int t) { return false; } public boolean getBoolean(String k) { return false; } public byte getByte(String k) { return 0; } public int getInt(String k) { return 0; } public CompoundTag getCompound(String k) { return null; } }")
        put(api, "net/minecraft/nbt/ListTag.java", "package net.minecraft.nbt; public class ListTag implements Tag { public int size() { return 0; } public CompoundTag getCompound(int i) { return null; } }")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component {}")
        put(api, "net/minecraft/world/effect/MobEffect.java", "package net.minecraft.world.effect; public class MobEffect {}")
        put(api, "net/minecraft/world/effect/MobEffectInstance.java", "package net.minecraft.world.effect; public class MobEffectInstance { public static MobEffectInstance load(net.minecraft.nbt.CompoundTag t) { return null; } public MobEffectInstance(Object e, int d, int a, boolean amb, boolean p, boolean ic, MobEffectInstance h) {} }")
        put(api, "net/minecraft/world/item/alchemy/Potion.java", "package net.minecraft.world.item.alchemy; public class Potion { public java.util.List<net.minecraft.world.effect.MobEffectInstance> getEffects() { return null; } public static String getName(java.util.Optional<?> p, String s) { return s; } }")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import com.mojang.serialization.Codec;
            public class ItemStack {
                public static final Codec<ItemStack> STRICT_CODEC = null;
                public static final Codec<ItemStack> CODEC = null;
            }
        """)
        put(api, "net/minecraft/world/item/alchemy/PotionContents.java", """
            package net.minecraft.world.item.alchemy;
            import java.util.List;
            import java.util.Optional;
            public class PotionContents {
                public PotionContents(Optional<?> p, Optional<Integer> c, List<?> e) {}
                public Optional<String> customName() { return Optional.empty(); }
            }
        """)
        val canonicalPotion = requireNotNull(
            com.modporter.compat.LegacyTemplates::class.java.getResourceAsStream("/compat/LegacyPotionUtils.java.template")
        ).bufferedReader().use { it.readText() }.replace("@PACKAGE@", "com.modporter.generated.examplemod.compat")
        val potion = put(project, "src/main/java/com/modporter/generated/examplemod/compat/LegacyPotionUtils.java", canonicalPotion)
        val codecs = put(project, "src/main/java/com/modporter/generated/examplemod/compat/LegacyRecipeCodecs.java", """
            package com.modporter.generated.examplemod.compat;
            import com.mojang.serialization.Codec;
            import net.minecraft.world.item.ItemStack;
            public final class LegacyRecipeCodecs {
                public static final Codec<ItemStack> S = ItemStack.STRICT_CODEC;
                public static final Codec<ItemStack> C = ItemStack.CODEC;
                public static void assignIds(net.minecraft.world.item.crafting.RecipeManager manager) {
                    for (net.minecraft.world.item.crafting.RecipeHolder<?> holder : manager.getRecipes()) {}
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val potionOut = potion.readText()
        assertContains(potionOut, "old.customName()")
        assertFalse(potionOut.contains("Optional.empty(), Optional.empty(), effects, java.util.Optional.empty()"), potionOut)
        val codecsOut = codecs.readText()
        assertFalse(codecsOut.contains("ItemStack.STRICT_CODEC"), codecsOut)
        assertTrue(StaticJavaParser.parse(codecsOut).types.isNotEmpty())
    }

    @Test
    fun `migrates dust transition same local, checkHotbarKeyPressed, newDoubleList, and skips static targeting selectors`() {
        val (project, api) = setupProject("misc-c1")
        put(api, "org/joml/Vector3f.java", "package org.joml; public class Vector3f { public Vector3f(float x, float y, float z) {} }")
        put(api, "net/minecraft/core/particles/DustColorTransitionOptions.java", """
            package net.minecraft.core.particles;
            import org.joml.Vector3f;
            public class DustColorTransitionOptions {
                public DustColorTransitionOptions(Vector3f from, Vector3f to, float scale) {}
            }
        """)
        put(api, "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java", """
            package net.minecraft.client.gui.screens.inventory;
            public abstract class AbstractContainerScreen {
                protected boolean checkHotbarKeyPressed(int keyCode, int scanCode) { return false; }
            }
        """)
        put(api, "net/minecraft/nbt/ListTag.java", "package net.minecraft.nbt; public class ListTag {}")
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            import net.minecraft.nbt.ListTag;
            public class Entity {
                protected ListTag newDoubleList(double... values) { return new ListTag(); }
                protected ListTag newFloatList(float... values) { return new ListTag(); }
            }
        """)
        put(api, "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java", "package net.minecraft.world.entity.ai.goal.target; public class NearestAttackableTargetGoal {}")
        put(api, "net/minecraft/world/entity/ai/targeting/TargetingConditions.java", """
            package net.minecraft.world.entity.ai.targeting;
            import java.util.function.Predicate;
            public class TargetingConditions {
                public static TargetingConditions forCombat() { return new TargetingConditions(); }
                public TargetingConditions selector(Predicate<?> p) { return this; }
            }
        """)
        put(api, "net/minecraft/world/entity/animal/Turtle.java", """
            package net.minecraft.world.entity.animal;
            import java.util.function.Predicate;
            public class Turtle { public static final Predicate<Object> BABY_ON_LAND_SELECTOR = x -> true; }
        """)
        put(api, "net/minecraft/world/entity/animal/Wolf.java", """
            package net.minecraft.world.entity.animal;
            import java.util.function.Predicate;
            public class Wolf { public static final Predicate<Object> PREY_SELECTOR = x -> true; }
        """)
        val dust = put(project, "src/main/java/example/DustUser.java", """
            package example;
            import net.minecraft.core.particles.DustColorTransitionOptions;
            import org.joml.Vector3f;
            public class DustUser {
                DustColorTransitionOptions make() {
                    Vector3f c = new Vector3f(1.0F, 0.5F, 0.25F);
                    return new DustColorTransitionOptions(c, c, 1.0F);
                }
            }
        """)
        val screen = put(project, "src/main/java/example/MyScreen.java", """
            package example;
            import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
            public class MyScreen extends AbstractContainerScreen {
                @Override protected boolean checkHotbarKeyPressed(int keyCode, int scanCode) {
                    return super.checkHotbarKeyPressed(keyCode, scanCode);
                }
            }
        """)
        val ent = put(project, "src/main/java/example/MyEntity.java", """
            package example;
            import net.minecraft.nbt.ListTag;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.entity.animal.Turtle;
            import net.minecraft.world.entity.animal.Wolf;
            public class MyEntity extends Entity {
                ListTag doubles() { return this.newDoubleList(1.0D, 2.0D); }
                ListTag floats() { return this.newFloatList(1.0F, 2.0F); }
                TargetingConditions t1() { return TargetingConditions.forCombat().selector(Turtle.BABY_ON_LAND_SELECTOR); }
                TargetingConditions t2() { return TargetingConditions.forCombat().selector(Wolf.PREY_SELECTOR); }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(dust.readText(), "LegacyRenderColors.dustTransition(c, c, 1.0F)")
        assertContains(screen.readText(), "KeyEvent")
        val entOut = ent.readText()
        assertContains(entOut, "LegacyEntityNbt.newDoubleList(1.0D, 2.0D)")
        assertContains(entOut, "LegacyEntityNbt.newFloatList(1.0F, 2.0F)")
        assertFalse(entOut.contains("LegacyTargetSelectors.selector("), entOut)
        assertContains(entOut, "Turtle.BABY_ON_LAND_SELECTOR")
        assertContains(entOut, "Wolf.PREY_SELECTOR")
    }

    @Test
    fun `inlines delegating EntityRenderer constructor using ModelLayers ZOMBIE_INNER_ARMOR`() {
        val (project, api) = setupProject("delegating-layer")
        put(api, "net/minecraft/client/model/geom/ModelLayerLocation.java", "package net.minecraft.client.model.geom; public class ModelLayerLocation {}")
        put(api, "net/minecraft/client/model/geom/ModelPart.java", "package net.minecraft.client.model.geom; public class ModelPart {}")
        put(api, "net/minecraft/client/model/geom/ModelLayers.java", """
            package net.minecraft.client.model.geom;
            public class ModelLayers { public static final ModelLayerLocation ZOMBIE_INNER_ARMOR = null; }
        """)
        put(api, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", """
            package net.minecraft.client.renderer.entity;
            import net.minecraft.client.model.geom.ModelLayerLocation;
            import net.minecraft.client.model.geom.ModelPart;
            public class EntityRendererProvider {
                public static class Context { public ModelPart bakeLayer(ModelLayerLocation l) { return null; } }
            }
        """)
        put(api, "net/minecraft/client/model/EntityModel.java", "package net.minecraft.client.model; public abstract class EntityModel<T> {}")
        put(api, "net/minecraft/client/model/HumanoidModel.java", """
            package net.minecraft.client.model;
            import net.minecraft.client.model.geom.ModelPart;
            public class HumanoidModel<T> extends EntityModel<T> { public HumanoidModel(ModelPart root) {} }
        """)
        put(api, "net/minecraft/client/renderer/entity/MobRenderer.java", """
            package net.minecraft.client.renderer.entity;
            import net.minecraft.client.model.EntityModel;
            public class MobRenderer<T, M extends EntityModel<T>> {
                public MobRenderer(EntityRendererProvider.Context ctx, M model, float shadow) {}
            }
        """)
        val renderer = put(project, "src/main/java/example/MyMobRenderer.java", """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.geom.ModelLayerLocation;
            import net.minecraft.client.model.geom.ModelLayers;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            public class MyMobRenderer extends MobRenderer<Object, HumanoidModel<Object>> {
                public MyMobRenderer(EntityRendererProvider.Context ctx) {
                    this(ctx, ModelLayers.ZOMBIE_INNER_ARMOR);
                }
                public MyMobRenderer(EntityRendererProvider.Context ctx, ModelLayerLocation layer) {
                    super(ctx, new HumanoidModel<>(ctx.bakeLayer(layer)), 0.5F);
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = renderer.readText()
        assertFalse(out.contains("ModelLayers.ZOMBIE_INNER_ARMOR"), out)
        assertContains(out, "LegacyHumanoidArmorModel.createBodyLayer")
        assertContains(out, ".bakeRoot()")
    }

    @Test
    fun `migrates unretired hop-1 LegacyPanoramaRendererMixin to 26_1_2 Panorama`() {
        val (project, api) = setupProject("panorama-mixin")
        put(api, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft {}")
        put(api, "net/minecraft/client/renderer/CubeMap.java", "package net.minecraft.client.renderer; public class CubeMap {}")
        put(api, "net/minecraft/client/renderer/PanoramaRenderer.java", "package net.minecraft.client.renderer; public class PanoramaRenderer {}")
        val mixin = put(project, "src/main/java/com/modporter/generated/examplemod/compat/mixin/LegacyPanoramaRendererMixin.java", """
            package com.modporter.generated.examplemod.compat.mixin;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.CubeMap;
            import net.minecraft.client.renderer.PanoramaRenderer;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(PanoramaRenderer.class)
            public abstract class LegacyPanoramaRendererMixin {
                @Shadow @Final private Minecraft minecraft;
                @Shadow @Final private CubeMap cubeMap;
                @Shadow private float spin;
                @Shadow private float bob;
                private static float modporter${'$'}wrapLegacyPanorama(float value, float modulus) { return value % modulus; }
                private void modporter${'$'}renderLegacyPanoramaBase(float partialTick, float alpha) {
                    this.bob = 0.0F;
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = mixin.readText()
        assertFalse(out.contains("private Minecraft minecraft;"), out)
        assertFalse(out.contains("private CubeMap cubeMap;"), out)
        assertFalse(out.contains("private float bob;"), out)
        assertContains(out, "private float spin;")
        assertContains(out, "PanoramaRenderState(-this.spin)")
        assertTrue(StaticJavaParser.parse(out).types.isNotEmpty())
    }

    @Test
    fun `migrates LevelRenderer sky and cloud mixin with comments and clean parsing`() {
        val (project, api) = setupProject("level-renderer-sky")
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(api, "com/mojang/blaze3d/vertex/Tesselator.java", "package com.mojang.blaze3d.vertex; public class Tesselator { public static Tesselator getInstance() { return null; } }")
        put(api, "com/mojang/blaze3d/vertex/MeshData.java", "package com.mojang.blaze3d.vertex; public class MeshData {}")
        put(api, "com/mojang/blaze3d/vertex/VertexBuffer.java", "package com.mojang.blaze3d.vertex; public class VertexBuffer { public enum Usage { STATIC } public VertexBuffer(Usage u) {} public void bind() {} public void upload(MeshData m) {} public void close() {} public static void unbind() {} }")
        put(api, "com/mojang/blaze3d/vertex/BufferUploader.java", "package com.mojang.blaze3d.vertex; public class BufferUploader {}")
        put(api, "org/joml/Matrix4f.java", "package org.joml; public class Matrix4f {}")
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 { public static final Vec3 ZERO = null; }")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/client/Camera.java", "package net.minecraft.client; public class Camera {}")
        put(api, "net/minecraft/client/CloudStatus.java", "package net.minecraft.client; public enum CloudStatus { FANCY }")
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; import net.minecraft.world.phys.Vec3; public class ClientLevel { public Vec3 getCloudColor(float pt) { return Vec3.ZERO; } }")
        put(api, "net/minecraft/client/renderer/RenderType.java", "package net.minecraft.client.renderer; public class RenderType { public void setupRenderState() {} public void clearRenderState() {} }")
        put(api, "net/minecraft/client/renderer/LevelRenderer.java", "package net.minecraft.client.renderer; public class LevelRenderer {}")
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }")
        val mixin = put(project, "src/main/java/example/mixin/MyLevelRendererMixin.java", """
            package example.mixin;
            import com.mojang.blaze3d.vertex.BufferUploader;
            import com.mojang.blaze3d.vertex.MeshData;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.Tesselator;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            import net.minecraft.client.Camera;
            import net.minecraft.client.CloudStatus;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.phys.Vec3;
            import org.joml.Matrix4f;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(LevelRenderer.class)
            public abstract class MyLevelRendererMixin {
                @Shadow private ClientLevel level;
                @Shadow private int prevCloudX;
                @Shadow private CloudStatus prevCloudsType;
                @Shadow private Vec3 prevCloudColor;
                @Shadow private boolean generateClouds;
                @Shadow private VertexBuffer cloudBuffer;
                @Shadow private VertexBuffer skyBuffer;
                @Shadow private VertexBuffer darkBuffer;
                @Shadow private VertexBuffer starBuffer;
                @Shadow @Final private static ResourceLocation SNOW_LOCATION;
                @Shadow protected abstract MeshData buildClouds(Tesselator t, double x, double y, double z, Vec3 c);
                @Shadow protected abstract boolean doesMobEffectBlockSky(Camera camera);
                @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
                private void onSky(Matrix4f fm, Matrix4f pm, float pt, Camera cam, boolean fog, Runnable setupFog, CallbackInfo ci) {
                    /* preserve custom sky comment */
                    if (this.level != null && !this.doesMobEffectBlockSky(cam)) {
                        this.skyBuffer.bind();
                        this.darkBuffer.bind();
                        this.starBuffer.bind();
                        VertexBuffer.unbind();
                        ci.cancel();
                    }
                }
                @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
                private void onClouds(PoseStack ps, Matrix4f fm, Matrix4f pm, float pt, double x, double y, double z, CallbackInfo ci) {
                    Vec3 cc = this.level.getCloudColor(pt);
                    if (this.generateClouds) {
                        this.cloudBuffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
                        this.cloudBuffer.upload(this.buildClouds(Tesselator.getInstance(), x, y, z, cc));
                        RenderType rt = null;
                        rt.setupRenderState();
                        rt.clearRenderState();
                    }
                    ci.cancel();
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = mixin.readText()
        assertContains(out, "addSkyPass(")
        assertContains(out, "addCloudsPass(")
        assertContains(out, "LegacyVertexBuffer")
        assertContains(out, "LegacySkyCloudsCompat.getCloudColor(this.level, pt)")
        assertContains(out, "LegacySkyCloudsCompat.wrapSkybox(this.levelRenderState.customSkyboxRenderer, this::onSky\$modporterLegacy)")
        assertContains(out, "LegacySkyCloudsCompat.wrapClouds(this.levelRenderState.customCloudsRenderer, this::onClouds\$modporterLegacy)")
        assertContains(out, "preserve custom sky comment")
        assertFalse(out.contains("@org.jspecify.annotations.Nullable"), out)
        assertFalse(out.contains("javax.annotation.Nullable"), out)
        assertFalse(out.contains("new net.neoforged.neoforge.client.Custom"), out)
        assertFalse(out.contains("setupRenderState()"), out)
        assertFalse(out.contains("clearRenderState()"), out)
        assertFalse(out.contains("SNOW_LOCATION"), out)
        assertFalse(out.contains("this.minecraft"), out)
        assertTrue(StaticJavaParser.parse(out).types.isNotEmpty())
    }

    @Test
    fun `migrates removed ItemEntity copy shadow in mixin and direct calls`() {
        val (project, api) = setupProject("item-entity-copy")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level() { return null; } }")
        put(api, "net/minecraft/world/entity/item/ItemEntity.java", """
            package net.minecraft.world.entity.item;
            import net.minecraft.world.entity.Entity;
            public class ItemEntity extends Entity {
                public ItemEntity copy() { return this; }
            }
        """)
        val mixin = put(project, "src/main/java/example/mixin/MyItemEntityMixin.java", """
            package example.mixin;
            import net.minecraft.world.entity.item.ItemEntity;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(ItemEntity.class)
            public abstract class MyItemEntityMixin {
                @Shadow public abstract ItemEntity copy();
                Level use() { return this.copy().level(); }
            }
        """)
        val caller = put(project, "src/main/java/example/CopyCaller.java", """
            package example;
            import net.minecraft.world.entity.item.ItemEntity;
            public class CopyCaller {
                ItemEntity dup(ItemEntity entity) { return entity.copy(); }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val mixinOut = mixin.readText()
        assertFalse(mixinOut.contains("@Shadow"), mixinOut)
        assertContains(mixinOut, "@org.spongepowered.asm.mixin.Unique")
        assertContains(mixinOut, "LegacyServerAndEntityAdapters.copyItemEntity((net.minecraft.world.entity.item.ItemEntity) (Object) this)")
        assertContains(mixinOut, "this.copy().level()")
        assertTrue(StaticJavaParser.parse(mixinOut).types.isNotEmpty())
        val callerOut = caller.readText()
        assertContains(callerOut, "LegacyServerAndEntityAdapters.copyItemEntity(entity)")
        val helperOut = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/server/LegacyServerAndEntityAdapters.java").readText()
        assertContains(helperOut, "public static net.minecraft.world.entity.item.ItemEntity copyItemEntity(")
    }
}
