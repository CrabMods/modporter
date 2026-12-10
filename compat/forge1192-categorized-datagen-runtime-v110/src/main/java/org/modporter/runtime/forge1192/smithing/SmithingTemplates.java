package org.modporter.runtime.forge1192.smithing;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** Shared old native item identities; recipe/source activation also requires acquisition and Menu proofs. */
public final class SmithingTemplates {
    private static final DeferredRegister<Item> ITEMS=DeferredRegister.create(ForgeRegistries.ITEMS,SmithingCore.MODID);
    public static final RegistryObject<TemplateItem> NETHERITE_UPGRADE_SMITHING_TEMPLATE=ITEMS.register(
        "netherite_upgrade_smithing_template",TemplateItem::netheriteUpgrade);
    public static final RegistryObject<TemplateItem> SNOUT_ARMOR_TRIM_SMITHING_TEMPLATE=ITEMS.register(
        "snout_armor_trim_smithing_template",()->TemplateItem.armorTrim(new ResourceLocation("minecraft","snout")));
    private SmithingTemplates(){}
    public static void register(IEventBus bus){ITEMS.register(bus);}
}
