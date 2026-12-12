package com.modporter.validation.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.security.MessageDigest;
import java.nio.file.Files;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.world.WorldServer;

/** Independent source-version replay, executed with the author's unmodified mod in a fresh server world. */
@Mod(modid="modporterdrop1710",name="ModPorter drop observation",version="1",acceptableRemoteVersions="*")
public class LegacySourceDrop1710 {
    private final String id=System.getProperty("modporter.drop.item");
    private int ticks, x,y,z, tx,ty,tz;
    private EntityItem drop;
    private ItemStack stack;
    private Block block;
    private String hash;
    private boolean done;
    private static void check(boolean test,String message) {
        if(!test) throw new IllegalStateException(message);
    }
    @Mod.EventHandler public void init(FMLInitializationEvent event) {
        FMLCommonHandler.instance().bus().register(this);
    }
    private static boolean stored(TileEntity tile,ItemStack expected) throws Exception {
        if(tile==null) return false;
        for(Class<?> c=tile.getClass(); c!=null && c!=TileEntity.class; c=c.getSuperclass()) {
            for(Field f:c.getDeclaredFields()) {
                if(Modifier.isStatic(f.getModifiers()) || f.getType()!=ItemStack.class) continue;
                f.setAccessible(true);
                if(f.get(tile)==expected) return true;
            }
        }
        return false;
    }
    private void begin(WorldServer world) throws Exception {
        String namespace=id.split(":")[0];
        for(ModContainer mod:Loader.instance().getActiveModList()) if(mod.getModId().equalsIgnoreCase(namespace)) {
            StringBuilder h=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(mod.getSource().toPath())))
                h.append(String.format(Locale.ROOT,"%02x",b&255));
            hash=h.toString();
        }
        check(hash!=null && hash.equals(System.getProperty("modporter.drop.sourceSha256")),"Wrong original mod");
        java.util.SortedSet<String> registered=new java.util.TreeSet<>();
        for(Object key:Item.itemRegistry.getKeys()) {
            String name=key.toString().toLowerCase(Locale.ROOT);
            if(name.startsWith(namespace+":")) check(registered.add(name),"Source registry name collision "+name);
            if(id.equals(name)) {
                check(stack==null,"Ambiguous source registry entry");
                stack=new ItemStack((Item)Item.itemRegistry.getObject(key));
            }
        }
        System.out.println("[ModPorterSourceItems] "+hash+" "+new Gson().toJson(registered));
        check(stack!=null,"No such registered source item "+id);
        ChunkCoordinates spawn=world.getSpawnPoint();
        x=spawn.posX; y=120; z=spawn.posZ;
        for(int i=-16;i<=16;i+=8) for(int k=-16;k<=16;k+=8) world.getChunkFromBlockCoords(x+i,z+k);
        for(int i=x-16;i<=x+16;i++) for(int k=z-16;k<=z+16;k++) for(int j=y-12;j<=y+12;j++)
            check(world.getBlock(i,j,k)==Blocks.air && world.getTileEntity(i,j,k)==null,"Non-empty source fixture");
        drop=new EntityItem(world,x+0.5,y+0.5,z+0.5,stack);
        stack=drop.getEntityItem();
        System.out.println("[ModPorterDrop] BEGIN "+id+" "+hash);
        check(!world.spawnEntityInWorld(drop),"Source accepted normal item spawn");
        int count=0;
        for(int i=x-16;i<=x+16;i++) for(int k=z-16;k<=z+16;k++) for(int j=y-12;j<=y+12;j++) {
            Block found=world.getBlock(i,j,k);
            if(found==Blocks.air) continue;
            count++;
            check(stored(world.getTileEntity(i,j,k),stack),"Unrelated source block");
            block=found;tx=i;ty=j;tz=k;
        }
        check(count==1,"Expected exactly one replacement, got "+count);
    }
    @SubscribeEvent public void tick(TickEvent.ServerTickEvent e) {
        if(done || e.phase!=TickEvent.Phase.END) return;
        try {
            WorldServer world=MinecraftServer.getServer().worldServerForDimension(0);
            if(++ticks==20) begin(world);
            if(ticks!=30) return;
            check(world.getBlock(tx,ty,tz)==block && stored(world.getTileEntity(tx,ty,tz),stack),"Lost source replacement");
            check(!world.loadedEntityList.contains(drop) && world.getEntityByID(drop.getEntityId())==null,"Source drop still live");
            JsonObject proof=new JsonObject();
            proof.addProperty("sourceSha256",hash);
            proof.addProperty("item",id);
            proof.addProperty("block",Block.blockRegistry.getNameForObject(block).toLowerCase(Locale.ROOT));
            proof.addProperty("dropCancelled",true);
            proof.addProperty("storedStack",true);
            proof.addProperty("serverTicks",ticks-20);
            proof.addProperty("uuid",drop.getUniqueID().toString());
            proof.add("position",new Gson().toJsonTree(new int[]{tx,ty,tz}));
            System.out.println("[ModPorterDrop] PASS "+proof);
            done=true;
        } catch(Throwable failure) {
            done=true;
            System.out.println("[ModPorterDrop] FAIL "+failure);
            failure.printStackTrace(System.out);
        }
    }
}
