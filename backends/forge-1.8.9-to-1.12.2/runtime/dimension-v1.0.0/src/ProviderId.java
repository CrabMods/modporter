package com.modporter.runtime.forge1122.dimension;

import net.minecraft.world.WorldProvider;

/** Dispatch the old virtual slot on the original receiver, never the unrelated getDimension(). */
public final class ProviderId {
    public static final String ABI = "forge1122-world-provider-id/1";
    private static final Object ANCHOR = link();

    private ProviderId() {}

    private static Object link() {
        try {
            ((WorldProvider) null).getDimensionId();
            throw new AssertionError("unexpected static accessor");
        } catch (NullPointerException resolved) {
            return new Object();
        }
    }

    public static Object require(String abi) {
        if (!ABI.equals(abi)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + abi);
        }
        return ANCHOR;
    }

    public static int read(String abi, WorldProvider provider) {
        require(abi);
        return provider.getDimensionId();
    }
}
