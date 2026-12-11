package com.modporter.fixture.packversion;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraftforge.fml.common.Mod;

@Mod("modporter_pack_version_probe")
public final class CountProbe {
  public static void afterNative() throws Exception {
    int count=Integer.parseInt(System.getProperty("modporter.native.count"));
    var codec=PlacementModifier.CODEC;
    var value=CountPlacement.of(count);
    var encoded=codec.encodeStart(JsonOps.INSTANCE,value).result().orElseThrow();
    if(!(encoded instanceof JsonObject obj)||obj.get("count").getAsInt()!=count||
       !"minecraft:count".equals(obj.get("type").getAsString())) throw new AssertionError("native encoded value");
    var decoded=codec.parse(JsonOps.INSTANCE,encoded).result().orElseThrow();
    if(!(decoded instanceof CountPlacement)||
       !encoded.equals(codec.encodeStart(JsonOps.INSTANCE,decoded).result().orElseThrow()))
        throw new AssertionError("native placement codec roundtrip");
    Files.writeString(Path.of("native-count.json"),encoded.toString());
    System.out.println("ACTUAL_FORGE_STOCK_COUNT_CODEC "+count);
  }
}
