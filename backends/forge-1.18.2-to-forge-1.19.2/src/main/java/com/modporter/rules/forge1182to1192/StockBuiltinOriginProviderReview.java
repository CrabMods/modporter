package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * Explicit STOCK_BUILTIN native-origin review. It does not accept project receipts, mint a
 * signature, install a listener or alter any source/target registry. Matching observations
 * are still a HOLD until a distinct production stock authority is defined and validated.
 */
public final class StockBuiltinOriginProviderReview {
    private StockBuiltinOriginProviderReview() {}
    private static final int MAX_OBSERVATION_BYTES=1_000_000;
    private static final String PREFIX="net/minecraft/";
    private static final String BIOME=PREFIX+"world/level/biome/Biome.class";
    private static final String ACCESS=PREFIX+"core/RegistryAccess.class";
    private static final String LOADER=PREFIX+"resources/RegistryLoader.class";
    private static final String STORAGE=PREFIX+"resources/RegistryResourceAccess$InMemoryStorage.class";
    private static final String STOCK_ORIGIN="STOCK_BUILTIN_IN_MEMORY_STORAGE";
    private static final String TARGET_ORIGIN="TARGET_STOCK_BUILTIN_HOLDER";
    private static final List<String> OLD_FLOW=List.of("native-builtin-before-decode","authored-listener-enter",
        "authored-listener-return","native-builtin-after-decode","old-native-registered-identical-object");
    private static final Set<String> OLD_FIELDS=Set.of("diagnosticOnly","originKind","registeredKey",
        "oldBuiltinDecodedRawSha256","oldCategory","nativeValueIsIdenticalRegistryPayload","layers","authorBefore","authorAfter");
    private static final Set<String> TARGET_FIELDS=Set.of("diagnosticOnly","originKind","registeredKey","targetStockEncodedRawSha256",
        "nativeValueIsIdenticalRegistryPayload","targetNativeDirectRoundTripPass","historicalCallbacks");
    private static final Set<String> CATEGORIES=Set.of("none","taiga","extreme_hills","jungle","mesa","plains","savanna",
        "icy","the_end","beach","forest","ocean","desert","river","swamp","mushroom","nether","underground","mountain");

    public record MeasuredInput(Path path,String independentlyApprovedSha256){}
    public record Request(String registeredKey,Path oldPatchedSdk,Path oldNativeSdk,Path oldForgeApi,Path targetNamedSdk,
        MeasuredInput oldObservation,MeasuredInput oldBuiltinCodecInput,
        MeasuredInput targetObservation,MeasuredInput targetBuiltinCodecOutput){}
    public enum Decision {
        HOLD_UNSUPPORTED_AUTHOR_CATEGORY_MUTATION,
        HOLD_NATIVE_BUILTIN_PAYLOAD_DIFFERS,
        HOLD_NO_PRODUCTION_STOCK_BUILTIN_ISSUER
    }
    public enum DifferenceKind { MODERN_ONLY, LEGACY_ONLY, ARRAY_LENGTH, VALUE_CHANGED }
    /** Paths are bound to the two raw payload fingerprints, not instructions to replace a value. */
    public record BaselineDifference(String pointer,DifferenceKind kind,List<String> strictModernTailPointers) {
        public BaselineDifference{strictModernTailPointers=List.copyOf(strictModernTailPointers);}
    }
    public record Report(Decision decision,String registeredKey,String oldBodySha256,String targetBodySha256,
        List<String> differencePaths,int differenceCount,List<BaselineDifference> baselineDifferences,
        String authoredCategoryBefore,String authoredCategoryAfter,List<String> observedOreAdds,List<String> observedSpawnAdds) {
        public Report{
            baselineDifferences=List.copyOf(baselineDifferences);
            differencePaths=List.copyOf(differencePaths);observedOreAdds=List.copyOf(observedOreAdds);
            observedSpawnAdds=List.copyOf(observedSpawnAdds);
        }
        public boolean hasNativeAuthority(){return false;}
    }

    public static Report review(Request input)throws Exception{
        Objects.requireNonNull(input);
        require(validKey(input.registeredKey()),"invalid selected built-in registry key");
        checkNativeRoles(input);
        byte[] oldReport=read(input.oldObservation()),source=read(input.oldBuiltinCodecInput());
        byte[] newReport=read(input.targetObservation()),target=read(input.targetBuiltinCodecOutput());
        return compareObservedPair(input.registeredKey(),HistoricalBiomeStrictJson.parseObject(oldReport),
            HistoricalBiomeStrictJson.parseObject(source),sha(source),HistoricalBiomeStrictJson.parseObject(newReport),
            HistoricalBiomeStrictJson.parseObject(target),sha(target));
    }

    private static void checkNativeRoles(Request i)throws Exception{
        TypedFixedBiomeCarrierReview.checkArchive(i.oldPatchedSdk(),"fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180",Map.of(
            STORAGE,"ee7c01f3639c0b9497291130f171a5e92ab49afee4adcae4d6beb863679421df",
            BIOME,"c1b9d4bf958a3721329c49448db4b11f5ff5b0e0174c270fcef3b6bf74b59aeb"),Set.of(ACCESS,LOADER));
        TypedFixedBiomeCarrierReview.checkArchive(i.oldNativeSdk(),"21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be",Map.of(
            ACCESS,"281392dc8b756a982e20e8864c9d4c96bcfc77de922f668d4ef7abbd82ef5d8b",
            LOADER,"313e87b2f109aa3c320703880de4bd528b9e3b8d47db25f8a72c470a8e5d346c"),Set.of());
        TypedFixedBiomeCarrierReview.checkArchive(i.oldForgeApi(),"05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c",Map.of(
            "net/minecraftforge/common/ForgeHooks.class","592e4a703c2097e58ffb3d7355620debf13f7cf19541bd062ca3e6142478e310"),Set.of());
        TypedFixedBiomeCarrierReview.checkArchive(i.targetNamedSdk(),"d3a7bf19f214dccbce1bcea3e2fd67ac4d342d519461efcab29dc53d9af301b4",Map.of(
            ACCESS,"29fdc94d8eb214dc8cb180bf6b288c68fa894d3fb66710eae621c2f7f851db58",
            LOADER,"e8945cba1fcf3e68c9f0d879312b09f78f4c5ad7ad55c7fa8349a34ed6558960",
            BIOME,"2f45f5f0e49f7c2831b8243b3bdd4db67b340a2045a060d8dcfb36b25f4e2d8d"),Set.of());
    }

    // The package-local comparison handles already measured artifacts. No returned object is usable as runtime authority.
    static Report compareObservedPair(String key,Map<String,Object> old,Map<String,Object> oldBody,String oldSha,
                                     Map<String,Object> target,Map<String,Object> targetBody,String targetSha){
        require(validKey(key)&&validSha(oldSha)&&validSha(targetSha),"invalid stock evidence declaration");
        require(old.keySet().equals(OLD_FIELDS)&&Boolean.TRUE.equals(old.get("diagnosticOnly"))
            &&STOCK_ORIGIN.equals(old.get("originKind"))&&key.equals(old.get("registeredKey"))
            &&oldSha.equals(old.get("oldBuiltinDecodedRawSha256"))&&Boolean.TRUE.equals(old.get("nativeValueIsIdenticalRegistryPayload"))
            &&OLD_FLOW.equals(old.get("layers")),"old diagnostic does not preserve native builtin ordering and holder identity");
        require(target.keySet().equals(TARGET_FIELDS)&&Boolean.TRUE.equals(target.get("diagnosticOnly"))
            &&TARGET_ORIGIN.equals(target.get("originKind"))&&key.equals(target.get("registeredKey"))
            &&targetSha.equals(target.get("targetStockEncodedRawSha256"))&&Boolean.TRUE.equals(target.get("nativeValueIsIdenticalRegistryPayload"))
            &&Boolean.TRUE.equals(target.get("targetNativeDirectRoundTripPass"))
            &&new HistoricalBiomeStrictJson.NumberToken("0").equals(target.get("historicalCallbacks")),
            "target diagnostic does not preserve same builtin holder and stock no-callback state");
        require(key.equals(oldBody.get("forge:registry_name"))
              &&old.get("oldCategory") instanceof String cat&&CATEGORIES.contains(cat)&&cat.equals(oldBody.get("category"))
              &&!targetBody.containsKey("forge:registry_name")&&!targetBody.containsKey("category"),
              "legacy builtin metadata lost, rekeyed or leaked to target stock");
        var prior=shape(old.get("authorBefore"));
        var after=shape(old.get("authorAfter"));
        require(old.get("oldCategory").equals(prior.category()),"authored callback received a different old category");
        require(after.ores().size()>=prior.ores().size()&&after.ores().subList(0,prior.ores().size()).equals(prior.ores()),
          "observer cannot infer an append delta across replaced ore identities");
        var oldBase=new LinkedHashMap<>(oldBody);oldBase.remove("category");oldBase.remove("forge:registry_name");
        var delta=new Delta();delta.walk("",oldBase,targetBody);
        var decision=!prior.category().equals(after.category())?Decision.HOLD_UNSUPPORTED_AUTHOR_CATEGORY_MUTATION
            :delta.total==0?Decision.HOLD_NO_PRODUCTION_STOCK_BUILTIN_ISSUER:Decision.HOLD_NATIVE_BUILTIN_PAYLOAD_DIFFERS;
        return new Report(decision,key,oldSha,targetSha,delta.paths.stream().map(BaselineDifference::pointer).toList(),
            delta.total,delta.paths,prior.category(),after.category(),after.ores().subList(prior.ores().size(),after.ores().size()),
            spawnAdds(prior.spawns(),after.spawns()));
    }
    private record Shape(String category,List<String> ores,List<String> spawns){}
    private static Shape shape(Object value){
        require(value instanceof Map<?,?>,"missing real native author readback");
        var obj=(Map<?,?>)value;
        require(obj.keySet().equals(Set.of("category","ores","spawns"))&&obj.get("category") instanceof String
            &&CATEGORIES.contains(obj.get("category")),"malformed readback category/keys");
        return new Shape((String)obj.get("category"),strings(obj.get("ores"),false),strings(obj.get("spawns"),true));
    }
    private static List<String> strings(Object v,boolean spawn){
        require(v instanceof List<?> list&&list.size()<=4096,"unbounded author readback");
        var out=new ArrayList<String>();
        for(Object part:(List<?>)v){
            require(part instanceof String s&&s.length()<=250&&(spawn
                ?validSpawn(s):validKey(s)),
                "invalid author readback element");
            out.add((String)part);
        }
        return out;
    }
    private static boolean validSpawn(String s){
        var parts=s.split("\\|",-1);
        return parts.length==5&&parts[0].matches("[a-z0-9_]{1,56}")&&validKey(parts[1])&&
            parts[2].matches("[1-9][0-9]{0,6}")&&parts[3].matches("(0|[1-9][0-9]{0,6})")&&
            parts[4].matches("(0|[1-9][0-9]{0,6})")&&Integer.parseInt(parts[3])<=Integer.parseInt(parts[4]);
    }
    private static Map<String,List<String>> bySpawnCategory(List<String> ordered){
        var groups=new LinkedHashMap<String,List<String>>();
        for(String row:ordered){
            String category=row.substring(0,row.indexOf('|'));
            groups.computeIfAbsent(category,k->new ArrayList<>()).add(row);
        }
        return groups;
    }
    private static List<String> spawnAdds(List<String> before,List<String> after){
        var initial=bySpawnCategory(before);var terminal=bySpawnCategory(after);
        var out=new ArrayList<String>();
        for(var row:terminal.entrySet()){
            var prior=initial.remove(row.getKey());if(prior==null)prior=List.of();
            var next=row.getValue();
            require(next.size()>=prior.size()&&next.subList(0,prior.size()).equals(prior),
                "cannot model changed spawn ordering or weights as a strict addition");
            out.addAll(next.subList(prior.size(),next.size()));
        }
        require(initial.isEmpty(),"cannot model an omitted spawn category as an addition");
        return out;
    }
    private static final class Delta{
        int total;
        final List<BaselineDifference> paths=new ArrayList<>();
        void add(String path,DifferenceKind kind,List<String> modernTail){
            total++;if(paths.size()<60)paths.add(new BaselineDifference(path,kind,modernTail));
        }
        void walk(String p,Object a,Object b){
            if(a instanceof Map<?,?> am&&b instanceof Map<?,?> bm){
                var keys=new TreeSet<String>();
                am.keySet().forEach(x->keys.add((String)x));bm.keySet().forEach(x->keys.add((String)x));
                for(String k:keys){
                    var n=p+"/"+k.replace("~","~0").replace("/","~1");
                    if(!am.containsKey(k))add(n,DifferenceKind.MODERN_ONLY,List.of());
                    else if(!bm.containsKey(k))add(n,DifferenceKind.LEGACY_ONLY,List.of());
                    else walk(n,am.get(k),bm.get(k));
                }
            }else if(a instanceof List<?> al&&b instanceof List<?> bl){
                if(al.size()!=bl.size()){
                    var tail=new ArrayList<String>();
                    if(bl.size()>al.size()&&bl.subList(0,al.size()).equals(al)){
                        for(int j=al.size();j<bl.size()&&tail.size()<60;j++)tail.add(p+"/"+j);
                    }
                    add(p+"/#length",DifferenceKind.ARRAY_LENGTH,tail);
                }
                for(int j=0;j<Math.min(al.size(),bl.size());j++)walk(p+"/"+j,al.get(j),bl.get(j));
            }else if(!Objects.equals(a,b))add(p,DifferenceKind.VALUE_CHANGED,List.of());
        }
    }
    private static byte[] read(MeasuredInput i)throws Exception{
        Objects.requireNonNull(i);
        var p=i.path();
        require(validSha(i.independentlyApprovedSha256())&&p!=null&&p.isAbsolute()&&p.equals(p.toRealPath())
            &&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS),"not an independently approved canonical observation");
        byte[] b;
        try(var f=Files.newInputStream(p)){b=f.readNBytes(MAX_OBSERVATION_BYTES+1);}
        require(b.length>0&&b.length<=MAX_OBSERVATION_BYTES&&sha(b).equals(i.independentlyApprovedSha256()),"native builtin observation drift");
        return b;
    }
    private static boolean validKey(String s){return s!=null&&s.matches("[a-z0-9_.-]+:[a-z0-9/_.-]+");}
    private static boolean validSha(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static String sha(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
