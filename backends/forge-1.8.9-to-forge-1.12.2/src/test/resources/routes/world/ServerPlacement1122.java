package com.modporter.validation.forge1122;import com.mojang.authlib.GameProfile;import java.util.HashSet;import java.util.Map;import java.util.Set;import java.util.TreeMap;import java.util.UUID;import net.minecraft.block.Block;import net.minecraft.init.Blocks;import net.minecraft.item.ItemBlock;import net.minecraft.item.ItemStack;import net.minecraft.server.MinecraftServer;import net.minecraft.util.EnumActionResult;import net.minecraft.util.EnumFacing;import net.minecraft.util.EnumHand;import net.minecraft.util.math.BlockPos;import net.minecraft.world.GameType;import net.minecraft.world.WorldServer;import net.minecraft.world.WorldType;import net.minecraftforge.common.MinecraftForge;import net.minecraftforge.common.util.FakePlayer;import net.minecraftforge.fml.common.FMLCommonHandler;import net.minecraftforge.fml.common.Mod;import net.minecraftforge.fml.common.event.FMLServerStartedEvent;import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;import net.minecraftforge.fml.common.gameevent.TickEvent;import static com.modporter.validation.forge1122.LiveContent.require;/** Dedicated-only mechanics control. It never emits world-content success markers. */@Mod(modid="modporterplacement1122", name="Disposable Forge placement control", version="1", serverSideOnly=true, acceptableRemoteVersions="*")public final class ServerPlacement1122 {    private final Set<String> sneakPlacedBlocks = new HashSet<>();
    private Map<String, Block> supportBlocks;
    private Map<String, String> blockItemNbt;
    private Set<String> unplaceableBlocks;
    private LiveContent live;    private MinecraftServer server;    private WorldServer world;    private BlockPos target;    private FakePlayer actor;    private LiveContent.Placement armed;    private boolean sneaking;    private int index, startTick;    @Mod.EventHandler    public void start(FMLServerStartedEvent event) throws Exception {        server = FMLCommonHandler.instance().getMinecraftServerInstance();        live = new LiveContent("dedicated");        String rawSneak = System.getProperty("modporter.probe.sneakPlacedBlocks", "");
        for (String entry : rawSneak.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) sneakPlacedBlocks.add(trimmed);
        }
        supportBlocks = LiveContent.parseSupportBlocks();
        blockItemNbt = LiveContent.parseBlockItemNbt();
        unplaceableBlocks = LiveContent.parseUnplaceableBlocks();        world = server.getWorld(0);        require(server.isDedicatedServer() && server.getFolderName().equals(live.worldName) &&            world.getWorldInfo().getTerrainType() == WorldType.FLAT, "Requires the named disposable flat world");        require(Boolean.getBoolean("modporter.probe.allowEmpty") || Boolean.getBoolean("modporter.probe.allowEmptyBlocks") || !live.blocks.isEmpty(), "No placeable control");        target = new BlockPos(world.getSpawnPoint().getX(), 100, world.getSpawnPoint().getZ());        require(world.isAirBlock(target) && world.isAirBlock(target.down()) && world.isAirBlock(target.add(2,-1,0)), "Unsafe fixture site");        require(world.setBlockState(target.down(), Blocks.STONE.getDefaultState()) &&            world.setBlockState(target.add(2,-1,0), Blocks.STONE.getDefaultState()), "Support preparation failed");        actor = new FakePlayer(world, new GameProfile(UUID.randomUUID(),"[MPProbe]"));        actor.interactionManager.setGameType(GameType.SURVIVAL);        actor.setPositionAndRotation(target.getX()+2.5, target.getY(), target.getZ()+0.5, 90, 37);        startTick = server.getTickCounter();        log("BEGIN " + live.namespace + " " + live.sha + " " + live.nonce + " " + LiveContent.JSON.toJson(live.registry));        MinecraftForge.EVENT_BUS.register(this);    }    @SubscribeEvent    public void tick(TickEvent.ServerTickEvent event) {        if (event.phase != TickEvent.Phase.END || world == null) return;        int tick = server.getTickCounter();        if (armed != null) {            armed.read();            if (tick-startTick < 10) return;            Map<String,Object> record = armed.evidence(tick-startTick);            record.put("actorKind","ForgeFakePlayer");            record.put("dispatch","PlayerInteractionManager.processRightClickBlock");            record.put("result","SUCCESS");            require(actor.getHeldItemMainhand().isEmpty(), "Survival use did not consume a stack");            record.put("consumed",true);            if (sneaking) record.put("sneaking",true);            MinecraftForge.EVENT_BUS.unregister(armed);
            world.setBlockToAir(target);
            for (int pass = 0; pass < 2; pass++) {
                if (world.getBlockState(target).getBlock() != Blocks.AIR) {
                    world.setBlockToAir(target);
                }
                for (EnumFacing side : EnumFacing.VALUES) {
                    if (side == EnumFacing.DOWN) continue;
                    BlockPos adj = target.offset(side);
                    if (world.getBlockState(adj).getBlock() != Blocks.AIR) {
                        world.setBlockToAir(adj);
                    }
                }
            }
            require(world.getBlockState(target).getBlock() == Blocks.AIR, "Placement cleanup failed");
            if (world.getBlockState(target.down()).getBlock() != Blocks.STONE) {
                require(world.setBlockState(target.down(), Blocks.STONE.getDefaultState()), "Support reset failed");
            }
            log("PLACED " + live.blocks.get(index) + " " + LiveContent.JSON.toJson(record));            armed = null;            index++;            return;        }        if (live.blocks.isEmpty() && tick - startTick < 10) return;        if (index == live.blocks.size()) {            require(world.setBlockToAir(target.down()) && world.setBlockToAir(target.add(2,-1,0)) &&                world.isAirBlock(target) && world.isAirBlock(target.down()) && world.isAirBlock(target.add(2,-1,0)), "Support cleanup failed");            log("RESTORED " + live.nonce + " " + index);            world = null;            server.initiateShutdown();            return;        }        String blockId = live.blocks.get(index);
        ItemBlock item = (ItemBlock)live.items.get(blockId);
        if (unplaceableBlocks.contains(blockId)) {
            Block expectedBlock = item.getBlock();
            require(expectedBlock != null && expectedBlock != Blocks.AIR && expectedBlock.getRegistryName() != null
                && expectedBlock.getRegistryName().toString().equals(blockId), "Invalid unplaceable block: " + blockId);
            require(world.getBlockState(target).getBlock() == Blocks.AIR, "Dirty target before unplaceable check: " + blockId);
            Map<String, Object> record = new TreeMap<>();
            record.put("item", blockId);
            record.put("expected", blockId);
            record.put("unplaceable", true);
            record.put("actor", actor.getUniqueID().toString());
            record.put("actorKind", "ForgeFakePlayer");
            record.put("serverTicks", 10);
            log("UNPLACEABLE " + blockId + " " + LiveContent.JSON.toJson(record));
            index++;
            startTick = tick;
            return;
        }
        Block support = supportBlocks.containsKey(blockId) ? supportBlocks.get(blockId) : Blocks.STONE;
        if (world.getBlockState(target.down()).getBlock() != support) {
            require(world.setBlockState(target.down(), support.getDefaultState()), "Support swap failed for " + blockId);
        }
        String nbt = blockItemNbt.get(blockId);
        actor.setHeldItem(EnumHand.MAIN_HAND, LiveContent.buildStack(item, nbt));
        require(actor.getHeldItemMainhand().getItem() == item, "No hand binding");
        sneaking = sneakPlacedBlocks.contains(blockId);
        actor.setSneaking(sneaking);
        armed = new LiveContent.Placement(world, actor, target, item, sneaking, support, nbt);        MinecraftForge.EVENT_BUS.register(armed);        startTick = tick;        EnumActionResult result;        try {            result = actor.interactionManager.processRightClickBlock(actor, world, actor.getHeldItemMainhand(),                EnumHand.MAIN_HAND, target.down(), EnumFacing.UP, 0.5F, 1.0F, 0.5F);        } finally {            actor.setSneaking(false);        }        require(result == EnumActionResult.SUCCESS, "Ordinary use declined " + blockId);        armed.read();    }    private static void log(String message) { System.out.println("[ModPorterServerPlacement] " + message); }}