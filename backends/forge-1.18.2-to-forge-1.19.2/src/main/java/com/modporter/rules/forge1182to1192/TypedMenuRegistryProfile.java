package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

final class TypedMenuRegistryProfile {
    private static final String PATCHED="fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180";
    private static final String JOINED="21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be";
    private static final String FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String TARGET="a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75";
    private static final Set<String> WATCHED=Set.of("net/minecraftforge/registries/ForgeRegistries.class",
        "net/minecraftforge/registries/ForgeRegistries$Keys.class","net/minecraftforge/registries/IForgeRegistry.class");
    private final Path manifest,target;
    private final String manifestSha;
    private final TypedMenuRegistryField.Scope scope;
    TypedMenuRegistryProfile(Path manifest,String manifestSha,Path target) {
        this(manifest,manifestSha,target,TypedMenuRegistryField.Scope.MENU);
    }
    TypedMenuRegistryProfile(Path manifest,String manifestSha,Path target,TypedMenuRegistryField.Scope scope) {
        this.manifest=manifest;this.manifestSha=manifestSha;this.target=target;this.scope=Objects.requireNonNull(scope);
    }
    TypedMenuRegistryField.Plan inspect(Path root,String graph)throws Exception{
        var witnesses=admit();

        var result=HistoricJavaAttribution.compile(root,witnesses,graph,true,"Historical menu registry attribution did not compile",units->{
            var edits=new ArrayList<TypedMenuRegistryField.Edit>();
            var holds=new ArrayList<TypedMenuRegistryField.Hold>();
            for(var unit:units){
                var plan=TypedMenuRegistryField.inspect(unit,scope);
                edits.addAll(plan.edits()); holds.addAll(plan.holds());
            }
            return new TypedMenuRegistryField.Plan(edits,holds);
        });
        require(witnesses.equals(admit())
            && graph.equals(HistoricJavaAttribution.freezeAnchored(root)),"Historical menu registry input changed during attribution");
        return result;
    }

    private List<Path> admit()throws Exception {
        require(manifestSha.matches("[0-9a-f]{64}")&&Files.size(physical(manifest))<=65_536,
            "Invalid historical menu registry manifest");
        byte[] descriptor;
        try(var in=Files.newInputStream(manifest,LinkOption.NOFOLLOW_LINKS)){descriptor=in.readNBytes(65_537);}
        require(descriptor.length<=65_536&&manifestSha.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(descriptor))),
            "Changed historical menu registry manifest");
        require(TARGET.equals(sha(physical(target)))&&checkRoles(target).equals(WATCHED),
            "Wrong target Forge menu registry evidence");
        var cp=new ArrayList<Path>();
        var seen=new HashSet<String>(); var found=new HashSet<String>(); long bytes=0;
        var expected=List.of(PATCHED,JOINED,FORGE);
        for(String row:new String(descriptor,java.nio.charset.StandardCharsets.UTF_8).lines().toList()){
            var a=row.split("\\t",-1);
            require(a.length==2&&a[0].matches("[a-f0-9]{64}"),"Bad historical menu registry manifest row");
            var p=physical(Path.of(a[1]));
            require(cp.size()<100&&(bytes+=Files.size(p))<450_000_000&&a[0].equals(sha(p))&&seen.add(a[0]),
                "Invalid, excessive, or duplicate historic menu registry input");
            if(cp.size()<3)require(expected.get(cp.size()).equals(a[0]),"Changed historical menu registry class role order");
            for(var prior:cp)require(!Files.isSameFile(prior,p),"Repeated historical menu registry file");
            var roles=checkRoles(p);
            require(roles.equals(a[0].equals(FORGE)?WATCHED:Set.of()),"Foreign or incomplete historical menu registry class role");
            found.addAll(roles);
            cp.add(p);
        }
        require(cp.size()>=3&&found.equals(WATCHED),"Incomplete historical menu registry closure");
        return List.copyOf(cp);
    }
    private static Set<String> checkRoles(Path p)throws Exception {
        var found=new HashSet<String>();
        try(var jar=new JarFile(p.toFile(),false)){
            var meta=jar.getManifest();
            require(meta==null||meta.getMainAttributes().getValue("Class-Path")==null,"Implicit menu registry classpath");
            for(var it=jar.entries();it.hasMoreElements();){
                var n=it.nextElement().getName();
                if(n.startsWith("META-INF/versions/")){
                    int i=n.indexOf('/',"META-INF/versions/".length());
                    require(i<0||!WATCHED.contains(n.substring(i+1)),"Versioned menu registry role shadow");
                }
                if(WATCHED.contains(n))require(found.add(n),"Duplicate menu registry class entry");
            }
        }
        return Set.copyOf(found);
    }
    private static Path physical(Path p)throws Exception{
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical historical menu registry operand");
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
