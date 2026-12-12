package com.modporter.validation.forge1165;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;
import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.Direction;
import net.minecraft.util.Hand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.RayTraceResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Test-only physical-client observer for one real BlockItem on a private
 * integrated server. The runner controls the disposable world and held item.
 * This observer queues normal use; it never writes world or inventory state.
 * Not a complete inventory, dimension or acceptance report.
 */
@Mod("modporter1165observation")
public final class Placement1165 {
    private static final String ID = "modporter1165observation";

    @Mod.EventBusSubscriber(modid = ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
    public static final class Client {
        private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger("ModPorterPlacement");
        private static final String TARGET = System.getProperty("modporter.probe.target");
        private static final String KEY = System.getProperty("modporter.probe.blockItem");
        private static final String SHA = System.getProperty("modporter.probe.sha256");
        private static final boolean ARMED = "integrated-disposable".equals(
            System.getProperty("modporter.probe.mode"));
        private static int waited;
        private static boolean finished;
        private static Attempt trial;

        private static void require(boolean ok, String reason) {
            if (!ok) {
                finished = true;
                LOG.info("[ModPorterPlacement1165] FAIL " + reason);
                throw new IllegalStateException(reason);
            }
        }

        private static String sha(Path path) {
            try {
                MessageDigest d = MessageDigest.getInstance("SHA-256");
                try (InputStream input = Files.newInputStream(path)) {
                    byte[] bytes = new byte[65536];
                    for (int n; (n = input.read(bytes)) != -1;) d.update(bytes, 0, n);
                }
                StringBuilder s = new StringBuilder();
                for (byte b : d.digest()) s.append(String.format(Locale.ROOT, "%02x", b & 255));
                return s.toString();
            } catch (Exception e) {
                throw new IllegalStateException("Cannot bind installed candidate", e);
            }
        }

        private static String blockKey(Block block) {
            return ForgeRegistries.BLOCKS.getKey(block).toString();
        }

        private static final class Attempt {
            final IntegratedServer server;
            final UUID player;
            final BlockPos hit;
            final Direction face;
            final BlockPos pos;
            final Item item;
            final int count;
            final Block block;
            final BlockState support;
            final Path installed, probe;
            final String probeSHA;
            final JsonObject data = new JsonObject();
            boolean dispatch, prediction, request, event;
            int serverTicks, age;
            BlockState state;
            Attempt(Minecraft mc, BlockRayTraceResult trace) {
                require(TARGET != null && TARGET.matches("[a-z][a-z0-9_]{1,63}") && !TARGET.equals(ID),
                    "missing candidate mod id");
                require(KEY != null && KEY.startsWith(TARGET + ":") && KEY.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"),
                    "wrong live-registry item id");
                require(SHA != null && SHA.matches("[0-9a-f]{64}"), "missing candidate digest");
                installed = ModList.get().getModFileById(TARGET).getFile().getFilePath();
                require(Files.isRegularFile(installed) && sha(installed).equals(SHA), "candidate hash mismatch");
                probe = ModList.get().getModFileById(ID).getFile().getFilePath();
                probeSHA = System.getProperty("modporter.probe.observerSHA256");
                require(probeSHA != null && probeSHA.matches("[0-9a-f]{64}") &&
                    Files.isRegularFile(probe) && sha(probe).equals(probeSHA), "observer hash mismatch");
                require(!mc.player.isCreative() && !mc.player.isSpectator(), "survival controls only");
                this.server = mc.getIntegratedServer();
                player = mc.player.getUniqueID();
                hit = trace.getPos();
                face = trace.getFace();
                pos = hit.offset(face);
                item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(KEY));
                require(item instanceof BlockItem && KEY.equals(ForgeRegistries.ITEMS.getKey(item).toString()),
                    "actual item is not a registered BlockItem");
                count = mc.player.getHeldItemMainhand().getCount();
                require(count > 0 && mc.player.getHeldItemMainhand().getItem() == item,
                    "wrong held item or empty hand");
                block = ((BlockItem) item).getBlock();
                require(block != Blocks.AIR && block.asItem() == item, "invalid item-block link");
                support = mc.world.getBlockState(hit);
                require(support.getBlock() == Blocks.STONE || support.getBlock() == Blocks.DIRT,
                    "runner must place a solid support");
                require(face == Direction.UP && mc.world.getBlockState(pos).getBlock() == Blocks.AIR,
                    "not an unobstructed top surface");
                data.addProperty("mod", TARGET);
                data.addProperty("sha256", SHA);
                data.addProperty("observerSHA256", probeSHA);
                data.addProperty("item", KEY);
                data.addProperty("block", blockKey(block));
                data.addProperty("hand", Hand.MAIN_HAND.name());
                data.addProperty("player", player.toString());
                data.addProperty("x", pos.getX());
                data.addProperty("y", pos.getY());
                data.addProperty("z", pos.getZ());
                data.addProperty("face", face.name());
                data.addProperty("support", support.toString());
                data.addProperty("clientBefore", mc.world.getBlockState(pos).toString());
                data.addProperty("count", count);
            }

            void checkRay(RayTraceResult ray) {
                require(ray instanceof BlockRayTraceResult && ray.getType() == RayTraceResult.Type.BLOCK,
                    "real game hit was not a block");
                BlockRayTraceResult h = (BlockRayTraceResult) ray;
                require(hit.equals(h.getPos()) && face == h.getFace(), "hit changed after queuing use");
            }

            boolean samePlayer(Entity entity) {
                return entity instanceof PlayerEntity && player.equals(entity.getUniqueID());
            }

            void sameStack(ItemStack stack) {
                require(stack.getItem() == item && stack.getCount() == count, "held item changed at dispatch");
            }

            void log(String stage) {
                LOG.info("[ModPorterPlacement1165] " + stage + " " + data);
            }
        }

        @SubscribeEvent
        public static synchronized void clientTick(TickEvent.ClientTickEvent e) {
            if (!ARMED || finished || e.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();
            if (trial == null) {
                if (mc.player == null || mc.world == null || mc.getIntegratedServer() == null) return;
                require(!mc.getIntegratedServer().getPublic(), "public server forbidden");
                require(++waited <= 2400, "no eligible client aim/stack");
                if (mc.currentScreen != null || !mc.isGameFocused() || mc.isGamePaused() ||
                    mc.player.isHandActive() || !mc.player.getHeldItemOffhand().isEmpty()) return;
                RayTraceResult hit = mc.objectMouseOver;
                if (!(hit instanceof BlockRayTraceResult) || hit.getType() != RayTraceResult.Type.BLOCK) return;
                BlockRayTraceResult h = (BlockRayTraceResult) hit;
                ItemStack held = mc.player.getHeldItemMainhand();
                if (held.isEmpty() || KEY == null || !KEY.equals(String.valueOf(held.getItem().getRegistryName()))) return;
                if (h.getFace() != Direction.UP || mc.world.getBlockState(h.getPos().up()).getBlock() != Blocks.AIR) return;
                Block s = mc.world.getBlockState(h.getPos()).getBlock();
                if (s != Blocks.DIRT && s != Blocks.STONE) return;
                trial = new Attempt(mc, h);
                trial.log("QUEUE");
                KeyBinding.onTick(mc.gameSettings.keyBindUseItem.getKey());
                return;
            }
            Attempt a = trial;
            require(mc.player != null && mc.world != null && a.samePlayer(mc.player) &&
                mc.getIntegratedServer() == a.server && !a.server.getPublic(), "changed session");
            require(++a.age <= 300, "placement event or synchronization missing");
            if (a.serverTicks < 12) return;
            require(a.event && a.dispatch && a.request && a.prediction, "unobserved native operation");
            BlockState received = mc.world.getBlockState(a.pos);
            if (received.getBlock() != a.block || !received.getValues().equals(a.state.getValues())) return;
            require(a.serverTicks <= 100, "state not synchronized promptly");
            require(sha(a.installed).equals(SHA) && sha(a.probe).equals(a.probeSHA), "observed artifacts changed");
            ItemStack left = mc.player.getHeldItemMainhand();
            if (left.getCount() != a.count - 1 || (!left.isEmpty() && left.getItem() != a.item)) return;
            a.data.addProperty("clientLoaded", mc.world.getBlockState(a.pos).getBlock() == a.block);
            a.data.addProperty("serverTicks", a.serverTicks);
            a.data.addProperty("clientAfter", received.toString());
            a.data.addProperty("serverAfter", a.state.toString());
            a.data.addProperty("afterCount", mc.player.getHeldItemMainhand().getCount());
            a.log("MATCH");
            finished = true;
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
        public static synchronized void click(InputEvent.ClickInputEvent e) {
            if (trial == null || finished) return;
            Attempt a = trial;
            Minecraft mc = Minecraft.getInstance();
            require(!a.dispatch && !e.isCanceled() && e.isUseItem() && e.getHand() == Hand.MAIN_HAND &&
                e.getKeyBinding() == mc.gameSettings.keyBindUseItem, "wrong, repeated or cancelled input");
            require(a.samePlayer(mc.player), "client player changed");
            a.checkRay(mc.objectMouseOver);
            a.sameStack(mc.player.getHeldItemMainhand());
            a.dispatch = true;
            a.data.addProperty("input", "USE_BLOCK");
            a.log("DISPATCH");
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
        public static synchronized void use(PlayerInteractEvent.RightClickBlock e) {
            if (trial == null || finished || !trial.samePlayer(e.getPlayer())) return;
            Attempt a = trial;
            require(!e.isCanceled() && a.dispatch && e.getHand() == Hand.MAIN_HAND, "invalid item-use event");
            a.sameStack(e.getItemStack());
            a.checkRay(e.getHitVec());
            require(a.support.equals(e.getWorld().getBlockState(a.hit)) &&
                e.getWorld().getBlockState(a.pos).getBlock() == Blocks.AIR, "peer disagrees on initial states");
            if (e.getWorld().isRemote()) {
                require(!a.prediction, "duplicate client use");
                a.prediction = true;
                a.log("CLIENT_USE");
            } else {
                require(!a.request && e.getPlayer() instanceof ServerPlayerEntity &&
                    ((ServerPlayerEntity) e.getPlayer()).getServer() == a.server, "not the same integrated server");
                a.request = true;
                a.data.addProperty("serverBefore", e.getWorld().getBlockState(a.pos).toString());
                a.log("SERVER_USE");
            }
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
        public static synchronized void place(BlockEvent.EntityPlaceEvent e) {
            if (trial == null || finished || !trial.samePlayer(e.getEntity()) || e.getWorld().isRemote()) return;
            Attempt a = trial;
            require(!a.event && !e.isCanceled() && a.request && !(e instanceof BlockEvent.EntityMultiPlaceEvent),
                "cancelled, duplicate or multiple placement");
            require(a.pos.equals(e.getPos()) && e.getPlacedBlock().getBlock() == a.block &&
                e.getBlockSnapshot().getReplacedBlock().getBlock() == Blocks.AIR, "unexpected placed block");
            a.event = true;
            a.data.addProperty("placed", e.getPlacedBlock().toString());
            a.log("PLACE");
        }

        @SubscribeEvent
        public static synchronized void serverTick(TickEvent.ServerTickEvent e) {
            if (trial == null || finished || !trial.event || e.phase != TickEvent.Phase.END) return;
            Attempt a = trial;
            ServerPlayerEntity player = a.server.getPlayerList().getPlayerByUUID(a.player);
            require(player != null && player.getServer() == a.server, "server player gone");
            BlockState state = player.getServerWorld().getBlockState(a.pos);
            require(state.getBlock() == a.block && (a.state == null || a.state.equals(state)),
                "server placement lost or changed");
            ItemStack remaining = player.getHeldItemMainhand();
            require(remaining.getCount() == a.count - 1 &&
                (remaining.isEmpty() || remaining.getItem() == a.item), "wrong server-side item consumption");
            a.state = state;
            a.serverTicks++;
            if (a.serverTicks == 12) {
                a.data.addProperty("serverCount", remaining.getCount());
                a.data.addProperty("serverStable", state.toString());
                a.log("SERVER_STABLE");
            }
        }
    }
}
