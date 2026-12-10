package portable.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/** Loads exact author declarations through the real target datapack runtime; no NBT was staged. */
public final class NativeDatapackPoolAndTags {
    static Map<String, JsonElement> asInputs(String path, String name) throws Exception {
        var result = new TreeMap<String, JsonElement>();
        for (String line:Files.readAllLines(Path.of(path))) {
            var row = JsonParser.parseString(line).getAsJsonObject();
            if (result.put(row.get(name).getAsString(), row.has("payload")?row.get("payload"):row)!=null)
                throw new AssertionError("Duplicate file key");
        }
        return result;
    }
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Class.forName("ab").getMethod("a").invoke(null);
        Class.forName("abd").getMethod("a").invoke(null);
        var registryAccess=Class.forName("hn");
        var type=Class.forName("ahm");
        var registry=Class.forName("hm");
        var location=Class.forName("abb");
        var templateKey=registry.getField("aQ").get(null);
        var poolIdentity=registryAccess.getMethod("d",Class.forName("aba"));
        var locationConstructor=location.getConstructor(String.class);
        var read=registry.getMethod("a",location);
        var payloads=asInputs(args[1],"name");
        payloads.putAll(asInputs(args[2],"fileKey"));
        var tagInputs=asInputs(args[3],"fileKey");

        Object access=registryAccess.getMethod("e").invoke(null);
        Object nativePoolRegistry=poolIdentity.invoke(access,templateKey);
        for (String identity:payloads.keySet()) {
            if(read.invoke(nativePoolRegistry,locationConstructor.newInstance(identity))!=null)
                throw new AssertionError("Author pool was not absent before datapack load "+identity);
        }
        Object pack=Class.forName("ahk").getConstructor(File.class).newInstance(Path.of(args[0]).toFile());
        try (AutoCloseable resources=(AutoCloseable)Class.forName("aif")
                .getConstructor(type,List.class).newInstance(type.getField("b").get(null),List.of(pack))) {
            Class<?> resourceManager=Class.forName("aim");
            DynamicOps<JsonElement> ops=(DynamicOps<JsonElement>)Class.forName("aay")
                .getMethod("a",DynamicOps.class,Class.forName("hn$e"),resourceManager).invoke(null,JsonOps.INSTANCE,access,resources);
            Codec<Object> codec=(Codec<Object>)Class.forName("dmk").getField("a").get(null);
            int n=0;
            for (var e:payloads.entrySet()) {
                Object selected=read.invoke(nativePoolRegistry,locationConstructor.newInstance(e.getKey()));
                if (selected==null) throw new AssertionError("Missing native registry entry "+e.getKey());
                JsonElement encoded=codec.encodeStart(ops,selected).getOrThrow(false,s->{throw new AssertionError(s);});
                if (!encoded.equals(e.getValue())) throw new AssertionError("Changed old schema at "+e.getKey());
                n+=encoded.getAsJsonObject().getAsJsonArray("elements").size();
            }
            var hut=read.invoke(nativePoolRegistry,locationConstructor.newInstance("mysticalworld:hut_pool/down_pool"));
            var ruined=read.invoke(nativePoolRegistry,locationConstructor.newInstance("mysticalworld:hut_ruined_pool/down_pool"));
            if (hut==ruined || payloads.size()!=8 || n!=22) throw new AssertionError("Bad duplicate payload name semantics");

            var actualBiomes=Class.forName("iw").getField("j").get(null);
            var lookup=(Function<Object,Optional<Object>>) id -> {
                try {return Optional.ofNullable(read.invoke(actualBiomes,id));}
                catch(ReflectiveOperationException err){throw new IllegalStateException(err);}
            };
            var loader=Class.forName("ala").getConstructor(Function.class,String.class).newInstance(lookup,"tags/worldgen/biome");
            Map<Object,Collection<?>> loaded=(Map<Object,Collection<?>>)Class.forName("ala").getMethod("b",resourceManager).invoke(loader,resources);
            for (var e:tagInputs.entrySet()) {
                var found=loaded.get(locationConstructor.newInstance(e.getKey()));
                List<Object> expected=new java.util.ArrayList<>();
                for (var v:e.getValue().getAsJsonObject().getAsJsonArray("values"))
                    expected.add(lookup.apply(locationConstructor.newInstance(v.getAsString())).orElseThrow());
                if(found==null || !found.containsAll(expected) || found.size()!=expected.size())
                    throw new AssertionError("Author exact biome tag did not load "+e.getKey());
            }
            if (loaded.size()!=4) throw new AssertionError("Unexpected tag closure");
            System.out.println("Real stock 1.19.2 SERVER_DATA FolderPack loaded 8 exact old pool keys/22 ordered entries and 4 exact old structure biome tags; overlapping embedded pool name remains two file keys. No NBT loaded, no world generated.");
        }
    }
}
