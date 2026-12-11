package com.modporter.rules.forge1182to1192;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

final class CommittedBlockRoundTripClasspath {
    private static final String OLD="3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5";
    private static final String TARGET="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final Set<String> COMMON=Set.of("net/minecraft/world/level/block/Block.class",
        "net/minecraft/world/level/block/state/BlockBehaviour.class",
        "net/minecraftforge/registries/ForgeRegistries.class","net/minecraftforge/registries/IForgeRegistry.class",
        "net/minecraftforge/registries/ForgeRegistry.class","net/minecraft/resources/ResourceLocation.class",
        "net/minecraft/resources/ResourceKey.class");
    private static final Set<String> HISTORICAL=Set.of("net/minecraftforge/registries/ForgeRegistryEntry.class",
        "net/minecraftforge/registries/IForgeRegistryEntry.class");

    static List<Path> admit(Path manifest,String manifestSha,boolean old)throws Exception{
        physical(manifest);
        byte[] bytes;
        try(var in=Files.newInputStream(manifest,LinkOption.NOFOLLOW_LINKS)){bytes=in.readNBytes(65_537);}
        require(bytes.length<=65_536&&manifestSha.matches("[a-f0-9]{64}")&&
            manifestSha.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))),
            "Changed committed block manifest");
        var body=new String(bytes,StandardCharsets.UTF_8);
        require(Arrays.equals(bytes,body.getBytes(StandardCharsets.UTF_8)),"Invalid committed block manifest UTF-8");
        var result=new ArrayList<Path>();
        var seen=new HashSet<String>();
        var roles=new HashSet<>(COMMON);
        if(old)roles.addAll(HISTORICAL);
        var watched=new HashSet<>(COMMON);
        watched.addAll(HISTORICAL);
        long total=0;
        for(var line:body.lines().toList()){
            var pair=line.split("\\t",-1);
            require(result.size()<100&&pair.length==2&&pair[0].matches("[a-f0-9]{64}")&&seen.add(pair[0]),
                "Malformed or repeated committed block classpath role");
            var jar=Path.of(pair[1]); physical(jar);
            require((total+=Files.size(jar))<450_000_000&&pair[0].equals(sha(jar)),"Changed committed block compiler input");
            for(var prior:result)require(!Files.isSameFile(prior,jar),"Repeated committed block classpath file");
            if(result.isEmpty())require(pair[0].equals(old?OLD:TARGET),"Wrong full named committed block role");
            var present=new HashSet<String>();
            try(var zip=new JarFile(jar.toFile(),false)){
                var fm=zip.getManifest();
                require(fm==null||fm.getMainAttributes().getValue("Class-Path")==null,"Implicit committed block classpath");
                for(var entry:Collections.list(zip.entries())){
                    var name=entry.getName();
                    if(watched.contains(name))require(present.add(name),"Repeated committed block class");
                    if(name.startsWith("META-INF/versions/")){
                        int split=name.indexOf('/',"META-INF/versions/".length());
                        require(split<0||!watched.contains(name.substring(split+1)),"Versioned committed block class shadow");
                    }
                }
            }
            require(present.equals(result.isEmpty()?roles:Set.of()),"Incomplete or shadowed committed block role");
            result.add(jar);
        }
        require(!result.isEmpty(),"Missing exact committed block SDK");
        return List.copyOf(result);
    }
    private static String sha(Path p)throws Exception{
        var state=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var b=new byte[131072];
            for(int n;(n=in.read(b))>=0;)state.update(b,0,n);
        }
        return HexFormat.of().formatHex(state.digest());
    }
    private static void physical(Path p)throws Exception{
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&
            p.toRealPath().equals(p),"Nonphysical committed block compiler input");
    }
    private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}

