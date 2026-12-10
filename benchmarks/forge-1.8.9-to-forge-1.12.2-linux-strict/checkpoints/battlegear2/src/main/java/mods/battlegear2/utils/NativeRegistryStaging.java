package mods.battlegear2.utils;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;

/**
 * Preserve authored item/flagpole names while moving actual registration into
 * the 1.12.2 typed Forge callbacks. A delayed IMC item must be resolved before
 * registry freeze rather than silently added after the native event.
 */
@Mod.EventBusSubscriber(modid="battlegear2")
public final class NativeRegistryStaging {
    private static final Map<ResourceLocation,Item> ITEMS = new LinkedHashMap<>();
    private static final Map<ResourceLocation,Block> BLOCKS = new LinkedHashMap<>();
    private static boolean itemsConsumed, blocksConsumed;

    private NativeRegistryStaging() { }

    public static void queueItem(Item item, String authoredName) {
        if (itemsConsumed) throw new IllegalStateException("Late Battlegear item registration: "+authoredName);
        final ResourceLocation id = new ResourceLocation("battlegear2",authoredName);
        checkAvailable(ITEMS,id,item);
        if (ITEMS.get(id)!=item) ITEMS.put(id,item.setRegistryName(id));
    }

    public static void queueBlockWithItem(Block block, ItemBlock item, String authoredName) {
        if (blocksConsumed || itemsConsumed) throw new IllegalStateException("Late Battlegear block registration: "+authoredName);
        if (item.getBlock()!=block) throw new IllegalArgumentException("Mismatched block and ItemBlock");
        final ResourceLocation id = new ResourceLocation("battlegear2",authoredName);
        checkAvailable(BLOCKS,id,block);checkAvailable(ITEMS,id,item);
        if (BLOCKS.get(id)!=block) BLOCKS.put(id,block.setRegistryName(id));
        if (ITEMS.get(id)!=item) ITEMS.put(id,item.setRegistryName(id));
    }

    @SubscribeEvent public static void registerBlocks(RegistryEvent.Register<Block> event) {
        if (blocksConsumed) throw new IllegalStateException("Duplicate Battlegear block registry event");
        register(event.getRegistry(),BLOCKS);
        blocksConsumed=true;
    }

    @SubscribeEvent public static void registerItems(RegistryEvent.Register<Item> event) {
        if (itemsConsumed) throw new IllegalStateException("Duplicate Battlegear item registry event");
        register(event.getRegistry(),ITEMS);
        itemsConsumed=true;
    }

    private static <T extends IForgeRegistryEntry<T>> void checkAvailable(Map<ResourceLocation,T> staged,ResourceLocation id,T value) {
        if (staged.containsKey(id) && staged.get(id)!=value) throw new IllegalArgumentException("Duplicate Battlegear ID "+id);
        if (value.getRegistryName()!=null && !id.equals(value.getRegistryName())) throw new IllegalArgumentException("Wrong authored ID "+id);
    }

    private static <T extends IForgeRegistryEntry<T>> void register(IForgeRegistry<T> target,Map<ResourceLocation,T> staged) {
        for (ResourceLocation id:staged.keySet())
            if (target.containsKey(id)) throw new IllegalStateException("Battlegear registry key taken: "+id);
        for (T value:staged.values()) target.register(value);
    }
}
