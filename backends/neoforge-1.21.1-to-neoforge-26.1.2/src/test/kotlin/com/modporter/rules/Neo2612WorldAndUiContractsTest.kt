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
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612WorldAndUiContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, content: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(content) }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\nminecraft_version=1.21.1\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos { public static final BlockPos ZERO = new BlockPos(); }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/core/NonNullList.java", "package net.minecraft.core; public class NonNullList<E> { public static <E> NonNullList<E> create() { return new NonNullList<>(); } }")
        put(api, "net/minecraft/server/packs/resources/PreparableReloadListener.java", "package net.minecraft.server.packs.resources; public interface PreparableReloadListener {}")
        put(api, "net/neoforged/neoforge/event/AddReloadListenerEvent.java",
            "package net.neoforged.neoforge.event; public class AddReloadListenerEvent { public void addListener(net.minecraft.server.packs.resources.PreparableReloadListener l) {} }")
        put(api, "net/neoforged/neoforge/client/event/RegisterClientReloadListenersEvent.java",
            "package net.neoforged.neoforge.client.event; public class RegisterClientReloadListenersEvent { public void registerReloadListener(net.minecraft.server.packs.resources.PreparableReloadListener l) {} }")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component { static Component literal(String s) { return null; } }")
        put(api, "net/minecraft/network/chat/ClickEvent.java", """
            package net.minecraft.network.chat;
            public class ClickEvent {
                public ClickEvent(Action action, String value) {}
                public enum Action { OPEN_URL, OPEN_FILE, RUN_COMMAND, SUGGEST_COMMAND, CHANGE_PAGE, COPY_TO_CLIPBOARD }
            }
        """.trimIndent())
        put(api, "net/minecraft/network/chat/HoverEvent.java", """
            package net.minecraft.network.chat;
            public class HoverEvent {
                public HoverEvent(Action action, Object value) {}
                public static final class Action<T> { public static final Action<Component> SHOW_TEXT = new Action<>(); }
            }
        """.trimIndent())
        put(api, "net/minecraft/client/gui/Font.java", "package net.minecraft.client.gui; public class Font {}")
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipComponent.java", """
            package net.minecraft.client.gui.screens.inventory.tooltip;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.GuiGraphics;
            public interface ClientTooltipComponent {
                int getHeight();
                int getWidth(Font font);
                default void renderImage(Font font, int x, int y, GuiGraphics gui) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter {}")
        put(api, "net/minecraft/world/level/BlockAndTintGetter.java", "package net.minecraft.world.level; public interface BlockAndTintGetter extends BlockGetter {}")
        put(api, "net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor extends BlockGetter {}")
        put(api, "net/minecraft/world/level/dimension/DimensionType.java", "package net.minecraft.world.level.dimension; public class DimensionType { public boolean ultraWarm() { return false; } }")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public abstract class Level implements LevelAccessor {
                public boolean isClientSide() { return false; }
                public net.minecraft.world.level.dimension.DimensionType dimensionType() { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public class BlockBehaviour {
                public abstract static class BlockStateBase {
                    public net.minecraft.world.phys.Vec3 getOffset(net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) { return null; }
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/state/BlockState.java",
            "package net.minecraft.world.level.block.state; public class BlockState extends BlockBehaviour.BlockStateBase {}")
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 {}")
        put(api, "net/minecraft/world/phys/BlockHitResult.java", "package net.minecraft.world.phys; public class BlockHitResult {}")
        put(api, "net/minecraft/world/level/material/FluidState.java", "package net.minecraft.world.level.material; public class FluidState {}")
        put(api, "net/minecraft/world/level/material/FlowingFluid.java", """
            package net.minecraft.world.level.material;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            public abstract class FlowingFluid {
                protected FluidState getNewLiquid(Level level, BlockPos pos, BlockState state) { return null; }
                public void tick(Level level, BlockPos pos, FluidState state) {}
            }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/common/SoundAction.java", "package net.neoforged.neoforge.common; public class SoundAction {}")
        put(api, "net/neoforged/neoforge/fluids/FluidType.java", """
            package net.neoforged.neoforge.fluids;
            import net.minecraft.core.BlockPos;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.material.FluidState;
            import net.neoforged.neoforge.common.SoundAction;
            public class FluidType {
                public int getLightLevel(FluidState state, BlockAndTintGetter getter, BlockPos pos) { return 0; }
                public int getDensity(FluidState state, BlockAndTintGetter getter, BlockPos pos) { return 1000; }
                public SoundEvent getSound(Player player, BlockGetter getter, BlockPos pos, SoundAction action) { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity {
                public float fallDistance;
                public void onAboveBubbleCol(boolean dragDown) {}
                public net.neoforged.neoforge.fluids.FluidType getEyeInFluidType() { return null; }
                public net.minecraft.core.BlockPos blockPosition() { return net.minecraft.core.BlockPos.ZERO; }
            }
        """.trimIndent())
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/server/level/ChunkHolder.java", "package net.minecraft.server.level; public class ChunkHolder {}")
        put(api, "net/minecraft/server/level/ChunkMap.java", "package net.minecraft.server.level; public class ChunkMap {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity {}")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        put(api, "net/minecraft/world/level/block/BucketPickup.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.state.BlockState;
            public interface BucketPickup {
                ItemStack pickupBlock(Player player, LevelAccessor level, BlockPos pos, BlockState state);
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/BucketItem.java", """
            package net.minecraft.world.item;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.phys.BlockHitResult;
            public class BucketItem extends Item {
                public boolean emptyContents(Player player, Level level, BlockPos pos, BlockHitResult hit) { return false; }
                protected void playEmptySound(Player player, LevelAccessor level, BlockPos pos) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/BottleItem.java", "package net.minecraft.world.item; public class BottleItem extends Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY = new ItemStack(); }")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }")
        put(api, "net/minecraft/world/InteractionResultHolder.java", """
            package net.minecraft.world;
            public class InteractionResultHolder<T> {
                public static <T> InteractionResultHolder<T> pass(T object) { return new InteractionResultHolder<>(); }
                public static <T> InteractionResultHolder<T> sidedSuccess(T object, boolean isClient) { return new InteractionResultHolder<>(); }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", "package net.minecraft.world.item.crafting; public class Ingredient {}")
        put(api, "net/minecraft/world/item/crafting/CraftingInput.java", "package net.minecraft.world.item.crafting; public class CraftingInput {}")
        put(api, "net/minecraft/world/item/crafting/CraftingBookCategory.java", "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }")
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        put(api, "net/minecraft/world/item/crafting/CraftingRecipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.ItemStack;
            public interface CraftingRecipe {
                ItemStack assemble(CraftingInput input, HolderLookup.Provider registry);
                boolean canCraftInDimensions(int width, int height);
                ItemStack getResultItem(HolderLookup.Provider registry);
                NonNullList<Ingredient> getIngredients();
                RecipeSerializer<?> getSerializer();
                CraftingBookCategory category();
            }
        """.trimIndent())
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent { public net.minecraft.resources.ResourceLocation getLocation() { return null; } }")
        put(api, "net/neoforged/fml/loading/VersionInfo.java", "package net.neoforged.fml.loading; public class VersionInfo { public String mcVersion() { return \"1.21.1\"; } }")
        put(api, "net/neoforged/fml/loading/LoadingModList.java", "package net.neoforged.fml.loading; public class LoadingModList { public Object getModFileById(String id) { return null; } }")
        put(api, "net/neoforged/fml/loading/FMLLoader.java", """
            package net.neoforged.fml.loading;
            public class FMLLoader {
                public static LoadingModList getLoadingModList() { return null; }
                public static VersionInfo versionInfo() { return null; }
                public static java.nio.file.Path getGamePath() { return null; }
            }
        """.trimIndent())
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
        put(api, "org/spongepowered/asm/mixin/Shadow.java", "package org.spongepowered.asm.mixin; public @interface Shadow { boolean remap() default true; }")
        put(api, "org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }")
        put(api, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); boolean cancellable() default false; }")
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java",
            "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> { public void setReturnValue(R value) {} }")
        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `constructor-bound reload hooks register on the mod bus without touching an absent client`() {
        val (source, api) = fixture()
        put(api, "net/neoforged/bus/api/IEventBus.java", "package net.neoforged.bus.api; public interface IEventBus { void register(Class<?> type); }")
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft {
                public static Minecraft getInstance() {return null;}
                public net.minecraft.server.packs.resources.ResourceManager getResourceManager() {return null;}
            }
        """)
        val resources = "net.minecraft.server.packs.resources"
        put(api, "net/minecraft/server/packs/resources/ResourceManager.java", "package $resources; public interface ResourceManager {}")
        put(api, "net/minecraft/server/packs/resources/ReloadableResourceManager.java", """
            package $resources;
            public class ReloadableResourceManager implements ResourceManager {
                public void registerReloadListener(PreparableReloadListener listener) {}
            }
        """)
        put(api, "net/minecraft/server/packs/resources/SimplePreparableReloadListener.java", """
            package $resources;
            public abstract class SimplePreparableReloadListener<T> implements PreparableReloadListener { public abstract void apply(); }
        """)
        val text = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.neoforged.bus.api.IEventBus;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.server.packs.resources.ReloadableResourceManager;
            import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
            class Client {
                static int reloadCount;
                public static void bind(IEventBus bus) {
                    bus.register(Events.class);
                    Events.attach();
                }
                static class Events {
                    public static void attach() {
                        ResourceManager manager = Minecraft.getInstance().getResourceManager();
                        if (manager instanceof ReloadableResourceManager) {
                            ((ReloadableResourceManager) manager).registerReloadListener(new SimplePreparableReloadListener<String>() {
                                @Override public void apply() { reloadCount++; }
                            });
                        }
                    }
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Client.java", text)
        for (notBound in listOf(text.replace("bus.register(Events.class);", ""),
            text.replace("reloadCount++;", "if (manager != null) reloadCount++;"),
            text.replace("Events.attach();", "if (reloadCount > 0) Events.attach();"))) {
            file.writeText(notBound)
            val untouched = apply(source, api)
            assertTrue(untouched.errors.isEmpty(), untouched.errors.joinToString())
            assertTrue("Events.attach();" in file.readText() && "modporterCreate" !in file.readText(), file.readText())
        }
        file.writeText(text)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue("Events.attach();" !in output && "bus.addListener((net.neoforged.neoforge.client.event.AddClientReloadListenersEvent" in output, output)
        assertTrue("Events.modporterCreateAttach()" in output && "registerReloadListener(modporterCreateAttach())" in output, output)
        assertTrue("fromNamespaceAndPath(\"example\", \"example.client.events.attach\")" in output, output)
        assertTrue(Regex("reloadCount\\+\\+").findAll(output).count() == 1, output)
    }

    @Test fun `run command text transport keeps lexical payload and value qualifiers`() {
        val (source, api) = fixture()
        val owner = "net.minecraft.network.chat.ClickEvent"
        val original = """
            package example;
            import net.minecraft.network.chat.ClickEvent;
            class TypedClickEvents {
                String payload(String v) { return v; }
                ClickEvent.Action computed() { return null; }
                ClickEvent direct(String v) {
                    return new ClickEvent(ClickEvent.Action.RUN_COMMAND, payload( v  ));
                }
                ClickEvent qualified(String v) {
                    return new net.minecraft.network.chat.ClickEvent(
                            net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND,
                            v);
                }
                ClickEvent instance(String v) {
                    return new ClickEvent(computed().RUN_COMMAND, v);
                }
                ClickEvent parameter(ClickEvent.Action Action, String v) {
                    return new ClickEvent(Action.RUN_COMMAND, v);
                }
                ClickEvent comment(String v) {
                    return new ClickEvent(ClickEvent.Action.RUN_COMMAND, /* keep */ v);
                }
            }
        """.trimIndent()
        val foreign = """
            package example;
            class ForeignClick {
                enum Action { RUN_COMMAND }
                record ClickEvent(Action kind, String payload) {}
                ClickEvent foreign(String v) { return new ClickEvent(Action.RUN_COMMAND, v); }
            }
        """.trimIndent()
        val java = put(source, "src/main/java/example/TypedClickEvents.java", original)
        val other = put(source, "src/main/java/example/ForeignClick.java", foreign)

        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(
            original.replace(
                "new ClickEvent(ClickEvent.Action.RUN_COMMAND, payload( v  ))",
                "new $owner.RunCommand(payload( v  ))"
            ).replace(
                "new $owner(\n                $owner.Action.RUN_COMMAND,\n                v)",
                "new $owner.RunCommand(v)"
            ),
            java.readText()
        )
        assertEquals(foreign, other.readText())
    }

    @Test fun `reload listeners chat events tooltip fluid bucket entity and recipe contracts migrate generally`() {
        val (source, api) = fixture()
        val reloadFile = put(source, "src/main/java/example/Reloads.java", """
            package example;
            import net.minecraft.server.packs.resources.PreparableReloadListener;
            import net.neoforged.neoforge.event.AddReloadListenerEvent;
            import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
            public class Reloads {
                public static void onServer(AddReloadListenerEvent event) {
                    PreparableReloadListener first = new PreparableReloadListener() {};
                    event.addListener(first);
                    event.addListener(new SecondListener());
                }
                public static void onClient(RegisterClientReloadListenersEvent event) {
                    event.registerReloadListener(new ClientListener());
                }
                static class SecondListener implements PreparableReloadListener {}
                static class ClientListener implements PreparableReloadListener {}
            }
        """.trimIndent())
        val uiFile = put(source, "src/main/java/example/UiHooks.java", """
            package example;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
            import net.minecraft.network.chat.ClickEvent;
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.HoverEvent;
            import net.neoforged.fml.loading.FMLLoader;
            public class UiHooks implements ClientTooltipComponent {
                public void chat() {
                    ClickEvent c = new ClickEvent(ClickEvent.Action.OPEN_URL, "https://example.org");
                    HoverEvent h = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("hi"));
                    String mc = FMLLoader.versionInfo().mcVersion();
                    Object m = FMLLoader.getLoadingModList().getModFileById("foo");
                    java.nio.file.Path p = FMLLoader.getGamePath();
                }
                @Override public int getHeight() { return 14; }
                @Override public int getWidth(Font font) { return 10; }
                @Override public void renderImage(Font font, int x, int y, GuiGraphics gui) {}
            }
        """.trimIndent())
        val fluidWorldFile = put(source, "src/main/java/example/FluidWorldHooks.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.BucketItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.BucketPickup;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.FlowingFluid;
            import net.minecraft.world.level.material.FluidState;
            import net.minecraft.world.phys.BlockHitResult;
            import net.minecraft.world.phys.Vec3;
            import net.neoforged.neoforge.common.SoundAction;
            import net.neoforged.neoforge.fluids.FluidType;
            public class FluidWorldHooks {
                static class MyFluidType extends FluidType {
                    @Override public int getLightLevel(FluidState s, BlockAndTintGetter g, BlockPos p) { return helper(g); }
                    private int helper(BlockAndTintGetter g) { return 0; }
                    @Override public SoundEvent getSound(Player player, BlockGetter g, BlockPos p, SoundAction a) {
                        return player != null ? null : null;
                    }
                }
                static class MyFluid extends FlowingFluid {
                    @Override protected FluidState getNewLiquid(Level level, BlockPos pos, BlockState state) { return null; }
                    @Override public void tick(Level level, BlockPos pos, FluidState state) { super.tick(level, pos, state); }
                }
                static class MyBlock implements BucketPickup {
                    @Override public ItemStack pickupBlock(Player player, LevelAccessor level, BlockPos pos, BlockState state) {
                        return player != null ? ItemStack.EMPTY : ItemStack.EMPTY;
                    }
                }
                static class MyBucket extends BucketItem {
                    @Override public boolean emptyContents(Player player, Level level, BlockPos pos, BlockHitResult hit) {
                        if (level.dimensionType().ultraWarm()) return true;
                        return player != null;
                    }
                    @Override protected void playEmptySound(Player player, LevelAccessor level, BlockPos pos) {}
                }
                public void checkEntity(Level level, BlockPos pos, BlockState state, Entity entity) {
                    entity.onAboveBubbleCol(false);
                    float f = entity.fallDistance / 3.0F;
                    Vec3 off = state.getOffset(level, pos);
                }
            }
        """.trimIndent())
        val recipeFile = put(source, "src/main/java/example/DirectRecipe.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            public class DirectRecipe implements CraftingRecipe {
                @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider registry) { return ItemStack.EMPTY; }
                @Override public boolean canCraftInDimensions(int w, int h) { return true; }
                @Override public ItemStack getResultItem(HolderLookup.Provider registry) { return ItemStack.EMPTY; }
                @Override public NonNullList<Ingredient> getIngredients() { return NonNullList.create(); }
                @Override public RecipeSerializer<?> getSerializer() { return null; }
                @Override public CraftingBookCategory category() { return CraftingBookCategory.MISC; }
            }
        """.trimIndent())
        val mixinFile = put(source, "src/main/java/example/BottleMixin.java", """
            package example;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResultHolder;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.BottleItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(BottleItem.class)
            public class BottleMixin {
                @Inject(method = "use", cancellable = true)
                private void hook(Level level, Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResultHolder<ItemStack>> cir) {
                    cir.setReturnValue(InteractionResultHolder.sidedSuccess(ItemStack.EMPTY, level.isClientSide()));
                }
            }
        """.trimIndent())
        val entityMixinFile = put(source, "src/main/java/example/EntityFluidMixin.java", """
            package example;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.Entity;
            import net.neoforged.neoforge.fluids.FluidType;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(Entity.class)
            public abstract class EntityFluidMixin {
                @Shadow(remap = false) public abstract FluidType getMaxHeightFluidType();
                @Shadow(remap = false) public abstract FluidType getEyeInFluidType();
                @Inject(method = "isEyeInFluid", cancellable = true)
                private void checkEye(TagKey<?> tag, CallbackInfoReturnable<Boolean> cir) {
                    FluidType a = this.getMaxHeightFluidType();
                    FluidType b = this.getEyeInFluidType();
                }
                public void nonMixin(Entity entity) {
                    FluidType c = entity.getEyeInFluidType();
                }
            }
        """.trimIndent())
        val chunkAccessorFile = put(source, "src/main/java/example/ChunkMapAccessor.java", """
            package example;
            import net.minecraft.server.level.ChunkHolder;
            import net.minecraft.server.level.ChunkMap;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(ChunkMap.class)
            public interface ChunkMapAccessor {
                @Invoker("getChunks")
                Iterable<ChunkHolder> loadedChunks();
            }
        """.trimIndent())
        val chunkCallerFile = put(source, "src/main/java/example/ChunkCaller.java", """
            package example;
            import net.minecraft.server.level.ChunkHolder;
            public class ChunkCaller {
                public void scan(ChunkMapAccessor accessor) {
                    for (ChunkHolder h : accessor.loadedChunks()) {}
                }
            }
        """.trimIndent())

        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val reloads = reloadFile.readText()
        assertTrue(reloads.contains("import net.neoforged.neoforge.event.AddServerReloadListenersEvent;"), reloads)
        assertTrue(reloads.contains("import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;"), reloads)
        assertTrue(reloads.contains("event.addListener(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"first\"), first);"), reloads)
        assertTrue(reloads.contains("event.addListener(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"second_listener\"), new SecondListener());"), reloads)
        assertTrue(reloads.contains("event.addDependency(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"first\"), net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"second_listener\"));"), reloads)
        assertTrue(reloads.contains("event.addListener(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"client_listener\"), new ClientListener());"), reloads)

        val ui = uiFile.readText()
        assertTrue(ui.contains("new net.minecraft.network.chat.ClickEvent.OpenUrl(java.net.URI.create(\"https://example.org\"))"), ui)
        assertTrue(ui.contains("new net.minecraft.network.chat.HoverEvent.ShowText(Component.literal(\"hi\"))"), ui)
        assertTrue(ui.contains("net.neoforged.fml.loading.FMLLoader.getCurrent().getVersionInfo().mcVersion()"), ui)
        assertTrue(ui.contains("net.neoforged.fml.loading.FMLLoader.getCurrent().getLoadingModList().getModFileById(\"foo\")"), ui)
        assertTrue(ui.contains("net.neoforged.fml.loading.FMLLoader.getCurrent().getGameDir()"), ui)
        assertTrue(ui.contains("public int getHeight(net.minecraft.client.gui.Font modporterFont)"), ui)
        assertTrue(ui.contains("public void extractImage(Font font, int x, int y, int modporterWidth, int modporterHeight, GuiGraphicsExtractor gui)"), ui)

        val fw = fluidWorldFile.readText()
        assertFalse(fw.contains("import net.minecraft.world.level.BlockAndTintGetter;"), fw)
        assertTrue(fw.contains("getLightLevel(FluidState s, net.minecraft.world.level.BlockAndLightGetter g, BlockPos p)"), fw)
        assertTrue(fw.contains("private int helper(net.minecraft.world.level.BlockAndLightGetter g)"), fw)
        assertTrue(fw.contains("getNewLiquid(net.minecraft.server.level.ServerLevel level, BlockPos pos, BlockState state)"), fw)
        assertTrue(fw.contains("tick(net.minecraft.server.level.ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState modporterBlockState, FluidState state)"), fw)
        assertTrue(fw.contains("super.tick(level, pos, modporterBlockState, state);"), fw)
        assertTrue(fw.contains("pickupBlock(net.minecraft.world.entity.LivingEntity modporterUser, LevelAccessor level, BlockPos pos, BlockState state)"), fw)
        assertTrue(fw.contains("final net.minecraft.world.entity.player.Player player = modporterUser instanceof net.minecraft.world.entity.player.Player ? (net.minecraft.world.entity.player.Player) modporterUser : null;"), fw)
        assertTrue(fw.contains("level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES, pos)"), fw)
        assertTrue(fw.contains("entity.onAboveBubbleColumn(false, pos);"), fw)
        assertTrue(fw.contains("((float) entity.fallDistance)"), fw)
        assertTrue(fw.contains("state.getOffset(pos);"), fw)

        val recipe = recipeFile.readText()
        assertTrue(recipe.contains("public ItemStack assemble(CraftingInput input)"), recipe)
        assertTrue(recipe.contains("RecipeSerializer<? extends net.minecraft.world.item.crafting.CraftingRecipe> getSerializer()"), recipe)
        assertTrue(recipe.contains("showNotification()"), recipe)
        assertTrue(recipe.contains("group()"), recipe)
        assertTrue(recipe.contains("placementInfo()"), recipe)

        val mixin = mixinFile.readText()
        assertFalse(mixin.contains("InteractionResultHolder"), mixin)
        assertTrue(mixin.contains("CallbackInfoReturnable<net.minecraft.world.InteractionResult> cir"), mixin)
        assertTrue(mixin.contains("heldItemTransformedTo(ItemStack.EMPTY)"), mixin)

        val entityMixin = entityMixinFile.readText()
        assertFalse(entityMixin.contains("import org.spongepowered.asm.mixin.Shadow;"), entityMixin)
        assertFalse(entityMixin.contains("@Shadow"), entityMixin)
        assertTrue(entityMixin.contains("method = \"isEyeInFluid(Lnet/minecraft/tags/TagKey;)Z\""), entityMixin)
        assertTrue(entityMixin.contains("((net.minecraft.world.entity.Entity) (Object) this).getMaxHeightFluidType()"), entityMixin)
        assertTrue(entityMixin.contains("((net.minecraft.world.entity.Entity) (Object) this).getFirstEyeInFluidType()"), entityMixin)
        assertTrue(entityMixin.contains("entity.getFirstEyeInFluidType()"), entityMixin)

        val accessor = chunkAccessorFile.readText()
        assertFalse(accessor.contains("@Invoker"), accessor)
        assertTrue(accessor.contains("@Accessor(\"visibleChunkMap\")"), accessor)
        assertTrue(accessor.contains("import org.spongepowered.asm.mixin.gen.Accessor;"), accessor)
        assertTrue(accessor.contains("Long2ObjectLinkedOpenHashMap<net.minecraft.server.level.ChunkHolder> loadedChunks()"), accessor)

        val chunkCaller = chunkCallerFile.readText()
        assertTrue(chunkCaller.contains("accessor.loadedChunks().values()"), chunkCaller)
    }

    @Test
    fun `rewrites Create OpenEndedPipe fromNBT arg order and FluidIngredient amount while preserving plain NeoForge SizedFluidIngredient`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag {}")
        put(api, "net/neoforged/neoforge/fluids/crafting/SizedFluidIngredient.java",
            "package net.neoforged.neoforge.fluids.crafting; public class SizedFluidIngredient { public int amount() { return 0; } }")
        put(api, "net/neoforged/neoforge/capabilities/BlockCapabilityCache.java",
            "package net.neoforged.neoforge.capabilities; public class BlockCapabilityCache<T, C> { public T getCapability() { return null; } }")
        put(api, "com/simibubi/create/foundation/ICapabilityProvider.java",
            "package com.simibubi.create.foundation; public interface ICapabilityProvider<T> { T getCapability(); }")
        put(api, "com/simibubi/create/content/fluids/OpenEndedPipe.java",
            "package com.simibubi.create.content.fluids; import net.minecraft.core.*; import net.minecraft.nbt.CompoundTag; " +
                "import com.simibubi.create.foundation.ICapabilityProvider; " +
                "public class OpenEndedPipe { public static OpenEndedPipe fromNBT(CompoundTag tag, HolderLookup.Provider reg, BlockPos pos) { return null; } " +
                "public void manageSource(Object level, Object be) {} " +
                "public ICapabilityProvider<Object> provideHandler() { return null; } }")
        put(api, "com/simibubi/create/content/processing/recipe/ProcessingRecipe.java",
            "package com.simibubi.create.content.processing.recipe; " +
                "import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient; " +
                "public class ProcessingRecipe { public java.util.List<SizedFluidIngredient> getFluidIngredients() { return java.util.List.of(); } }")
        put(api, "net/minecraft/core/RegistryAccess.java",
            "package net.minecraft.core; public interface RegistryAccess extends HolderLookup.Provider { interface Frozen extends RegistryAccess {} }")
        put(api, "com/simibubi/create/content/kinetics/mixer/MixingRecipe.java",
            "package com.simibubi.create.content.kinetics.mixer; import com.simibubi.create.content.processing.recipe.ProcessingRecipe; " +
                "public class MixingRecipe extends ProcessingRecipe {}")

        val testFile = put(source, "src/main/java/example/CreateInteropSample.java", """
            package example;
            import com.simibubi.create.content.fluids.OpenEndedPipe;
            import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.nbt.CompoundTag;
            import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
            import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
            public class CreateInteropSample {
                Object pipe(CompoundTag tag, HolderLookup.Provider registries, RegistryAccess.Frozen access, BlockPos pos, Object level, BlockCapabilityCache<Object, Object> nonCreateCache) {
                    OpenEndedPipe pipe = OpenEndedPipe.fromNBT(tag, registries, pos);
                    OpenEndedPipe pipe2 = OpenEndedPipe.fromNBT(tag, access, pos);
                    pipe.manageSource(level, null);
                    var h1 = pipe.provideHandler().getCapability();
                    var cache = pipe.provideHandler();
                    var h2 = cache.getCapability();
                    return nonCreateCache.getCapability();
                }
                int amounts(MixingRecipe mixing, SizedFluidIngredient plain) {
                    var fluids = mixing.getFluidIngredients();
                    int a = fluids.get(0).amount();
                    List<SizedFluidIngredient> typed = mixing.getFluidIngredients();
                    int b = typed.get(0).amount();
                    int c = 0;
                    for (var f : mixing.getFluidIngredients()) {
                        c += f.amount();
                    }
                    int d = plain.amount();
                    return a + b + c + d;
                }
            }
        """.trimIndent())

        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val updated = testFile.readText()
        assertTrue(updated.contains("OpenEndedPipe.fromNBT(tag, pos, registries)"), updated)
        assertTrue(updated.contains("OpenEndedPipe.fromNBT(tag, pos, access)"), updated)
        assertTrue(updated.contains("pipe.manageSource(level);"), updated)
        assertTrue(updated.contains("pipe.provideHandler().orElse(null)"), updated)
        assertTrue(updated.contains("cache.orElse(null)"), updated)
        assertTrue(updated.contains("nonCreateCache.getCapability()"), updated)
        assertTrue(updated.contains("fluids.get(0).getRequiredAmount()"), updated)
        assertTrue(updated.contains("typed.get(0).getRequiredAmount()"), updated)
        assertTrue(updated.contains("f.getRequiredAmount()"), updated)
        assertTrue(updated.contains("List<FluidIngredient> typed = mixing.getFluidIngredients()"), updated)
        assertTrue(updated.contains("import com.simibubi.create.foundation.fluid.FluidIngredient;"), updated)
        assertTrue(updated.contains("int d = plain.amount();"), updated)
        assertTrue(updated.contains("SizedFluidIngredient plain"), updated)

        // Second pass must be idempotent even when parsed against the migrated source.
        put(api, "com/simibubi/create/foundation/fluid/FluidIngredient.java",
            "package com.simibubi.create.foundation.fluid; public class FluidIngredient { public int getRequiredAmount() { return 0; } }")
        val rerun = apply(source, api)
        assertEquals(0, rerun.changeCount, "Expected idempotent second pass, got changes: ${rerun.changes}")
    }

    @Test
    fun `converts ClientTooltipComponent renderText and guards opaque Font alpha`() {
        val source = temp.resolve("tooltip-text-source")
        val api = temp.resolve("tooltip-text-api")
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipComponent.java", """
            package net.minecraft.client.gui.screens.inventory.tooltip;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.renderer.MultiBufferSource;
            import org.joml.Matrix4f;
            public interface ClientTooltipComponent {
                default void renderText(Font font, int mouseX, int mouseY, Matrix4f matrix, MultiBufferSource.BufferSource bufferSource) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/client/gui/Font.java", """
            package net.minecraft.client.gui;
            import net.minecraft.client.renderer.MultiBufferSource;
            import org.joml.Matrix4f;
            public class Font {
                public enum DisplayMode { NORMAL }
                public int drawInBatch(String text, float x, float y, int color, boolean dropShadow, Matrix4f matrix, MultiBufferSource buffer, DisplayMode mode, int bg, int light) { return 0; }
            }
        """.trimIndent())
        put(api, "org/joml/Matrix4f.java", "package org.joml; public class Matrix4f {}")
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java",
            "package net.minecraft.client.renderer; public interface MultiBufferSource { interface BufferSource extends MultiBufferSource {} }")
        put(api, "net/minecraft/ChatFormatting.java",
            "package net.minecraft; public enum ChatFormatting { GRAY; public Integer getColor() { return 0xAAAAAA; } }")

        val testFile = put(source, "src/main/java/example/SampleTooltip.java", """
            package example;
            import net.minecraft.ChatFormatting;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
            import net.minecraft.client.renderer.MultiBufferSource;
            import org.joml.Matrix4f;
            public class SampleTooltip implements ClientTooltipComponent {
                @Override
                public void renderText(Font font, int mouseX, int mouseY, Matrix4f matrix, MultiBufferSource.BufferSource buffer) {
                    font.drawInBatch("x2", mouseX + 10, mouseY + 8, ChatFormatting.GRAY.getColor(), true, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
                    font.drawInBatch("ok", mouseX + 1.5f, mouseY, -1, false, matrix, buffer, Font.DisplayMode.NORMAL, 0, 15728880);
                }
            }
        """.trimIndent())

        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val updated = testFile.readText()
        assertTrue(updated.contains("import net.minecraft.client.gui.GuiGraphicsExtractor;"), updated)
        assertTrue(updated.contains("public void extractText(GuiGraphicsExtractor guiGraphics, Font font, int mouseX, int mouseY)"), updated)
        assertTrue(updated.contains("final int modporterColor = ChatFormatting.GRAY.getColor();"), updated)
        assertTrue(updated.contains("guiGraphics.text(font, \"x2\", mouseX + 10, mouseY + 8, ((modporterColor & 0xFC000000) == 0 ? (modporterColor | 0xFF000000) : modporterColor), true);"), updated)
        assertTrue(updated.contains("guiGraphics.text(font, \"ok\", (int) (mouseX + 1.5f), mouseY, ((-1 & 0xFC000000) == 0 ? (-1 | 0xFF000000) : -1), false);"), updated)
        assertFalse(updated.contains("org.joml.Matrix4f"), updated)
        assertFalse(updated.contains("MultiBufferSource"), updated)

        val rerun = apply(source, api)
        assertEquals(0, rerun.changeCount, "Expected idempotent rerun, got changes: ${rerun.changes}")
    }

    @Test fun `BucketItem subclass overriding emptyContents is widened once without duplicate DispensibleContainerItem bridge`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/world/item/DispensibleContainerItem.java", "package net.minecraft.world.item; public interface DispensibleContainerItem {}")
        put(api, "net/minecraft/world/item/BucketItem.java", """
            package net.minecraft.world.item;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.phys.BlockHitResult;
            public class BucketItem extends Item implements DispensibleContainerItem {
                public boolean emptyContents(Player player, Level level, BlockPos pos, BlockHitResult hit) { return false; }
                protected void playEmptySound(Player player, LevelAccessor level, BlockPos pos) {}
            }
        """.trimIndent())
        put(api, "org/jetbrains/annotations/Nullable.java", "package org.jetbrains.annotations; public @interface Nullable {}")

        val bucket = put(source, "src/main/java/example/CustomBucket.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.BucketItem;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.phys.BlockHitResult;
            import org.jetbrains.annotations.Nullable;
            public class CustomBucket extends BucketItem {
                @Override
                public boolean emptyContents(@Nullable Player player, Level level, BlockPos pos, @Nullable BlockHitResult hit) {
                    return player != null;
                }
            }
        """.trimIndent())

        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val updated = bucket.readText()
        assertEquals(1, Regex("""\bemptyContents\s*\(""").findAll(updated).count(), updated)
        assertTrue(updated.contains("LivingEntity modporterUser"), updated)
        assertFalse(updated.contains("modporterEntity"), updated)
    }
}
