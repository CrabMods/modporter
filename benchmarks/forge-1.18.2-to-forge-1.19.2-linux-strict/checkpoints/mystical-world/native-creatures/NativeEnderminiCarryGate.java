package portable.creatures;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.TreeMap;
import java.util.TreeSet;

/** Whole stock native block registry against the real original authored Endermini carry predicate. */
public final class NativeEnderminiCarryGate {
    public static void main(String[] args) throws Exception {
        Class.forName("ab").getMethod("a").invoke(null);
        Class.forName("abd").getMethod("a").invoke(null);
        var registryType=Class.forName("hm"); var lid=Class.forName("abb");
        Object nativeBlocks=registryType.getField("V").get(null);
        var keys=(Collection<?>)registryType.getMethod("d").invoke(nativeBlocks);
        var find=registryType.getMethod("a",lid);
        var block=Class.forName("cjt");
        var owner=Class.forName("mysticmods.mysticalworld.entity.EnderminiEntity");
        var get=owner.getMethod("getCarriable",block); var set=owner.getMethod("setCarriable",block,boolean.class);
        var actual=new TreeSet<String>(); var all=new TreeMap<String,Object>();
        for(var key:keys) {
            var v=find.invoke(nativeBlocks,key);
            all.put(key.toString(),v);
            if(Boolean.TRUE.equals(get.invoke(null,v))) actual.add(key.toString());
        }
        var expected=new TreeSet<>(Files.readAllLines(Path.of(args[0])));
        if(expected.size()!=15 || !expected.equals(actual) || all.size()<800)
            throw new AssertionError("Exact source/runtime carry lists disagree "+expected+" "+actual);
        String[] exercise={"minecraft:dirt","minecraft:diamond_block","minecraft:tnt","minecraft:air","minecraft:grass_block"};
        for(String permitted:exercise) {
            var v=all.get(permitted);
            if(v==null) throw new AssertionError("Native stock block missing "+permitted);
            boolean originally=expected.contains(permitted);
            for(boolean proposed:new boolean[]{!originally,!originally,originally,originally}) {
                set.invoke(null,v,proposed);
                if(!Boolean.valueOf(proposed).equals(get.invoke(null,v)))
                    throw new AssertionError("Actual author toggling failed "+permitted);
            }
        }
        for(var entry:all.entrySet()) {
            if(Boolean.TRUE.equals(get.invoke(null,entry.getValue()))!=expected.contains(entry.getKey()))
                throw new AssertionError("Authored behavior did not recover exact scope "+entry.getKey());
        }
        System.out.println("Native Endermini author carry predicate: all "+all.size()+" stock target blocks twice, exactly "+expected.size()+" allowed by original source; 20 actual setter roundtrips return to the unchanged scope. No AI/world/player simulated.");
    }
}
