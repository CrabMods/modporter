package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA25ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(project: Path, api: Map<String, String>) {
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
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, visuals = Neo2612ItemVisuals()).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }

    private fun stubs(): Map<String, String> = mapOf(
        "net/minecraft/Util.java" to "package net.minecraft; public class Util { public static <T> T make(T t, java.util.function.Consumer<T> c) { return t; } }",
        "net/minecraft/core/registries/BuiltInRegistries.java" to "package net.minecraft.core.registries; public class BuiltInRegistries { public static final Object ITEM = new Object(); public static final Object BLOCK = new Object(); }",
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
        "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
        "net/minecraft/world/phys/shapes/VoxelShape.java" to "package net.minecraft.world.phys.shapes; public class VoxelShape {}",
        "net/minecraft/world/phys/shapes/CollisionContext.java" to "package net.minecraft.world.phys.shapes; public class CollisionContext {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item APPLE = new Item(); }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack(Item i) {} }",
        "net/minecraft/world/item/DyeColor.java" to "package net.minecraft.world.item; public enum DyeColor { RED }",
        "net/minecraft/world/item/DyeItem.java" to "package net.minecraft.world.item; public class DyeItem extends Item { public static DyeItem byColor(DyeColor c) { return null; } }",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; import net.minecraft.world.item.ItemStack; public class Ingredient { public ItemStack[] getItems() { return new ItemStack[0]; } }",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } public static ResourceLocation fromNamespaceAndPath(String n, String p) { return null; } }",
        "net/minecraft/resources/Identifier.java" to "package net.minecraft.resources; public class Identifier { public static Identifier parse(String s) { return null; } public static Identifier fromNamespaceAndPath(String n, String p) { return null; } }",
        "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag { public int getInt(String k) { return 0; } public long getLong(String k) { return 0L; } public java.util.Set<String> keySet() { return java.util.Set.of(); } }",
        "net/minecraft/nbt/NbtOps.java" to "package net.minecraft.nbt; public class NbtOps { public static final com.mojang.serialization.DynamicOps<Object> INSTANCE = new com.mojang.serialization.DynamicOps<>(); }",
        "com/mojang/serialization/DynamicOps.java" to "package com.mojang.serialization; public class DynamicOps<T> {}",
        "net/minecraft/server/players/GameProfileCache.java" to "package net.minecraft.server.players; public class GameProfileCache { public java.util.Optional<Object> get(java.util.UUID id) { return java.util.Optional.empty(); } }",
        "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public net.minecraft.server.players.GameProfileCache getProfileCache() { return null; } }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public void tick() {} public net.minecraft.world.level.Level level() { return null; } }",
        "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
        "net/neoforged/fml/event/IModBusEvent.java" to "package net.neoforged.fml.event; public interface IModBusEvent {}",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}",
        "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; public class LocalPlayer extends net.minecraft.world.entity.player.Player { public net.minecraft.client.multiplayer.ClientLevel clientLevel; }",
        "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity { public boolean isWithinRestriction(net.minecraft.core.BlockPos p) { return true; } }",
        "net/minecraft/world/entity/ExperienceOrb.java" to "package net.minecraft.world.entity; public class ExperienceOrb extends Entity { public int value; }",
        "net/minecraft/world/entity/npc/VillagerTrades.java" to "package net.minecraft.world.entity.npc; public class VillagerTrades { public interface ItemListing {} }",
        "net/minecraft/world/entity/ai/gossip/GossipContainer.java" to "package net.minecraft.world.entity.ai.gossip; public class GossipContainer { public <T> T store(com.mojang.serialization.DynamicOps<T> ops) { return null; } }",
        "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to "package net.minecraft.world.entity.ai.targeting; public class TargetingConditions {}",
        "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level implements BlockGetter { public java.util.List<net.minecraft.world.entity.player.Player> getNearbyPlayers(net.minecraft.world.entity.ai.targeting.TargetingConditions t, net.minecraft.world.entity.LivingEntity e, net.minecraft.world.phys.AABB a) { return java.util.List.of(); } }",
        "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel extends net.minecraft.world.level.Level {}",
        "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
        "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; public class BlockBehaviour { public net.minecraft.world.phys.shapes.VoxelShape getOcclusionShape(BlockState s, net.minecraft.world.level.BlockGetter g, net.minecraft.core.BlockPos p) { return null; } }",
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}",
        "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public void saveToItem(net.minecraft.world.item.ItemStack s, net.minecraft.core.HolderLookup.Provider p) {} }",
        "net/minecraft/network/chat/Style.java" to "package net.minecraft.network.chat; public class Style { public Style withFont(net.minecraft.resources.ResourceLocation id) { return this; } }",
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
        "net/minecraft/client/KeyMapping.java" to "package net.minecraft.client; public class KeyMapping { public static final String CATEGORY_GAMEPLAY = \"key.categories.gameplay\"; public KeyMapping(String n, int k, String c) {} }",
        "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public static Minecraft getInstance() { return null; } public java.util.function.Function<net.minecraft.resources.ResourceLocation, Object> getTextureAtlas(net.minecraft.resources.ResourceLocation l) { return null; } }",
        "net/minecraft/client/particle/Particle.java" to "package net.minecraft.client.particle; public class Particle { public void setColor(float r, float g, float b) {} }",
        "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
        "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static RenderType guiOverlay() { return null; } }",
        "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics { public void fill(net.minecraft.client.renderer.RenderType r, int x0, int y0, int x1, int y1, int c) {} public void renderTooltip(Font f, net.minecraft.network.chat.Component c, int x, int y) {} }",
        "net/minecraft/client/renderer/item/ClampedItemPropertyFunction.java" to "package net.minecraft.client.renderer.item; public interface ClampedItemPropertyFunction { float unclampedCall(net.minecraft.world.item.ItemStack s, net.minecraft.client.multiplayer.ClientLevel l, net.minecraft.world.entity.LivingEntity e, int seed); }",
        "net/minecraft/client/renderer/item/ItemProperties.java" to "package net.minecraft.client.renderer.item; public class ItemProperties { public static void register(net.minecraft.world.item.Item i, net.minecraft.resources.ResourceLocation id, ClampedItemPropertyFunction f) {} }",
        "net/minecraft/client/model/AgeableListModel.java" to "package net.minecraft.client.model; public class AgeableListModel<T> {}",
        "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel<T> extends AgeableListModel<T> {}",
        "net/minecraft/client/model/PlayerModel.java" to "package net.minecraft.client.model; public class PlayerModel<T> extends HumanoidModel<T> {}",
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}"
    )

    @Test fun `batch A25 migrates lazy VillagerTrades map cleanly and covers general BTV contracts`() {
        val project = temp.resolve("proj-a25").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"example\"\n")

        put(project, "src/main/java/test/TraderEntity.java", """
            package test;
            import java.util.HashMap;
            import java.util.Map;
            import net.minecraft.Util;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.npc.VillagerTrades;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class TraderEntity extends Entity {
                public enum Prof { ONE }
                private static final Map<Prof, VillagerTrades.ItemListing[]> TRADES = Util.make(new HashMap<>(), map -> {
                    map.put(Prof.ONE, new VillagerTrades.ItemListing[] { new Listing(new ItemStack(Items.APPLE)) });
                });
                @Override public void tick() { Object o = TRADES.get(Prof.ONE); }
                public static void init() {}
                static class Listing implements VillagerTrades.ItemListing {
                    Listing(ItemStack s) {}
                }
            }
        """)

        put(project, "src/main/java/test/ModInit.java", """
            package test;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.event.IModBusEvent;
            public class ModInit {
                public static class ModBusEvt implements IModBusEvent {}
                @SubscribeEvent
                public static void onMod(ModBusEvt e) {
                    TraderEntity.init();
                }
            }
        """)

        put(project, "src/main/java/test/ServerAndNbtCases.java", """
            package test;
            import java.util.List;
            import java.util.UUID;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.NbtOps;
            import net.minecraft.network.chat.Style;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.players.GameProfileCache;
            import net.minecraft.world.entity.ExperienceOrb;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.ai.gossip.GossipContainer;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.item.DyeItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.phys.AABB;
            public class ServerAndNbtCases {
                void test(MinecraftServer server, CompoundTag tag, ExperienceOrb orb, Mob mob, BlockPos pos,
                          Level level, LivingEntity living, AABB box, TargetingConditions cond,
                          GossipContainer gossips, BlockEntity be, ItemStack stack, HolderLookup.Provider reg,
                          List<Ingredient> ings, Style style, ResourceLocation id) {
                    GameProfileCache cache = server.getProfileCache();
                    cache.get(UUID.randomUUID());
                    int v = orb.value;
                    boolean ok = mob.isWithinRestriction(pos);
                    DyeItem dye = DyeItem.byColor(DyeColor.RED);
                    List<Player> nearby = level.getNearbyPlayers(cond, living, box);
                    Object stored = gossips.store(NbtOps.INSTANCE);
                    be.saveToItem(stack, reg);
                    Style s2 = style.withFont(id);
                    List<Long> longs = tag.keySet().stream().map(tag::getLong).toList();
                    List<ItemStack[]> items = ings.stream().map(Ingredient::getItems).toList();
                }
            }
        """)

        put(project, "src/main/java/test/ClientAndBlockCases.java", """
            package test;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.player.LocalPlayer;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.item.ClampedItemPropertyFunction;
            import net.minecraft.client.renderer.item.ItemProperties;
            import net.minecraft.core.BlockPos;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.shapes.VoxelShape;
            public class ClientAndBlockCases extends Block {
                public static final KeyMapping KEY = new KeyMapping("k", 0, KeyMapping.CATEGORY_GAMEPLAY);
                @Override
                public VoxelShape getOcclusionShape(BlockState s, BlockGetter g, BlockPos p) {
                    return p == null ? null : null;
                }
                void client(LocalPlayer player, Particle p, GuiGraphics gg, Font f, Component c, Item item) {
                    ClientLevel lvl = player.clientLevel;
                    p.setColor(1.0F, 0.5F, 0.25F);
                    gg.fill(RenderType.guiOverlay(), 0, 0, 10, 10, -1);
                    gg.renderTooltip(f, c, 0, 0);
                    Object atlas = Minecraft.getInstance().getTextureAtlas(ResourceLocation.fromNamespaceAndPath("minecraft", "textures/atlas/blocks.png"));
                    ItemProperties.register(item, ResourceLocation.parse("example:prop"), new ClampedItemPropertyFunction() {
                        @Override public float unclampedCall(ItemStack st, ClientLevel cl, LivingEntity en, int seed) { return 0.5F; }
                    });
                }
            }
        """)

        put(project, "src/main/java/test/PlayerAnimMixin.java", """
            package test;
            import net.minecraft.client.model.AgeableListModel;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(PlayerModel.class)
            public abstract class PlayerAnimMixin<T extends LivingEntity> extends AgeableListModel<T> {
                @Inject(method = "setupAnim*", at = @At("RETURN"))
                private void anim(T entity, float a, float b, float c, float d, float e, CallbackInfo ci) {}
            }
        """)

        runPass(project, stubs())

        val trader = project.resolve("src/main/java/test/TraderEntity.java").readText()
        assertTrue("Supplier<Map<Prof," in trader, trader)
        assertTrue("LegacyVillagerTrades.ItemListing" in trader, trader)
        assertFalse("import net.minecraft.world.entity.npc.VillagerTrades;" in trader, trader)

        val srv = project.resolve("src/main/java/test/ServerAndNbtCases.java").readText()
        assertTrue("LegacyServerCompat.GameProfileCache" in srv, srv)
        assertTrue("LegacyServerCompat.getProfileCache(" in srv, srv)
        assertTrue("orb.getValue()" in srv, srv)
        assertTrue("mob.isWithinHome(pos)" in srv, srv)
        assertTrue("LegacyServerCompat.dyeByColor(" in srv, srv)
        assertTrue("LegacyServerCompat.getNearbyPlayers(" in srv, srv)
        assertTrue("LegacyServerCompat.storeGossips(" in srv, srv)
        assertTrue("LegacyServerCompat.saveToItem(" in srv, srv)
        assertTrue("LegacyServerCompat.fontResource(" in srv, srv)
        assertTrue("getLongOr(" in srv, srv)
        assertTrue("LegacyRecipeCompat::getItems" in srv, srv)

        val cli = project.resolve("src/main/java/test/ClientAndBlockCases.java").readText()
        assertTrue("KeyMapping.Category.GAMEPLAY" in cli, cli)
        assertFalse(Regex("""@Override\s+public VoxelShape getOcclusionShape""").containsMatchIn(cli), cli)
        assertTrue("(net.minecraft.client.multiplayer.ClientLevel) player.level()" in cli, cli)
        assertTrue("instanceof net.minecraft.client.particle.SingleQuadParticle" in cli, cli)
        assertTrue("gg.fill(0, 0, 10, 10, -1)" in cli, cli)
        assertTrue("gg.setTooltipForNextFrame(f, c, 0, 0)" in cli, cli)
        assertTrue("LegacyAtlases.blocks()" in cli, cli)
        assertTrue("LegacyItemVisuals.PropertyFunction" in cli, cli)
        assertTrue("public float call(" in cli, cli)
        assertTrue("Mth.clamp(" in cli, cli)

        val mx = project.resolve("src/main/java/test/PlayerAnimMixin.java").readText()
        assertTrue("net.minecraft.client.model.player.PlayerModel" in mx, mx)
        assertFalse("extends AgeableListModel" in mx, mx)
        assertTrue("Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)V" in mx, mx)
    }
}
