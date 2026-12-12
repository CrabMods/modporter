package com.modporter.runtime.forge1122.biome;

/** Canonical identity token for private, order-insensitive membership tests only. */
public final class LegacyBiomeType {
    private final String label;

    LegacyBiomeType(String label) {
        this.label = label;
    }

    public String name() {
        return label;
    }
}
