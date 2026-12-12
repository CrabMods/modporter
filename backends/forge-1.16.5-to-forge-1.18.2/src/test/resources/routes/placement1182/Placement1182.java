package com.modporter.validation.forge1182;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

/** Test-only, isolated Forge 40.3 / official 1.18.2. Dedicated observations never certify a client. */
@Mod(Placement1182.PROBE)
@Mod.EventBusSubscriber(modid = Placement1182.PROBE)
public final class Placement1182 {
    static final String PROBE = "mp_place1182";
    static final String WORLD = "ModPorter1182Probe";
    static final InteractionHand HAND = InteractionHand.MAIN_HAND;
    static final String MODE = System.getProperty("modporter.probe.mode", "disabled");
    static final UUID ACTOR = UUID.fromString("b53f7e20-34a8-4166-a81e-563d981223c8");
    static final Logger LOG = LogManager.getLogger(PROBE);
    static volatile Trial active;

    static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("1182 placement: " + reason);
    }

    static void trace(String message) {
        LOG.info("NATIVE_PLACE|{}", message);
    }

    static ResourceLocation requested() {
        String key = Objects.requireNonNull(System.getProperty("modporter.probe.item"));
        ResourceLocation requested = new ResourceLocation(key);
        require(key.equals(requested.toString()) && !requested.getNamespace().equals("minecraft")
                && !requested.getNamespace().equals(PROBE), "expected a fully qualified candidate item");
        return requested;
    }

    static BlockItem item(ResourceLocation key) {
        var value = ForgeRegistries.ITEMS.getValue(key);
        require(value instanceof BlockItem && key.equals(ForgeRegistries.ITEMS.getKey(value)),
                "not a registered BlockItem: " + key);
        var item = (BlockItem) value;
        require(item.getBlock().asItem() == item && ForgeRegistries.BLOCKS.getValue(key) == item.getBlock()
                && key.equals(ForgeRegistries.BLOCKS.getKey(item.getBlock())), "not a same-key pair");
        return item;
    }

    // This first end-to-end contract covers an entire singleton BlockItem namespace.
    // A subset of a larger namespace is never reported as complete.
    static Map<String, List<String>> inventory(ResourceLocation key) {
        var blocks = new TreeSet<String>();
        var items = new TreeSet<String>();
        var other = new TreeSet<String>();
        var entities = new TreeSet<String>();
        String ns = key.getNamespace();
        for (var k : ForgeRegistries.BLOCKS.getKeys()) if (k.getNamespace().equals(ns)) blocks.add(k.toString());
        for (var k : ForgeRegistries.ENTITIES.getKeys()) if (k.getNamespace().equals(ns)) entities.add(k.toString());
        for (var k : ForgeRegistries.ITEMS.getKeys()) {
            if (!k.getNamespace().equals(ns)) continue;
            if (ForgeRegistries.ITEMS.getValue(k) instanceof BlockItem) items.add(k.toString());
            else other.add(k.toString());
        }
        trace("INVENTORY|" + blocks + "|" + items + "|" + other + "|" + entities);
        require(blocks.equals(items) && blocks.size() == 1 && blocks.contains(key.toString())
                && other.isEmpty() && entities.isEmpty(), "unsupported extra or unpaired live content");
        item(key);
        return Map.of("BLOCK", List.copyOf(items), "ITEM", List.of(), "MOB", List.of());
    }

    static BlockHitResult ray(Player player) {
        var hit = player.pick(4.5, 1.0f, false);
        require(hit.getType() == HitResult.Type.BLOCK && hit instanceof BlockHitResult, "no block ray");
        BlockHitResult block = (BlockHitResult) hit;
        require(block.getDirection() == Direction.UP && !block.isInside(), "unsupported surface");
        return block;
    }

    static final class Trial {
        final ServerPlayer player;
        final ServerLevel world;
        final BlockPos support;
        final BlockPos target;
        final BlockItem item;
        final boolean veto;
        final int started;
        int clicks, placements, observations;
        BlockState accepted;

        Trial(ServerPlayer player, BlockPos support, BlockItem item, boolean veto) {
            this.player = player;
            this.world = player.getLevel();
            this.support = support.immutable();
            this.target = support.above();
            this.item = item;
            this.veto = veto;
            this.started = player.server.getTickCount();
            thread();
            require(active == null && !player.isSpectator() && !player.isCreative(), "not idle survival");
            require(world.isLoaded(target) && world.getBlockState(support).is(Blocks.STONE)
                    && world.getBlockState(target).is(Blocks.AIR) && world.getBlockEntity(target) == null,
                    "site must be fresh stone with air above");
            require(ItemStack.matches(player.getMainHandItem(), new ItemStack(item, 2)), "server held stack");
            require(ray(player).getBlockPos().equals(support), "server ray mismatch");
        }

        void thread() {
            require(world.getServer().isSameThread() && player.getLevel() == world
                    && world == player.server.overworld(), "server thread or level changed");
        }

        void confirm() {
            thread();
            require(clicks == 1 && placements == 1 && observations == 1 && !veto, "missing placement events");
            require(ItemStack.matches(player.getMainHandItem(), new ItemStack(item, 1)), "server consumption");
            require(world.isLoaded(target) && world.getBlockState(target).equals(accepted)
                    && accepted.is(item.getBlock()) && world.getBlockState(support).is(Blocks.STONE),
                    "server state mismatch");
            if (accepted.hasBlockEntity()) {
                var tile = Objects.requireNonNull(world.getBlockEntity(target));
                require(tile.getBlockPos().equals(target) && tile.getBlockState().equals(accepted), "block entity mismatch");
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void click(PlayerInteractEvent.RightClickBlock event) {
        Trial t = active;
        if (t == null || event.getWorld().isClientSide()) return;
        t.thread();
        require(event.getPlayer() == t.player && event.getWorld() == t.world && event.getHand() == HAND
                && event.getItemStack().is(t.item) && event.getPos().equals(t.support)
                && event.getHitVec().getDirection() == Direction.UP && !event.isCanceled()
                && ++t.clicks == 1 && t.placements == 0, "unexpected server use-on");
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void placing(BlockEvent.EntityPlaceEvent event) {
        Trial t = active;
        if (t == null || event.getWorld().isClientSide()) return;
        t.thread();
        require(event.getEntity() == t.player && event.getWorld() == t.world && event.getPos().equals(t.target)
                && event.getBlockSnapshot().getReplacedBlock().is(Blocks.AIR)
                && event.getPlacedAgainst().is(Blocks.STONE) && event.getPlacedBlock().is(t.item.getBlock())
                && !event.isCanceled() && t.clicks == 1 && ++t.placements == 1, "unbound placement");
        if (t.veto) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void placed(BlockEvent.EntityPlaceEvent event) {
        Trial t = active;
        if (t == null || event.getWorld().isClientSide()) return;
        t.thread();
        require(event.getEntity() == t.player && event.getPos().equals(t.target)
                && event.isCanceled() == t.veto && t.placements == 1 && ++t.observations == 1,
                "placement canceled or not observed");
        t.accepted = event.getPlacedBlock();
    }

    private static void run(ServerPlayer actor, BlockPos support, BlockItem item, boolean veto) {
        actor.setItemInHand(HAND, new ItemStack(item, 2));
        Trial t = new Trial(actor, support, item, veto);
        active = t;
        try {
            var hit = ray(actor);
            trace("RAY|" + hit.getBlockPos() + "|" + hit.getDirection() + "|" + hit.getLocation());
            var result = actor.gameMode.useItemOn(actor, t.world, actor.getMainHandItem(), HAND, hit);
            trace("RESULT|" + veto + "|" + result + "|" + t.clicks + "|" + t.placements + "|" + t.observations
                    + "|" + actor.getMainHandItem().getCount() + "|" + t.world.getBlockState(t.target));
            require(t.clicks == 1 && t.placements == 1 && t.observations == 1, "missing event");
            if (!veto) {
                require(result.consumesAction(), "use-on declined");
                t.confirm();
            } else {
                require(!result.consumesAction() && t.world.getBlockState(t.target).is(Blocks.AIR)
                        && t.world.getBlockEntity(t.target) == null
                        && ItemStack.matches(actor.getMainHandItem(), new ItemStack(item, 2)),
                        "Forge did not roll back the canceled placement");
            }
        } finally {
            active = null;
        }
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) {
        if (!"dedicated".equals(MODE)) return;
        try {
            var server = event.getServer();
            require(server.isDedicatedServer() && server.isSameThread() && server.getPlayerList().getPlayerCount() == 0
                    && WORLD.equals(server.getWorldData().getLevelName()), "dedicated isolated fixture required");
            var key = requested();
            inventory(key);
            var item = item(key);
            var world = server.overworld();
            var support = new BlockPos(9, world.getMaxBuildHeight() - 8, 9);
            var target = support.above();
            String phase = System.getProperty("modporter.probe.phase", "");
            if (phase.equals("create")) {
                require(world.getBlockState(support).is(Blocks.AIR) && world.getBlockState(target).is(Blocks.AIR)
                        && world.getBlockState(support.north(2)).is(Blocks.AIR), "site not pristine");
                // These two blocks are only the floor and the ray support; never write the target block.
                require(world.setBlockAndUpdate(support, Blocks.STONE.defaultBlockState())
                        && world.setBlockAndUpdate(support.north(2), Blocks.STONE.defaultBlockState()), "support failed");
                var actor = new FakePlayer(world, new GameProfile(ACTOR, "MPPlaceCheck"));
                actor.moveTo(9.5, support.getY() + 1.0, 7.5, 0f, (float)Math.toDegrees(Math.atan2(actor.getEyeHeight(), 2.0)));
                run(actor, support, item, true);
                run(actor, support, item, false);
            } else require(phase.equals("reopen"), "unknown phase");
            var state = world.getBlockState(target);
            require(state.is(item.getBlock()) && world.getBlockState(support).is(Blocks.STONE), "lost placement");
            if (state.hasBlockEntity()) {
                var tag = Objects.requireNonNull(world.getBlockEntity(target)).saveWithFullMetadata();
                require(tag.getInt("x") == target.getX() && tag.getInt("y") == target.getY()
                        && tag.getInt("z") == target.getZ() && !tag.getString("id").isEmpty(), "tile location");
                trace("TILE|" + tag);
            }
            trace("READ|" + target + "|" + state);
            trace("PASS|" + phase + "|" + key + "|" + ACTOR);
        } catch (RuntimeException cause) {
            trace("FAIL|" + cause);
            cause.printStackTrace();
        }
    }
}
