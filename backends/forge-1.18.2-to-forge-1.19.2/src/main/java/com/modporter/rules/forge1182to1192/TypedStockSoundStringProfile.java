package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

final class TypedStockSoundStringProfile {
    private static final String PROJECTION="0a64678cd620f5c1811beca6c107861af669c7d39622f38858869f5f070fd5b6";
    private static final String PATCHED="fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180";
    private static final String JOINED="21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be";
    private static final String FULL_NAMED="3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5";
    private static final String FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String OLD_OWNER="net/minecraftforge/registries/ForgeRegistryEntry.class";
    private static final Set<String> STOCK_TYPES=Set.of("net/minecraft/sounds/SoundEvents.class",
        "net/minecraft/sounds/SoundEvent.class","net/minecraft/resources/ResourceLocation.class");
    private final Path manifest,target;
    private final String manifestSha;
    TypedStockSoundStringProfile(Path manifest,String manifestSha,Path target) {
        this.manifest=manifest;this.manifestSha=manifestSha;this.target=target;
    }
    TypedStockSoundName.Plan inspect(Path root,String graph)throws Exception{
        var witnesses=admit();
        var stock=StockSoundStringCatalog.intersect(witnesses.get(0),target);
        var result=HistoricJavaAttribution.compile(root,witnesses,graph,true,"Historical sound attribution did not compile",units->{
            var edits=new ArrayList<TypedStockSoundName.Edit>();
            var holds=new ArrayList<TypedStockSoundName.Hold>();
            for(var unit:units){
                var plan=TypedStockSoundName.inspect(unit,stock);
                edits.addAll(plan.candidates()); holds.addAll(plan.holds());
            }
            return new TypedStockSoundName.Plan(edits,holds);
        });
        require(witnesses.equals(admit())&&StockSoundStringCatalog.intersect(witnesses.get(0),target).equals(stock)
            && graph.equals(HistoricJavaAttribution.freezeAnchored(root)),"Historical sound input changed during attribution");
        return result;
    }

    private List<Path> admit()throws Exception {
        require(manifestSha.matches("[0-9a-f]{64}")&&Files.size(physical(manifest))<=65_536,
            "Invalid historical sound manifest");
        byte[] descriptor;
        try(var in=Files.newInputStream(manifest,LinkOption.NOFOLLOW_LINKS)){descriptor=in.readNBytes(65_537);}
        require(descriptor.length<=65_536&&manifestSha.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(descriptor))),
            "Changed historical sound manifest");
        var cp=new ArrayList<Path>();
        var seen=new HashSet<String>(); var found=new HashSet<String>(); long bytes=0;
        var originalRoles=List.of(PROJECTION,PATCHED,JOINED,FORGE);
        var completeRoles=List.of(PROJECTION,FULL_NAMED);
        boolean complete=false;
        for(String row:new String(descriptor,java.nio.charset.StandardCharsets.UTF_8).lines().toList()){
            var a=row.split("\\t",-1);
            require(a.length==2&&a[0].matches("[a-f0-9]{64}"),"Bad historical sound manifest row");
            var p=physical(Path.of(a[1]));
            require(cp.size()<100&&(bytes+=Files.size(p))<450_000_000&&a[0].equals(sha(p))&&seen.add(a[0]),
                "Invalid, excessive, or duplicate historic sound input");
            if(cp.size()==1)complete=a[0].equals(FULL_NAMED);
            var expected=complete?completeRoles:originalRoles;
            if(cp.size()<expected.size())require(expected.get(cp.size()).equals(a[0]),"Changed historical sound class role order");
            for(var prior:cp)require(!Files.isSameFile(prior,p),"Repeated historical sound file");
            try(var jar=new JarFile(p.toFile(),false)){
                var meta=jar.getManifest();
                require(meta==null||meta.getMainAttributes().getValue("Class-Path")==null,"Implicit sound classpath");
                var inJar=new HashSet<String>();
                for(var e:java.util.Collections.list(jar.entries())){
                    var n=e.getName();
                    if(n.startsWith("META-INF/versions/")){
                        int i=n.indexOf('/',"META-INF/versions/".length());
                        require(i<0||!watched(n.substring(i+1)),"Versioned Forge sound class shadow");
                    }
                    if(watched(n)){
                        require(inJar.add(n),"Duplicate sound class entry");
                        boolean exact=complete?
                            (a[0].equals(FULL_NAMED)||!n.equals(OLD_OWNER)&&a[0].equals(PROJECTION)):
                            (n.equals(OLD_OWNER)?a[0].equals(FORGE):(a[0].equals(PROJECTION)||a[0].equals(PATCHED)||a[0].equals(JOINED)));
                        require(exact,
                            "Forge sound class role shadow");
                        found.add(n);
                    }
                }
                if(a[0].equals(PROJECTION))require(inJar.equals(STOCK_TYPES),"Incomplete exact three-owner old named projection");
                if(a[0].equals(FULL_NAMED))require(inJar.contains(OLD_OWNER)&&inJar.containsAll(STOCK_TYPES),
                    "Incomplete exact full historical named sound SDK");
            }
            cp.add(p);
        }
        require(cp.size()>=(complete?2:4)&&found.contains(OLD_OWNER)&&found.containsAll(STOCK_TYPES),"Incomplete historical sound closure");
        return List.copyOf(cp);
    }
    private static boolean watched(String n){return n.equals(OLD_OWNER)||STOCK_TYPES.contains(n);}
    private static Path physical(Path p)throws Exception{
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical historical sound operand");
        return p;
    }
    private static String sha(Path p)throws Exception{
        var d=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var b=new byte[128*1024];
            for(int n;(n=in.read(b))>=0;)d.update(b,0,n);
        }
        return HexFormat.of().formatHex(d.digest());
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
