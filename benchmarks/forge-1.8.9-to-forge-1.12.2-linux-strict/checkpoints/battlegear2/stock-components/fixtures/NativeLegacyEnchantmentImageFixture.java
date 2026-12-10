package com.modporter.fixture.bg2;

import java.util.HashMap;
import java.util.Map;
import mods.battlegear2.enchantments.NativeLegacyEnchantmentImage;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** Real native NBT classes; never opens a user's world. */
public final class NativeLegacyEnchantmentImageFixture {
    private static NBTTagCompound enchant(int id,int level) {
        NBTTagCompound rec=new NBTTagCompound();
        rec.setShort("id",(short)id);rec.setShort("lvl",(short)level);return rec;
    }
    private static void req(boolean x,String why){if(!x)throw new AssertionError(why);}
    public static void main(String[] args) {
        NBTTagCompound raw=new NBTTagCompound();
        NBTTagList ench=new NBTTagList(),books=new NBTTagList();
        ench.appendTag(enchant(125,3));ench.appendTag(enchant(126,2));
        ench.appendTag(enchant(19,1));ench.appendTag(enchant(-1,1));
        NBTTagCompound bad=enchant(125,1);bad.setInteger("id",125);ench.appendTag(bad);
        books.appendTag(enchant(125,5));
        raw.setTag("ench",ench);raw.setTag("StoredEnchantments",books);raw.setString("ForgeCaps","guard");
        NBTTagCompound before=raw.copy();
        Map<Integer,Integer> explicit=new HashMap<>();explicit.put(125,126);explicit.put(126,201);
        NativeLegacyEnchantmentImage rewrite=NativeLegacyEnchantmentImage.forVerified189Registry(explicit);
        explicit.put(125,319);
        NBTTagCompound out=rewrite.remapCopy(raw);
        NBTTagList actual=out.getTagList("ench",10);
        req(raw.equals(before),"input immutable and detached registry");
        req(actual.getCompoundTagAt(0).getShort("id")==126 && actual.getCompoundTagAt(1).getShort("id")==201,"no cascades");
        req(actual.getCompoundTagAt(0).getShort("lvl")==3 && actual.getCompoundTagAt(2).getShort("id")==19 &&
            actual.getCompoundTagAt(3).getShort("id")==-1 && actual.getCompoundTagAt(4).hasKey("id",3),"unknown/malformed records and levels unchanged");
        req(out.getTagList("StoredEnchantments",10).getCompoundTagAt(0).getShort("id")==126 &&
            out.getString("ForgeCaps").equals("guard"),"stored enchant ID and unrelated payload");
        explicit.put(125,201);
        try {NativeLegacyEnchantmentImage.forVerified189Registry(explicit);throw new AssertionError("allowed ID collapse");}
        catch(IllegalArgumentException expected) { }
        Map<Integer,Integer> incomplete=new HashMap<>();incomplete.put(125,126);
        try {NativeLegacyEnchantmentImage.forVerified189Registry(incomplete).remapCopy(raw);
            throw new AssertionError("overwrote a preserved unknown coordinate");}
        catch(IllegalArgumentException expected) {req(raw.equals(before),"failed remap left input unchanged");}
        System.out.println("BATTLEGEAR_NATIVE_NBT_LEGACY_ENCHANT_COMPONENT_PASS item_and_books=1 no_cascades=1 unknown_retained=1 invalid_rejected=1 unknown_target_collision_rejected=1");
    }
}
