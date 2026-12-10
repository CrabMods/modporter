import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.Encoder;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;

public class NativeLegacyLootCodecParity {
    private static final Codec<ResourceLocation> ADDRESS = Codec.PASSTHROUGH.flatXmap(
        dynamic -> {
            try {
                String text = GsonHelper.convertToString(dynamic.convert(JsonOps.INSTANCE).getValue(), "address");
                ResourceLocation location = ResourceLocation.tryParse(text);
                return location == null ? DataResult.error("Invalid resource location: " + text) : DataResult.success(location);
            } catch (com.google.gson.JsonSyntaxException error) {
                return DataResult.error(error.getMessage());
            }
        },
        location -> DataResult.success(new Dynamic<>(JsonOps.INSTANCE, new JsonPrimitive(location.toString())))
    );
    private static final Codec<Integer> READ_ONLY = Codec.of(new Encoder<Integer>() {
        @Override public <T> DataResult<T> encode(Integer value, DynamicOps<T> ops, T prefix) {
            return DataResult.error("Original serializer did not support encoding");
        }
    }, Codec.INT);
    public static void main(String[] args) {
        int valid = 0, invalid = 0, canonical = 0;
        for(String value : new String[]{"\"base:other\"", "\"custom/items\"", "123", "42.50", "true", "false", "\"a:UPPER\"", "null", "{}", "[]", "\"invalid path\""}) {
            JsonElement input = JsonParser.parseString(value);
            ResourceLocation old;
            try { old = ResourceLocation.tryParse(GsonHelper.convertToString(input, "address")); }
            catch (com.google.gson.JsonSyntaxException error) { old = null; }
            var target = ADDRESS.parse(JsonOps.INSTANCE, input).result();
            if (old == null) {
                if (target.isPresent()) throw new AssertionError(value);
                ++invalid;
            } else {
                if (!target.orElseThrow().equals(old)) throw new AssertionError(value);
                ++valid;
                JsonElement encoded = ADDRESS.encodeStart(JsonOps.INSTANCE, old).result().orElseThrow();
                if (!encoded.equals(new JsonPrimitive(old.toString()))) throw new AssertionError(encoded);
                ++canonical;
            }
        }
        if (READ_ONLY.parse(JsonOps.INSTANCE, new JsonPrimitive(11)).result().orElseThrow() != 11 ||
            READ_ONLY.encodeStart(JsonOps.INSTANCE, 11).result().isPresent() ||
            ADDRESS.parse(JsonOps.INSTANCE, JsonNull.INSTANCE).result().isPresent())
            throw new AssertionError("directional legacy writer escaped");
        System.out.printf("NATIVE_LEGACY_LOOT_CODEC scalar_accept=%d invalid_reject=%d canonical=%d decode_only=1%n", valid, invalid, canonical);
    }
}
