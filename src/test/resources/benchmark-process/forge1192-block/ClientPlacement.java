package com.modporter.validation.forge1192;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opt-in validation mod for an isolated disposable integrated world. No production mod dependency.
 * The ordinary Minecraft use key must generate the interactions. No useOn shortcut, packet
 * injection, pre-set output, fabricated ray, fake player, or replacement for the game tick loop.
 */
@Mod("modporter_block_gate")
@Mod.EventBusSubscriber(modid="modporter_block_gate", value=Dist.CLIENT)
public final class ClientPlacement {
    private static final Logger LOG = LoggerFactory.getLogger("ModPorterPlacement");
    private static final Gson JSON = new Gson();
    private static final String PREFIX = "modporter.probe.";
    private static final String MOD = System.getProperty(PREFIX+"target");
    private static final String HASH = System.getProperty(PREFIX+"sha256");
    private static final String NONCE = System.getProperty(PREFIX+"nonce");
    private static final String WORLD = System.getProperty(PREFIX+"world");
    private static final TreeMap<String,BlockItem> SUBJECTS = new TreeMap<>();
    private enum Phase { TITLE, LOADING, READY, INVENTORY, STAGE, AIM, CLICK, CONFIRMED, RESET, CLEAN, FINALIZE, RESTORED, DONE, FAILED }
    private static volatile Phase phase = Phase.TITLE;
    private static volatile Throwable failure;
    private static UUID playerId;
    private static Vec3 start;
    private static float startYaw, startPitch;
    private static boolean spawning;
    private static BlockPos support, target;
    private static int index, slot, serverStart, clientStart, stable, age;
    private static String active;
    private static Map<String,List<String>> manifest;
    private static Map<String,Object> serverRead;
    private static Map<String,Object> clientRead;
    private static Map<String,Object> clientClick, serverClick;
    private static int placed, clientClicks, serverClicks;
    private static String eventState;

    private static void require(boolean ok, String why) {
        if (!ok) throw new IllegalStateException(why);
    }
    private static List<Integer> pos(BlockPos v) { return List.of(v.getX(),v.getY(),v.getZ()); }
    private static List<Double> vector(Vec3 v) { return List.of(v.x,v.y,v.z); }
    private static String digest(Path file) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            for(int n; (n=input.read(buffer))!=-1; ) hash.update(buffer,0,n);
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static String installed(Path mods) throws Exception {
        var hash=MessageDigest.getInstance("SHA-256");
        try (var files=Files.list(mods)) {
            var members=files.sorted(java.util.Comparator.comparing(p -> p.getFileName().toString())).toList();
            for (var file:members) {
                String name=file.getFileName().toString();
                require(name.matches("[A-Za-z0-9][A-Za-z0-9_.+-]*[.]jar") &&
                        Files.isRegularFile(file) && file.toRealPath().equals(file),"foreign mod entry");
                hash.update((digest(file)+"  "+name+"\n").getBytes(StandardCharsets.US_ASCII));
            }
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static void begin(Minecraft mc, TitleScreen title) throws Exception {
        require(MOD.matches("[a-z][a-z0-9_]{1,63}") && HASH.matches("[0-9a-f]{64}"),"binding");
        require(NONCE.matches("[a-f0-9]{32}") && WORLD.equals("mp-"+NONCE),"disposable world");
        var root = Path.of(System.getProperty(PREFIX+"root")).toRealPath();
        var fixture = root.resolve("saves").resolve(WORLD);
        require(mc.gameDirectory.toPath().toRealPath().equals(root) &&
                Files.readString(root.resolve(".modporter-disposable")).equals(NONCE) &&
                fixture.toRealPath().equals(fixture) && Files.isRegularFile(fixture.resolve("level.dat")) &&
                Files.isDirectory(root.resolve("mods")) && mc.level==null && mc.getSingleplayerServer()==null,
                "not the requested isolated launch");
        var artifact = ModList.get().getModFileById(MOD).getFile().getFilePath().toRealPath();
        require(artifact.getParent().equals(root.resolve("mods")) && HASH.equals(digest(artifact)),
                "wrong installed artifact");
        var observer = ModList.get().getModFileById("modporter_block_gate").getFile().getFilePath().toRealPath();
        String probe=digest(observer);
        require(observer.getParent().equals(root.resolve("mods")) &&
                probe.equals(System.getProperty(PREFIX+"observer")),"wrong test mod");
        require(Runtime.version().feature()==17 && "client".equals(System.getProperty(PREFIX+"mode")),
                "requires the pinned client Java 17 runtime");
        var modules=digest(Path.of(System.getProperty("java.home"),"lib","modules"));
        var installedHash=installed(root.resolve("mods"));
        require(modules.equals(System.getProperty(PREFIX+"modules")) &&
                installedHash.equals(System.getProperty(PREFIX+"installed")),"changed JDK or runtime mod set");
        Files.createFile(root.resolve(".probe-started"));
        LOG.info("[ModPorterPlacement] SESSION {}",JSON.toJson(Map.of(
                "target",MOD,"sha256",HASH,"nonce",NONCE,"world",WORLD,"observer",probe,
                "mode","client","modules",modules,"installed",installedHash,
                "loader","forge-"+net.minecraftforge.versions.forge.ForgeVersion.getVersion())));
        phase=Phase.LOADING;
        mc.createWorldOpenFlows().loadLevel(title,WORLD);
    }
    private static Map<String,List<String>> inventory(boolean server) {
        var blocks = new TreeSet<String>();
        var items = new TreeMap<String,BlockItem>();
        for (var id:ForgeRegistries.BLOCKS.getKeys())
            if (MOD.equals(id.getNamespace())) blocks.add(id.toString());
        for (var id:ForgeRegistries.ITEMS.getKeys()) {
            if (!MOD.equals(id.getNamespace())) continue;
            var item=ForgeRegistries.ITEMS.getValue(id);
            require(item instanceof BlockItem,"non-block item needs the six-input and drop gate: "+id);
            var b=(BlockItem)item;
            require(ForgeRegistries.BLOCKS.getValue(id)==b.getBlock() && b.getBlock().asItem()==b,
                    "unsupported block/item pairing: "+id);
            items.put(id.toString(),b);
        }
        for (var id:ForgeRegistries.ENTITY_TYPES.getKeys())
            require(!MOD.equals(id.getNamespace()),"entity needs its own live gate: "+id);
        require(!blocks.isEmpty() && items.keySet().equals(blocks),"incomplete live block inventory");
        if (server) SUBJECTS.putAll(items); else require(SUBJECTS.equals(items),"client registry identity");
        return Map.of("BLOCK",List.copyOf(blocks),"ITEM",List.of(),"MOB",List.of());
    }
    private static void requireEmpty(Player p) {
        require(p.getInventory().isEmpty() && p.containerMenu==p.inventoryMenu &&
                p.containerMenu.getCarried().isEmpty() && p.getInventory().selected==slot,
                "disposable world needs a clean player and unmodified hotbar");
    }
    private static boolean holding(Player p) {
        var held=p.getMainHandItem();
        return held.is(SUBJECTS.get(active)) && held.getCount()==1 && p.getInventory().selected==slot &&
                p.getOffhandItem().isEmpty() && !p.isUsingItem();
    }
    private static boolean loaded(Level level, BlockPos cell) {
        return level.getChunkSource().getChunkNow(cell.getX() >> 4, cell.getZ() >> 4) != null;
    }
    private static boolean supported(Level level) {
        return loaded(level,support) && loaded(level,target) &&
                level.getBlockState(support).isFaceSturdy(level,support,Direction.UP) &&
                level.getBlockState(target).is(Blocks.AIR) && level.getBlockEntity(target)==null;
    }
    private static Map<String,Object> read(Level level) {
        require(loaded(level,target),"unloaded observed chunk");
        var state=level.getBlockState(target);
        require(state.is(SUBJECTS.get(active).getBlock()) && !state.isAir(),"wrong resulting block");
        var tile=level.getBlockEntity(target);
        require((tile!=null)==state.hasBlockEntity() && (tile==null || (!tile.isRemoved() &&
                tile.getBlockPos().equals(target) && tile.getBlockState().equals(state))),"block entity not loaded");
        return Map.of("position",pos(target),"block",Objects.requireNonNull(
                ForgeRegistries.BLOCKS.getKey(state.getBlock())).toString(), "state",state.toString(),
                "blockEntity",tile==null?"":Objects.requireNonNull(
                ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(tile.getType())).toString());
    }
    private static boolean surface(BlockHitResult hit) {
        return hit.getType()==HitResult.Type.BLOCK && hit.getBlockPos().equals(support) &&
                hit.getDirection()==Direction.UP && !hit.isInside() &&
                hit.getLocation().distanceToSqr(support.getX()+0.5,support.getY()+1.0,support.getZ()+0.5)<0.01;
    }
    private static boolean aimed(HitResult hit) {
        return hit instanceof BlockHitResult block && surface(block);
    }
    private static void fail(Throwable ex) {
        if (failure==null) {
            failure=ex;
            phase=Phase.FAILED;
            LOG.error("[ModPorterPlacement] ABORT",ex);
        }
    }
    @SubscribeEvent(priority=EventPriority.LOWEST, receiveCanceled=true)
    public static void interact(PlayerInteractEvent.RightClickBlock e) {
        if (phase!=Phase.CLICK) return;
        try {
            var player=e.getEntity();
            require(!e.isCanceled() && player.getUUID().equals(playerId) &&
                    e.getHand()==InteractionHand.MAIN_HAND && holding(player) &&
                    e.getLevel().dimension()==Level.OVERWORLD && surface(e.getHitVec()),"unbound right click");
            var hit=e.getHitVec();
            var evidence=Map.<String,Object>of("player",player.getUUID().toString(),
                    "item",active,"support",pos(hit.getBlockPos()),"face",hit.getDirection().name(),
                    "hit",vector(hit.getLocation()),"count",player.getMainHandItem().getCount());
            if (e.getLevel().isClientSide) {
                require(++clientClicks==1 && player==Minecraft.getInstance().player,"extra client click");
                clientClick=evidence;
            } else {
                require(++serverClicks==1 && player instanceof ServerPlayer sp && !(sp instanceof
                        net.minecraftforge.common.util.FakePlayer) && sp.getServer().isSameThread(),
                        "extra or synthetic server click");
                serverClick=evidence;
            }
        } catch (RuntimeException ex) { fail(ex); }
    }

    @SubscribeEvent(priority=EventPriority.LOWEST, receiveCanceled=true)
    public static void placement(BlockEvent.EntityPlaceEvent e) {
        if (phase!=Phase.CLICK || e.getLevel().isClientSide()) return;
        try {
            require(!e.isCanceled() && e.getEntity() instanceof ServerPlayer player &&
                    player.getUUID().equals(playerId) && player.getServer().isSameThread() &&
                    e.getLevel()==player.getLevel() && e.getPos().equals(target) &&
                    e.getPlacedBlock().is(SUBJECTS.get(active).getBlock()) &&
                    !(e instanceof BlockEvent.EntityMultiPlaceEvent) && ++placed==1,"server place event");
            eventState=e.getPlacedBlock().toString();
        } catch (RuntimeException ex) { fail(ex); }
    }

    private static void stage(ServerPlayer p, ServerLevel world) {
        requireEmpty(p);
        require(supported(world) && world.isPositionEntityTicking(target) &&
                world.getEntities(p,new AABB(target)).isEmpty(),"clean face required");
        active=manifest.get("BLOCK").get(index);
        placed=clientClicks=serverClicks=stable=0;
        clientClick=serverClick=clientRead=serverRead=null;
        eventState=null;
        var stand=support.north(2).above();
        p.connection.teleport(stand.getX()+0.5,stand.getY(),stand.getZ()+0.5,0.0f,
                (float)Math.toDegrees(Math.atan2(p.getEyeHeight(),2.0)));
        p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(SUBJECTS.get(active),1));
        p.inventoryMenu.broadcastChanges();
        LOG.info("[ModPorterContent] CHECK BLOCK {}",active);
        phase=Phase.AIM;
    }

    private static boolean restored(Player p) {
        return p.position().distanceToSqr(start)<0.001 &&
                Math.abs(p.getXRot()-startPitch)<0.1 && Math.abs(p.getYRot()-startYaw)<0.1;
    }

    @SubscribeEvent
    public static void tickServer(TickEvent.ServerTickEvent e) {
        if (e.phase!=TickEvent.Phase.END || phase==Phase.TITLE || phase==Phase.LOADING ||
                phase==Phase.FAILED || phase==Phase.DONE) return;
        try {
            var server=e.getServer();
            require(server.isSingleplayer() && server.isSameThread() && server.getPlayerCount()==1,
                    "not an isolated integrated server");
            var p=Objects.requireNonNull(server.getPlayerList().getPlayer(playerId));
            var world=server.overworld();
            require(p.getLevel()==world && p.gameMode.getGameModeForPlayer()==GameType.SURVIVAL &&
                    !p.getAbilities().instabuild && p.isAlive() && !p.isPassenger() && !p.isSleeping(),
                    "requires the integrated survival player");
            switch (phase) {
                case READY -> {
                    if (!p.isOnGround()) return;
                    slot=p.getInventory().selected;
                    requireEmpty(p);
                    start=p.position();
                    startPitch=p.getXRot();
                    startYaw=p.getYRot();
                    var stand=p.blockPosition().below();
                    support=stand.south(2);
                    target=support.above();
                    require(world.getBlockState(stand).isFaceSturdy(world,stand,Direction.UP) &&
                            world.getBlockState(stand.above()).is(Blocks.AIR) &&
                            world.getBlockState(stand.above(2)).is(Blocks.AIR) && supported(world),
                            "spawn the test player on unobstructed flat ground");
                    manifest=inventory(true);
                    onlyVanilla(server);
                    spawning=world.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);
                    phase=Phase.INVENTORY;
                }
                case STAGE -> stage(p,world);
                case CLICK -> {
                    if (placed==0) return;
                    require(placed==1 && serverClicks==1 && serverClick!=null,"server must receive use packet");
                    requireEmpty(p);
                    consumedCount=p.getMainHandItem().getCount();
                    var evidence=read(world);
                    require(eventState.equals(evidence.get("state")),"changed after event");
                    if (serverRead==null) {
                        serverRead=evidence;
                        serverStart=p.tickCount;
                    }
                    require(serverRead.equals(evidence) && world.isPositionEntityTicking(target),
                            "state is not stable on server");
                    if (p.tickCount-serverStart>=10) {
                        tickDelta=p.tickCount-serverStart;
                        phase=Phase.CONFIRMED;
                    }
                }
                case CONFIRMED -> {
                    require(read(world).equals(serverRead),"server state changed as client read");
                    requireEmpty(p);
                }
                case RESET -> {
                    require(serverRead.equals(read(world)) && clientRead.equals(serverRead),
                            "client/server changed before cleanup");
                    requireEmpty(p);
                    // Only remove the block we just observed; no block writer supplies a positive trial.
                    require(world.removeBlock(target,false) && supported(world),"could not restore air");
                    p.connection.teleport(start.x,start.y,start.z,startYaw,startPitch);
                    phase=Phase.CLEAN;
                }
                case FINALIZE -> {
                    requireEmpty(p);
                    require(restored(p) && supported(world) &&
                            world.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)==spawning &&
                            inventory(false).equals(manifest),"server fixture was not restored");
                    onlyVanilla(server);
                    phase=Phase.RESTORED;
                }
                default -> { }
            }
        } catch(RuntimeException ex) { fail(ex); }
    }
    private static int tickDelta;
    private static void onlyVanilla(MinecraftServer server) {
        var ids=new TreeSet<String>();
        server.levelKeys().forEach(key -> ids.add(key.location().toString()));
        require(ids.equals(java.util.Set.of("minecraft:overworld","minecraft:the_nether","minecraft:the_end")),
                "additional dimensions require their own live visits");
    }

    @SubscribeEvent
    public static void tickClient(TickEvent.ClientTickEvent e) {
        if (e.phase!=TickEvent.Phase.END || phase==Phase.DONE) return;
        var mc=Minecraft.getInstance();
        try {
            require(++age<7200,"timed out waiting for live content");
            if (failure!=null) { mc.stop(); return; }
            if (phase==Phase.TITLE) {
                if (mc.screen instanceof TitleScreen title && mc.getOverlay()==null) begin(mc,title);
                return;
            }
            if (phase==Phase.LOADING) {
                if (mc.screen!=null || mc.level==null || mc.player==null || mc.player.tickCount<35 ||
                        !mc.player.isOnGround() || mc.getOverlay()!=null || !mc.isWindowActive()) return;
                require(mc.isLocalServer() && mc.getSingleplayerServer()!=null,"missing integrated server");
                playerId=mc.player.getUUID();
                phase=Phase.READY;
                return;
            }
            var world=Objects.requireNonNull(mc.level);
            var player=Objects.requireNonNull(mc.player);
            require(mc.isSameThread() && mc.isLocalServer() && mc.screen==null && !mc.isPaused() &&
                    mc.getSingleplayerServer()!=null && player.getUUID().equals(playerId) &&
                    world.dimension()==Level.OVERWORLD && mc.gameMode.getPlayerMode()==GameType.SURVIVAL &&
                    !player.getAbilities().instabuild && mc.isWindowActive() && player.isAlive(),
                    "wrong client context");
            switch (phase) {
                case INVENTORY -> {
                    requireEmpty(player);
                    require(inventory(false).equals(manifest) && supported(world),"client inventory/site mismatch");
                    LOG.info("[ModPorterContent] BEGIN {} {}",MOD,JSON.toJson(manifest));
                    phase=Phase.STAGE;
                }
                case AIM -> {
                    if (!holding(player) || !supported(world) || !player.isOnGround() || !aimed(mc.hitResult) ||
                            !aimed(player.pick(mc.gameMode.getPickRange(),1.0f,false))) return;
                    var use=mc.options.keyUse;
                    require(!use.isUnbound() && !use.isDown() && !mc.options.keyAttack.isDown(),
                            "unbound or already active input");
                    clientStart=player.tickCount;
                    phase=Phase.CLICK;
                    KeyMapping.click(use.getKey());
                }
                case CONFIRMED -> {
                    require(clientClicks==1 && clientClick!=null && placed==1 && serverClicks==1,
                            "missing normal interactions");
                    requireEmpty(player);
                    clientRead=read(world);
                    require(clientRead.equals(serverRead),"client placement differs from server");
                    if (++stable<5) return;
                    var sample=new LinkedHashMap<String,Object>();
                    sample.put("clientLoaded",true);
                    sample.put("placed",clientRead.get("block"));
                    sample.put("client",clientRead);
                    sample.put("server",serverRead);
                    sample.put("clientClick",clientClick);
                    sample.put("serverClick",serverClick);
                    sample.put("placedState",eventState);
                    sample.put("placementEvents",placed);
                    sample.put("clientEvents",clientClicks);
                    sample.put("serverEvents",serverClicks);
                    sample.put("serverTicks",tickDelta);
                    sample.put("clientTicks",player.tickCount-clientStart);
                    sample.put("clientStableTicks",stable);
                    sample.put("clientAfter",player.getMainHandItem().getCount());
                    sample.put("serverAfter",consumedCount);
                    LOG.info("[ModPorterContent] OK BLOCK/{} {}",active,JSON.toJson(sample));
                    phase=Phase.RESET;
                }
                case CLEAN -> {
                    if (!supported(world) || !restored(player)) return;
                    requireEmpty(player);
                    phase=++index==manifest.get("BLOCK").size()?Phase.FINALIZE:Phase.STAGE;
                }
                case RESTORED -> {
                    requireEmpty(player);
                    require(supported(world) && restored(player) && inventory(false).equals(manifest),
                            "client fixture changed");
                    LOG.info("[ModPorterContent] RESTORED {} {}",MOD,playerId);
                    LOG.info("[ModPorterContent] PASS {} {}",MOD,index);
                    LOG.info("[ModPorterDimensions] BEGIN []");
                    LOG.info("[ModPorterDimensions] PASS {}",JSON.toJson(Map.of(
                            "schema","modporter.dimension-visits.v1","origin","minecraft:overworld",
                            "dimensions",List.of(),"player",playerId.toString(),"visits",Map.of(),
                            "spawningRestored",true,"returned",true)));
                    LOG.info("[ModPorterPlacement] END {}",NONCE);
                    phase=Phase.DONE;
                    mc.stop();
                }
                default -> { }
            }
        } catch (Exception ex) { fail(ex); mc.stop(); }
    }

    private static int consumedCount;
}
