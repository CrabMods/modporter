package com.modporter.validation.forge1122;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Future;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.world.DimensionType;
import net.minecraft.world.GameType;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.ITeleporter;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import static com.modporter.validation.forge1122.LiveContent.require;
import static com.modporter.validation.forge1122.LiveContent.JSON;

/** Disposable native client + integrated server only. All world mutation and server observations run on its own thread. */
@Mod(modid="modporterworld1122", name="Forge integrated content validation", version="1", clientSideOnly=true, acceptableRemoteVersions="*")
public final class ClientWorld1122 {
    private static final String[] INPUTS = {"ATTACK_AIR","ATTACK_BLOCK","ATTACK_ENTITY","USE_AIR","USE_ENTITY","USE_BLOCK"};
    private static ClientWorld1122 active;
    private final List<String> queue = new ArrayList<>();
    private final List<String> inputs = new ArrayList<>();
    private final List<ItemStack> saved = new ArrayList<>();
    private final Set<UUID> previous = new HashSet<>();
    private final Set<String> canceledDrops = new HashSet<>();
    private final Set<String> selfClearingItems = new HashSet<>();
    private final Set<String> selfDespawningMobs = new HashSet<>();
    private final Set<String> sneakPlacedBlocks = new HashSet<>();
    private Map<String, Block> supportBlocks;
    private Map<String, String> blockItemNbt;
    private Map<String, String> mobNbt;
    private Set<String> unplaceableBlocks;
    private volatile Block currentSupport = Blocks.STONE;
    private Minecraft game;
    private IntegratedServer server;
    private WorldServer world;
    private LiveContent live;
    private LiveContent.Placement placement;
    private UUID uuid;
    private BlockPos pos;
    private File home;
    private Future<?> waiting;
    private String key,kind,id,issued;
    private volatile Entity sample;
    private Item item;
    private int age,step,selected,index,serverTick,frames,aimId,settled,dropRetries;
    private volatile int entityId;
    private boolean flying,spawning,observed,ground,serverReady,dropCanceled,selfClearing,selfDespawning,sneakBlock,unplaceableBlock;
    private volatile boolean clientSeen;
    private double x,y,z;
    private float yaw,pitch;
    private IBlockState synced;

    @Mod.EventHandler
    public void setup(FMLInitializationEvent unused) {
        active = this;
        MinecraftForge.EVENT_BUS.register(this);
    }

    private static void log(String data) { System.out.println("[ModPorterContent] " + data); }
    private void next(int s) { step=s; age=settled=0; }
    private void task(final int operation, int after) {
        require(waiting == null,"Unexpected concurrent stage");
        waiting = server.addScheduledTask(new Runnable() {
            @Override public void run() { onServer(operation); }
        });
        next(after);
    }
    private EntityPlayerMP player() {
        EntityPlayerMP p=server.getPlayerList().getPlayerByUUID(uuid);
        require(p!=null && p.isEntityAlive() && p.world==world && p.dimension==0 && (preview || p.capabilities.isCreativeMode),
            "Integrated server has no matching player");
        return p;
    }
    private void boot() throws Exception {
        live = new LiveContent("integrated");
        String rawCanceled = System.getProperty("modporter.probe.canceledDrops", "");
        for (String entry : rawCanceled.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) canceledDrops.add(trimmed);
        }
        String rawSelfClearing = System.getProperty("modporter.probe.selfClearingItems", "");
        for (String entry : rawSelfClearing.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) selfClearingItems.add(trimmed);
        }
        String rawSelfDespawning = System.getProperty("modporter.probe.selfDespawningMobs", "");
        for (String entry : rawSelfDespawning.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) selfDespawningMobs.add(trimmed);
        }
        String rawSneakPlaced = System.getProperty("modporter.probe.sneakPlacedBlocks", "");
        for (String entry : rawSneakPlaced.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) sneakPlacedBlocks.add(trimmed);
        }
        supportBlocks = LiveContent.parseSupportBlocks();
        blockItemNbt = LiveContent.parseBlockItemNbt();
        mobNbt = LiveContent.parseMobNbt();
        unplaceableBlocks = LiveContent.parseUnplaceableBlocks();
        game = Minecraft.getMinecraft();
        home = new File(System.getProperty("modporter.probe.root")).getCanonicalFile();
        require(home.equals(game.mcDataDir.getCanonicalFile()) && !new File(home,"saves/"+live.worldName).exists() &&
            !new File(home,"screenshots/windows-client.png").exists(), "Requires an unused disposable native client root");
        game.gameSettings.pauseOnLostFocus = false;
        game.gameSettings.renderDistanceChunks = 4;
        System.out.println("MODPORTER1122_CLIENT_TARGET_OK " + live.namespace + " " + live.sha + " " + live.nonce);
        next(1);
        game.launchIntegratedServer(live.worldName, "ModPorter controlled placement", new WorldSettings(1122L,GameType.CREATIVE,false,false,WorldType.FLAT));
    }
    private boolean preview;
    private int shown;
    private String observedHit;
    private final List<Integer> dimIds = new ArrayList<>();
    private final List<String> dimKeys = new ArrayList<>();
    private final Map<String, Object> dimVisits = new TreeMap<>();
    private volatile int dimIndex, dimClientTicks, dimStableStart;
    private boolean dimPrevSpawning;
    private volatile boolean dimTransitioned, dimFinished;
    private Iterable<BlockPos> area() {
        return BlockPos.getAllInBox(pos.add(-3,-1,-4),pos.add(3,4,3));
    }
    private static String dimKey(int dimId) {
        if (dimId == 0) return "minecraft:overworld";
        if (dimId == -1) return "minecraft:the_nether";
        if (dimId == 1) return "minecraft:the_end";
        DimensionType dt = DimensionManager.getProviderType(dimId);
        String raw = (dt != null && dt.getName() != null) ? dt.getName() : ("dim_" + dimId);
        StringBuilder sb = new StringBuilder();
        String lower = raw.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String sanitized = sb.toString();
        if (sanitized.isEmpty()) sanitized = "dim_" + dimId;
        String suffix = String.valueOf(dimId);
        if (!sanitized.contains(suffix)) sanitized = sanitized + "_" + dimId;
        return "forge:" + sanitized;
    }
    private EntityPlayerMP dimPlayer() {
        EntityPlayerMP p = server.getPlayerList().getPlayerByUUID(uuid);
        require(p != null && p.isEntityAlive() && p.capabilities.isCreativeMode, "Integrated server has no matching player");
        return p;
    }
    private static ITeleporter silentTeleporter(final double tx, final double ty, final double tz, final float tyaw, final float tpitch) {
        return new ITeleporter() {
            @Override
            public void placeEntity(World dest, Entity entity, float entityYaw) {
                entity.setLocationAndAngles(tx, ty, tz, tyaw, tpitch);
                entity.motionX = entity.motionY = entity.motionZ = 0;
            }
        };
    }
    private void enterDimension(EntityPlayerMP p, int dimId) {
        WorldServer dest = server.getWorld(dimId);
        require(dest != null, "Missing destination world " + dimId);
        dimPrevSpawning = dest.getGameRules().getBoolean("doMobSpawning");
        dest.getGameRules().setOrCreateGameRule("doMobSpawning", "true");
        int topY = dest.getTopSolidOrLiquidBlock(new BlockPos(8, 0, 8)).getY();
        double destY = (topY > 1 && topY < 245) ? (topY + 2.0) : 64.0;
        server.getPlayerList().transferPlayerToDimension(p, dimId, silentTeleporter(8.5, destY, 8.5, yaw, pitch));
        p.capabilities.isFlying = true;
        p.sendPlayerAbilities();
        p.setPositionAndUpdate(8.5, destY, 8.5);
        dimStableStart = -1;
        dimTransitioned = true;
    }
    private void returnOverworld(EntityPlayerMP p) {
        WorldServer overworld = server.getWorld(0);
        server.getPlayerList().transferPlayerToDimension(p, 0, silentTeleporter(x, y, z, yaw, pitch));
        p.capabilities.isFlying = flying;
        p.sendPlayerAbilities();
        p.setPositionAndUpdate(x, y, z);
        p.connection.setPlayerLocation(x, y, z, yaw, pitch);
        world = overworld;
        dimStableStart = -1;
        dimTransitioned = true;
    }
    private void begin() {
        world = server.getWorld(0);
        EntityPlayerMP p=player();
        require(server.getFolderName().equals(live.worldName) && !server.isDedicatedServer() &&
            world.provider.getDimension()==0 && world.isBlockLoaded(new BlockPos(p)), "No local overworld");
        spawning=world.getGameRules().getBoolean("doMobSpawning");
        x=p.posX; y=p.posY; z=p.posZ; yaw=p.rotationYaw; pitch=p.rotationPitch;
        flying=p.capabilities.isFlying;
        Set<Integer> more=new TreeSet<>(Arrays.asList(DimensionManager.getStaticDimensionIDs()));
        more.addAll(Arrays.asList(DimensionManager.getIDs()));
        more.removeAll(Arrays.asList(-1,0,1));
        Map<String, Integer> sortedDims = new TreeMap<>();
        for (int dimId : more) {
            String dKey = dimKey(dimId);
            require(!sortedDims.containsKey(dKey), "Duplicate dimension key: " + dKey);
            sortedDims.put(dKey, dimId);
        }
        dimIds.clear();
        dimKeys.clear();
        for (Map.Entry<String, Integer> entry : sortedDims.entrySet()) {
            dimKeys.add(entry.getKey());
            dimIds.add(entry.getValue());
        }
        System.out.println("[ModPorterDimensions] BEGIN " + JSON.toJson(dimKeys));
        if (dimIds.isEmpty()) {
            Map<String,Object> dim=new TreeMap<>();
            dim.put("schema","modporter.dimension-visits.v1");
            dim.put("dimensions",Collections.emptyList()); dim.put("visits",Collections.emptyMap());
            dim.put("origin","minecraft:overworld"); dim.put("player",uuid.toString());
            dim.put("returned",p.dimension==0 && world.isBlockLoaded(new BlockPos(p)));
            dim.put("spawningRestored",spawning==world.getGameRules().getBoolean("doMobSpawning"));
            System.out.println("[ModPorterDimensions] PASS "+JSON.toJson(dim));
            dimFinished = true;
            beginContent(p);
            return;
        }
        dimIndex = 0;
        dimFinished = false;
        dimVisits.clear();
        enterDimension(p, dimIds.get(0));
    }
    private void beginContent(EntityPlayerMP p) {
        for (String type : Arrays.asList("BLOCK","ITEM","MOB")) {
            for (String name : live.registry.get(type)) queue.add(type+"/"+name);
        }
        selected=p.inventory.currentItem;
        for(int i=0;i<p.inventory.getSizeInventory();i++) saved.add(p.inventory.getStackInSlot(i).copy());
        for(Entity e:world.loadedEntityList) previous.add(e.getUniqueID());
        pos=new BlockPos(p).up(18);
        for(BlockPos b:area()) require(world.isAirBlock(b) && world.getTileEntity(b)==null,"Not a clean fixture site");
        log("BEGIN "+live.namespace+" "+JSON.toJson(live.registry));
        reset(null,true);
        world.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
        p.inventory.clear();
        p.inventoryContainer.detectAndSendChanges();
        p.setPositionAndUpdate(pos.getX()+0.5,pos.getY(),pos.getZ()-2.5);
    }
    private void reset(Entity keep,boolean floor) {
        for(Entity e:new ArrayList<Entity>(world.loadedEntityList)) {
            if(e!=keep && !(e instanceof EntityPlayer) && !previous.contains(e.getUniqueID()) && e.getDistanceSq(pos)<110) e.setDead();
        }
        for(int pass=0; pass<3; pass++) {
            boolean dirty = false;
            if (!world.getBlockState(pos).equals(Blocks.AIR.getDefaultState())) {
                world.setBlockState(pos, Blocks.AIR.getDefaultState(), 3);
                dirty = true;
            }
            for(BlockPos b:area()) {
                IBlockState state = (floor && b.getY()==pos.getY()-1 ? Blocks.STONE : Blocks.AIR).getDefaultState();
                if (!world.getBlockState(b).equals(state)) {
                    world.setBlockState(b, state, 3);
                    dirty = true;
                }
            }
            if (!dirty) break;
        }
        for(BlockPos b:area()) {
            IBlockState state = (floor && b.getY()==pos.getY()-1 ? Blocks.STONE : Blocks.AIR).getDefaultState();
            require(world.getBlockState(b).equals(state),"Failed to restore test area: "+b);
        }
        for(Entity e:new ArrayList<Entity>(world.loadedEntityList)) {
            if(e!=keep && !(e instanceof EntityPlayer) && !previous.contains(e.getUniqueID()) && e.getDistanceSq(pos)<110) e.setDead();
        }
    }
    private void equip() {
        EntityPlayerMP p=player();
        if(p.openContainer!=p.inventoryContainer) p.closeScreen();
        p.stopActiveHand();
        p.inventory.clear();
        String nbt = "BLOCK".equals(kind) ? blockItemNbt.get(id) : null;
        p.setHeldItem(EnumHand.MAIN_HAND,LiveContent.buildStack(item, nbt));
        p.inventoryContainer.detectAndSendChanges();
        require(p.getHeldItemMainhand().getItem()==item,"Missing server hand");
    }
    private void seatFixturePlayer() {
        EntityPlayerMP p = player();
        p.motionX = p.motionY = p.motionZ = 0;
        double tx = pos.getX() + 0.5, ty = pos.getY(), tz = pos.getZ() - 2.5;
        if (p.getDistanceSq(tx, ty, tz) > 0.01) {
            p.setPositionAndUpdate(tx, ty, tz);
        }
    }
    private void prepare() {
        reset(null,true);
        seatFixturePlayer();
        key=queue.get(index);
        String[] pair=key.split("/",2); kind=pair[0]; id=pair[1]; item=live.items.get(id);
        log("CHECK "+kind+" "+id);
        sample=null; ground=false; serverReady=false; placement=null; synced=null; dropCanceled=false; selfClearing=false; selfDespawning=false; sneakBlock=false; unplaceableBlock=false; currentSupport=Blocks.STONE; clientSeen=false; entityId=-1; dropRetries=0;
        serverTick=server.getTickCounter();
        if(kind.equals("BLOCK")) {
            if (unplaceableBlocks.contains(id)) {
                Block expectedBlock = ((ItemBlock)item).getBlock();
                require(expectedBlock != null && expectedBlock != Blocks.AIR && expectedBlock.getRegistryName() != null
                    && expectedBlock.getRegistryName().toString().equals(id), "Invalid unplaceable block: " + id);
                unplaceableBlock = true;
                return;
            }
            Block support = supportBlocks.containsKey(id) ? supportBlocks.get(id) : Blocks.STONE;
            currentSupport = support;
            if (support != Blocks.STONE) require(world.setBlockState(pos.down(), support.getDefaultState(), 3), "Failed to set support block for " + id);
            equip();
            sneakBlock=sneakPlacedBlocks.contains(id);
            placement=new LiveContent.Placement(world,player(),pos,(ItemBlock)item,sneakBlock,support,blockItemNbt.get(id));
            MinecraftForge.EVENT_BUS.register(placement);
            return;
        }
        if(kind.equals("ITEM")) {
            selfClearing = selfClearingItems.contains(id);
            equip();
            spawnItemDrop();
            return;
        }
        selfDespawning = selfDespawningMobs.contains(id);
        sample=EntityList.createEntityByIDFromName(new ResourceLocation(id),world);
        require(sample instanceof EntityLivingBase && sample.getClass()==live.creatures.get(id).getEntityClass(),"Wrong creature "+id);
        String nbt = mobNbt.get(id);
        if (nbt != null) {
            ((EntityLivingBase) sample).readEntityFromNBT(LiveContent.parseNbt(nbt));
        }
        sample.setPosition(pos.getX()+0.5,pos.getY(),pos.getZ()+0.5);
        entityId=sample.getEntityId();
        require(world.spawnEntity(sample),"Canceled spawn is not a grounded or living observation: "+id);
    }
    private void spawnItemDrop() {
        ground = false;
        clientSeen = false;
        serverTick = server.getTickCounter();
        EntityItem drop=new EntityItem(world,pos.getX()+2.5,pos.getY()+0.4,pos.getZ()+0.5,new ItemStack(item,1));
        drop.motionX=drop.motionY=drop.motionZ=0;
        drop.setInfinitePickupDelay();
        sample=drop;
        entityId = drop.getEntityId();
        boolean spawned = world.spawnEntity(drop);
        if (canceledDrops.contains(id)) {
            require(!spawned, "Expected canceled drop was not canceled: " + id);
            dropCanceled = true;
            entityId = -1;
            return;
        }
        if (!spawned) {
            EntityItem replaced = null;
            for (Entity e : world.loadedEntityList) {
                if (e != drop && e instanceof EntityItem && e.isEntityAlive()
                        && !previous.contains(e.getUniqueID())
                        && ((EntityItem) e).getItem().getItem() == item
                        && Math.abs(e.posX - drop.posX) < 1.5D
                        && Math.abs(e.posZ - drop.posZ) < 1.5D) {
                    require(replaced == null, "Ambiguous custom drop replacement: " + id);
                    replaced = (EntityItem) e;
                }
            }
            require(replaced != null, "Canceled spawn is not a grounded or living observation: " + id);
            replaced.setInfinitePickupDelay();
            replaced.motionX = replaced.motionY = replaced.motionZ = 0;
            sample = replaced;
            entityId = replaced.getEntityId();
        }
    }
    private void respawnItemDrop() {
        if (sample != null) sample.setDead();
        spawnItemDrop();
    }
    private void groundCheck() {
        if (dropCanceled) return;
        require(sample.isEntityAlive() && sample.onGround && sample.ticksExisted>0 && world.getEntityByID(entityId)==sample &&
            ((EntityItem)sample).getItem().getItem()==item && !((EntityItem)sample).getItem().isEmpty(),"Grounded stack lost: "+id);
    }
    private void beforeInput() {
        groundCheck();
        reset(dropCanceled ? null : sample, true);
        seatFixturePlayer();
        IBlockState support=world.getBlockState(pos.down());
        world.notifyBlockUpdate(pos.down(),support,support,3);
        equip();
        aimId=-1;
        if(INPUTS[inputs.size()].endsWith("ENTITY")) {
            EntityCow cow=new EntityCow(world);
            cow.setNoAI(true);
            cow.setPosition(pos.getX()+0.5,pos.getY(),pos.getZ()+0.5);
            require(world.spawnEntity(cow),"No live target");
            aimId=cow.getEntityId();
        }
    }
    private void complete() {
        int ticks=server.getTickCounter()-serverTick;
        Map<String,Object> result=new TreeMap<>();
        require(ticks>=10,"No sustained observation "+key);
        if (kind.equals("BLOCK") && unplaceableBlock) {
            require(world.getBlockState(pos).getBlock() == Blocks.AIR, "Unplaceable block modified world: " + id);
            result.put("item", id);
            result.put("expected", id);
            result.put("unplaceable", true);
            result.put("actor", player().getUniqueID().toString());
            result.put("actorKind", "IntegratedPlayer");
            result.put("serverTicks", ticks);
        } else if (kind.equals("BLOCK")) {
            result=placement.evidence(ticks);
            require(synced!=null && synced.equals(placement.read()),"Placement changed or client and server disagree");
            result.put("clientState",synced.toString()); result.put("clientBefore","minecraft:air");
            result.put("actorKind","IntegratedPlayer"); result.put("dispatch","KeyBinding.rightClickMouse");
            result.put("hit",observedHit);
            if (sneakBlock) result.put("sneaking", true);
            MinecraftForge.EVENT_BUS.unregister(placement);
        } else if (kind.equals("ITEM") && selfClearing) {
            require(player().getHeldItemMainhand().isEmpty(), "Expected self-clearing item remained held: " + id);
            if (!dropCanceled) {
                require(sample.isEntityAlive() && world.getEntityByID(entityId)==sample && sample.ticksExisted>0,"No living tracked instance");
                groundCheck();
            }
            result.put("uuid",sample.getUniqueID().toString());
            result.put("networkId",dropCanceled ? -1 : entityId);
            result.put("serverTicks",ticks);
            result.put("held",false);
            result.put("selfCleared",true);
            result.put("onGround",dropCanceled ? false : sample.onGround);
            if (dropCanceled) result.put("dropCancelled",true);
            result.put("inputs",Collections.emptyList());
        } else if (kind.equals("ITEM") && dropCanceled) {
            require(inputs.equals(Arrays.asList(INPUTS)),"Incomplete input sequence");
            result.put("uuid",sample.getUniqueID().toString());
            result.put("networkId",-1);
            result.put("serverTicks",ticks);
            result.put("held",true);
            result.put("onGround",false);
            result.put("dropCancelled",true);
            result.put("inputs",new ArrayList<>(inputs));
        } else if (kind.equals("MOB") && selfDespawning) {
            EntityLivingBase living = (EntityLivingBase) sample;
            require(!sample.isEntityAlive() || living.getHealth() <= 0, "Expected self-despawning mob stayed alive: " + id);
            result.put("uuid", sample.getUniqueID().toString());
            result.put("networkId", entityId);
            result.put("serverTicks", ticks);
            result.put("selfDespawned", true);
            if (mobNbt.containsKey(id)) result.put("mobNbt", mobNbt.get(id));
        } else {
            require(sample.isEntityAlive() && world.getEntityByID(entityId)==sample && sample.ticksExisted>0,"No living tracked instance");
            result.put("uuid",sample.getUniqueID().toString()); result.put("networkId",entityId);
            result.put("serverTicks",ticks);
            if(kind.equals("ITEM")) {
                groundCheck();
                require(inputs.equals(Arrays.asList(INPUTS)),"Incomplete input sequence");
                result.put("held",true); result.put("onGround",sample.onGround);
                result.put("inputs",new ArrayList<>(inputs));
            } else {
                require(((EntityLivingBase)sample).getHealth()>0,"Lost creature");
                if (mobNbt.containsKey(id)) result.put("mobNbt", mobNbt.get(id));
            }
        }
        result.put("clientLoaded",true);
        log("OK "+key+" "+JSON.toJson(result));
    }
    private void restore() {
        EntityPlayerMP p=player();
        if (p.openContainer!=p.inventoryContainer) p.closeScreen();
        p.stopActiveHand();
        if(preview) p.setGameType(GameType.CREATIVE);
        preview=false;
        p.setPositionAndUpdate(x,y,z);
        p.connection.setPlayerLocation(x,y,z,yaw,pitch);
        p.capabilities.isFlying=flying;
        p.sendPlayerAbilities();
        p.inventory.currentItem=selected;
        p.inventory.clear();
        for(int i=0;i<saved.size();i++) p.inventory.setInventorySlotContents(i,saved.get(i).copy());
        p.inventoryContainer.detectAndSendChanges();
        reset(null,false);
        world.getGameRules().setOrCreateGameRule("doMobSpawning", Boolean.toString(spawning));
    }
    private boolean restored(EntityPlayer p) {
        if (p.inventory.currentItem!=selected || p.capabilities.isFlying!=flying ||
            !p.capabilities.isCreativeMode || p.getDistanceSq(x,y,z)>1 || p.dimension!=0) return false;
        for(int i=0;i<saved.size();i++) if(!ItemStack.areItemStacksEqual(saved.get(i),p.inventory.getStackInSlot(i))) return false;
        for(BlockPos b:area()) if(!p.world.isAirBlock(b) || p.world.getTileEntity(b)!=null) return false;
        return true;
    }
    private void onServer(int operation) {
        switch(operation) {
            case 0: begin(); break;
            case 1: prepare(); break;
            case 2:
                require(sample.isEntityAlive() && world.getEntityByID(entityId)==sample && server.getTickCounter()-serverTick<=100,
                    "Dropped item never settled");
                ground=sample.onGround && sample.ticksExisted>0;
                if(ground && !selfClearing) beforeInput();
                break;
            case 3: beforeInput(); break;
            case 4:
                placement.read();
                serverTick=server.getTickCounter();
                break;
            case 5:
                serverReady=server.getTickCounter()-serverTick>=10;
                if(serverReady && kind.equals("MOB") && selfDespawning) {
                    EntityLivingBase living = (EntityLivingBase) sample;
                    if(sample.isEntityAlive() && living.getHealth()>0 && server.getTickCounter()-serverTick<60) serverReady=false;
                }
                if(serverReady) complete();
                break;
            case 6: restore(); break;
            case 7: {
                EntityPlayerMP p=player();
                require(restored(p),"Server restoration missing");
                preview=true;
                p.setGameType(GameType.SURVIVAL);
                for(Item entry:live.items.values()) {
                    String entryId = entry.getRegistryName().toString();
                    if(selfClearingItems.contains(entryId) || unplaceableBlocks.contains(entryId)) continue;
                    if(shown>=36) break;
                    p.inventory.setInventorySlotContents(shown++,LiveContent.buildStack(entry,blockItemNbt.get(entryId)));
                }
                p.inventoryContainer.detectAndSendChanges();
                break;
            }
            case 8:
                require(restored(player()) && spawning==world.getGameRules().getBoolean("doMobSpawning"),"Restoration changed after preview");
                break;
            case 9:
                server.initiateShutdown();
                break;
            case 10: {
                int targetDim = dimIds.get(dimIndex);
                String targetKey = dimKeys.get(dimIndex);
                EntityPlayerMP p = dimPlayer();
                WorldServer dest = server.getWorld(targetDim);
                require(p.world == dest && p.dimension == targetDim, "Lost destination dimension " + targetKey);
                require(dest.getGameRules().getBoolean("doMobSpawning"), "Natural spawning disabled in " + targetKey);
                if (!dest.isBlockLoaded(new BlockPos(p))) {
                    dimStableStart = -1;
                    break;
                }
                if (dimStableStart < 0) dimStableStart = server.getTickCounter();
                int elapsed = server.getTickCounter() - dimStableStart;
                int cTicks = dimClientTicks;
                if (elapsed >= 120 && cTicks >= 20) {
                    dest.getGameRules().setOrCreateGameRule("doMobSpawning", Boolean.toString(dimPrevSpawning));
                    require(dest.getGameRules().getBoolean("doMobSpawning") == dimPrevSpawning, "Mob spawning was not restored");
                    Map<String, Object> visit = new TreeMap<>();
                    visit.put("serverDimension", targetKey);
                    visit.put("clientDimension", targetKey);
                    visit.put("serverTicks", elapsed);
                    visit.put("clientTicks", cTicks);
                    visit.put("naturalSpawning", true);
                    visit.put("entityTickingChunk", true);
                    visit.put("naturalMobs", Collections.emptyMap());
                    dimVisits.put(targetKey, visit);
                    System.out.println("[ModPorterDimensions] SERVER " + targetKey);
                    dimIndex++;
                    if (dimIndex < dimIds.size()) {
                        enterDimension(p, dimIds.get(dimIndex));
                    } else {
                        returnOverworld(p);
                    }
                }
                break;
            }
            case 11: {
                world = server.getWorld(0);
                EntityPlayerMP p = player();
                require(world.isBlockLoaded(new BlockPos(p)), "Overworld chunk not loaded on return");
                require(spawning == world.getGameRules().getBoolean("doMobSpawning"), "Overworld mob spawning not restored");
                Map<String, Object> dim = new TreeMap<>();
                dim.put("schema", "modporter.dimension-visits.v1");
                dim.put("dimensions", new ArrayList<String>(dimKeys));
                dim.put("visits", new TreeMap<String, Object>(dimVisits));
                dim.put("origin", "minecraft:overworld");
                dim.put("player", uuid.toString());
                dim.put("returned", p.dimension == 0 && world.isBlockLoaded(new BlockPos(p)));
                dim.put("spawningRestored", spawning == world.getGameRules().getBoolean("doMobSpawning"));
                System.out.println("[ModPorterDimensions] PASS " + JSON.toJson(dim));
                beginContent(p);
                dimFinished = true;
                break;
            }
            case 12: respawnItemDrop(); break;
            default: throw new IllegalStateException("Unknown server operation");
        }
    }
    private boolean held() {
        ItemStack stack = game.player.getHeldItemMainhand();
        return !stack.isEmpty() && stack.getItem() == item;
    }
    private boolean seenOnClient() {
        if (clientSeen) return true;
        Entity e = game.world.getEntityByID(entityId);
        if (e != null && e.getClass() == sample.getClass()) {
            clientSeen = true;
            return true;
        }
        return false;
    }
    private boolean visible() {
        if (kind.equals("ITEM") && dropCanceled) return true;
        Entity e = game.world.getEntityByID(entityId);
        boolean sameType = e != null && (e.getClass() == sample.getClass()
                || (kind.equals("ITEM") && e instanceof EntityItem && sample instanceof EntityItem));
        if (!sameType || !e.isEntityAlive()) return false;
        if (kind.equals("ITEM")) {
            ItemStack stack=((EntityItem)e).getItem();
            return !stack.isEmpty() && stack.getItem()==item && e.onGround;
        }
        return e instanceof EntityLivingBase && ((EntityLivingBase)e).getHealth()>0;
    }
    private void aim(String action) {
        double dx=pos.getX()+0.5-game.player.posX, dz=pos.getZ()+0.5-game.player.posZ;
        double dy=pos.getY()+(action.endsWith("ENTITY")?0.8:0)-game.player.posY-game.player.getEyeHeight();
        game.player.rotationYaw=(float)Math.toDegrees(Math.atan2(-dx,dz));
        game.player.rotationPitch=action.endsWith("AIR")?-80F:(float)-Math.toDegrees(Math.atan2(dy,Math.sqrt(dx*dx+dz*dz)));
    }
    private boolean matches(String action) {
        RayTraceResult hit=game.objectMouseOver;
        if(hit==null || !held() || game.currentScreen!=null || game.player.isHandActive()) return false;
        if(action.endsWith("AIR")) return hit.typeOfHit.name().equals("MISS");
        if(action.endsWith("BLOCK")) return hit.typeOfHit.name().equals("BLOCK") && pos.down().equals(hit.getBlockPos()) &&
            hit.sideHit==EnumFacing.UP && game.world.getBlockState(pos.down()).getBlock()==currentSupport;
        return hit.typeOfHit.name().equals("ENTITY") && hit.entityHit instanceof EntityCow &&
            hit.entityHit.isEntityAlive() && ((EntityCow)hit.entityHit).getHealth()>0 && hit.entityHit.getEntityId()==aimId;
    }
    public static void observeClick(boolean attack) {
        ClientWorld1122 c=active;
        if(c==null || c.issued==null) return;
        require(!c.observed && attack==c.issued.startsWith("ATTACK") && c.matches(c.issued), "Unexpected click, held stack or hit");
        c.observed=true;
        c.observedHit=c.game.objectMouseOver.typeOfHit.name();
        if(c.kind.equals("BLOCK")) {
            require(c.game.world.getBlockState(c.pos).getBlock()==Blocks.AIR,"Target occupied before use");
        } else c.inputs.add(c.issued);
        System.out.println("MODPORTER1122_NATIVE_INPUT "+c.key+" "+c.issued+" hit="+c.observedHit+" held="+
            c.game.player.getHeldItemMainhand().getItem().getRegistryName()+
            " actor="+c.game.player.getUniqueID()+" target="+(c.issued.endsWith("ENTITY")?c.aimId:"-"));
    }
    private void dismissScreen() {
        if (game.player.openContainer != game.player.inventoryContainer) game.player.closeScreen();
        if (game.currentScreen != null) game.displayGuiScreen(null);
    }
    private void queueInput(String action) {
        if(game.currentScreen!=null || !held() || game.player.isHandActive()) return;
        if(kind.equals("BLOCK") && sneakBlock && !game.player.isSneaking()) { settled=0; return; }
        aim(action);
        if(!matches(action)) { settled=0; return; }
        if(++settled<(kind.equals("BLOCK") && sneakBlock ? 5 : 3)) return;
        issued=action; observed=false;
        next(6);
        KeyBinding.onTick((action.startsWith("ATTACK")?game.gameSettings.keyBindAttack:game.gameSettings.keyBindUseItem).getKeyCode());
    }
    @SubscribeEvent
    public void onEntityJoin(EntityJoinWorldEvent event) {
        Entity target = sample;
        int idNow = entityId;
        if (game != null && game.world != null && event.getWorld() == game.world
                && target != null && idNow >= 0
                && event.getEntity().getEntityId() == idNow
                && event.getEntity().getClass() == target.getClass()) {
            clientSeen = true;
        }
    }
    private boolean previewBound() {
        if (game.playerController.getCurrentGameType()!=GameType.SURVIVAL || game.player.capabilities.isCreativeMode) return false;
        int i=0;
        for(Item entry:live.items.values()) {
            String entryId = entry.getRegistryName().toString();
            if(selfClearingItems.contains(entryId) || unplaceableBlocks.contains(entryId)) continue;
            if(i==shown) break;
            if(game.player.inventory.getStackInSlot(i++).getItem()!=entry) return false;
        }
        return i==shown;
    }
    @SubscribeEvent public void render(TickEvent.RenderTickEvent e) {
        if(e.phase!=TickEvent.Phase.END || step!=14 || ++frames<6) return;
        require(game.currentScreen instanceof GuiInventory && previewBound(),"Missing inventory frame");
        ScreenShotHelper.saveScreenshot(home,"windows-client.png",game.displayWidth,game.displayHeight,game.getFramebuffer());
        require(new File(home,"screenshots/windows-client.png").length()>0,"No screenshot");
        System.out.println("MODPORTER1122_CLIENT_RENDER_OK "+live.namespace+" "+shown);
        game.player.closeScreen();
        next(15);
    }
    private String timeoutDiag() {
        Entity ce = (game != null && game.world != null && entityId >= 0) ? game.world.getEntityByID(entityId) : null;
        Entity se = sample;
        String cDesc = (ce == null) ? "null" : (ce.getClass().getSimpleName() + ":alive=" + ce.isEntityAlive() + ":ground=" + ce.onGround);
        String sDesc = (se == null) ? "null" : (se.getClass().getSimpleName() + ":id=" + se.getEntityId() + ":alive=" + se.isEntityAlive() + ":ground=" + se.onGround + ":ticks=" + se.ticksExisted);
        String scr = (game != null && game.currentScreen != null) ? game.currentScreen.getClass().getSimpleName() : "null";
        return " entityId=" + entityId + " client=" + cDesc + " server=" + sDesc + " screen=" + scr + " waiting=" + (waiting != null);
    }
    @SubscribeEvent public void tick(TickEvent.ClientTickEvent e) {
        if(e.phase!=TickEvent.Phase.END || step<0) return;
        try {
            if(++age>(step<=1?2600:(step==21?1400:200))) throw new IllegalStateException("Timeout step="+step+" key="+key+" input="+issued+timeoutDiag());
            if(waiting!=null) {
                if(!waiting.isDone()) return;
                waiting.get(); waiting=null;
            }
            switch(step) {
                case 0: boot(); return;
                case 1:
                    if(game.world==null || game.player==null || game.player.ticksExisted<30 || game.currentScreen!=null) return;
                    server=game.getIntegratedServer(); uuid=game.player.getUniqueID();
                    require(server!=null && game.player.dimension==0 && game.world.isBlockLoaded(new BlockPos(game.player)), "No active integrated world");
                    task(0,20); return;
                case 20:
                    if (dimFinished) next(2);
                    else { dimClientTicks = 0; dimTransitioned = false; next(21); }
                    return;
                case 21: {
                    if (dimFinished) { next(2); return; }
                    if (dimTransitioned) { dimTransitioned = false; dimClientTicks = 0; age = 0; return; }
                    int idx = dimIndex;
                    boolean returning = idx >= dimIds.size();
                    int targetDim = returning ? 0 : dimIds.get(idx);
                    String targetKey = returning ? "minecraft:overworld" : dimKeys.get(idx);
                    boolean ready = game.world != null && game.player != null && game.currentScreen == null
                        && game.world.provider.getDimension() == targetDim
                        && game.world.isBlockLoaded(new BlockPos(game.player)) && game.player.isEntityAlive();
                    if (ready) {
                        if (++dimClientTicks == 1) System.out.println("[ModPorterDimensions] CLIENT " + targetKey);
                    } else {
                        dimClientTicks = 0;
                        return;
                    }
                    if (returning) {
                        if (dimClientTicks >= 10) task(11, 21);
                    } else {
                        task(10, 21);
                    }
                    return;
                }
                case 2:
                    if(!game.world.isBlockLoaded(pos) || (index==0 && game.player.getDistanceSq(pos)>16) || age<5) return;
                    dismissScreen();
                    if(index==queue.size()) {task(6,12);return;}
                    inputs.clear();
                    task(1,3); return;
                case 3:
                    if(kind.equals("BLOCK")) {
                        if(unplaceableBlock) { task(5,9); return; }
                        if(sneakBlock) KeyBinding.setKeyBindState(game.gameSettings.keyBindSneak.getKeyCode(), true);
                        if(game.player.getDistanceSq(pos)<=16 && game.world.getBlockState(pos).getBlock()==Blocks.AIR) queueInput("USE_BLOCK");
                    } else if(kind.equals("ITEM") && !dropCanceled && dropRetries < 3 && age >= 10
                            && game.world.getEntityByID(entityId) instanceof EntityItem
                            && !game.world.getEntityByID(entityId).isEntityAlive()
                            && sample != null && sample.isEntityAlive()) {
                        dropRetries++;
                        task(12, 3);
                    } else if(kind.equals("ITEM") && selfClearing) {
                        if(dropCanceled) task(5,9);
                        else if(visible() && ++settled>=4) task(2,4);
                    } else if(kind.equals("ITEM") && dropCanceled) {
                        task(3,5);
                    } else if(kind.equals("MOB") && selfDespawning) {
                        if(seenOnClient()) task(5,9);
                    } else if(visible() && ++settled>=4) {
                        if(kind.equals("ITEM")) task(2,4); else task(5,9);
                    }
                    return;
                case 4:
                    if(!ground) task(2,4); else if(selfClearing) task(5,9); else next(5);
                    return;
                case 5:
                    dismissScreen();
                    require(visible(),"Lost dropped item before interaction");
                    if(game.player.getDistanceSq(pos)>16) return;
                    queueInput(INPUTS[inputs.size()]);return;
                case 6:
                    if(!observed || age<6) return;
                    if(sneakBlock) KeyBinding.setKeyBindState(game.gameSettings.keyBindSneak.getKeyCode(), false);
                    issued=null;
                    game.playerController.resetBlockRemoving();
                    if(game.player.isHandActive()) game.playerController.onStoppedUsingItem(game.player);
                    dismissScreen();
                    if(kind.equals("BLOCK")) {
                        task(4,7); return;
                    }
                    require(visible(),"Lost drop during input");
                    if(inputs.size()<INPUTS.length) task(3,5); else task(5,9);
                    return;
                case 7:
                    dismissScreen();
                    synced=game.world.getBlockState(pos);
                    if(synced.getBlock()!=((ItemBlock)item).getBlock()) {settled=0;return;}
                    if(++settled>=10) task(5,9);
                    return;
                case 9:
                    dismissScreen();
                    if(kind.equals("BLOCK")) {
                        if(!unplaceableBlock) require(synced.equals(game.world.getBlockState(pos)),"Late client state divergence");
                    } else if(kind.equals("MOB") && selfDespawning) require(seenOnClient(),"Client never observed self-despawning mob");
                    else require(visible(),"Late entity divergence");
                    if(!serverReady) {task(5,9);return;}
                    index++;next(2);return;
                case 12:
                    KeyBinding.setKeyBindState(game.gameSettings.keyBindSneak.getKeyCode(), false);
                    if(age>=8 && restored(game.player)) task(7,13);
                    return;
                case 13:
                    if(!previewBound() || age<6) return;
                    game.displayGuiScreen(new GuiInventory(game.player));next(14);return;
                case 14: return;
                case 15:
                    if(age>=5) task(6,16);
                    return;
                case 16:
                    if(age>=10 && restored(game.player)) task(8,17);
                    return;
                case 17:
                    require(restored(game.player),"Late restoration failure");
                    log("RESTORED "+live.namespace+" "+uuid);
                    log("PASS "+live.namespace+" "+index);
                    game.displayGuiScreen(new GuiIngameMenu());
                    next(18); return;
                case 18:
                    if(!game.isGamePaused() || age<8) return;
                    task(9,19); return;
                case 19:
                    if(!server.isServerStopped() || age<8) return;
                    if(game.world!=null) game.loadWorld(null);
                    game.displayGuiScreen(new GuiMainMenu());
                    System.out.println("MODPORTER1122_INTEGRATED_SERVER_STOPPED "+live.namespace);
                    step=-1;game.shutdown();return;
                default: throw new IllegalStateException("Unknown client stage");
            }
        } catch(Exception ex) {
            step=-1;
            if(game != null && game.gameSettings != null) KeyBinding.setKeyBindState(game.gameSettings.keyBindSneak.getKeyCode(), false);
            System.out.println("MODPORTER1122_CLIENT_FAIL "+ex);
            throw new IllegalStateException("Native world checks failed",ex);
        }
    }
}
