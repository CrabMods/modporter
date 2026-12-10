package com.modporter.fixture.bg2;

import com.mojang.authlib.GameProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import mods.battlegear2.api.core.InventoryPlayerBattle;
import mods.battlegear2.api.core.NativeBattleInventoryPersistence;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_forgecaps_save",version="1",acceptableRemoteVersions="*")
public final class NativeForgeCapsPlayerSaveFixture {
    private static final UUID A=UUID.fromString("a001beef-0100-4000-8000-000000000000");
    private static final UUID B=UUID.fromString("b002beef-0200-4000-8000-000000000000");
    private static final String CAP="battlegear2:battle_inventory";
    private static void req(boolean ok,String phase){if(!ok)throw new AssertionError(phase);}
    @Mod.EventHandler public void bootstrap(FMLPreInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(NativeBattleInventoryPersistence.class);
    }
    private static FakePlayer make(WorldServer world,UUID id,String name) {
        FakePlayer p=new FakePlayer(world,new GameProfile(id,name));
        p.inventory=new InventoryPlayerBattle(p);
        return p;
    }
    @Mod.EventHandler public void ready(FMLServerStartedEvent event)throws Exception {
        WorldServer world=FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0);
        Path location=world.getSaveHandler().getWorldDirectory().toPath().resolve("bg2-forgecaps-native-player-checkpoint.dat");
        FakePlayer a=make(world,A,"BG2OwnerTest");
        InventoryPlayerBattle inv=(InventoryPlayerBattle)a.inventory;
        int offset=InventoryPlayerBattle.OFFSET,pairs=InventoryPlayerBattle.WEAPON_SETS;
        if (!Files.exists(location)) {
            inv.currentItem=2;
            inv.mainInventory.set(2,new ItemStack(Items.APPLE,4));
            inv.offHandInventory.set(0,new ItemStack(Items.SHIELD));
            inv.setInventorySlotContents(offset,new ItemStack(Items.DIAMOND_SWORD));
            inv.setInventorySlotContents(offset+pairs,new ItemStack(Items.ARROW,17));
            inv.setActiveBattlePair(0);
            inv.decrStackSize(offset+pairs,3);
            NBTTagCompound nativePlayer=a.writeToNBT(new NBTTagCompound());
            NBTTagCompound cap=nativePlayer.getCompoundTag("ForgeCaps").getCompoundTag(CAP);
            req(cap.getInteger("Version")==1 && cap.getTagList("Pairs",10).tagCount()==2,"Forge capability automatically serialized");
            try(java.io.OutputStream out=Files.newOutputStream(location)){CompressedStreamTools.writeCompressed(nativePlayer,out);}
            LogManager.getLogger("modporter_bg2_forgecaps_save").info("BATTLEGEAR_NATIVE_FORGECAPS_SAVE_COMPONENT_PASS actual_forgecaps=1 typed_player_file=1 native_pair=1");
        } else {
            final NBTTagCompound saved;
            try(java.io.InputStream in=Files.newInputStream(location)){saved=CompressedStreamTools.readCompressed(in);}
            a.readFromNBT(saved.copy());
            inv.currentItem=2;
            req(a.getHeldItemMainhand().getItem()==Items.APPLE && a.getHeldItemMainhand().getCount()==4
                    && a.getHeldItemOffhand().getItem()==Items.SHIELD,"native player ordinary offhand restored");
            inv.setActiveBattlePair(0);
            req(a.getHeldItemMainhand().getItem()==Items.DIAMOND_SWORD && a.getHeldItemOffhand().getCount()==14,"server reopen restored exact battle ownership");
            FakePlayer b=make(world,B,"BG2OtherTest");
            InventoryPlayerBattle other=(InventoryPlayerBattle)b.inventory;
            req(other.getStackInSlot(offset).isEmpty() && other.getStackInSlot(offset+pairs).isEmpty(),"second owner not overwritten");
            NBTTagCompound unresolved=saved.copy();
            unresolved.getCompoundTag("ForgeCaps").getCompoundTag(CAP).setInteger("Version",999);
            b.readFromNBT(unresolved);
            NBTTagCompound next=b.writeToNBT(new NBTTagCompound()).getCompoundTag("ForgeCaps").getCompoundTag(CAP);
            req(next.getInteger("Version")==999 && next.getTagList("Pairs",10).tagCount()==2,"unknown saved schema retained");
            LogManager.getLogger("modporter_bg2_forgecaps_save").info("BATTLEGEAR_NATIVE_FORGECAPS_REOPEN_COMPONENT_PASS actual_forgecaps=1 source_owner_separate=1 native_offhand=1 consumed_saved=1 unknown_preserved=1");
        }
    }
}
