package com.modporter.validation.forge1165;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.Hand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.EntityRayTraceResult;
import net.minecraft.util.math.RayTraceResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

/** One actual held non-block item, manual discrete actions, isolated integrated server only. */
@Mod.EventBusSubscriber(modid="modporter1165observation", value=Dist.CLIENT, bus=Mod.EventBusSubscriber.Bus.FORGE)
public final class Item1165 {
    private static final String MODE = "integrated-disposable-item";
    private static final boolean ENABLED = MODE.equals(System.getProperty("modporter.probe.mode"));
    private static final String TARGET = System.getProperty("modporter.probe.target");
    private static final String KEY = System.getProperty("modporter.probe.item");
    private static final String SHA = System.getProperty("modporter.probe.sha256");
    private static final String PROBE = System.getProperty("modporter.probe.observerSHA256");
    private static final String[] INPUTS = {"ATTACK_AIR","ATTACK_BLOCK","ATTACK_ENTITY","USE_AIR","USE_ENTITY","USE_BLOCK"};
    private static final Logger LOGGER = LogManager.getLogger("ModPorterPhysicalItem");
    private static Item item;
    private static IntegratedServer server;
    private static UUID actor;
    private static int inputIndex, age, frame, actionTick;
    private static boolean finished;
    private static Entity dropped;
    private static UUID droppedUuid;
    private static int droppedServerTicks;
    private static int dispatchTick;
    private static int synchronizedHits;
    private static int heldTick;
    private static int dropId;
    private static int seen;
    private static boolean ground;
    private static boolean serverIdle;
    private static Pending pending;

    private Item1165(){}
    private static final class Pending {
        final String action;
        final UUID entity;
        final int entityId;
        final BlockPos pos;
        boolean client;
        boolean serverUse;
        Pending(String action, RayTraceResult hit){
            this.action = action;
            Entity e = hit instanceof EntityRayTraceResult ? ((EntityRayTraceResult)hit).getEntity() : null;
            require(e == null || (e.isAlive() && !(e instanceof PlayerEntity)), "require safe non-player test subject");
            entity = e==null?null:e.getUniqueID();
            entityId = e==null?-1:e.getEntityId();
            pos = hit.getType()==RayTraceResult.Type.BLOCK?((BlockRayTraceResult)hit).getPos():null;
        }
        String target(){
            if (entity!=null) return "entity:"+entity+":"+entityId;
            if (pos!=null) return "block:"+pos.getX()+":"+pos.getY()+":"+pos.getZ();
            return "miss";
        }
        JsonObject json(){
            JsonObject o = actorRecord();
            o.addProperty("action",action);
            o.addProperty("step",inputIndex);
            o.addProperty("target",target());
            o.addProperty("client",client);
            o.addProperty("server",serverUse);
            o.addProperty("serverTick",actionTick);
            return o;
        }
    }
    private static void require(boolean ok,String why){
        if (!ok) {
            finished=true;
            LOGGER.error("[ModPorterItem1165] FAIL "+why);
            throw new IllegalStateException(why);
        }
    }
    private static boolean own(PlayerEntity p) {
        return actor!=null && p!=null && actor.equals(p.getUniqueID());
    }
    private static boolean matches(ItemStack s){
        return !s.isEmpty() && s.getItem()==item;
    }
    private static JsonObject actorRecord(){
        JsonObject o = new JsonObject();
        o.addProperty("item",KEY);
        o.addProperty("player",actor.toString());
        o.addProperty("candidateSHA",SHA);
        o.addProperty("probeSHA",PROBE);
        return o;
    }
    private static void log(String stage,JsonObject data){
        LOGGER.info("[ModPorterItem1165] "+stage+" "+data);
    }
    private static void bindArtifact(String mod,String digest){
        require(mod!=null && digest!=null && digest.matches("[a-f0-9]{64}"),"missing binding");
        Path p = ModList.get().getModFileById(mod).getFile().getFilePath();
        require(Files.isRegularFile(p),"require installed jar");
        try(InputStream in = Files.newInputStream(p)) {
            MessageDigest m=MessageDigest.getInstance("SHA-256");
            byte[] b=new byte[65536];
            for(int n;(n=in.read(b))!=-1;)m.update(b,0,n);
            StringBuilder s=new StringBuilder();
            for(byte v:m.digest())s.append(String.format(Locale.ROOT,"%02x",v&255));
            require(digest.equals(s.toString()),"artifact changed");
        } catch (Exception ex) {
            finished=true;
            throw new IllegalStateException("cannot verify installed artifact",ex);
        }
    }
    private static void artifacts(){
        bindArtifact(TARGET,SHA);
        bindArtifact("modporter1165observation",PROBE);
    }
    @SubscribeEvent
    public static synchronized void client(TickEvent.ClientTickEvent e){
        if (!ENABLED || finished || e.phase!=TickEvent.Phase.END)return;
        Minecraft mc=Minecraft.getInstance();
        if (actor==null) {
            if(mc.player==null||mc.world==null||mc.getIntegratedServer()==null)return;
            require(!mc.getIntegratedServer().getPublic() && !mc.player.isCreative() &&
                !mc.player.isSpectator(),"private survival world required");
            require(KEY!=null && TARGET!=null && !TARGET.equals("modporter1165observation") &&
                KEY.startsWith(TARGET+":"),"wrong item scope");
            ItemStack hand=mc.player.getHeldItemMainhand();
            if(hand.isEmpty()||!KEY.equals(String.valueOf(hand.getItem().getRegistryName())))return;
            item=ForgeRegistries.ITEMS.getValue(new ResourceLocation(KEY));
            require(item!=null && !(item instanceof BlockItem) && matches(hand),"non-block item required");
            require(mc.player.getHeldItemOffhand().isEmpty(),"off-hand must be empty");
            artifacts();
            actor=mc.player.getUniqueID();
            server=mc.getIntegratedServer();
            log("HELD_CLIENT",actorRecord());return;
        }
        require(++age<=12000 && mc.player!=null && own(mc.player) && mc.world!=null &&
            server==mc.getIntegratedServer() && !server.getPublic(),"lost integrated session");
        ++frame;
        if(pending!=null){
            require(frame-dispatchTick<240,"missing gameplay event");
            if(pending.client && pending.serverUse) {
                log("OBSERVED",pending.json());
                pending=null;inputIndex++;synchronizedHits++;
            }
        }
        if(dropped!=null){
            require(frame-dispatchTick<300,"missing dropped entity from either peer");
            Entity candidate=mc.world.getEntityByID(dropId);
            if(candidate==null)return;
            require(candidate instanceof ItemEntity && droppedUuid.equals(candidate.getUniqueID()) &&
                matches(((ItemEntity)candidate).getItem()),"different client entity");
            if(!candidate.isOnGround() || !ground || droppedServerTicks<10)return;
            if(++seen<3)return;
            require(synchronizedHits==INPUTS.length,"missing native dispatch");
            artifacts();
            JsonObject o=actorRecord();
            o.addProperty("uuid",droppedUuid.toString());
            o.addProperty("network",dropId);
            o.addProperty("serverTicks",droppedServerTicks);
            o.addProperty("clientTicks",seen);
            o.addProperty("clientLoaded",candidate.isAlive());
            o.addProperty("onGround",candidate.isOnGround() && ground);
            log("GROUND_MATCH",o);
            finished=true;
        }
    }
    @SubscribeEvent
    public static synchronized void tick(TickEvent.ServerTickEvent e){
        if (!ENABLED || finished || actor==null || e.phase!=TickEvent.Phase.END)return;
        ServerPlayerEntity owner=server.getPlayerList().getPlayerByUUID(actor);
        require(own(owner) && owner.getServer()==server && !server.getPublic(),"wrong server actor");
        ++actionTick;
        serverIdle=!owner.isSwingInProgress;
        if(heldTick==0) {
            require(matches(owner.getHeldItemMainhand()),"not held on server");
            heldTick=actionTick;
            log("HELD_SERVER",actorRecord());
        }
        if(pending!=null && pending.action.equals("ATTACK_AIR") && pending.client && !pending.serverUse &&
            owner.isSwingInProgress && owner.swingingHand==Hand.MAIN_HAND) {
            require(matches(owner.getHeldItemMainhand()),"air swing with different item");
            pending.serverUse=true;
            log("SERVER_SWING",pending.json());
        }
        if(dropped!=null){
            Entity entity=owner.getServerWorld().getEntityByID(dropId);
            require(entity==dropped && entity.isAlive() && entity.getUniqueID().equals(droppedUuid) &&
                matches(((ItemEntity)entity).getItem()),"drop replaced, removed or picked up");
            if(++droppedServerTicks>0 && entity.isOnGround() && !ground){
                ground=true;
                JsonObject o=actorRecord();
                o.addProperty("uuid",droppedUuid.toString());o.addProperty("network",dropId);
                o.addProperty("onGround",true);
                log("GROUND_SERVER",o);
            }
            ground=entity.isOnGround();
        }
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static synchronized void click(InputEvent.ClickInputEvent e){
        if(!ENABLED||finished||actor==null||e.getHand()!=Hand.MAIN_HAND)return;
        Minecraft mc=Minecraft.getInstance();
        require(!e.isCanceled() && heldTick>0 && serverIdle && pending==null && dropped==null &&
            inputIndex<INPUTS.length && mc.player!=null && own(mc.player) &&
            matches(mc.player.getHeldItemMainhand()) && mc.player.getHeldItemOffhand().isEmpty() &&
            mc.currentScreen==null && !mc.isGamePaused() && mc.isGameFocused(),"extra input, busy or empty hand");
        require(e.isAttack() != e.isUseItem() && e.getKeyBinding()==(e.isAttack()?
            mc.gameSettings.keyBindAttack:mc.gameSettings.keyBindUseItem),"not a normal bound mouse action");
        RayTraceResult hit=mc.objectMouseOver;
        require(hit!=null,"missing physical ray");
        String where=hit.getType()==RayTraceResult.Type.MISS?"AIR":hit.getType().name();
        String action=(e.isAttack()?"ATTACK_":"USE_")+where;
        require(action.equals(INPUTS[inputIndex]),"wrong order: "+action);
        dispatchTick=frame;
        pending=new Pending(action,hit);
        log("DISPATCH",pending.json());
    }
    private static void observe(PlayerEntity p,String expected,boolean canceled,BlockPos pos,Entity actual,String source){
        if(!ENABLED || finished || !own(p) || pending==null || !pending.action.equals(expected))return;
        require(!canceled && matches(p.getHeldItemMainhand()),"canceled action or wrong stack");
        if (pending.pos!=null)require(pending.pos.equals(pos),"different block from ray");
        if (pending.entity!=null)require(actual!=null && actual.getEntityId()==pending.entityId &&
            actual.getUniqueID().equals(pending.entity),"different target UUID");
        if (p.getEntityWorld().isRemote()){
            if(pending.client)return;
            pending.client=true;
        } else {
            require(p instanceof ServerPlayerEntity && ((ServerPlayerEntity)p).getServer()==server,"not integrated");
            if(pending.serverUse)return;
            pending.serverUse=true;
        }
        JsonObject o=pending.json();o.addProperty("hook",source);
        log(p.getEntityWorld().isRemote()?"CLIENT_EVENT":"SERVER_EVENT",o);
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static synchronized void interaction(PlayerInteractEvent e){
        if(!ENABLED||finished||!own(e.getPlayer())||pending==null||e.getHand()!=Hand.MAIN_HAND)return;
        String action;Entity target=null;
        if(e instanceof PlayerInteractEvent.LeftClickEmpty)action="ATTACK_AIR";
        else if(e instanceof PlayerInteractEvent.LeftClickBlock)action="ATTACK_BLOCK";
        else if(e instanceof PlayerInteractEvent.RightClickItem)action="USE_AIR";
        else if(e instanceof PlayerInteractEvent.RightClickBlock)action="USE_BLOCK";
        else if(e instanceof PlayerInteractEvent.EntityInteractSpecific) {
            action="USE_ENTITY";target=((PlayerInteractEvent.EntityInteractSpecific)e).getTarget();
        } else if(e instanceof PlayerInteractEvent.EntityInteract) {
            action="USE_ENTITY";target=((PlayerInteractEvent.EntityInteract)e).getTarget();
        } else return;
        observe(e.getPlayer(),action,e.isCanceled(),e.getPos(),target,e.getClass().getSimpleName());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static synchronized void attack(AttackEntityEvent e){
        observe(e.getPlayer(),"ATTACK_ENTITY",e.isCanceled(),null,e.getTarget(),"AttackEntityEvent");
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public static synchronized void drop(ItemTossEvent e){
        if(!ENABLED || finished || !own(e.getPlayer()) || e.getPlayer().getEntityWorld().isRemote())return;
        require(inputIndex==INPUTS.length && pending==null && !e.isCanceled() && dropped==null &&
            e.getPlayer() instanceof ServerPlayerEntity && ((ServerPlayerEntity)e.getPlayer()).getServer()==server,
            "unexpected or replaced drop");
        ItemEntity entity=e.getEntityItem();
        require(matches(entity.getItem()) && entity.getItem().getCount()==1,"not one real item");
        dispatchTick=frame;dropped=entity;
        droppedUuid=entity.getUniqueID();dropId=entity.getEntityId();
        JsonObject o=actorRecord();o.addProperty("uuid",droppedUuid.toString());o.addProperty("network",dropId);
        log("TOSS_SERVER",o);
    }
}
