package portable.creatures;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Calls true compiled authored predicate with genuine native states and a two-cell input witness, not a playable world. */
public final class NativeClamSpawnPredicate {
    public static void main(String[] args) throws Exception {
        Class.forName("ab").getMethod("a").invoke(null);
        Class.forName("abd").getMethod("a").invoke(null);
        var registry=Class.forName("hm");var key=Class.forName("abb");var block=Class.forName("cjt");
        var blocks=registry.getField("V").get(null);
        var get=registry.getMethod("a",key);
        var makeKey=key.getConstructor(String.class);
        var state=block.getMethod("m");
        var holder=Class.forName("cvq");var property=Class.forName("cwr");
        var setProperty=holder.getMethod("a",property,Comparable.class);
        var liquidLevel=Class.forName("cnz").getField("a").get(null);
        var water=state.invoke(get.invoke(blocks,makeKey.newInstance("minecraft:water")));
        var flowing=setProperty.invoke(water,liquidLevel,3);
        Map<String,Object> states=Map.of("source",water,"flowing",flowing,
            "air",state.invoke(get.invoke(blocks,makeKey.newInstance("minecraft:air"))),
            "lava",state.invoke(get.invoke(blocks,makeKey.newInstance("minecraft:lava"))),
            "stone",state.invoke(get.invoke(blocks,makeKey.newInstance("minecraft:stone"))),
            "bubble",state.invoke(get.invoke(blocks,makeKey.newInstance("minecraft:bubble_column"))));
        var posType=Class.forName("gt");
        var makePos=posType.getConstructor(int.class,int.class,int.class);
        var levelType=Class.forName("cgy"); var spawnType=Class.forName("bcg"); var rngType=Class.forName("amn");
        var natural=spawnType.getField("a").get(null);
        var rng=rngType.getMethod("a",long.class).invoke(null,33914L);
        var clam=Class.forName("mysticmods.mysticalworld.entity.ClamEntity");
        var method=clam.getMethod("checkClamSpawnRules",Class.forName("bbr"),levelType,spawnType,posType,rngType);
        int tested=0, positive=0;
        for(int y:new int[]{-64,0,63,120}) for(var lower:states.entrySet()) for(var upper:states.entrySet()) {
            var low=makePos.newInstance(13,y,-29);var high=makePos.newInstance(13,y+1,-29);
            var query=new ArrayList<Object>();
            var input=Proxy.newProxyInstance(levelType.getClassLoader(),new Class<?>[]{levelType},(w,m,a)->{
                if(!m.getName().equals("a_") || a==null || a.length!=1)throw new AssertionError("Unexpected native world query "+m);
                query.add(a[0]);
                if(low.equals(a[0]))return lower.getValue();
                if(high.equals(a[0]))return upper.getValue();
                throw new AssertionError("Unexpected target position "+a[0]);
            });
            boolean belowOk=lower.getKey().equals("flowing")||lower.getKey().equals("source");
            boolean aboveOk=upper.getKey().equals("flowing")||upper.getKey().equals("source");
            // The historical authored predicate never consults the EntityType parameter.
            boolean actual=(boolean)method.invoke(null,null,input,natural,low,rng);
            if(actual!=(belowOk&&aboveOk) || !query.equals(belowOk?List.of(low,high):List.of(low)))
                throw new AssertionError(lower.getKey()+" "+upper.getKey()+" "+query);
            if(actual)positive++;
            tested++;
        }
        if(tested!=144 || positive!=16)throw new AssertionError(tested+"/"+positive);
        System.out.println("Authored Clam checkClamSpawnRules on actual stock block identities: "+tested+" input-proxy cases, "+positive+" expected positive at four heights, flowing-water allowed, bubble/lava/air/stone reject; exact source short-circuit/query ordering. No native world, entity registration or spawning.");
    }
}
