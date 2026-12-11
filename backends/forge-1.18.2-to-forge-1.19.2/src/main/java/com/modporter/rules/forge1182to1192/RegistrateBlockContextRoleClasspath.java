package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Only reviewed official server-derived compiler roles and the exact Registrate publishers. */
final class RegistrateBlockContextRoleClasspath {
    private static final String NAMED="0a64678cd620f5c1811beca6c107861af669c7d39622f38858869f5f070fd5b6";
    private static final String PATCH="fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180";
    private static final String BASE="21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be";
    private static final String FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String TARGET="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final String OLD_VENDOR="d7edc5b33aa4e948b91d433a8dc2e8ab1dec25b123915a3a81e9bdd4402099a7";
    private static final String NEW_VENDOR="b63fc673560f464e3bbb4bea8030efbea3ab0320f403ae9ffc97800e1bb7988e";
    private static final String RL="net/minecraft/resources/ResourceLocation";
    private static final String BLOCK="net/minecraft/world/level/block/Block";
    private static final String BEHAVIOUR="net/minecraft/world/level/block/state/BlockBehaviour";
    private static final String FR="net/minecraftforge/registries/ForgeRegistries";
    private static final String IF="net/minecraftforge/registries/IForgeRegistry";
    private static final String IE="net/minecraftforge/registries/IForgeRegistryEntry";
    private static final String FE="net/minecraftforge/registries/ForgeRegistryEntry";
    private static final String REG="com/tterrag/registrate/";
    private static final Set<String> REQUIRED=classes(REG+"Registrate",REG+"AbstractRegistrate",REG+"builders/BlockBuilder",
        REG+"builders/AbstractBuilder",REG+"providers/DataGenContext");
    private static final Map<String,Set<String>> OLD=Map.of(NAMED,classes(RL),PATCH,classes(RL,BLOCK,BEHAVIOUR),
        BASE,classes(RL,BLOCK,BEHAVIOUR),FORGE,classes(FR,IF,IE,FE),OLD_VENDOR,REQUIRED);
    private static final Map<String,Set<String>> NEW=Map.of(TARGET,classes(RL,BLOCK,BEHAVIOUR,FR,IF),NEW_VENDOR,REQUIRED);
    private static final Set<String> WATCHED=java.util.stream.Stream.concat(OLD.values().stream(),NEW.values().stream())
        .flatMap(Collection::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());
    static List<Path> admit(Path manifest,String expected,boolean historical)throws Exception{
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid Registrate block context compile manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Registrate block context compile manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid Registrate block context compile manifest encoding");
        var roles=historical?OLD:NEW;
        var first=historical?List.of(NAMED,PATCH,BASE,FORGE):List.of(TARGET);
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed Registrate block context compile manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified Registrate block context compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate Registrate block context compile operand");
            if(out.size()<first.size())require(parts[0].equals(first.get(out.size())),"Registrate block context class role precedence changed");
            var exp=roles.getOrDefault(parts[0],Set.of());
            require(jarRoles(binary,WATCHED,parts[0].equals(historical?OLD_VENDOR:NEW_VENDOR)).equals(exp),"Foreign or incomplete Registrate block context compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate Registrate block context compile role");
            out.add(binary);
        }
        require(seen.containsAll(roles.keySet()),"Missing Registrate block context compile role");
        return List.copyOf(out);
    }
    private static Set<String> classes(String... names) {
        var out=new HashSet<String>();
        for(var n:names)out.add(n+".class");
        return Set.copyOf(out);
    }
    private static Set<String> jarRoles(Path artifact,Set<String> watched,boolean vendor)throws Exception {
        var found=new HashSet<String>();
        try(var jar=new JarFile(artifact.toFile(),false)) {
            var manifest=jar.getManifest();
            require(manifest==null||manifest.getMainAttributes().getValue("Class-Path")==null,
                "Implicit Registrate block context classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(key.startsWith("com/tterrag/registrate/")&&key.endsWith(".class"))
                    require(vendor,"Other JAR supplies a Registrate namespace class");
                if(watched.contains(key))require(found.add(key),"Duplicate Registrate block context class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||(!watched.contains(key.substring(end+1))&&!key.substring(end+1).startsWith("com/tterrag/registrate/")),"Versioned Registrate block context class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical Registrate block context evidence operand");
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
