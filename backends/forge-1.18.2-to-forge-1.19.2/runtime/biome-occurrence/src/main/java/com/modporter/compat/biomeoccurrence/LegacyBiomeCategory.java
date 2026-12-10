package com.modporter.compat.biomeoccurrence;

import com.mojang.serialization.Codec;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.minecraft.util.StringRepresentable;

/** Historical Forge 1.18.2 biome category ordinal and codec IDs, owned by one shared runtime. */
public enum LegacyBiomeCategory implements StringRepresentable {
    NONE("none"), TAIGA("taiga"), EXTREME_HILLS("extreme_hills"), JUNGLE("jungle"),
    MESA("mesa"), PLAINS("plains"), SAVANNA("savanna"), ICY("icy"), THEEND("the_end"),
    BEACH("beach"), FOREST("forest"), OCEAN("ocean"), DESERT("desert"), RIVER("river"),
    SWAMP("swamp"), MUSHROOM("mushroom"), NETHER("nether"), UNDERGROUND("underground"),
    MOUNTAIN("mountain");

    public static final Codec<LegacyBiomeCategory> CODEC=StringRepresentable.fromEnum(LegacyBiomeCategory::values);
    private static final Map<String,LegacyBiomeCategory> BY_NAME=Arrays.stream(values())
        .collect(Collectors.toUnmodifiableMap(LegacyBiomeCategory::getName,Function.identity()));
    private final String name;

    LegacyBiomeCategory(String name){this.name=name;}
    public String getName(){return name;}
    public static LegacyBiomeCategory byName(String name){return name==null?null:BY_NAME.get(name);}
    @Override public String getSerializedName(){return name;}
}
