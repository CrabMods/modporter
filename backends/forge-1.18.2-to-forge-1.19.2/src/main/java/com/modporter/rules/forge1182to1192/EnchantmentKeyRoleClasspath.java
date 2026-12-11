package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Ordered, reviewed Forge 40.2 and 43.5 server-derived class roles. */
final class EnchantmentKeyRoleClasspath {
    private static final List<String> OLD_ORDER=List.of("d0a075da714852ec265db7aa18b181be674c6c215455fcb60250cc88fc74fd5f","4993f609d3a36a79be1d097cddd26b70b408110072852c669feaa47e0d4033ab","21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be","df22490651a6fe07a0996c3cf59a89df0b1e74579418be98aba0ccdc7b16ab7d");
    private static final Map<String,Set<String>> OLD=Map.of(
        "d0a075da714852ec265db7aa18b181be674c6c215455fcb60250cc88fc74fd5f",classes("net/minecraft/resources/ResourceLocation","net/minecraft/core/Registry","net/minecraft/world/item/enchantment/Enchantment"),
        "4993f609d3a36a79be1d097cddd26b70b408110072852c669feaa47e0d4033ab",classes("net/minecraft/resources/ResourceLocation","net/minecraft/core/Registry","net/minecraft/world/item/enchantment/Enchantment"),
        "21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be",classes("net/minecraft/resources/ResourceLocation","net/minecraft/core/Registry","net/minecraft/world/item/enchantment/Enchantment"),
        "df22490651a6fe07a0996c3cf59a89df0b1e74579418be98aba0ccdc7b16ab7d",classes("net/minecraftforge/fml/event/lifecycle/FMLCommonSetupEvent","net/minecraftforge/fml/event/lifecycle/ParallelDispatchEvent","net/minecraftforge/registries/ForgeRegistryEntry","net/minecraftforge/registries/IForgeRegistryEntry"),
        "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9",classes("net/minecraftforge/eventbus/api/IEventBus"),
        "7f03c6bf7c0dec61ee9fed43530b9de899f9634a17620be67f25558c8f965905",classes("net/minecraftforge/fml/common/Mod","net/minecraftforge/fml/javafmlmod/FMLJavaModLoadingContext"));
    private static final List<String> NEW_ORDER=List.of("c3e9e6f7a6ef45f593f62a074e26bc3ef07406364bb9792a54c84d3e8a1e1319","6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2","18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a","a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75");
    private static final Map<String,Set<String>> NEW=Map.of(
        "c3e9e6f7a6ef45f593f62a074e26bc3ef07406364bb9792a54c84d3e8a1e1319",classes("net/minecraft/resources/ResourceLocation","net/minecraft/core/Registry","net/minecraft/world/item/enchantment/Enchantment"),
        "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2",classes("net/minecraft/resources/ResourceLocation","net/minecraft/core/Registry","net/minecraft/world/item/enchantment/Enchantment"),
        "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",classes("net/minecraft/resources/ResourceLocation","net/minecraft/core/Registry","net/minecraft/world/item/enchantment/Enchantment"),
        "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",classes("net/minecraftforge/fml/event/lifecycle/FMLCommonSetupEvent","net/minecraftforge/fml/event/lifecycle/ParallelDispatchEvent"),
        "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897",classes("net/minecraftforge/eventbus/api/IEventBus"),
        "5952204ba4db34b9c0066988a5994f8eb414b32e970e7d2a03fd7dfe7a91877f",classes("net/minecraftforge/fml/common/Mod","net/minecraftforge/fml/javafmlmod/FMLJavaModLoadingContext"));
    private static final Set<String> WATCHED=java.util.stream.Stream.concat(OLD.values().stream(),NEW.values().stream())
        .flatMap(Collection::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());
    static List<Path> admit(Path manifest,String expected,boolean historical)throws Exception{
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid enchantment key compile manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "enchantment key compile manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid enchantment key compile manifest encoding");
        var roles=historical?OLD:NEW;
        var first=historical?OLD_ORDER:NEW_ORDER;
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed enchantment key compile manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified enchantment key compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate enchantment key compile operand");
            if(out.size()<first.size())require(parts[0].equals(first.get(out.size())),"enchantment key class role precedence changed");
            var exp=roles.getOrDefault(parts[0],Set.of());
            require(jarRoles(binary,WATCHED).equals(exp),"Foreign or incomplete enchantment key compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate enchantment key compile role");
            out.add(binary);
        }
        require(seen.containsAll(roles.keySet()),"Missing enchantment key compile role");
        return List.copyOf(out);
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
                "Implicit enchantment key classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched.contains(key))require(found.add(key),"Duplicate enchantment key class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched.contains(key.substring(end+1)),"Versioned enchantment key class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical enchantment key evidence operand");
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
