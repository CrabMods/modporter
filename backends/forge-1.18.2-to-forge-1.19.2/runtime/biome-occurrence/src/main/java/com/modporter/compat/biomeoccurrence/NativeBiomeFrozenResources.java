package com.modporter.compat.biomeoccurrence;

import com.modporter.compat.biomeoccurrence.provenance.ProjectBiomeEvidence;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceMetadata;

/** Pin only explicitly reviewed biome resources at the actual ResourceManager loading boundary. */
final class NativeBiomeFrozenResources implements ResourceManager {
    private static final int MAX_RAW=1_000_000;
    private static final long MAX_ALL_RAW=16_000_000;
    private record Frozen(String sourcePack,byte[] bytes,ResourceMetadata metadata) {
        Resource snapshot(){return new Resource(sourcePack,()->new ByteArrayInputStream(bytes),()->metadata);}
    }
    private final ResourceManager stock;
    private final Map<ResourceLocation,Frozen> owned;

    private NativeBiomeFrozenResources(ResourceManager stock,Map<ResourceLocation,Frozen> owned) {
        this.stock=stock;this.owned=Map.copyOf(owned);
    }

    static ResourceLocation pathOf(ResourceLocation element) {
        return new ResourceLocation(element.getNamespace(),"worldgen/biome/"+element.getPath()+".json");
    }

    static Optional<NativeBiomeFrozenResources> freeze(ResourceManager stock,Map<ResourceLocation,String> expected)
            throws IOException {
        if(stock==null||expected==null||expected.isEmpty()||expected.size()>4096)return Optional.empty();
        var stable=Map.copyOf(expected);
        var listed=stock.listResources("worldgen/biome",stable::containsKey);
        var seen=new LinkedHashMap<ResourceLocation,Frozen>();
        long budget=0L;
        for(var row:stable.entrySet()) {
            var path=row.getKey();
            var winner=stock.getResource(path);
            var stack=stock.getResourceStack(path);
            var catalog=listed.get(path);
            if(winner.isEmpty()||stack.size()!=1||catalog==null)return Optional.empty();
            var exact=winner.orElseThrow();
            if(!exact.sourcePackId().equals(catalog.sourcePackId())||
               !exact.sourcePackId().equals(stack.get(0).sourcePackId()))return Optional.empty();
            var bytes=readBounded(exact);
            if(bytes==null||!ProjectBiomeEvidence.sha(bytes).equals(row.getValue())||
               (catalog!=exact&&!row.getValue().equals(checkedHash(catalog)))||
               (stack.get(0)!=exact&&stack.get(0)!=catalog&&!row.getValue().equals(checkedHash(stack.get(0)))))
                return Optional.empty();
            budget+=bytes.length;
            if(budget>MAX_ALL_RAW)return Optional.empty();
            seen.put(path,new Frozen(exact.sourcePackId(),bytes,exact.metadata()));
        }
        return Optional.of(new NativeBiomeFrozenResources(stock,seen));
    }

    private static byte[] readBounded(Resource input)throws IOException {
        try(var stream=input.open()){
            var bytes=stream.readNBytes(MAX_RAW+1);
            return bytes.length==0||bytes.length>MAX_RAW?null:bytes;
        }
    }
    private static String checkedHash(Resource r)throws IOException {
        var bytes=readBounded(r);return bytes==null?null:ProjectBiomeEvidence.sha(bytes);
    }

    byte[] selectedBytes(ResourceLocation path){return owned.get(path).bytes().clone();}

    @Override public Optional<Resource> getResource(ResourceLocation location) {
        var captured=owned.get(location);
        return captured==null?stock.getResource(location):Optional.of(captured.snapshot());
    }
    @Override public Set<String> getNamespaces(){return stock.getNamespaces();}
    @Override public List<Resource> getResourceStack(ResourceLocation location) {
        var captured=owned.get(location);
        return captured==null?stock.getResourceStack(location):List.of(captured.snapshot());
    }
    @Override public Map<ResourceLocation,Resource> listResources(String prefix,Predicate<ResourceLocation> filter) {
        var result=new LinkedHashMap<>(stock.listResources(prefix,filter));
        result.replaceAll((id,r)->owned.containsKey(id)?owned.get(id).snapshot():r);
        return result;
    }
    @Override public Map<ResourceLocation,List<Resource>> listResourceStacks(String prefix,Predicate<ResourceLocation> filter) {
        var result=new LinkedHashMap<>(stock.listResourceStacks(prefix,filter));
        result.replaceAll((id,stack)->owned.containsKey(id)?List.of(owned.get(id).snapshot()):stack);
        return result;
    }
    @Override public Stream<PackResources> listPacks(){return stock.listPacks();}
}
