package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import java.util.List;

public final class LegacyBiomeCategorySmoke {
    private LegacyBiomeCategorySmoke(){}

    public static void main(String[] ignored) {
        var names=List.of("none","taiga","extreme_hills","jungle","mesa","plains","savanna","icy","the_end",
            "beach","forest","ocean","desert","river","swamp","mushroom","nether","underground","mountain");
        var values=LegacyBiomeCategory.values();
        if(values.length!=names.size())throw new AssertionError("Historical category count changed");
        for(int ordinal=0;ordinal<values.length;ordinal++){
            var value=values[ordinal];
            var id=names.get(ordinal);
            if(!value.getName().equals(id)||LegacyBiomeCategory.byName(id)!=value||
                !LegacyBiomeCategory.CODEC.encodeStart(JsonOps.INSTANCE,value).result().orElseThrow().equals(new JsonPrimitive(id))||
                !LegacyBiomeCategory.CODEC.encodeStart(JsonOps.COMPRESSED,value).result().orElseThrow().equals(new JsonPrimitive(ordinal))||
                LegacyBiomeCategory.CODEC.parse(JsonOps.INSTANCE,new JsonPrimitive(id)).result().orElseThrow()!=value||
                LegacyBiomeCategory.CODEC.parse(JsonOps.COMPRESSED,new JsonPrimitive(ordinal)).result().orElseThrow()!=value)
                throw new AssertionError("Historical serialized category changed at "+ordinal+": "+value);
        }
        if(!LegacyBiomeCategory.THEEND.getName().equals("the_end")||LegacyBiomeCategory.byName("PLAINS")!=null||
            LegacyBiomeCategory.CODEC.parse(JsonOps.INSTANCE,new JsonPrimitive("PLAINS")).error().isEmpty()||
            LegacyBiomeCategory.CODEC.parse(JsonOps.COMPRESSED,new JsonPrimitive(600)).error().isEmpty())
            throw new AssertionError("Unknown historical category accepted");
        System.out.println("Forge 1.19.2 historical biome codec source smoke: 19 JSON IDs and ordinals");
    }
}
