package com.modporter.runtime.forge1122.legacy;

/** Explicit capability checks for the single loaded legacy runtime. */
public final class LegacyRuntimeAbi {
    private static final String WORLD_DIFFICULTY = "forge1122-legacy-world-difficulty/1";
    private static final String RANGED_TASK = "forge1122-legacy-ranged-task/1";
    private static final Object ANCHOR = new Object();
    private LegacyRuntimeAbi() {}
    public static void requireWorldDifficulty(String requested) {
        if (!WORLD_DIFFICULTY.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: world difficulty requires "
                    + requested + ", loaded capability is " + WORLD_DIFFICULTY);
        }
    }
    public static void requireLegacyRangedTask(String requested) {
        if (!RANGED_TASK.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: ranged task requires "
                    + requested + ", loaded capability is " + RANGED_TASK);
        }
    }
    public static Object identityAnchor() { return ANCHOR; }
}
