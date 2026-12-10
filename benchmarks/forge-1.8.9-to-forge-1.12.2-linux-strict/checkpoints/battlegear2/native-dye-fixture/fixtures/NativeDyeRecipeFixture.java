package com.modporter.fixture.bg2;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;
import mods.battlegear2.api.IDyable;
import mods.battlegear2.recipies.DyeRecipie;

@Mod(modid="modporter_bg2_dye_fixture",version="1",acceptableRemoteVersions="*")
public final class NativeDyeRecipeFixture {
    private static final class DyableFixtureItem extends Item implements IDyable {
        public boolean hasColor(ItemStack s) {return s.hasTagCompound() && s.getTagCompound().hasKey("testColor",3);}
        public int getColor(ItemStack s) {return s.getTagCompound().getInteger("testColor");}
        public void setColor(ItemStack s,int c) {s.getTagCompound().setInteger("testColor",c);}
        public void removeColor(ItemStack s) {s.getTagCompound().removeTag("testColor");}
        public int getDefaultColor(ItemStack s) {return -1;}
    }
    private static void req(boolean x,String label) {if(!x) throw new AssertionError(label);}
    @Mod.EventHandler public void ready(FMLServerStartedEvent event) {
        InventoryCrafting mat = new InventoryCrafting(new Container() {
            @Override public boolean canInteractWith(EntityPlayer p) {return true;}
        },2,2);
        DyeRecipie r = new DyeRecipie();
        DyableFixtureItem owner=new DyableFixtureItem();
        ItemStack gear=new ItemStack(owner,2);
        gear.setTagCompound(new NBTTagCompound());
        gear.getTagCompound().setInteger("saveSentinel",303);
        mat.setInventorySlotContents(0,gear);
        mat.setInventorySlotContents(1,new ItemStack(Items.DYE,3,1));
        req(r.matches(mat,null),"red recipe recognized");
        ItemStack red=r.getCraftingResult(mat);
        req(red.getCount()==1 && gear.getCount()==2 && !owner.hasColor(gear),"immutable preview and single output");
        req(owner.hasColor(red) && (owner.getColor(red)>>>16 & 255) > (owner.getColor(red)&255) &&
            red.getTagCompound().getInteger("saveSentinel")==303,"red output and preserved metadata");
        // Independent 1.8.9 native EntitySheep palette census, WHITE to BLACK.
        final int[] originalRgb = {0xffffff,0xd87f33,0xb24cd8,0x6699d8,0xe5e533,0x7fcc19,0xf27fa5,0x4c4c4c,0x999999,0x4c7f99,0x7f3fb2,0x334cb2,0x664c33,0x667f33,0x993333,0x191919};
        for (int damage = 0; damage < 16; ++damage) {
            mat.setInventorySlotContents(0,gear);
            mat.setInventorySlotContents(1,new ItemStack(Items.DYE,1,damage));
            req(owner.getColor(r.getCraftingResult(mat))==originalRgb[15-damage],
                "legacy output parity for dye damage " + damage);
        }
        mat.setInventorySlotContents(0,red);
        mat.setInventorySlotContents(1,new ItemStack(Items.WATER_BUCKET));
        req(r.matches(mat,null),"water recipe recognized");
        ItemStack clear=r.getCraftingResult(mat);
        req(!owner.hasColor(clear) && owner.hasColor(red) && clear.getTagCompound().getInteger("saveSentinel")==303,"only output color cleared");
        NonNullList<ItemStack> remaining=r.getRemainingItems(mat);
        req(remaining.size()==4 && remaining.get(1).getItem()==Items.BUCKET,"native container remainder");
        mat.setInventorySlotContents(2,new ItemStack(Items.DYE));
        req(!r.matches(mat,null) && r.getCraftingResult(mat).isEmpty(),"reject mixed removal and dye");
        LogManager.getLogger("modporter_bg2_dye_fixture").info("BATTLEGEAR_NATIVE_1122_DYE_COMPONENT_PASS legacy_single_color_parity=16 colored_preview=1 immutable_input=1 water_only=1 bucket_remainder=1 preserve_nbt=1 mixed_rejected=1");
    }
}
