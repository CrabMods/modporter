package com.modporter.validation.legacy;

import com.google.common.collect.ListMultimap;
import com.google.gson.Gson;
import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Future;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.*;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.*;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.*;
import net.minecraft.world.*;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.*;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.registry.EntityRegistry;
import net.minecraftforge.fml.common.registry.EntityRegistry.EntityRegistration;
import net.minecraftforge.fml.relauncher.ReflectionHelper;

/** Native world-content probe for an isolated, disposable Forge 1.8.9 client and integrated server.
 * The test mod is independent of the converted project's classes and never ships in its JAR. */
@Mod(modid="modporterworld189", name="ModPorter 1.8.9 world checks", version="1", clientSideOnly=true, acceptableRemoteVersions="*")
public final class LegacyWorldGate189 {
    private static final Gson JSON = new Gson();
    private static final String TARGET = System.getProperty("modporter.probe.target");
    private static final String NS = TARGET.toLowerCase(Locale.ROOT);
    private static final String[] INPUTS = {"ATTACK_AIR","ATTACK_BLOCK","ATTACK_ENTITY","USE_AIR","USE_ENTITY","USE_BLOCK"};
    private static LegacyWorldGate189 active;
    private final Map<String,List<String>> inventory = new LinkedHashMap<>();
    private final Map<String,Item> items = new TreeMap<>();
    private final Map<String,Class<? extends Entity>> mobs = new TreeMap<>();
    private final List<String> queue = new ArrayList<>();
    private final List<String> actions = new ArrayList<>();
    private final List<ItemStack> saved = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();
    private final Set<UUID> original = new HashSet<>();
    private Minecraft mc;
    private IntegratedServer server;
    private UUID playerId;
    private WorldServer world;
    private BlockPos target;
    private double x,y,z;
    private float yaw,pitch;
    private int selected,step,age,index,visible,frames,serverTicks;
    private boolean flying,spawn,observed,groundReady;
    private String key,kind,id,issued;
    private Item item;
    private Entity sample,aimEntity;
    private boolean clientPlacement, placementClick;
    private IBlockState placed;
    private volatile IBlockState followup;
    private boolean sawPlacement;
    private int followupTick;
    private String followupTile;
    private IBlockState clientFollowup;
    private net.minecraft.tileentity.TileEntity placingTile;

    @SubscribeEvent(priority=net.minecraftforge.fml.common.eventhandler.EventPriority.LOWEST)
    public void placedByAutomation(net.minecraftforge.event.world.BlockEvent.PlaceEvent event) {
        if (world==null || event.world!=world || !event.pos.equals(target) || placed==null ||
            !"BLOCK".equals(kind) || !(event.player instanceof net.minecraftforge.common.util.FakePlayer)) return;
        if (placingTile==null || world.getTileEntity(target)!=placingTile || !world.getBlockState(target).equals(placed) ||
            !placed.getBlock().isReplaceable(world,target)) return;
        IBlockState after=event.blockSnapshot.getReplacedBlock();
        check(after!=null && after.getBlock()!=Blocks.air && after.getBlock()!=placed.getBlock() && followup==null,
            "Ambiguous automated placement "+key);
        followupTick=server.getTickCounter();
        followup=after;
    }
    private BlockPos replacement;
    private IBlockState replacementState;
    private ItemStack replacedStack;
    private final List<BlockPos> retiredReplacements=new ArrayList<>();
    private boolean replacementConfirmed, replacementReady;

    private boolean storesOriginal(BlockPos pos) {
        net.minecraft.tileentity.TileEntity tile=world.getTileEntity(pos);
        if(tile==null) return false;
        try {
            for(Class<?> c=tile.getClass();c!=net.minecraft.tileentity.TileEntity.class && c!=null;c=c.getSuperclass()) {
                for(java.lang.reflect.Field f:c.getDeclaredFields()) {
                    if(java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType()!=ItemStack.class) continue;
                    f.setAccessible(true);
                    if(f.get(tile)==replacedStack) return true;
                }
            }
            return false;
        } catch(ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
    }
    private void findReplacement() {
        BlockPos origin=new BlockPos(sample);
        for(BlockPos pos:BlockPos.getAllInBox(origin.add(-16,-12,-16),origin.add(16,12,16))) {
            // The fixture is above the flat world. A reference to this exact drop stack is
            // required. Arbitrary item cancellation or an unrelated placed block cannot pass.
            if(!world.isBlockLoaded(pos) || world.isAirBlock(pos) || !storesOriginal(pos)) continue;
            check(replacement==null,"Multiple candidate replacements "+id);
            replacement=pos;
            replacementState=world.getBlockState(pos);
        }
        check(replacement!=null,"Drop canceled without observable replacement "+id);
        confirmReplacement();
    }
    private void confirmReplacement() {
        check(!world.loadedEntityList.contains(sample) && world.getEntityByID(sample.getEntityId())==null &&
            world.getBlockState(replacement).equals(replacementState) && storesOriginal(replacement) &&
            replacedStack.getItem()==item && replacedStack.stackSize>0,"Lost replacement for "+id);
    }
    private Future<?> pending;
    private ModContainer owner;
    private static void check(boolean ok, String why) {
        if (!ok) throw new IllegalStateException(why);
    }
    private static void content(String s) { System.out.println("[ModPorterContent] " + s); }
    private static void dimension(String s) { System.out.println("[ModPorterDimensions] " + s); }
    @Mod.EventHandler public void initialize(FMLInitializationEvent event) {
        active = this;
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this);
    }
    private void advance(int n) { step=n; age=0; visible=0; }
    private void onServer(Runnable task,int next) {
        check(pending==null, "Concurrent world checks");
        pending=server.addScheduledTask(task);
        advance(next);
    }
    private EntityPlayerMP player() {
        EntityPlayerMP p=server.getConfigurationManager().getPlayerByUUID(playerId);
        check(p!=null && p.isEntityAlive() && p.worldObj==world && p.capabilities.isCreativeMode, "Missing creative overworld player");
        return p;
    }
    private void boot() throws Exception {
        mc=Minecraft.getMinecraft();
        mc.gameSettings.pauseOnLostFocus=false;
        mc.gameSettings.renderDistanceChunks=4;
        owner=Loader.instance().getIndexedModList().get(TARGET);
        check(owner!=null,"Missing target "+TARGET);
        StringBuilder hash=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(owner.getSource().toPath())))
            hash.append(String.format(Locale.ROOT,"%02x",b&255));
        check(hash.toString().equalsIgnoreCase(System.getProperty("modporter.probe.sha256")),"Mismatched candidate");
        System.out.println("MODPORTER189_CLIENT_TARGET_OK "+TARGET+" "+hash);
        WorldSettings settings=new WorldSettings(189L,WorldSettings.GameType.CREATIVE,false,false,WorldType.FLAT);
        advance(1);
        mc.launchIntegratedServer("modporter-win-189","ModPorter 1.8.9",settings);
    }
    private static String identity(String path) {
        return identity(NS, path);
    }
    private static String identity(String namespace, String path) {
        check(namespace.matches("[a-z0-9_.-]+") && !path.isEmpty(), "Invalid registry key");
        // Old Forge admits punctuation excluded by modern resource IDs. Encode it only
        // in the report. Native registry entries, save keys and item instances are untouched.
        String key=path.toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z0-9_./-]+") || key.startsWith("legacyhex_")) {
            StringBuilder escaped=new StringBuilder("legacyhex_");
            for (byte part:path.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                escaped.append(String.format(Locale.ROOT,"%02x",part&255));
            key=escaped.toString();
        }
        return namespace+":"+key;
    }
    private static String identity(ResourceLocation location) {
        return identity(location.getResourceDomain().toLowerCase(Locale.ROOT), location.getResourcePath());
    }
    @SuppressWarnings("unchecked")
    private void begin() {
        world=server.worldServerForDimension(0);
        EntityPlayerMP p=player();
        check(world.provider.getDimensionId()==0 && world.isBlockLoaded(new BlockPos(p)), "Overworld not loaded");
        SortedSet<Integer> dimensions=new TreeSet<>(Arrays.asList(DimensionManager.getStaticDimensionIDs()));
        dimensions.addAll(Arrays.asList(DimensionManager.getIDs()));
        dimensions.removeAll(Arrays.asList(-1,0,1));
        check(dimensions.isEmpty(), "Unvisited non-vanilla dimension IDs "+dimensions);
        spawn=world.getGameRules().getBoolean("doMobSpawning");
        dimension("BEGIN "+JSON.toJson(dimensions));
        for(String family:Arrays.asList("BLOCK","ITEM","MOB")) inventory.put(family,new ArrayList<>());
        for(ResourceLocation resource:Item.itemRegistry.getKeys()) {
            if(!NS.equalsIgnoreCase(resource.getResourceDomain())) continue;
            Item i=Item.itemRegistry.getObject(resource);
            String name=identity(resource.getResourcePath());
            check(i!=null && items.put(name,i)==null, "Ambiguous item "+resource);
            inventory.get(i instanceof ItemBlock?"BLOCK":"ITEM").add(name);
        }
        ListMultimap<ModContainer,EntityRegistration> registry=ReflectionHelper.getPrivateValue(
            EntityRegistry.class,EntityRegistry.instance(),"entityRegistrations");
        for(EntityRegistration r:registry.get(owner)) {
            if(!EntityLivingBase.class.isAssignableFrom(r.getEntityClass())) continue;
            String name=identity(r.getEntityName());
            check(mobs.put(name,r.getEntityClass())==null,"Duplicate living registration "+name);
        }
        for(Map.Entry<String,Class<? extends Entity>> entry:EntityList.stringToClassMapping.entrySet()) {
            String name=entry.getKey().toLowerCase(Locale.ROOT);
            if(!EntityLivingBase.class.isAssignableFrom(entry.getValue()) || mobs.containsValue(entry.getValue())) continue;
            if(name.startsWith(NS+":")||name.startsWith(NS+".")) {
                check(mobs.put(identity(name.substring(NS.length()+1)),entry.getValue())==null,"Duplicate global creature "+name);
            }
        }
        inventory.get("MOB").addAll(mobs.keySet());
        for(String family:inventory.keySet()) {
            Collections.sort(inventory.get(family));
            for(String name:inventory.get(family)) queue.add(family+"/"+name);
        }
        x=p.posX; y=p.posY; z=p.posZ; yaw=p.rotationYaw; pitch=p.rotationPitch;
        selected=p.inventory.currentItem; flying=p.capabilities.isFlying;
        for(int i=0;i<p.inventory.getSizeInventory();i++) saved.add(ItemStack.copyItemStack(p.inventory.getStackInSlot(i)));
        for(Object obj:world.loadedEntityList) original.add(((Entity)obj).getUniqueID());
        target=new BlockPos(p).up(18);
        for(BlockPos pos:area()) check(world.isAirBlock(pos)&&world.getTileEntity(pos)==null,"Not an empty test site "+pos);
    }
    private Iterable<BlockPos> area() { return BlockPos.getAllInBox(target.add(-3,-1,-4),target.add(3,4,3)); }
    private void confirmDimensions() {
        EntityPlayerMP p=player();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("schema","modporter.dimension-visits.v1");
        result.put("dimensions",Collections.emptyList());
        result.put("visits",Collections.emptyMap());
        result.put("origin","minecraft:overworld");
        result.put("player",p.getUniqueID().toString());
        result.put("returned",p.dimension==0 && world.isBlockLoaded(new BlockPos(p)));
        result.put("spawningRestored",spawn==world.getGameRules().getBoolean("doMobSpawning"));
        dimension("PASS "+JSON.toJson(result));
        content("BEGIN "+NS+" "+JSON.toJson(inventory));
        reset(null,true);
        p.inventory.clear();
        p.inventoryContainer.detectAndSendChanges();
        p.setPositionAndUpdate(target.getX()+0.5,target.getY(),target.getZ()-2.5);
    }
    private void reset(Entity keep,boolean floor) {
        for(Object obj:new ArrayList<>(world.loadedEntityList)) {
            Entity entity=(Entity)obj;
            if(entity==keep || entity instanceof net.minecraft.entity.player.EntityPlayer ||
                    original.contains(entity.getUniqueID())) continue;
            if(entity.getDistanceSq(target)<100) entity.setDead();
        }
        for(BlockPos pos:area()) {
            if(keep!=null && pos.equals(replacement)) continue;
            IBlockState required=(floor && pos.getY()==target.getY()-1?Blocks.stone:Blocks.air).getDefaultState();
            if(world.getBlockState(pos)!=required) world.setBlockState(pos,required,2);
        }
    }
    private void equip(EntityPlayerMP p) {
        if (p.openContainer!=p.inventoryContainer) p.closeScreen();
        p.stopUsingItem();
        p.inventory.setInventorySlotContents(p.inventory.currentItem,new ItemStack(item));
        p.inventoryContainer.detectAndSendChanges();
    }
    private boolean useOn(EntityPlayerMP p,BlockPos support,EnumFacing face) {
        equip(p);
        p.theItemInWorldManager.activateBlockOrUseItem(p,world,p.getHeldItem(),support,face,
            0.5F+0.5F*face.getFrontOffsetX(),0.5F+0.5F*face.getFrontOffsetY(),0.5F+0.5F*face.getFrontOffsetZ());
        placed=world.getBlockState(target);
        Block block=placed.getBlock();
        return block!=Blocks.air && (block==((ItemBlock)item).getBlock() || Item.getItemFromBlock(block)==item);
    }
    private void place(EntityPlayerMP p) {
        for(Block support:new Block[]{Blocks.stone,Blocks.dirt,Blocks.grass,Blocks.farmland,Blocks.sand,Blocks.soul_sand,Blocks.end_stone,Blocks.water}) {
            world.setBlockState(target.down(),support.getDefaultState(),2);
            if(useOn(p,target.down(),EnumFacing.UP)) return;
        }
        world.setBlockState(target.down(),Blocks.stone.getDefaultState(),2);
        world.setBlockState(target,Blocks.water.getDefaultState(),2);
        world.setBlockState(target.up(),Blocks.water.getDefaultState(),2);
        if(useOn(p,target.down(),EnumFacing.UP)) return;
        world.setBlockToAir(target);
        world.setBlockToAir(target.up());
        for(EnumFacing side:new EnumFacing[]{EnumFacing.NORTH,EnumFacing.DOWN}) {
            BlockPos support=target.offset(side.getOpposite());
            world.setBlockState(support,Blocks.stone.getDefaultState(),2);
            if(useOn(p,support,side)) return;
            world.setBlockToAir(support);
        }
        // Items which require an actual client ray trace or a client-originated network
        // message may decline ItemInWorldManager.useOn. Try a genuine use key over still water.
        reset(null,true);
        for(int i=-1;i<=1;i++) for(int k=-1;k<=1;k++)
            world.setBlockState(target.add(i,-1,k),Blocks.water.getDefaultState(),2);
        equip(p);
        placed=null;
        clientPlacement=true;
    }
    private void prepare() {
        EntityPlayerMP p=player();
        reset(null,true);
        key=queue.get(index);
        String[] parts=key.split("/",2);
        kind=parts[0]; id=parts[1]; item=items.get(id);
        sample=null; aimEntity=null; placed=null; clientPlacement=false; placementClick=false;
        serverTicks=server.getTickCounter();
        replacement=null; replacementState=null; replacedStack=null; replacementConfirmed=false; replacementReady=false;
        content("CHECK "+kind+" "+id);
        followup=null; followupTile=null; clientFollowup=null; sawPlacement=false; placingTile=null;
        if(kind.equals("BLOCK")) { place(p); placingTile=world.getTileEntity(target); return; }
        if(kind.equals("ITEM")) {
            equip(p);
            EntityItem drop=new EntityItem(world,target.getX()+2.5,target.getY()+0.4,target.getZ()+0.5,new ItemStack(item));
            drop.motionX=drop.motionY=drop.motionZ=0;
            drop.setInfinitePickupDelay();
            sample=drop;
            replacedStack=drop.getEntityItem();
        } else {
            try { sample=mobs.get(id).getConstructor(World.class).newInstance(world); }
            catch(ReflectiveOperationException e) {throw new IllegalStateException("Creature construction "+id,e);}
            sample.setPosition(target.getX()+0.5,target.getY(),target.getZ()+0.5);
        }
        if(!world.spawnEntityInWorld(sample)) {
            check(kind.equals("ITEM"),"Cannot spawn "+key);
            findReplacement();
        }
    }
    private boolean hand() {
        ItemStack held=mc.thePlayer.getHeldItem();
        return held!=null && held.getItem()==item && held.stackSize>0;
    }
    private boolean visible() {
        if(!mc.theWorld.isBlockLoaded(target)) return false;
        if(kind.equals("BLOCK")) {
            IBlockState actual=mc.theWorld.getBlockState(target);
            if (placed!=null && actual.equals(placed)) sawPlacement=true;
            if (age==2 || age==15) System.out.println("MODPORTER189_PLACE_VIEW "+key+" placed="+placed+
                    " client="+actual+" observed="+sawPlacement+" followup="+followup);
            if (followup==null) return placed!=null && actual.equals(placed);
            // Placement events describe the proposed state. The block may then derive
            // connection properties. Require the final, synchronized state independently.
            if (!sawPlacement || actual.getBlock()!=followup.getBlock() ||
                actual.getBlock().getMetaFromState(actual)!=followup.getBlock().getMetaFromState(followup)) return false;
            clientFollowup=actual;
            net.minecraft.tileentity.TileEntity current=mc.theWorld.getTileEntity(target);
            if (current==null || current.isInvalid()) return false;
            followupTile=current.getClass().getName();
            return true;
        }
        if(replacement!=null) {
            replacementConfirmed=mc.theWorld.isBlockLoaded(replacement) &&
                mc.theWorld.getBlockState(replacement).equals(replacementState) && hand();
            return replacementConfirmed;
        }
        Entity entity=mc.theWorld.getEntityByID(sample.getEntityId());
        if(entity==null || !entity.isEntityAlive() || entity.getClass()!=sample.getClass()) return false;
        if(kind.equals("ITEM")) return ((EntityItem)entity).getEntityItem().getItem()==item && hand();
        return entity instanceof EntityLivingBase && ((EntityLivingBase)entity).getHealth()>0;
    }
    private void awaitGround() {
        if(replacement!=null) {
            confirmReplacement();
            groundReady=false;
            if(server.getTickCounter()-serverTicks>=10) { targetInput(); replacementReady=true; }
            return;
        }
        check(sample instanceof EntityItem && sample.isEntityAlive() &&
            world.getEntityByID(sample.getEntityId())==sample && ((EntityItem)sample).getEntityItem().getItem()==item,
            "Lost dropped stack before landing "+key);
        int elapsed=server.getTickCounter()-serverTicks;
        check(elapsed<=100, "Drop never settled on server for "+key);
        groundReady=sample.onGround && sample.ticksExisted>0;
        if(groundReady) targetInput();
    }
    private void verifyGround() {
        if(replacement!=null) {confirmReplacement(); return;}
        check(sample instanceof EntityItem && sample.onGround && sample.isEntityAlive() &&
            world.getEntityByID(sample.getEntityId())==sample && ((EntityItem)sample).getEntityItem().getItem()==item,
            "Ground item not present "+key);
    }
    private void targetInput() {
        EntityPlayerMP p=player();
        verifyGround();
        reset(sample,true);
        // The client may predict a break that the server declined (e.g. no energy).
        // Resend the authoritative support even when the server still has the same block.
        world.markBlockForUpdate(target.down());
        equip(p);
        aimEntity=null;
        if(INPUTS[actions.size()].endsWith("ENTITY")) {
            EntityCow cow=new EntityCow(world);
            cow.setNoAI(true);
            cow.setPosition(target.getX()+0.5,target.getY(),target.getZ()+0.5);
            check(world.spawnEntityInWorld(cow),"Cannot spawn interaction target");
            aimEntity=cow;
        }
    }
    private boolean matches(String action) {
        MovingObjectPosition hit=mc.objectMouseOver;
        if(hit==null || !hand()) return false;
        if(action.endsWith("AIR")) return hit.typeOfHit==MovingObjectPosition.MovingObjectType.MISS;
        if(action.endsWith("BLOCK")) return hit.typeOfHit==MovingObjectPosition.MovingObjectType.BLOCK &&
            hit.getBlockPos().equals(target.down()) && hit.sideHit==EnumFacing.UP;
        return hit.typeOfHit==MovingObjectPosition.MovingObjectType.ENTITY && hit.entityHit instanceof EntityCow &&
            hit.entityHit.isEntityAlive() && hit.entityHit.getEntityId()==aimEntity.getEntityId();
    }
    private void aim(String input) {
        double dx=target.getX()+0.5-mc.thePlayer.posX, dz=target.getZ()+0.5-mc.thePlayer.posZ;
        double dy=target.getY()+(input.endsWith("ENTITY")?0.8:0)-mc.thePlayer.posY-mc.thePlayer.getEyeHeight();
        mc.thePlayer.rotationYaw=(float)Math.toDegrees(Math.atan2(-dx,dz));
        mc.thePlayer.rotationPitch=input.endsWith("AIR")?-80F:(float)-Math.toDegrees(Math.atan2(dy,Math.sqrt(dx*dx+dz*dz)));
    }
    public static void observeClick(boolean attack) {
        LegacyWorldGate189 a=active;
        if(a!=null && a.step==17 && a.clientPlacement && !attack && a.hand() && a.mc.currentScreen==null) {
            a.placementClick=true;
            System.out.println("MODPORTER189_NATIVE_PLACEMENT_KEY "+a.key);
        }
        if(a==null || a.issued==null || a.observed || attack!=a.issued.startsWith("ATTACK")) return;
        if(a.mc.currentScreen!=null || !a.matches(a.issued)) return;
        a.observed=true;
        a.actions.add(a.issued);
        System.out.println("MODPORTER189_NATIVE_INPUT "+a.key+" "+a.issued+" hit="+a.mc.objectMouseOver.typeOfHit);
    }
    private void finishOne() {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("clientLoaded",true);
        if(kind.equals("BLOCK")) {
            check(sawPlacement,"Initial placement was never seen on the client "+key);
            if (followup==null) {
                check(world.getBlockState(target).equals(placed),"Server placement changed "+key);
            } else {
                net.minecraft.tileentity.TileEntity current=world.getTileEntity(target);
                int ticks=server.getTickCounter()-followupTick;
                check(ticks>0 && world.getBlockState(target).equals(clientFollowup) && current!=null &&
                    current!=placingTile && !current.isInvalid() && current.getClass().getName().equals(followupTile),
                    "Automated placement did not persist on both peers "+key);
                ResourceLocation next=Block.blockRegistry.getNameForObject(followup.getBlock());
                Map<String,Object> detail=new LinkedHashMap<>();
                detail.put("initialClientLoaded",true);
                detail.put("serverPlaceEvent",true);
                detail.put("serverTicks",ticks);
                detail.put("block",next.toString());
                detail.put("syncedState",clientFollowup.toString());
                detail.put("syncedTile",followupTile);
                result.put("automatedPlacement",detail);
                System.out.println("MODPORTER189_AUTOMATED_PLACEMENT "+key+" "+JSON.toJson(detail));
            }
            result.put("placed",identity(Block.blockRegistry.getNameForObject(placed.getBlock())));
        } else {
            if(replacement==null) check(sample.isEntityAlive() && world.getEntityByID(sample.getEntityId())==sample,"Lost "+key);
            else confirmReplacement();
            int ticks=server.getTickCounter()-serverTicks;
            check(ticks>0 && (replacement!=null || sample.ticksExisted>0),"No server ticks "+key);
            result.put("serverTicks",ticks);
            result.put("uuid",sample.getUniqueID().toString());
            if(replacement==null) result.put("networkId",sample.getEntityId());
            if(kind.equals("ITEM")) {
                verifyGround();
                check(actions.equals(Arrays.asList(INPUTS)),"Incomplete inputs "+key);
                result.put("held",true);
                result.put("onGround",replacement==null && sample.onGround);
                if(replacement!=null) {
                    check(replacementConfirmed,"Replacement was not confirmed on the client");
                    Map<String,Object> detail=new LinkedHashMap<>();
                    detail.put("item",id);
                    detail.put("block",identity(Block.blockRegistry.getNameForObject(replacementState.getBlock())));
                    detail.put("position",new int[]{replacement.getX(),replacement.getY(),replacement.getZ()});
                    detail.put("dropCancelled",true);
                    detail.put("storedStack",true);
                    detail.put("clientLoaded",replacementConfirmed);
                    result.put("replacement",detail);
                    retiredReplacements.add(replacement);
                    world.removeTileEntity(replacement);
                    world.setBlockToAir(replacement);
                }
                result.put("inputs",new ArrayList<>(actions));
            }
        }
        content("OK "+key+" "+JSON.toJson(result));
    }
    private void restore() {
        EntityPlayerMP p=player();
        p.setPositionAndUpdate(x,y,z);
        p.playerNetServerHandler.setPlayerLocation(x,y,z,yaw,pitch);
        p.capabilities.isFlying=flying;
        p.sendPlayerAbilities();
        if(p.openContainer!=p.inventoryContainer) p.closeScreen();
        p.stopUsingItem();
        p.inventory.currentItem=selected;
        p.inventory.clear();
        for(int i=0;i<saved.size();i++) p.inventory.setInventorySlotContents(i,ItemStack.copyItemStack(saved.get(i)));
        p.inventoryContainer.detectAndSendChanges();
        reset(null,false);
    }
    private boolean restored(net.minecraft.entity.player.EntityPlayer p) {
        if (p.inventory.currentItem!=selected || p.capabilities.isFlying!=flying || p.getDistanceSq(x,y,z)>1) return false;
        for(int i=0;i<saved.size();i++) if (!ItemStack.areItemStacksEqual(saved.get(i),p.inventory.getStackInSlot(i))) return false;
        for(BlockPos pos:retiredReplacements) if(!p.worldObj.isAirBlock(pos) || p.worldObj.getTileEntity(pos)!=null) return false;
        for(BlockPos pos:area()) if(!p.worldObj.isAirBlock(pos) || p.worldObj.getTileEntity(pos)!=null) return false;
        return true;
    }
    @SubscribeEvent public void tick(TickEvent.ClientTickEvent e) {
        if(e.phase!=TickEvent.Phase.END || step<0) return;
        try {
            if(++age>2600 || (step>2 && age>150))
                throw new IllegalStateException("Timeout step="+step+" subject="+key+" input="+issued+" pos="+target+
                    " hit="+mc.objectMouseOver+" screen="+mc.currentScreen);
            if(pending!=null) {
                if(!pending.isDone()) return;
                pending.get();
                pending=null;
            }
            switch(step) {
                case 0: boot(); return;
                case 1:
                    if(mc.theWorld==null || mc.thePlayer==null || mc.thePlayer.ticksExisted<30) return;
                    server=mc.getIntegratedServer();
                    playerId=mc.thePlayer.getUniqueID();
                    check(mc.thePlayer.dimension==0 && mc.theWorld.isBlockLoaded(new BlockPos(mc.thePlayer)), "No active client overworld");
                    onServer(this::begin,2);return;
                case 2:
                    check(mc.thePlayer.dimension==0 && mc.theWorld.isBlockLoaded(new BlockPos(mc.thePlayer)), "Overworld lost");
                    System.out.println("MODPORTER189_CLIENT_WORLD_READY "+TARGET+" "+items.keySet());
                    onServer(this::confirmDimensions,3);return;
                case 3:
                    if(mc.thePlayer.getDistanceSq(target)>16 || !mc.theWorld.isBlockLoaded(target) || age<4) return;
                    actions.clear();
                    if(index==queue.size()) {onServer(this::restore,8);return;}
                    onServer(this::prepare,4);return;
                case 4:
                    if(clientPlacement && placed==null) {
                        if(!hand() || mc.theWorld.getBlockState(target.down()).getBlock()!=Blocks.water) return;
                        aim("USE_BLOCK");
                        if(age<8) return;
                        advance(17);
                        KeyBinding.onTick(mc.gameSettings.keyBindUseItem.getKeyCode());
                        return;
                    }
                    if(!visible()) {visible=0;return;}
                    if(++visible<8) return;
                    if(kind.equals("ITEM")) {onServer(this::awaitGround,16);return;}
                    onServer(this::finishOne,7);return;
                case 17:
                    if(!placementClick || age<8) return;
                    onServer(() -> {
                        placed=world.getBlockState(target);
                        Block block=placed.getBlock();
                        check(block!=Blocks.air && (block==((ItemBlock)item).getBlock() || Item.getItemFromBlock(block)==item),
                            "Native client placement rejected "+key);
                    },4);
                    return;
                case 16:
                    if(!groundReady && replacement==null) {onServer(this::awaitGround,16);return;}
                    if(replacement!=null && !replacementReady) {
                        onServer(this::awaitGround,16);return;
                    }
                    advance(5);
                    return;
                case 5:
                    if(mc.currentScreen!=null) {mc.displayGuiScreen(null);return;}
                    if(!hand() || mc.thePlayer.isUsingItem()) return;
                    String input=INPUTS[actions.size()];
                    if (input.endsWith("BLOCK") && mc.theWorld.getBlockState(target.down()).getBlock()!=Blocks.stone) return;
                    aim(input);
                    if(++visible<3 || !matches(input)) return;
                    observed=false;
                    issued=input;
                    advance(6);
                    KeyBinding.onTick((input.startsWith("ATTACK")?mc.gameSettings.keyBindAttack:mc.gameSettings.keyBindUseItem).getKeyCode());
                    return;
                case 6:
                    if(!observed || age<5) return;
                    if(replacement!=null) check(mc.theWorld.getBlockState(replacement).equals(replacementState),
                        "Client lost replacement "+id);
                    issued=null;
                    mc.playerController.resetBlockRemoving();
                    if(mc.thePlayer.isUsingItem()) mc.playerController.onStoppedUsingItem(mc.thePlayer);
                    if(mc.thePlayer.openContainer!=mc.thePlayer.inventoryContainer) mc.thePlayer.closeScreen();
                    if(mc.currentScreen!=null) mc.displayGuiScreen(null);
                    if(actions.size()<INPUTS.length) onServer(this::targetInput,5);
                    else onServer(this::finishOne,7);
                    return;
                case 7: index++; advance(3);return;
                case 8:
                    if(age<6 || !restored(mc.thePlayer)) return;
                    onServer(() -> {
                        check(restored(player()),"Server fixture not restored");
                        check(spawn==world.getGameRules().getBoolean("doMobSpawning"),"Spawning altered");
                    },9);
                    return;
                case 9:
                    check(restored(mc.thePlayer),"Client fixture not restored");
                    // Creative inventory previews synchronize to the server. Restore both peers again
                    // after closing the preview and only then emit the completion record.
                    for(Map.Entry<String,Item> entry:items.entrySet()) {
                        if(shown.size()>=36) break;
                        mc.thePlayer.inventory.setInventorySlotContents(shown.size(),new ItemStack(entry.getValue()));
                        shown.add(entry.getKey());
                    }
                    GuiContainerCreative preview=new GuiContainerCreative(mc.thePlayer);
                    mc.displayGuiScreen(preview);
                    ReflectionHelper.findMethod(GuiContainerCreative.class,preview,
                        new String[]{"setCurrentCreativeTab","func_147050_b"},CreativeTabs.class)
                        .invoke(preview,CreativeTabs.tabInventory);
                    advance(10);return;
                case 11:
                    if(age<6) return;
                    onServer(this::restore,12);
                    return;
                case 12:
                    if(age<10 || !restored(mc.thePlayer)) return;
                    onServer(() -> check(restored(player()),"Server state changed after preview"),13);
                    return;
                case 13:
                    check(restored(mc.thePlayer),"Inventory changed after preview");
                    content("RESTORED "+NS+" "+playerId);
                    content("PASS "+NS+" "+index);
                    // Follow the single-player disconnect path. Stopping the JVM immediately
                    // can race the integrated server save against the shutdown hook.
                    advance(15);
                    return;
                case 15:
                    // Stop accepting new chunk packets only after the completed trial. The integrated
                    // server sends chunk unloads during initiateShutdown, after Minecraft clears the
                    // receiving world. Drain the existing client queue before releasing that world.
                    if (age==1) mc.getNetHandler().getNetworkManager().disableAutoRead();
                    if (age<6) return;
                    advance(14);
                    mc.loadWorld(null);
                    mc.displayGuiScreen(new net.minecraft.client.gui.GuiMainMenu());
                    return;
                case 14:
                    if(!server.isServerStopped() || age<8) return;
                    System.out.println("MODPORTER189_INTEGRATED_SERVER_STOPPED "+NS);
                    step=-1;
                    mc.shutdown();
                    return;
                default: return;
            }
        } catch(Throwable failure) { fail(failure); }
    }
    @SubscribeEvent public void render(TickEvent.RenderTickEvent event) {
        if(event.phase!=TickEvent.Phase.END || step!=10 || ++frames<6) return;
        try {
            check(mc.currentScreen instanceof GuiContainerCreative &&
                ((GuiContainerCreative)mc.currentScreen).getSelectedTabIndex()==CreativeTabs.tabInventory.getTabIndex(),
                "Missing inventory frame");
            ScreenShotHelper.saveScreenshot(new File(System.getProperty("modporter.probe.root")),"windows-client.png",
                mc.displayWidth,mc.displayHeight,mc.getFramebuffer());
            System.out.println("MODPORTER189_CLIENT_RENDER_OK "+TARGET+" "+shown.size());
            for(int i=0;i<shown.size();i++) mc.thePlayer.inventory.setInventorySlotContents(i,ItemStack.copyItemStack(saved.get(i)));
            mc.displayGuiScreen(null);
            advance(11);
        } catch(Throwable failure) { fail(failure); }
    }
    private void fail(Throwable error) {
        System.out.println("MODPORTER189_CLIENT_FAIL step="+step+" key="+key+" "+error);
        error.printStackTrace(System.out);
        step=-1;
        Minecraft.getMinecraft().shutdown();
    }
}
