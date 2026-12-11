package com.modporter.compat.forge1192.loot;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import com.google.gson.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

/** Pure target resource preflight. Authority for specs must come from the managed deployment.
 * This class deliberately has no project/env/receipt reader and no static activation.
 */
public final class ReviewedLootReload1192 {
    private static final int MAX_JSON_BYTES = 4*1024*1024;
    private record Selected(JsonElement object, JsonElement verifiedSnapshot) {}
    public record ApprovedFile(String selectedPackId, String rawSha256) {
        public ApprovedFile {
            if (selectedPackId == null || selectedPackId.isBlank() || rawSha256 == null ||
                !rawSha256.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Unbound loot asset");
        }
    }

    private final ResourceManager exactManager;
    private final Map<ResourceLocation,Selected> admitted;

    private ReviewedLootReload1192(ResourceManager manager, Map<ResourceLocation,Selected> admitted) {
        this.exactManager=manager;
        this.admitted=Map.copyOf(admitted);
    }

    public static ReviewedLootReload1192 prepare(ResourceManager manager,
            Map<ResourceLocation, JsonElement> nativePrepared, Map<ResourceLocation,ApprovedFile> approved) {
        var checks=new HashMap<ResourceLocation,Selected>();
        for (var entry:approved.entrySet()) {
            var id=entry.getKey();
            var spec=entry.getValue();
            var nativeTree=nativePrepared.get(id);
            if (nativeTree==null || !nativeTree.isJsonObject())
                throw new IllegalStateException("Reviewed loot table missing from native prepare: "+id);
            var path = ResourceLocation.tryParse(id.getNamespace()+":loot_tables/"+id.getPath()+".json");
            var resource = manager.getResource(path).orElseThrow(
                ()->new IllegalStateException("No selected native resource for "+id));
            if (!resource.sourcePackId().equals(spec.selectedPackId()))
                throw new IllegalStateException("Reviewed resource selected a different pack: "+id+" actual="+resource.sourcePackId()+" expected="+spec.selectedPackId());
            try(var input=resource.open()) {
                byte[] raw=input.readNBytes(MAX_JSON_BYTES+1);
                if(raw.length>MAX_JSON_BYTES || !digest(raw).equals(spec.rawSha256()))
                    throw new IllegalStateException("Reviewed resource bytes changed: "+id);
                JsonElement authored=JsonParser.parseString(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
                if (!nativeTree.equals(authored) || NamedLootRootIngress1192.reviewedNamedKey(authored.getAsJsonObject())==null)
                    throw new IllegalStateException("Native prepared JSON differs from reviewed named table: "+id);
                checks.put(id,new Selected(nativeTree,nativeTree.deepCopy()));
            } catch(IOException e) {
                throw new UncheckedIOException("Could not read reviewed native loot resource "+id,e);
            }
        }
        return new ReviewedLootReload1192(manager,checks);
    }

    public boolean containsExact(ResourceManager manager, ResourceLocation id, JsonElement tree) {
        var match=admitted.get(id);
        if (match==null) return false;
        if (exactManager!=manager || match.object!=tree || !match.verifiedSnapshot.equals(tree))
            throw new IllegalStateException("Selected loot request changed after native prepare: "+id);
        return true;
    }

    private static String digest(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
