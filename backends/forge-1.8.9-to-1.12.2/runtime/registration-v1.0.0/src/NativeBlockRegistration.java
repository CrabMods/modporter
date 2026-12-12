package com.modporter.runtime.forge1122.registration;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemAnvilBlock;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemCloth;
import net.minecraft.item.ItemLilyPad;
import net.minecraft.item.ItemPiston;
import net.minecraft.item.ItemSnow;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.registries.GameData;

/**
 * Fresh, injective block writes in the active pre-init container only.
 * Constructor selection is static; no class token, member lookup or dynamic fallback.
 * The caller must prove that a supplied factory is the original nonthrowing (Block) constructor.
 */
public final class NativeBlockRegistration {
    public static final String ABI = "forge1122-native-block-registration/1";
    private static final Map<Block, String> SPELLINGS = new IdentityHashMap<>();

    private NativeBlockRegistration() {}

    public interface Factory {
        ItemBlock create(Block block);
    }

    public static void require(String abi) {
        if (!ABI.equals(abi)) throw new LinkageError("MODPORTER_ABI_MISMATCH: block registration");
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new LinkageError("MODPORTER_REGISTRATION_HOLD: " + reason);
    }

    public static Block standard(String abi, Block block, String name) {
        return submit(abi, block, name, 1, null);
    }

    public static Block noItem(String abi, Block block, String name) {
        return submit(abi, block, name, 0, null);
    }

    public static Block anvil(String abi, Block block, String name) {
        return submit(abi, block, name, 2, null);
    }

    public static Block lily(String abi, Block block, String name) {
        return submit(abi, block, name, 3, null);
    }

    public static Block cloth(String abi, Block block, String name) {
        return submit(abi, block, name, 4, null);
    }

    public static Block piston(String abi, Block block, String name) {
        return submit(abi, block, name, 5, null);
    }

    public static Block snow(String abi, Block block, String name) {
        return submit(abi, block, name, 6, null);
    }

    public static Block custom(String abi, Block block, String name, Factory constructor) {
        return submit(abi, block, name, 7, constructor);
    }

    private static ItemBlock construct(int shape, Block block, Factory constructor) {
        switch (shape) {
        case 0: return null;
        case 1: return new ItemBlock(block);
        case 2: return new ItemAnvilBlock(block);
        case 3: return new ItemLilyPad(block);
        case 4: return new ItemCloth(block);
        case 5: return new ItemPiston(block);
        case 6:
            // The 2859 constructor no longer sets this legacy bit. Its metadata mapping is still identity.
            ItemSnow item = new ItemSnow(block);
            ((Item) item).setHasSubtypes(true);
            return item;
        case 7: return constructor.create(block);
        default: throw new AssertionError("unknown constructor shape");
        }
    }

    private static Block submit(String abi, Block block, String name, int shape, Factory constructor) {
        require(abi);
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Attempted to register a block with no name: " + block);
        }
        check(block != null && Loader.instance().getLoaderState() == LoaderState.PREINITIALIZATION,
                "expected live pre-initialization");
        // 2318 constructs the item before even its first block write. A null class means block only.
        ItemBlock item = construct(shape, block, constructor);
        check((shape == 0) == (item == null), "invalid factory");
        ModContainer active = Loader.instance().activeModContainer();
        check(active != null, "no active container");
        int split = name.lastIndexOf(':');
        String prefix = split < 0 ? "" : name.substring(0, split);
        // Match GameData.addPrefix and ResourceLocation on 2318, including the process locale.
        String domain = (prefix.isEmpty() ? active.getModId() : prefix).toLowerCase();
        String path = name.substring(split + 1);
        check(domain.matches("[a-z0-9_.-]+") && path.matches("[a-zA-Z0-9_./-]+"), "unverified name");
        ResourceLocation id = new ResourceLocation(domain, path);
        check(block.getRegistryName() == null && !ForgeRegistries.BLOCKS.containsValue(block) &&
                !ForgeRegistries.BLOCKS.containsKey(id) && !ForgeRegistries.ITEMS.containsKey(id) &&
                !GameData.getBlockItemMap().containsKey(block), "not fresh or folded key collision");
        check(item == null || (item.getRegistryName() == null && !ForgeRegistries.ITEMS.containsValue(item)),
                "pre-registered item");
        block.setRegistryName(id);
        ForgeRegistries.BLOCKS.register(block);
        if (item != null) {
            item.setRegistryName(id);
            ForgeRegistries.ITEMS.register(item);
        }
        check(ForgeRegistries.BLOCKS.getValue(id) == block && GameData.getBlockItemMap().get(block) == item &&
                (item == null || ForgeRegistries.ITEMS.getValue(id) == item), "inconsistent registry write");
        SPELLINGS.put(block, domain + ":" + path);
        return block;
    }

    /** No modern AIR fallback. A missing original block-to-item association was null. */
    public static Item item(String abi, Block block) {
        require(abi);
        return GameData.getBlockItemMap().get(block);
    }

    /** For a fresh object in this write cohort only. No implicit default-key substitution. */
    public static String name(String abi, Block block) {
        require(abi);
        if (block == null || !ForgeRegistries.BLOCKS.containsValue(block)) return null;
        String spelling = SPELLINGS.get(block);
        check(spelling != null, "not a cohort block");
        return new String(spelling);
    }
}
