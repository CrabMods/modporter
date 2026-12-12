package com.modporter.runtime.forge1122.labels;

import java.util.Map;
import java.util.Properties;
import net.minecraft.block.Block;

/**
 * Default 2318 addName labels are staged, not injected into the active translations.
 * The original client merges these only after all ordinary language resources.
 */
public final class NativeLabels {
    public static final String ABI = "forge1122-native-language-labels/1";
    private static final Properties DEFAULTS = new Properties();

    private NativeLabels() {}

    public static void require(String abi) {
        if (!ABI.equals(abi)) throw new LinkageError("MODPORTER_ABI_MISMATCH: language labels");
    }

    public static void addName(String abi, Block block, String value) {
        require(abi);
        if (block == null) throw new IllegalArgumentException("Illegal object for naming null");
        DEFAULTS.put(block.getUnlocalizedName() + ".name", value);
    }

    /** Called only on the actual locale map, immediately before the native replaceWith. */
    public static void fillMissing(Map<String,String> resources) {
        for (Map.Entry<Object,Object> entry : DEFAULTS.entrySet()) {
            String key = (String) entry.getKey();
            if (!resources.containsKey(key)) resources.put(key, (String) entry.getValue());
        }
    }
}
