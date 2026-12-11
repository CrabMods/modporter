package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Read-only, operator-configured evidence for gaps in the existing data-provider pass. */
final class TypedGatherDataSchedulingProfile {
    private static final String PATCHED="cd2b08550c4efb70db1dad762815f62c8719033bd75067992f8963e6f1ace0a0";
    private static final String BASE="61c7303b6fe9f3a33bade3a707eeba18b68e8ff49de56398555b84211d27f9c3";
    private static final String UNIVERSAL="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String BUS="81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9";
    private static final String LOADER="842b3750055dada682402889791d9f2871a3fab0fa2934176a7411b7570d151c";
    private static final String TARGET="d3a7bf19f214dccbce1bcea3e2fd67ac4d342d519461efcab29dc53d9af301b4";
    private static final Set<String> VANILLA=classes("net/minecraft/data/DataGenerator",
        "net/minecraft/data/loot/LootTableProvider","net/minecraft/data/recipes/RecipeProvider","net/minecraft/data/HashCache");
    private static final Set<String> JOINED;
    static {
        var copy=new HashSet<>(VANILLA);
        copy.add("net/minecraft/data/DataProvider.class");
        JOINED=Set.copyOf(copy);
    }
    private static final List<String> ROLES=List.of(PATCHED,BASE,UNIVERSAL,BUS,LOADER);
    private static final Map<String,Set<String>> OLDER=Map.of(
        PATCHED,VANILLA, BASE,JOINED,
        UNIVERSAL,classes("net/minecraftforge/forge/event/lifecycle/GatherDataEvent",
                          "net/minecraftforge/forge/event/lifecycle/GatherDataEvent$DataGeneratorConfig"),
        BUS,classes("net/minecraftforge/eventbus/api/IEventBus","net/minecraftforge/eventbus/api/SubscribeEvent"),
        LOADER,classes("net/minecraftforge/fml/common/Mod","net/minecraftforge/fml/common/Mod$EventBusSubscriber",
                      "net/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus",
                      "net/minecraftforge/fml/javafmlmod/FMLJavaModLoadingContext"));
    private static final Set<String> NEWER=classes("net/minecraft/data/DataGenerator","net/minecraft/data/DataProvider",
        "net/minecraft/data/HashCache","net/minecraft/data/CachedOutput",
        "net/minecraft/data/loot/LootTableProvider","net/minecraft/data/recipes/RecipeProvider",
        "net/minecraftforge/data/event/GatherDataEvent","net/minecraftforge/data/event/GatherDataEvent$DataGeneratorConfig");
    private static final Set<String> ALL;
    static {
        var copy=new HashSet<>(NEWER);
        OLDER.values().forEach(copy::addAll);
        ALL=Set.copyOf(copy);
    }

    record Finding(String path,int line,String reason,String nameProof,String busProof) {}
    private final Path manifest,target;
    private final String manifestSha;
    TypedGatherDataSchedulingProfile(Path manifest,String manifestSha,Path target) {
        this.manifest=manifest;this.manifestSha=manifestSha;this.target=target;
    }
    List<Finding> inspect(Path root)throws Exception {
        var cp=checkedOperands();
        var graph=HistoricJavaAttribution.freezeAnchored(root);
        var reviewed=HistoricJavaAttribution.compile(root,cp,graph,true,"Historical Forge data-provider source attribution failed",units->{
            var routes=TypedGatherDataModBusReview.inspect(units);
            var found=new ArrayList<Finding>();
            for(var u:units)for(var site:TypedGatherDataSchedulingReview.review(u)) {
                var admitted=routes.stream().filter(r->r.callback().equals(site.callback())).toList();
                var why=site.state();
                String bus=admitted.size()==1?admitted.get(0).kind():"";
                if(why.equals("HOLD_REQUIRE_ACTUAL_STOCK_CALLBACK")&&!bus.isEmpty())
                    why="HOLD_NATIVE_NAME_TIMING_AND_UNPROVED_GENERATOR_COHORT";
                else if(admitted.size()>1&&why.equals("HOLD_REQUIRE_ACTUAL_STOCK_CALLBACK"))
                    why="HOLD_MULTIPLE_FORGE_MOD_BUS_SOURCE_EDGES";
                found.add(new Finding(u.relativePath(),(int)u.tree().getLineMap().getLineNumber(site.at()),
                    why,site.getNameProof(),bus));
            }
            return List.copyOf(found);
        });
        require(graph.equals(HistoricJavaAttribution.freezeAnchored(root))&&cp.equals(checkedOperands()),
            "Historical Forge data-provider source or operands changed during review");
        return reviewed;
    }

    List<Path> checkedOperands()throws Exception {
        require(manifestSha.matches("[0-9a-f]{64}")&&Files.size(physical(manifest))<=65_536&&manifestSha.equals(sha(manifest)),
            "Invalid or changed data-provider SDK manifest");
        require(TARGET.equals(sha(physical(target)))&&jarRoles(target,NEWER).equals(NEWER),"Unreviewed target data-provider SDK");
        var cp=new ArrayList<Path>();var seen=new HashSet<String>(); long bytes=0;
        for(String row:Files.readAllLines(manifest)) {
            var v=row.split("\\t",2);
            require(v.length==2&&v[0].matches("[0-9a-f]{64}"),"Malformed data-provider manifest entry");
            var physical=physical(Path.of(v[1]));
            require(cp.size()<100&&(bytes+=Files.size(physical))<450_000_000&&v[0].equals(sha(physical)),
                    "Unverified or excessive data-provider classpath entry");
            for(var prior:cp)require(!Files.isSameFile(prior,physical),"Duplicate historical data-provider classpath entry");
            if(cp.size()<3)require(v[0].equals(ROLES.get(cp.size())),"Historical native class role precedence changed");
            var expected=OLDER.getOrDefault(v[0],Set.of());
            require(jarRoles(physical,ALL).equals(expected),"Historical data-provider class role shadow or missing role");
            if(!expected.isEmpty())require(seen.add(v[0]),"Duplicate historical data-provider native role");
            cp.add(physical);
        }
        require(seen.containsAll(ROLES),"Missing historical data-provider native classpath roles");
        return List.copyOf(cp);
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
                "Implicit historical data-provider classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched.contains(key))require(found.add(key),"Duplicate data-provider class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched.contains(key.substring(end+1)),"Versioned data-provider class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical data-provider evidence operand");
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
