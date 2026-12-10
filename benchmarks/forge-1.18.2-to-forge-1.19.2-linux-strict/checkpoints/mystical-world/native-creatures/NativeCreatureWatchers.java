package portable.creatures;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.TreeMap;

/** Checks actual authored watcher fields, native serializer identities and in-memory IO on the target. */
public final class NativeCreatureWatchers {
    private record Spec(String owner,String field,String nativeSerializer) {}
    public static void main(String[] args) throws Exception {
        Class.forName("ab").getMethod("a").invoke(null);
        Class.forName("abd").getMethod("a").invoke(null);
        var serials=Class.forName("aal");
        var access=Class.forName("aaj");
        var serial=Class.forName("aak");
        var buffer=Class.forName("qx");
        var id=access.getMethod("a"); var codec=access.getMethod("b");
        var write=serial.getMethod("a",buffer,Object.class); var read=serial.getMethod("a",buffer);
        Object state=Class.forName("cjt").getMethod("m").invoke(Class.forName("cju").getField("b").get(null));
        Map<String,Object[]> payloads=Map.of(
            "b",new Object[]{0,1,127,128,257,Integer.MIN_VALUE,Integer.MAX_VALUE,-1},
            "c",new Object[]{0F,2F,12.25F,Float.MIN_VALUE},
            "i",new Object[]{false,true},
            "h",new Object[]{Optional.empty(), Optional.of(state)});
        Spec[] all={
            new Spec("ClamEntity","isEnder","i"),new Spec("ClamEntity","age","b"),new Spec("ClamEntity","FROM_BUCKET","i"),
            new Spec("DeerEntity","hasHorns","i"),
            new Spec("EnderminiEntity","CARRIED_BLOCK","h"),new Spec("EnderminiEntity","SCREAMING","i"),
            new Spec("FennecEntity","DATA_HEALTH_ID","c"),
            new Spec("LavaCatEntity","IS_LAVA","i"),
            new Spec("SilkwormEntity","SIZE","b"),new Spec("SilkwormEntity","LEAVES_CONSUMED","b"),
            new Spec("SproutEntity","variant","b")
        };
        var prior=new TreeMap<String,Integer>();
        int n=0;
        for(var item:all) {
            var owner=Class.forName("mysticmods.mysticalworld.entity."+item.owner());
            var f=owner.getDeclaredField(item.field());
            if(!f.trySetAccessible())throw new AssertionError("Authored field cannot be read");
            var field=f.get(null); var actual=codec.invoke(field);
            if(actual!=serials.getField(item.nativeSerializer()).get(null))
                throw new AssertionError("Wrong native serializer owner "+item);
            int slot=(int)id.invoke(field);
            var last=prior.put(item.owner(),slot);
            if(last!=null && slot!=last+1)throw new AssertionError("Wrong watcher slot order "+item);
            for(Object value:payloads.get(item.nativeSerializer())) {
                ByteBuf raw=Unpooled.buffer();
                try {
                    var friendly=buffer.getConstructor(ByteBuf.class).newInstance(raw);
                    write.invoke(actual,friendly,value);
                    if(!raw.isReadable())throw new AssertionError("Empty native encoding");
                    var back=read.invoke(actual,friendly);
                    if(!Objects.equals(value,back) || raw.isReadable())throw new AssertionError("Bad full target roundtrip for "+item);
                    n++;
                } finally {raw.release();}
            }
        }
        if(n!=48)throw new AssertionError("Wrong coverage "+n);
        System.out.println("Actual authored creature watchers: "+all.length+" exact fields on "+prior.size()+" native stock owners, "+n+" complete target network-serializer read/writes in memory; no client/server network, spawn, or original protocol parity.");
    }
}
