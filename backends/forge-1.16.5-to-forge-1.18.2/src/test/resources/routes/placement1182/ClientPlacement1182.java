package com.modporter.validation.forge1182;

import static com.modporter.validation.forge1182.Placement1182.*;

import com.google.gson.Gson;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Client arm: use the real local player's crosshair, packet path and integrated server. */
@Mod.EventBusSubscriber(modid = PROBE, value = Dist.CLIENT)
public final class ClientPlacement1182 {
    private static final Gson GSON = new Gson();
    private enum Step { ARM, PREPARE, USE, OBSERVE, CLEAN, VERIFY, DONE, FAILED }
    private static Step step = Step.ARM;
    private static IntegratedServer server;
    private static LocalPlayer local;
    private static UUID id;
    private static ResourceLocation key;
    private static BlockItem item;
    private static BlockPos support;
    private static BlockPos target;
    private static ListTag saved;
    private static int selected, ticks, clickCount, age, stable;
    private static CompletableFuture<Boolean> pending;
    private static volatile BlockState confirmed;
    private static volatile int elapsed;

    private static void event(String text) {
        LOG.info("[ModPorterContent] {}", text);
    }

    private static ListTag inventoryOf(Player player) {
        return player.getInventory().save(new ListTag());
    }

    private static boolean original(Player player) {
        return player.getInventory().selected == selected && saved.equals(inventoryOf(player));
    }

    private static ServerPlayer remote() {
        require(server.isSameThread() && !server.isPublished() && !server.isDedicatedServer()
                && WORLD.equals(server.getWorldData().getLevelName())
                && server.getPlayerList().getPlayerCount() == 1, "isolated singleplayer server required");
        var player = server.getPlayerList().getPlayer(id);
        require(player != null && player.isAlive() && server.isSingleplayerOwner(player.getGameProfile())
                && player.getLevel() == server.overworld() && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL,
                "integrated player changed");
        return player;
    }

    private static boolean prepare() {
        ServerPlayer player = remote();
        require(original(player), "original client and server inventory differ");
        active = new Trial(player, support, item, false);
        return true;
    }

    private static boolean observe() {
        ServerPlayer player = remote();
        Trial t = active;
        require(t != null && t.player == player, "missing server trial");
        int delay = server.getTickCount() - t.started;
        require(delay <= 180, "server placement timeout");
        if (t.observations == 0 || delay < 6) return false;
        t.confirm();
        confirmed = t.accepted;
        elapsed = delay;
        return true;
    }

    private static boolean clean() {
        ServerPlayer player = remote();
        active.confirm();
        require(active.player == player && player.getInventory().selected == selected, "inventory switched");
        active = null;
        require(player.getLevel().removeBlock(target, false)
                && player.getLevel().getBlockState(target).is(Blocks.AIR)
                && player.getLevel().getBlockEntity(target) == null, "fixture cleanup failed");
        player.setItemInHand(HAND, new ItemStack(item, 2));
        player.inventoryMenu.broadcastChanges();
        require(original(player), "player inventory was not restored");
        return true;
    }

    private static boolean verify() {
        var player = remote();
        return original(player) && active == null && player.getLevel().getBlockState(target).is(Blocks.AIR)
                && player.getLevel().getBlockEntity(target) == null
                && player.getLevel().getBlockState(support).is(Blocks.STONE);
    }

    private static boolean aimed(Minecraft mc) {
        return mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(support) && hit.getDirection() == Direction.UP && !hit.isInside()
                && ray(local).getBlockPos().equals(support);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void click(PlayerInteractEvent.RightClickBlock event) {
        if (!event.getWorld().isClientSide() || step != Step.USE) return;
        require(event.getPlayer() == local && event.getPos().equals(support)
                && event.getHitVec().getDirection() == Direction.UP && event.getHand() == HAND
                && event.getItemStack().is(item) && !event.isCanceled() && ++clickCount == 1, "unexpected local use-on");
    }

    private static void tick(Minecraft mc) {
        if (step == Step.ARM) {
            if (mc.screen != null || mc.isPaused() || !mc.hasSingleplayerServer() || mc.player == null
                    || mc.level == null || mc.gameMode == null || !mc.player.isAlive()) return;
            server = mc.getSingleplayerServer();
            require(server != null && !server.isPublished() && WORLD.equals(server.getWorldData().getLevelName()),
                    "wrong world; the test is restricted to a private disposable save");
            local = mc.player;
            id = local.getUUID();
            key = requested();
            item = item(key);
            if (mc.gameMode.getPlayerMode() != GameType.SURVIVAL
                    || !ItemStack.matches(local.getMainHandItem(), new ItemStack(item, 2))
                    || !(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                    || hit.getDirection() != Direction.UP || !mc.level.getBlockState(hit.getBlockPos()).is(Blocks.STONE)) {
                stable = 0;
                return;
            }
            if (!hit.getBlockPos().equals(support)) {
                support = hit.getBlockPos().immutable();
                target = support.above();
                stable = 0;
                return;
            }
            if (++stable < 15) return;
            require(aimed(mc) && mc.level.isLoaded(target) && mc.level.getBlockState(target).is(Blocks.AIR)
                    && mc.level.getBlockEntity(target) == null, "not a clear top face");
            var inventory = inventory(key);
            selected = local.getInventory().selected;
            saved = inventoryOf(local);
            event("BEGIN " + key.getNamespace() + " " + GSON.toJson(inventory));
            event("CHECK BLOCK " + key);
            pending = server.submit(ClientPlacement1182::prepare);
            step = Step.PREPARE;
            return;
        }
        require(++ticks <= 240 && mc.player == local && mc.getSingleplayerServer() == server
                && !server.isPublished() && local.isAlive() && mc.level != null
                && mc.level.isLoaded(target) && mc.gameMode != null && mc.screen == null,
                "session changed, timed out or interrupted");
        if (!pending.isDone()) return;
        boolean completed = pending.join();
        if (step == Step.PREPARE) {
            require(completed && aimed(mc) && original(local) && mc.level.getBlockState(target).is(Blocks.AIR),
                    "changed before use-on");
            step = Step.USE;
            var result = mc.gameMode.useItemOn(local, mc.level, HAND, (BlockHitResult) mc.hitResult);
            require(result.consumesAction() && clickCount == 1, "client use-on not observed");
            local.swing(HAND);
            step = Step.OBSERVE;
            pending = server.submit(ClientPlacement1182::observe);
        } else if (step == Step.OBSERVE) {
            if (!completed || !mc.level.getBlockState(target).equals(confirmed)
                    || !ItemStack.matches(local.getMainHandItem(), new ItemStack(item, 1))) {
                pending = server.submit(ClientPlacement1182::observe);
                return;
            }
            require(confirmed.is(item.getBlock()) && mc.level.getBlockState(support).is(Blocks.STONE)
                    && elapsed >= 6 && (mc.level.getBlockEntity(target) != null) == confirmed.hasBlockEntity(),
                    "client/server block or tile disagreement");
            var record = Map.of("clientLoaded", true, "placed", key.toString(),
                    "player", id.toString(), "action", "useItemOn", "serverTicks", elapsed,
                    "clientState", mc.level.getBlockState(target).toString(), "serverState", confirmed.toString(),
                    "position", new int[] {target.getX(),target.getY(),target.getZ()},
                    "heldBefore", 2, "heldAfter", 1);
            event("OK BLOCK/" + key + " " + GSON.toJson(record));
            pending = server.submit(ClientPlacement1182::clean);
            step = Step.CLEAN;
        } else if (step == Step.CLEAN) {
            require(completed, "server cleanup failed");
            if (++age < 6 || !original(local) || !mc.level.getBlockState(target).is(Blocks.AIR)
                    || mc.level.getBlockEntity(target) != null) return;
            pending = server.submit(ClientPlacement1182::verify);
            step = Step.VERIFY;
        } else if (step == Step.VERIFY) {
            require(completed && original(local) && mc.level.getBlockState(target).is(Blocks.AIR)
                    && mc.level.getBlockEntity(target) == null && mc.level.getBlockState(support).is(Blocks.STONE),
                    "restoration changed");
            event("RESTORED " + key.getNamespace() + " " + id);
            event("PASS " + key.getNamespace() + " 1");
            step = Step.DONE;
        }
    }

    @SubscribeEvent
    public static void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !"integrated".equals(MODE)
                || step == Step.FAILED || step == Step.DONE) return;
        try {
            tick(Minecraft.getInstance());
        } catch (RuntimeException failure) {
            step = Step.FAILED;
            active = null;
            trace("FAIL|" + failure);
            failure.printStackTrace();
        }
    }

    private ClientPlacement1182() {}
}
