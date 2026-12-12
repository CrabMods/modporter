package com.modporter.runtime.forge1122.registry;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;

/** Version-locked old names and ids, live target Block objects. */
public final class NativeBlockKeys {
    public static final String ABI = "forge1122-native-block-keys/1";
    private static final Map<String,BlockIndex> TABLES = new HashMap<>();
    private NativeBlockKeys() {}

    public static void require(String abi) {
        if (!ABI.equals(abi)) throw new LinkageError("MODPORTER_ABI_MISMATCH: block keys");
    }

    private static synchronized BlockIndex index(String abi, String phases) {
        require(abi);
        BlockIndex.require(phases != null && phases.matches("[0-9a-f]{64}:[0-9a-f]{64}"), "invalid phase pair");
        LoaderState state = Loader.instance().getLoaderState();
        boolean early = state == LoaderState.PREINITIALIZATION;
        BlockIndex.require(early || state == LoaderState.INITIALIZATION || state == LoaderState.POSTINITIALIZATION ||
                state == LoaderState.AVAILABLE || state == LoaderState.SERVER_ABOUT_TO_START ||
                state == LoaderState.SERVER_STARTING || state == LoaderState.SERVER_STARTED ||
                state == LoaderState.SERVER_STOPPING || state == LoaderState.SERVER_STOPPED,
                "no source inventory at this phase");
        // A late id can mean a completely different block during mod pre-initialization.
        String digest = early ? phases.substring(0,64) : phases.substring(65);
        BlockIndex table = TABLES.get(digest);
        if (table == null) {
            table = new BlockIndex(digest);
            TABLES.put(digest, table);
        }
        return table;
    }

    public static Block find(String abi, String phases, String namespace, String path) {
        BlockIndex table = index(abi, phases);
        return table.resolve(table.lookup(namespace, path));
    }

    public static Block parse(String abi, String phases, String value) {
        BlockIndex table = index(abi, phases);
        // Keep 2318's splitObjectName boundary, including one-letter domains.
        int colon = value.indexOf(':');
        String domain = colon > 1 ? value.substring(0, colon) : null;
        String path = colon < 0 ? value : value.substring(colon + 1);
        String name = table.lookup(domain, path);
        if (name != null) return table.resolve(name);
        final int id;
        try { id = Integer.parseInt(value); }
        catch (NumberFormatException absent) { return null; }
        return table.resolve(table.id(id));
    }

    public static String name(String abi, String phases, Block block) {
        return index(abi, phases).name(block);
    }
}
