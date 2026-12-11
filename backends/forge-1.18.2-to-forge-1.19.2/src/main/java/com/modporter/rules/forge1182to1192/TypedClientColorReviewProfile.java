package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Explicit read-only review; the projected client operand is not a whole SDK. */
final class TypedClientColorReviewProfile {
    private static final String PROJECTED="ca23318ea1003e43e61394e4fb6d2db091430a675ce87f35e36e5860c0171852";
    private static final String PATCHED="f77beb3e2c3115c233991d8318bb5defdc2aa113c116e6794d995b3d0fa6151c";
    private static final String BASE="1203e857332e8d8655beb956dfc62e7fb527ca5419904e48185cc4c5bb0ccd62";
    private static final String FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String BUS="81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9";
    private static final String SPI="5ec3c46f6b3ef3671ab4984d45807ae7b907e285fd6cf93b74e3626eb369397f";
    private static final String LOADER="842b3750055dada682402889791d9f2871a3fab0fa2934176a7411b7570d151c";
    private static final String BLOCK_COLORS="net/minecraft/client/color/block/BlockColors",
        BLOCK_COLOR="net/minecraft/client/color/block/BlockColor", ITEM_COLORS="net/minecraft/client/color/item/ItemColors",
        ITEM_COLOR="net/minecraft/client/color/item/ItemColor", ITEMS="net/minecraft/world/item/Items",
        ITEM="net/minecraft/world/item/Item", BLOCKS="net/minecraft/world/level/block/Blocks",
        BLOCK="net/minecraft/world/level/block/Block", ITEM_LIKE="net/minecraft/world/level/ItemLike";
    private static final Map<String,Set<String>> ROLES=Map.of(
        PROJECTED,classes(BLOCK_COLORS,BLOCK_COLOR,ITEM_COLORS,ITEM_COLOR,ITEMS,BLOCKS),
        PATCHED,classes(BLOCK_COLORS,ITEM_COLORS,ITEM,ITEMS,BLOCK,BLOCKS),
        BASE,classes(BLOCK_COLORS,BLOCK_COLOR,ITEM_COLORS,ITEM_COLOR,ITEMS,ITEM,BLOCKS,BLOCK,ITEM_LIKE),
        FORGE,classes("net/minecraftforge/client/event/ColorHandlerEvent","net/minecraftforge/client/event/ColorHandlerEvent$Item",
                      "net/minecraftforge/client/event/ColorHandlerEvent$Block"),
        BUS,classes("net/minecraftforge/eventbus/api/SubscribeEvent"),
        SPI,classes("net/minecraftforge/api/distmarker/Dist"),
        LOADER,classes("net/minecraftforge/fml/common/Mod$EventBusSubscriber","net/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus"));
    private static final List<String> FIRST=List.of(PROJECTED,PATCHED,BASE);
    private static final Set<String> WATCHED;
    static {
        var all=new HashSet<String>();
        ROLES.values().forEach(all::addAll);
        WATCHED=Set.copyOf(all);
    }
    private final Path manifest;
    private final String expected;
    TypedClientColorReviewProfile(Path manifest,String expected){this.manifest=manifest;this.expected=expected;}
    List<TypedClientColorHandlersReview.Finding> inspect(Path root)throws Exception{
        var cp=admit();var graph=HistoricJavaAttribution.freezeAnchored(root);
        var findings=HistoricJavaAttribution.compile(root,cp,graph,true,
           "Historical client color source attribution failed against the admitted compile graph",
           u->TypedClientColorHandlersReview.inspect(u,TypedClientColorHandlersReview.Side.HISTORICAL));
        require(graph.equals(HistoricJavaAttribution.freezeAnchored(root))&&cp.equals(admit()),
            "Historical client color inputs changed during review");
        return findings;
    }
    List<Path> admit()throws Exception {
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid client color manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Client color manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid client color manifest encoding");
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed client color manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified client color compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate client color compile operand");
            if(out.size()<3)require(parts[0].equals(FIRST.get(out.size())),"Client color compile role precedence changed");
            var exp=ROLES.getOrDefault(parts[0],Set.of());
            require(jarRoles(binary,WATCHED).equals(exp),"Foreign or incomplete client color compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate client color compile role");
            out.add(binary);
        }
        require(seen.containsAll(ROLES.keySet()),"Missing historical client color compile role");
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
                "Implicit historical client color classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched.contains(key))require(found.add(key),"Duplicate client color class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched.contains(key.substring(end+1)),"Versioned client color class shadow");
                }
            }
        }
        return found;
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical client color evidence operand");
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
