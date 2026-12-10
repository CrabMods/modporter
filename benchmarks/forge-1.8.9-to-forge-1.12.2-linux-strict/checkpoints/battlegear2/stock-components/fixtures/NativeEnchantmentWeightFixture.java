package com.modporter.fixture.bg2;

import java.util.Arrays;
import java.util.List;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentData;
import net.minecraft.enchantment.EnumEnchantmentType;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.util.WeightedRandom;
import net.minecraftforge.common.util.EnumHelper;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_enchant_weight",version="1",acceptableRemoteVersions="*")
public final class NativeEnchantmentWeightFixture {
    private static final class Sample extends Enchantment {
        Sample(Rarity rarity) {
            super(rarity, EnumEnchantmentType.ALL, new EntityEquipmentSlot[]{EntityEquipmentSlot.MAINHAND});
        }
    }
    private static final class Weighted extends EnchantmentData {
        Weighted(Enchantment enchantment) { super(enchantment,1); }
        int nativeItemWeight() {return itemWeight;}
    }
    private Enchantment.Rarity exact;
    @Mod.EventHandler public void early(FMLPreInitializationEvent e) {
        exact=EnumHelper.addEnum(Enchantment.Rarity.class,"MODPORTER_BG2_FIXTURE_WEIGHT_3",new Class<?>[]{int.class},3);
        if(exact==null || exact.getWeight()!=3) throw new AssertionError("Forge enum helper did not attach exact weight");
    }
    @Mod.EventHandler public void ready(FMLServerStartedEvent e) {
        Weighted sample=new Weighted(new Sample(exact));
        Weighted stock=new Weighted(new Sample(Enchantment.Rarity.RARE));
        List<Weighted> choices=Arrays.asList(sample,stock);
        int count=0;
        for(int roll=0;roll<5;roll++) if(WeightedRandom.getRandomItem(choices,roll)==sample) count++;
        if(sample.nativeItemWeight()!=3 || stock.nativeItemWeight()!=2 || count!=3 || WeightedRandom.getTotalWeight(choices)!=5)
            throw new AssertionError("Target enchantment data did not keep exact integer weight");
        LogManager.getLogger("modporter_bg2_enchant_weight").info("BATTLEGEAR_NATIVE_ENCHANT_WEIGHT_COMPONENT_PASS exact=3 stock=2 total=5");
    }
}
