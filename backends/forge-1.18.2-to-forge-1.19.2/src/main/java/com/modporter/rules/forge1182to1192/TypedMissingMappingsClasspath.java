package com.modporter.rules.forge1182to1192;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Independent old/target compiler closures for the missing-mappings producer. */
final class TypedMissingMappingsClasspath {
    enum Side { OLD, TARGET }
    enum Scope { MISSING_MAPPINGS, PREPARED_SOUND_REGISTRATION }
    private static final String[] OLD = {
        "fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180",
        "21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be",
        "05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c",
        "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9",
        "842b3750055dada682402889791d9f2871a3fab0fa2934176a7411b7570d151c"
    };
    private static final String[] TARGET = {
        "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2",
        "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",
        "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",
        "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897",
        "5952204ba4db34b9c0066988a5994f8eb414b32e970e7d2a03fd7dfe7a91877f"
    };
    private static final Set<String> MC = Set.of(
        "net/minecraft/core/Registry.class","net/minecraft/resources/ResourceKey.class",
        "net/minecraft/resources/ResourceLocation.class","net/minecraft/world/entity/EntityType.class",
        "net/minecraft/world/item/Item.class","net/minecraft/world/level/block/Block.class");
    private static final Set<String> EVENT_BUS = Set.of("net/minecraftforge/eventbus/api/SubscribeEvent.class");
    private static final Set<String> FML = Set.of("net/minecraftforge/fml/common/Mod.class",
        "net/minecraftforge/fml/common/Mod$EventBusSubscriber.class","net/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus.class");
    private static final Set<String> OLD_FORGE = Set.of("net/minecraftforge/registries/ForgeRegistries.class",
        "net/minecraftforge/registries/ForgeRegistries$Keys.class","net/minecraftforge/event/RegistryEvent.class",
        "net/minecraftforge/event/RegistryEvent$MissingMappings.class","net/minecraftforge/event/RegistryEvent$MissingMappings$Mapping.class");
    private static final Set<String> TARGET_FORGE=Set.of("net/minecraftforge/registries/ForgeRegistries.class",
        "net/minecraftforge/registries/ForgeRegistries$Keys.class","net/minecraftforge/registries/MissingMappingsEvent.class",
        "net/minecraftforge/registries/MissingMappingsEvent$Mapping.class");

    private static final String OLD_SOUND_PROJECTION="0a64678cd620f5c1811beca6c107861af669c7d39622f38858869f5f070fd5b6";
    private static final String TARGET_SOUND_PROJECTION="a07c72fb76372d521054de2ef8a03b9fa99a794c26590d3d8e9338ba7f7b1328";
    private static final Set<String> SOUND_MC=Set.of("net/minecraft/sounds/SoundEvent.class","net/minecraft/sounds/SoundEvents.class");
    private static final Set<String> SOUND_OLD_FORGE=Set.of("net/minecraftforge/registries/ForgeRegistryEntry.class",
        "net/minecraftforge/registries/IForgeRegistry.class","net/minecraftforge/event/RegistryEvent$Register.class");
    private static final Set<String> SOUND_TARGET_FORGE=Set.of("net/minecraftforge/registries/IForgeRegistry.class",
        "net/minecraftforge/registries/RegisterEvent.class");

    static List<Path> admit(Path manifest,String manifestSha,Side side)throws Exception {
        return admit(manifest,manifestSha,side,Scope.MISSING_MAPPINGS);
    }

    static List<Path> admit(Path manifest,String manifestSha,Side side,Scope scope)throws Exception {
        boolean prepared=scope==Scope.PREPARED_SOUND_REGISTRATION;
        require(manifestSha.matches("[a-f0-9]{64}")&&Files.size(physical(manifest))<=65_536,"Invalid missing-mappings classpath manifest");
        byte[] raw;
        try(var in=Files.newInputStream(manifest,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&manifestSha.equals(hex(MessageDigest.getInstance("SHA-256").digest(raw))),"Changed missing-mappings classpath manifest");
        String rows=new String(raw,StandardCharsets.UTF_8);
        require(Arrays.equals(raw,rows.getBytes(StandardCharsets.UTF_8)),"Invalid missing-mappings classpath encoding");
        var cp=new ArrayList<Path>();
        var seen=new HashSet<String>();
        var order=side==Side.OLD?OLD:TARGET;
        var roles=new HashMap<String,Set<String>>();
        var projection=side==Side.OLD?OLD_SOUND_PROJECTION:TARGET_SOUND_PROJECTION;
        var ordered=prepared?List.of(projection,order[0],order[1],order[2]):List.of(order[0],order[1],order[2]);
        roles.put(order[2],prepared
            ? union(side==Side.OLD?OLD_FORGE:TARGET_FORGE,side==Side.OLD?SOUND_OLD_FORGE:SOUND_TARGET_FORGE)
            : (side==Side.OLD?OLD_FORGE:TARGET_FORGE));
        roles.put(order[3],EVENT_BUS);
        roles.put(order[4],FML);
        var watched=new HashSet<String>(MC);
        watched.addAll(EVENT_BUS);watched.addAll(FML);watched.addAll(OLD_FORGE);watched.addAll(TARGET_FORGE);
        if(prepared){
            watched.addAll(SOUND_MC); watched.addAll(SOUND_OLD_FORGE); watched.addAll(SOUND_TARGET_FORGE);
            roles.put(projection,union(SOUND_MC,Set.of("net/minecraft/resources/ResourceLocation.class")));
        }
        long bytes=0;
        for(var row:rows.lines().toList()){
            var pair=row.split("\\t",-1);
            require(pair.length==2&&pair[0].matches("[a-f0-9]{64}"),"Invalid missing-mappings classpath row");
            var p=physical(Path.of(pair[1]));
            require(cp.size()<100&&(bytes+=Files.size(p))<450_000_000&&pair[0].equals(sha(p))&&seen.add(pair[0]),
                "Invalid, excessive, or duplicate missing-mappings classpath jar");
            if(cp.size()<ordered.size()) require(ordered.get(cp.size()).equals(pair[0]),"Wrong missing-mappings patched/base/Forge order");
            for(var prior:cp) require(!Files.isSameFile(prior,p),"Repeated missing-mappings classpath jar");
            var expected=roles.getOrDefault(pair[0],Set.of());
            var found=new HashSet<>(entries(p,watched));
            if(pair[0].equals(order[0])||pair[0].equals(order[1])){
                // The exact authenticated patched/base server archives legitimately overlap.
                var vanillaExpected=prepared && (side==Side.OLD || pair[0].equals(order[1]))?union(MC,SOUND_MC):MC;
                require(found.equals(vanillaExpected),"Wrong vanilla class role for verified Forge attribution");
            }else require(found.equals(expected),"Unexpected or incomplete Forge missing-mappings class role");
            cp.add(p);
        }
        require(cp.size()>=(prepared?6:5)&&seen.containsAll(List.of(order))&&(!prepared||seen.contains(projection)),"Incomplete missing-mappings compiler closure");
        return List.copyOf(cp);
    }

    private static Set<String> union(Set<String> a,Set<String> b){
        var together=new HashSet<String>(a); together.addAll(b); return Set.copyOf(together);
    }

    private static Set<String> entries(Path p,Set<String> watched)throws Exception {
        var result=new HashSet<String>();
        try(var jar=new JarFile(p.toFile(),false)){
            var manifest=jar.getManifest();
            require(manifest==null||manifest.getMainAttributes().getValue("Class-Path")==null,"Implicit missing-mappings classpath");
            for(var e=jar.entries();e.hasMoreElements();){
                var n=e.nextElement().getName();
                if(n.startsWith("META-INF/versions/")){
                    int i=n.indexOf('/',"META-INF/versions/".length());
                    require(i<0||!watched.contains(n.substring(i+1)),"Versioned missing-mappings class role");
                }
                if(watched.contains(n)) require(result.add(n),"Duplicate missing-mappings class role");
            }
        }
        return result;
    }

    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)
            &&p.toRealPath().equals(p),"Nonphysical missing-mappings classpath input");
        return p;
    }

    private static String sha(Path p)throws Exception {
        var d=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var b=new byte[128*1024];
            for(int n;(n=in.read(b))>=0;)d.update(b,0,n);
        }
        return hex(d.digest());
    }
    private static String hex(byte[] bytes){return HexFormat.of().formatHex(bytes);}
    private static void require(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
}
