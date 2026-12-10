package com.modporter.fixture.bg2;
import com.mojang.authlib.GameProfile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import mods.battlegear2.api.core.InventoryPlayerBattle;
import mods.battlegear2.api.core.InventorySlotType;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_inventory_bridge",version="1",acceptableRemoteVersions="*")
public final class NativeInventoryBridgeFixture {
    private static void req(boolean ok,String phase){if(!ok)throw new AssertionError(phase);}
    @Mod.EventHandler public void ready(FMLServerStartedEvent e)throws Exception {
        WorldServer world=FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0);
        EntityPlayerMP p=FakePlayerFactory.get(world,new GameProfile(UUID.fromString("0b020000-1111-4000-8000-000000000000"),"BG2Fixture"));
        InventoryPlayerBattle inv=new InventoryPlayerBattle(p);
        p.inventory=inv;
        int offset=InventoryPlayerBattle.OFFSET,pairs=InventoryPlayerBattle.WEAPON_SETS;
        inv.mainInventory.set(0,new ItemStack(Items.APPLE,2));
        inv.mainInventory.set(4,new ItemStack(Items.STICK));
        inv.offHandInventory.set(0,new ItemStack(Items.SHIELD));
        inv.setInventorySlotContents(offset,new ItemStack(Items.IRON_SWORD));
        inv.setInventorySlotContents(offset+pairs,new ItemStack(Items.ARROW,5));
        inv.setInventorySlotContents(offset+1,new ItemStack(Items.BOW));
        inv.setInventorySlotContents(offset+pairs+1,new ItemStack(Items.ARROW,7));
        int allocated=inv.requestNewSlot(InventorySlotType.BATTLE);
        req(allocated==offset+2*pairs && inv.getSizeInventory()==41,"separate exact native dimensions");
        inv.setInventorySlotContents(allocated,new ItemStack(Items.QUARTZ,2));
        inv.setActiveBattlePair(0);
        req(p.getHeldItemMainhand().getItem()==Items.IRON_SWORD&&p.getHeldItemOffhand().getCount()==5,"native physical pair");
        inv.currentItem=4;inv.refreshNativeHotbar();
        req(p.getHeldItemMainhand().getItem()==Items.IRON_SWORD&&inv.mainInventory.get(0).getItem()==Items.APPLE,"native hotbar reprojection");
        req(inv.decrStackSize(offset+pairs,2).getCount()==2&&p.getHeldItemOffhand().getCount()==3,"virtual/physical own same stack once");
        NBTTagCompound raw=inv.captureOwnerImage(new NBTTagList());
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(raw,out);
        NBTTagCompound decoded=CompressedStreamTools.readCompressed(new ByteArrayInputStream(out.toByteArray()));
        InventoryPlayerBattle reopened=new InventoryPlayerBattle(p);
        p.inventory=reopened;
        reopened.currentItem=4;
        reopened.readFromNBT(decoded.getTagList("Inventory",10));
        reopened.readBattleImage(decoded.getCompoundTag("Battlegear"));
        req(reopened.offHandInventory.get(0).getItem()==Items.SHIELD&&reopened.getCurrentItem().getItem()==Items.STICK,"distinct vanilla offhand save");
        req(reopened.getStackInSlot(allocated).getCount()==2,"extension payload");
        reopened.setActiveBattlePair(1);
        req(p.getHeldItemMainhand().getItem()==Items.BOW&&p.getHeldItemOffhand().getCount()==7,"second pair");
        int all=reopened.clearMatchingItems(Items.ARROW,-1,0,null);
        req(all==10,"sum active + inactive exactly once");
        int cleared=reopened.clearMatchingItems(Items.ARROW,-1,8,null);
        req(cleared==8 && reopened.clearMatchingItems(Items.ARROW,-1,0,null)==2,"native clear ownership and inactive cap");
        reopened.setActiveBattlePair(-1);
        req(p.getHeldItemMainhand().getItem()==Items.STICK&&p.getHeldItemOffhand().getItem()==Items.SHIELD,"restore actual stock hands");
        LogManager.getLogger("modporter_bg2_inventory_bridge").info("BATTLEGEAR_NATIVE_INVENTORY_BRIDGE_COMPONENT_PASS vanilla_slots=41 three_pair_schema=1 extension=1 native_offhand=1 compressed_roundtrip=1 clear_exact=1");
    }
}
