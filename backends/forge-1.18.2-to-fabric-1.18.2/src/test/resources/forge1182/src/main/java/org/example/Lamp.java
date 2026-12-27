package org.example;

import net.minecraft.world.item.Item;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(Lamp.ID)
public final class Lamp {
    public static final String ID = "signal_lamp";
    private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, ID);
    public static final RegistryObject<Item> LAMP = ITEMS.register("lamp", () -> new Item(new Item.Properties()));
    public static final RegistryObject<Item> SHADE = ITEMS.register("shade", () -> new Item(new Item.Properties()));

    public Lamp() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(bus);
    }

    public static Item item() {
        return LAMP.get();
    }
}
