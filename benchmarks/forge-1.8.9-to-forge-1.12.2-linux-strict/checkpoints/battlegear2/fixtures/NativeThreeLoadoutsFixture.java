package com.modporter.fixture.bg2;
import mods.battlegear2.api.core.NativeThreeLoadouts;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_loadout_fixture", version="1.0", acceptableRemoteVersions="*")
public final class NativeThreeLoadoutsFixture {
    private static void req(boolean ok,String stage) { if(!ok) throw new AssertionError(stage); }
    @Mod.EventHandler public void ready(FMLServerStartedEvent e) {
        WorldServer world=FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0);
        EntityPlayerMP player=FakePlayerFactory.getMinecraft(world);
        InventoryPlayer inv=player.inventory;
        req(inv.mainInventory.size()==36 && inv.offHandInventory.size()==1,"native inventory widths");
        ItemStack originalMain=new ItemStack(Items.STICK), originalOff=new ItemStack(Items.APPLE);
        ItemStack parked5=new ItemStack(Items.LEATHER), sword=new ItemStack(Items.IRON_SWORD), bow=new ItemStack(Items.BOW);
        ItemStack axe=new ItemStack(Items.GOLDEN_AXE), shield=new ItemStack(Items.SHIELD), diamond=new ItemStack(Items.DIAMOND),
                quartz=new ItemStack(Items.QUARTZ);
        inv.currentItem=0; inv.mainInventory.set(0,originalMain);inv.mainInventory.set(5,parked5);inv.offHandInventory.set(0,originalOff);
        NativeThreeLoadouts state=new NativeThreeLoadouts(inv);
        state.exchangeInactive(0,EnumHand.MAIN_HAND,sword);
        state.exchangeInactive(0,EnumHand.OFF_HAND,bow);
        state.exchangeInactive(1,EnumHand.MAIN_HAND,axe);
        state.exchangeInactive(1,EnumHand.OFF_HAND,shield);
        state.exchangeInactive(2,EnumHand.MAIN_HAND,diamond);
        state.exchangeInactive(2,EnumHand.OFF_HAND,quartz);
        state.activate(0);
        req(player.getHeldItemMainhand()==sword && player.getHeldItemOffhand()==bow && inv.currentItem==0,"actual first pair");
        inv.currentItem=5; state.afterVanillaHeldSlotChanged();
        req(player.getHeldItemMainhand()==sword && player.getHeldItemOffhand()==bow && inv.currentItem==5
                && inv.mainInventory.get(0)==originalMain,"ordinary hotbar reprojection");
        inv.mainInventory.set(5,ItemStack.EMPTY); // the selected item was consumed or dropped
        state.activate(1);
        req(player.getHeldItemMainhand()==axe && player.getHeldItemOffhand()==shield,"switch pair");
        try {state.exchangeInactive(1,EnumHand.MAIN_HAND,diamond); throw new AssertionError("allowed active ownership duplication");}
        catch(IllegalStateException expected) {req(player.getHeldItemMainhand()==axe,"mutation on rejecting active overwrite");}
        state.deactivate();
        req(player.getHeldItemMainhand()==parked5 && player.getHeldItemOffhand()==originalOff && inv.currentItem==5,"restore parked ordinary inventory");
        req(state.exchangeInactive(0,EnumHand.MAIN_HAND,ItemStack.EMPTY).isEmpty(),"lost item not resurrected");
        req(state.exchangeInactive(0,EnumHand.OFF_HAND,ItemStack.EMPTY)==bow,"correct inactive offhand ownership");
        state.activate(2);
        req(player.getHeldItemMainhand()==diamond && player.getHeldItemOffhand()==quartz,"third pair");
        inv.currentItem=150; // ensure invalid legacy values never sneak into the adapter
        try {state.activate(0); throw new AssertionError("accepted legacy currentItem value");}
        catch(IllegalStateException expected) {req(inv.mainInventory.get(5)==diamond && inv.offHandInventory.get(0)==quartz,"mutation on rejected index");}
        inv.currentItem=5; state.deactivate();
        req(inv.mainInventory.get(0)==originalMain && player.getHeldItemMainhand()==parked5 && player.getHeldItemOffhand()==originalOff,
                "restore slot values without duplication or cross-hand overwrite");
        LogManager.getLogger("modporter_bg2_loadout_fixture").info(
                "BATTLEGEAR_NATIVE_1122_LOADOUT_COMPONENT_PASS pairs=3 hotbar_reproject=1 consumed_not_resurrected=1 active_mutation_rejected=1 invalid_slot_rejected=1 native_hands=2");
    }
}
