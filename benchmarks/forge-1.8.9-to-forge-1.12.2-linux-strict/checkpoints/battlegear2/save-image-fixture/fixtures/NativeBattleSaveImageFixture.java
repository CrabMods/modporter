package com.modporter.fixture.bg2;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import mods.battlegear2.api.core.NativeThreeLoadouts;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.EnumHand;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_save_image",version="1",acceptableRemoteVersions="*")
public final class NativeBattleSaveImageFixture {
    private static void req(boolean ok,String phase) { if(!ok) throw new AssertionError(phase); }
    @Mod.EventHandler public void ready(FMLServerStartedEvent event) throws Exception {
        EntityPlayer p=FakePlayerFactory.getMinecraft(FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0));
        InventoryPlayer inv=p.inventory;
        inv.currentItem=3;
        inv.mainInventory.set(3,new ItemStack(Items.APPLE,13));
        inv.offHandInventory.set(0,new ItemStack(Items.SHIELD));
        NativeThreeLoadouts source=new NativeThreeLoadouts(inv);
        source.exchangeInactive(0,EnumHand.MAIN_HAND,new ItemStack(Items.IRON_SWORD));
        source.exchangeInactive(0,EnumHand.OFF_HAND,new ItemStack(Items.ARROW,21));
        source.exchangeInactive(1,EnumHand.MAIN_HAND,new ItemStack(Items.BOW));
        source.activate(0);
        req(p.getHeldItemMainhand().getItem()==Items.IRON_SWORD && p.getHeldItemOffhand().getItem()==Items.ARROW,"active physical hands");
        p.getHeldItemOffhand().shrink(1);
        NBTTagCompound image=source.captureSaveImage();
        req(source.activePair()==0 && p.getHeldItemMainhand().getItem()==Items.IRON_SWORD && p.getHeldItemOffhand().getCount()==20,"non-mutating owner capture");
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(image,buffer);
        image=CompressedStreamTools.readCompressed(new ByteArrayInputStream(buffer.toByteArray()));
        InventoryPlayer reopened=new InventoryPlayer(p);
        reopened.currentItem=3;
        reopened.readFromNBT(image.getTagList("Inventory",10));
        req(reopened.offHandInventory.get(0).getItem()==Items.SHIELD&&reopened.mainInventory.get(3).getCount()==13,"target native slot150 is only ordinary offhand");
        NativeThreeLoadouts recovered=new NativeThreeLoadouts(reopened);
        NBTTagCompound battle=image.getCompoundTag("Battlegear");
        recovered.readInactiveBattleImage(battle);
        NBTTagCompound invalid=battle.copy();
        NBTTagList dupe=invalid.getTagList("Pairs",10);
        dupe.appendTag(dupe.getCompoundTagAt(0).copy());
        try {recovered.readInactiveBattleImage(invalid); throw new AssertionError("accepted duplicate");}
        catch(IllegalArgumentException expected) { }
        recovered.activate(0);
        req(reopened.getCurrentItem().getItem()==Items.IRON_SWORD&&reopened.offHandInventory.get(0).getCount()==20,"battle pair separate and consumed count persisted");
        recovered.activate(1);
        req(reopened.getCurrentItem().getItem()==Items.BOW&&reopened.offHandInventory.get(0).isEmpty(),"inactive pair and immutable rejection preserved");
        recovered.deactivate();
        req(reopened.mainInventory.get(3).getItem()==Items.APPLE&&reopened.offHandInventory.get(0).getItem()==Items.SHIELD,"exact park/restore");
        LogManager.getLogger("modporter_bg2_save_image").info("BATTLEGEAR_NATIVE_SAVE_IMAGE_COMPONENT_PASS isolated_offhand_slot150=1 compressed_nbt=1 active_capture_immutable=1 duplicate_rejected=1 consumed_persisted=1");
    }
}
