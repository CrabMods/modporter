package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Mechanical authorization of the exact historical and target class owners used by the typed rule. */
final class EntityJoinOwnerClasspath {
    private static final String OLD_NAMED="e457e82aa18e5800dc98456fc0cc63f964ff0f4ce7068ad36c74943ab6a977d5";
    private static final String OLD_PATCHED="f77beb3e2c3115c233991d8318bb5defdc2aa113c116e6794d995b3d0fa6151c";
    private static final String OLD_BASE="1203e857332e8d8655beb956dfc62e7fb527ca5419904e48185cc4c5bb0ccd62";
    private static final String OLD_FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String OLD_BUS="81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9";
    private static final String NEW_SDK="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final String NEW_BUS="4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897";
    private static final String ENTITY="net/minecraft/world/entity/Entity", LEVEL="net/minecraft/world/level/Level",
        ENTITY_EVENT="net/minecraftforge/event/entity/EntityEvent", FORGE="net/minecraftforge/common/MinecraftForge",
        OLD="net/minecraftforge/event/entity/EntityJoinWorldEvent", NEW="net/minecraftforge/event/entity/EntityJoinLevelEvent";
    private static final Set<String> STOCK=classes(ENTITY,LEVEL);
    private static final Set<String> BUS=classes("net/minecraftforge/eventbus/api/IEventBus","net/minecraftforge/eventbus/api/Event",
        "net/minecraftforge/eventbus/api/Cancelable","net/minecraftforge/eventbus/api/EventPriority");
    private static final Map<String,Set<String>> HISTORICAL=Map.of(
        OLD_NAMED,STOCK,OLD_PATCHED,STOCK,OLD_BASE,STOCK,OLD_FORGE,classes(OLD,ENTITY_EVENT,FORGE),OLD_BUS,BUS);
    private static final Map<String,Set<String>> TARGET=Map.of(NEW_SDK,classes(NEW,ENTITY_EVENT,FORGE,ENTITY,LEVEL),NEW_BUS,BUS);
    private static final String PLACE_OLD="net/minecraftforge/event/world/BlockEvent";
    private static final String PLACE_NEW="net/minecraftforge/event/level/BlockEvent";
    private static final String STATE="net/minecraft/world/level/block/state/BlockState";
    private static final String ACCESSOR="net/minecraft/world/level/LevelAccessor";
    private static final String POS="net/minecraft/core/BlockPos";
    private static final String SNAPSHOT="net/minecraftforge/common/util/BlockSnapshot";
    private static final Set<String> PLACE_FIELDS=classes(STATE,ACCESSOR,POS,SNAPSHOT);
    private static final Set<String> WATCHED;
    static {
        var s=new HashSet<String>();
        HISTORICAL.values().forEach(s::addAll);TARGET.values().forEach(s::addAll);WATCHED=Set.copyOf(s);
    }
    static List<Path> admit(Path manifest,String expected,boolean historical)throws Exception{
        return admit(manifest,expected,historical,TypedEntityJoinCallbackReview.Scope.ENTITY_JOIN);
    }

    static List<Path> admit(Path manifest,String expected,boolean historical,TypedEntityJoinCallbackReview.Scope scope)throws Exception{
        if(scope==TypedEntityJoinCallbackReview.Scope.EFFECT_ADDED)
            return HistoricRegistryAndTickClasspath.admitEffectAdded(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.PLAYER_LOGOUT)
            return HistoricRegistryAndTickClasspath.admitLogout(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.PLAYER_CLONE)
            return HistoricRegistryAndTickClasspath.admitClone(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.CHUNK_LIFETIME)
            return HistoricRegistryAndTickClasspath.admitChunk(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.PLAYER_TRACKING)
            return HistoricRegistryAndTickClasspath.admitTracking(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.ENTITY_LEAVE)
            return HistoricRegistryAndTickClasspath.admitLeave(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.LEVEL_LIFETIME)
            return HistoricRegistryAndTickClasspath.admitLifetime(manifest,expected,historical);
        if(scope==TypedEntityJoinCallbackReview.Scope.LEVEL_TICK)
            return LevelTickRoleClasspath.admit(manifest,expected,historical);
        boolean place=scope==TypedEntityJoinCallbackReview.Scope.BLOCK_PLACE;
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid entity join compile manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Entity join compile manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid entity join compile manifest encoding");
        var roles=historical?HISTORICAL:TARGET;
        var first=historical?List.of(OLD_NAMED,OLD_PATCHED,OLD_BASE):List.of(NEW_SDK);
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed entity join compile manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified entity join compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate entity join compile operand");
            if(out.size()<first.size())require(parts[0].equals(first.get(out.size())),"Entity join class role precedence changed");
            var exp=new HashSet<>(roles.getOrDefault(parts[0],Set.of()));
            if(place)exp.addAll(placeRoles(parts[0]));
            require(jarRoles(binary,WATCHED,place).equals(exp),"Foreign or incomplete entity join compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate entity join compile role");
            out.add(binary);
        }
        require(seen.containsAll(roles.keySet()),"Missing entity join compile role");
        return List.copyOf(out);
    }
    private static Set<String> classes(String... names) {
        var out=new HashSet<String>();
        for(var n:names)out.add(n+".class");
        return Set.copyOf(out);
    }
    private static Set<String> placeRoles(String artifact){
        return switch(artifact) {
            case OLD_PATCHED -> classes(STATE);
            case OLD_BASE -> classes(STATE,ACCESSOR,POS);
            case OLD_FORGE -> placeFamily(PLACE_OLD,true);
            case NEW_SDK -> placeFamily(PLACE_NEW,false);
            default -> Set.of();
        };
    }
    private static Set<String> placeFamily(String umbrella,boolean old){
        var n=new HashSet<String>();
        var variants=List.of("BlockToolModificationEvent","BreakEvent","CreateFluidSourceEvent","CropGrowEvent",
            "CropGrowEvent$Post","CropGrowEvent$Pre","EntityMultiPlaceEvent","EntityPlaceEvent",
            "FarmlandTrampleEvent","FluidPlaceBlockEvent","NeighborNotifyEvent","PortalSpawnEvent");
        n.add(umbrella+".class");
        for(var variant:variants)n.add(umbrella+"$"+variant+".class");
        if(old) {
            n.add(umbrella+"$BlockToolInteractEvent.class");
            n.addAll(classes(SNAPSHOT));
        } else n.addAll(PLACE_FIELDS);
        return n;
    }
    private static boolean watched(Set<String> owned,String name,boolean placement){
        return owned.contains(name)||placement&&(PLACE_FIELDS.contains(name)||
            name.equals(PLACE_OLD+".class")||name.equals(PLACE_NEW+".class")||
            name.endsWith(".class")&&(name.startsWith(PLACE_OLD+"$")||name.startsWith(PLACE_NEW+"$")));
    }
    private static Set<String> jarRoles(Path artifact,Set<String> watched,boolean placement)throws Exception {
        var found=new HashSet<String>();
        try(var jar=new JarFile(artifact.toFile(),false)) {
            var manifest=jar.getManifest();
            require(manifest==null||manifest.getMainAttributes().getValue("Class-Path")==null,
                "Implicit historical entity join classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched(watched,key,placement))require(found.add(key),"Duplicate entity join class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched(watched,key.substring(end+1),placement),"Versioned entity join class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical entity join evidence operand");
        return p;
    }
    private static String sha(Path p)throws Exception {
        var state=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var b=new byte[65_536];for(int n;(n=in.read(b))>=0;)state.update(b,0,n);
        }
        return HexFormat.of().formatHex(state.digest());
    }
    private static void require(boolean ok,String cause){if(!ok)throw new IllegalArgumentException(cause);}
}
