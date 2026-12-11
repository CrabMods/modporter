package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Physical watched owner admission for the verified 40.1 -> 43.5 LivingDeath route. */
final class LivingDeathOwnerClasspath {
    private static final String NAMED="e457e82aa18e5800dc98456fc0cc63f964ff0f4ce7068ad36c74943ab6a977d5";
    private static final String PATCH="f77beb3e2c3115c233991d8318bb5defdc2aa113c116e6794d995b3d0fa6151c";
    private static final String BASE="1203e857332e8d8655beb956dfc62e7fb527ca5419904e48185cc4c5bb0ccd62";
    private static final String FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String OLD_BUS="81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9";
    private static final String OLD_LOADER="842b3750055dada682402889791d9f2871a3fab0fa2934176a7411b7570d151c";
    private static final String TARGET="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final String TARGET_BUS="4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897";
    private static final String TARGET_LOADER="5952204ba4db34b9c0066988a5994f8eb414b32e970e7d2a03fd7dfe7a91877f";
    private static final String ENTITY="net/minecraft/world/entity/Entity", LIVING="net/minecraft/world/entity/LivingEntity",
        DAMAGE="net/minecraft/world/damagesource/DamageSource", ENTITY_EVENT="net/minecraftforge/event/entity/EntityEvent",
        LIVING_EVENT="net/minecraftforge/event/entity/living/LivingEvent", DEATH="net/minecraftforge/event/entity/living/LivingDeathEvent";
    private static final Set<String> BUS=classes("net/minecraftforge/eventbus/api/SubscribeEvent",
        "net/minecraftforge/eventbus/api/Cancelable","net/minecraftforge/eventbus/api/Event");
    private static final Set<String> LOADER=classes("net/minecraftforge/fml/common/Mod",
        "net/minecraftforge/fml/common/Mod$EventBusSubscriber","net/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus");
    private static final Map<String,Set<String>> OLD=Map.of(NAMED,classes(ENTITY),
        PATCH,classes(ENTITY,LIVING),BASE,classes(ENTITY,LIVING,DAMAGE),
        FORGE,classes(ENTITY_EVENT,LIVING_EVENT,DEATH),OLD_BUS,BUS,OLD_LOADER,LOADER);
    private static final Map<String,Set<String>> NEW=Map.of(
        TARGET,classes(ENTITY,LIVING,DAMAGE,ENTITY_EVENT,LIVING_EVENT,DEATH),TARGET_BUS,BUS,TARGET_LOADER,LOADER);
    private static final Set<String> WATCHED;
    static {
        var set=new HashSet<String>();OLD.values().forEach(set::addAll);NEW.values().forEach(set::addAll);WATCHED=Set.copyOf(set);
    }
    private static final String CHANGE_PATCH="92de04b82205209189d6e501516d0cb1ec72a97e9779a4f11d058940de04c3c1";
    private static final String CHANGE_BASE="483126784d3736fc9863135f9409b5497b3a5c89f73f590a82875202bc148d29";
    private static final String CHANGE_FORGE="8a355283d1b35c994a2176ffef03e8b59ec9be3bfeb641ee31fcede17e249f17";
    private static final String CHANGE_LOADER="3dd6e75363f44cfb41efaf19e8f0973cd7f0b1d711cf7dd65f284f2abef329fd";
    private static final String STOCK_ITEMS_CLASS="net/minecraft/world/item/Items.class";
    private static final String STOCK_ITEMS_PROJECTION="3b569a197857bccfca94bd130905ff3970a526de2004e0261540c1eb44f7d3bb";
    private static final String STOCK_STACK_CLASS="net/minecraft/world/item/ItemStack.class";
    private static final String STOCK_STACK_PROJECTION="96958045ff3f181966bd9d41789fe8e3ddc92ffe259e3fa09cc338d2c9bfdf42";
    private static final String CHANGE="net/minecraftforge/event/entity/living/LivingChangeTargetEvent";
    private static final Set<String> CHANGE_EVENTS=classes(CHANGE,CHANGE+"$LivingTargetType",CHANGE+"$ILivingTargetType",ENTITY_EVENT,LIVING_EVENT);
    private static final Map<String,Set<String>> CHANGE_OLD=Map.of(
        CHANGE_PATCH,classes(ENTITY,LIVING),CHANGE_BASE,classes(ENTITY,LIVING),CHANGE_FORGE,CHANGE_EVENTS,
        OLD_BUS,BUS,CHANGE_LOADER,LOADER);
    private static final Map<String,Set<String>> DEATH_403_OLD=Map.of(
        CHANGE_PATCH,classes(ENTITY,LIVING),CHANGE_BASE,classes(ENTITY,LIVING,DAMAGE),
        CHANGE_FORGE,classes(ENTITY_EVENT,LIVING_EVENT,DEATH),OLD_BUS,BUS,CHANGE_LOADER,LOADER);
    private static final Map<String,Set<String>> CHANGE_NEW=Map.of(
        TARGET,classes(ENTITY,LIVING,ENTITY_EVENT,LIVING_EVENT,CHANGE,CHANGE+"$LivingTargetType",CHANGE+"$ILivingTargetType"),
        TARGET_BUS,BUS,TARGET_LOADER,LOADER);
    private static final Set<String> CHANGE_WATCHED;
    static {
        var set=new HashSet<String>();
        CHANGE_OLD.values().forEach(set::addAll);CHANGE_NEW.values().forEach(set::addAll);
        CHANGE_WATCHED=Set.copyOf(set);
    }

    static List<Path> admit(Path manifest,String expected,boolean historical)throws Exception{
        return admit(manifest,expected,historical,TypedLivingDeathGetterReview.Scope.DEATH);
    }
    static List<Path> admit(Path manifest,String expected,boolean historical,TypedLivingDeathGetterReview.Scope scope)throws Exception{
        boolean change=scope==TypedLivingDeathGetterReview.Scope.TARGET_CHANGE;
        var watched=change?CHANGE_WATCHED:WATCHED;
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid living-death compile manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Living-death compile manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid living-death compile manifest encoding");
        boolean stockItems=historical&&body.startsWith(STOCK_ITEMS_PROJECTION+"\t");
        boolean old403=historical&&(stockItems||change||body.startsWith(CHANGE_PATCH+"\t"));
        var roles=change?(historical?CHANGE_OLD:CHANGE_NEW):(historical?(old403?DEATH_403_OLD:OLD):NEW);
        var first=historical?(old403?List.of(CHANGE_PATCH,CHANGE_BASE,CHANGE_FORGE):List.of(NAMED,PATCH,BASE)):List.of(TARGET);
        if(stockItems) {
            // The separately reviewed Items projection cannot contribute a contributor or event type;
            // both real 40.3.10 class containers retain their watched SRG Items duplicate.
            watched=withClass(watched,STOCK_ITEMS_CLASS);
            var shared=new HashMap<>(roles);
            shared.put(STOCK_ITEMS_PROJECTION,Set.of(STOCK_ITEMS_CLASS));
            shared.put(CHANGE_PATCH,withClass(shared.get(CHANGE_PATCH),STOCK_ITEMS_CLASS));
            shared.put(CHANGE_BASE,withClass(shared.get(CHANGE_BASE),STOCK_ITEMS_CLASS));
            var rows=body.lines().toList();
            if(rows.size()>1&&rows.get(1).startsWith(STOCK_STACK_PROJECTION+"\t")){
                watched=withClass(watched,STOCK_STACK_CLASS);
                shared.put(STOCK_STACK_PROJECTION,Set.of(STOCK_STACK_CLASS));
                shared.put(CHANGE_PATCH,withClass(shared.get(CHANGE_PATCH),STOCK_STACK_CLASS));
                shared.put(CHANGE_BASE,withClass(shared.get(CHANGE_BASE),STOCK_STACK_CLASS));
                first=List.of(STOCK_ITEMS_PROJECTION,STOCK_STACK_PROJECTION,CHANGE_PATCH,CHANGE_BASE,CHANGE_FORGE);
            } else first=List.of(STOCK_ITEMS_PROJECTION,CHANGE_PATCH,CHANGE_BASE,CHANGE_FORGE);
            roles=Map.copyOf(shared);
        }
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed living-death compile manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified living-death compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate living-death compile operand");
            if(out.size()<first.size())require(parts[0].equals(first.get(out.size())),"Living-death class role precedence changed");
            var exp=roles.getOrDefault(parts[0],Set.of());
            require(jarRoles(binary,watched).equals(exp),"Foreign or incomplete living-death compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate living-death compile role");
            out.add(binary);
        }
        require(seen.containsAll(roles.keySet()),"Missing living-death compile role");
        return List.copyOf(out);
    }
    private static Set<String> withClass(Set<String> known,String extra) {
        var out=new HashSet<>(known);out.add(extra);return Set.copyOf(out);
    }
    private static Set<String> classes(String... names) {
        var out=new HashSet<String>();
        for(var n:names)out.add(n+".class");
        return Set.copyOf(out);
    }
    private static Set<String> jarRoles(Path artifact,Set<String> watched)throws Exception {
        var found=new HashSet<String>();
        try(var jar=new JarFile(artifact.toFile(),false)) {
            var manifest=jar.getManifest();
            require(manifest==null||manifest.getMainAttributes().getValue("Class-Path")==null,
                "Implicit historical living death classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched.contains(key))require(found.add(key),"Duplicate living death class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched.contains(key.substring(end+1)),"Versioned living death class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical living death evidence operand");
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
