package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

final class StrictNbtPredicateRoleClasspath {
    private static final String NAMED="3b569a197857bccfca94bd130905ff3970a526de2004e0261540c1eb44f7d3bb";
    private static final String NAMED_STACK="96958045ff3f181966bd9d41789fe8e3ddc92ffe259e3fa09cc338d2c9bfdf42";
    private static final String PATCH="92de04b82205209189d6e501516d0cb1ec72a97e9779a4f11d058940de04c3c1";
    private static final String BASE="483126784d3736fc9863135f9409b5497b3a5c89f73f590a82875202bc148d29";
    private static final String FORGE="8a355283d1b35c994a2176ffef03e8b59ec9be3bfeb641ee31fcede17e249f17";
    private static final String TARGET="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final String ITEMS="net/minecraft/world/item/Items";
    private static final String STACK="net/minecraft/world/item/ItemStack";
    private static final String ITEM="net/minecraft/world/item/Item";
    private static final String INGREDIENT="net/minecraft/world/item/crafting/Ingredient";
    private static final String ITEM_LIKE="net/minecraft/world/level/ItemLike";
    private static final String OLD_TYPE="net/minecraftforge/common/crafting/NBTIngredient";
    private static final String TARGET_TYPE="net/minecraftforge/common/crafting/StrictNBTIngredient";
    private static final Map<String,Set<String>> OLD=Map.of(NAMED,classes(ITEMS),PATCH,classes(ITEMS,STACK,ITEM,INGREDIENT),
        BASE,classes(ITEMS,STACK,ITEM,INGREDIENT,ITEM_LIKE),FORGE,classes(OLD_TYPE,OLD_TYPE+"$Serializer"));
    private static final Map<String,Set<String>> NEW=Map.of(TARGET,
        classes(ITEMS,STACK,ITEM,INGREDIENT,ITEM_LIKE,TARGET_TYPE,TARGET_TYPE+"$Serializer"));
    private static final Set<String> WATCHED=java.util.stream.Stream.concat(OLD.values().stream(),NEW.values().stream())
        .flatMap(Collection::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());
    static List<Path> admit(Path manifest,String expected,boolean historical)throws Exception{
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid strict NBT compile manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Strict NBT compile manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid strict NBT compile manifest encoding");
        var roles=historical?OLD:NEW;
        var first=historical?List.of(NAMED,PATCH,BASE,FORGE):List.of(TARGET);
        var entries=body.lines().toList();
        if(historical&&entries.size()>1&&entries.get(1).startsWith(NAMED_STACK+"\t")){
            var withStack=new HashMap<>(roles);
            withStack.put(NAMED_STACK,classes(STACK));
            roles=Map.copyOf(withStack);
            first=List.of(NAMED,NAMED_STACK,PATCH,BASE,FORGE);
        }
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed strict NBT compile manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified strict NBT compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate strict NBT compile operand");
            if(out.size()<first.size())require(parts[0].equals(first.get(out.size())),"Strict NBT class role precedence changed");
            var exp=roles.getOrDefault(parts[0],Set.of());
            require(jarRoles(binary,WATCHED).equals(exp),"Foreign or incomplete strict NBT compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate strict NBT compile role");
            out.add(binary);
        }
        require(seen.containsAll(roles.keySet()),"Missing strict NBT compile role");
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
                "Implicit strict NBT classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched.contains(key))require(found.add(key),"Duplicate strict NBT class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched.contains(key.substring(end+1)),"Versioned strict NBT class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical strict NBT evidence operand");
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
