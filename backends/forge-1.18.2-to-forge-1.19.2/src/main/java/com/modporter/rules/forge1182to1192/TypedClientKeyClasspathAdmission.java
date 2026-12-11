package com.modporter.rules.forge1182to1192;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Admits only the reviewed target client SDK and the source-derived shared bridge operand. */
final class TypedClientKeyClasspathAdmission {
    private static final String TARGET="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final String RUNTIME="f28b9edb3c8627a247e87e18907f81bee7e954e4ffdedc8b72a2dd76a6632834";
    private static final String BRIDGE_PATH="com/modporter/compat/forge1192/client/LegacyClientKeyBindings.class";
    private static final String BRIDGE_SHA="f2624119aa1ae1ac6c1fe8fde542264cf591fdb9018a4787b0eb717f4e17ce9c";
    private static final String OLD_OWNER="net/minecraftforge/client/ClientRegistry.class";
    private static final String OLD_PROJECTION="8384898351ce72e702326368af7f92f93918d76f57c822290de7df786bcf8d50";
    private static final String OLD_PATCHED="f77beb3e2c3115c233991d8318bb5defdc2aa113c116e6794d995b3d0fa6151c";
    private static final String OLD_SRG="1203e857332e8d8655beb956dfc62e7fb527ca5419904e48185cc4c5bb0ccd62";
    private static final String OLD_FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String KEY="net/minecraft/client/KeyMapping.class";
    private static final String CONFLICT="net/minecraftforge/client/settings/KeyConflictContext.class";
    private static final Set<String> GAME_CLIENT=Set.of("net/minecraft/client/Minecraft.class","net/minecraft/client/Options.class");
    private static final Set<String> INPUTS=Set.of(KEY,"com/mojang/blaze3d/platform/InputConstants.class",
        "com/mojang/blaze3d/platform/InputConstants$Type.class","com/mojang/blaze3d/platform/InputConstants$Key.class");
    private static final Set<String> LIFECYCLE=Set.of("net/minecraftforge/fml/event/lifecycle/FMLClientSetupEvent.class",
        "net/minecraftforge/fml/event/lifecycle/ParallelDispatchEvent.class");
    private static final Set<String> EVENT=Set.of("net/minecraftforge/eventbus/api/SubscribeEvent.class");
    private static final Set<String> DIST=Set.of("net/minecraftforge/api/distmarker/Dist.class");
    private static final Set<String> FML=Set.of("net/minecraftforge/fml/common/Mod.class",
        "net/minecraftforge/fml/common/Mod$EventBusSubscriber.class","net/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus.class");
    private static final Set<String> GLFW=Set.of("org/lwjgl/glfw/GLFW.class");
    private static final Map<String,Set<String>> OLD_ROLES=Map.of(
        OLD_PROJECTION,INPUTS, OLD_SRG,union(INPUTS,GAME_CLIENT), OLD_PATCHED,union(Set.of(KEY),GAME_CLIENT),
        OLD_FORGE,union(LIFECYCLE,Set.of(OLD_OWNER,CONFLICT)),
        "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9",EVENT,
        "5ec3c46f6b3ef3671ab4984d45807ae7b907e285fd6cf93b74e3626eb369397f",DIST,
        "842b3750055dada682402889791d9f2871a3fab0fa2934176a7411b7570d151c",FML,
        "45b6ec9491f09260f0c8218762c021bffe0e1b96f650891d9c773d50fdc945c9",GLFW);
    private static final Map<String,Set<String>> TARGET_ROLES=Map.of(
        TARGET,union(union(INPUTS,LIFECYCLE),union(Set.of(CONFLICT),GAME_CLIENT)),
        RUNTIME,Set.of(BRIDGE_PATH),
        "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897",EVENT,
        "f7bbe556d381b9c138aae2a348ddf42ecb72de4f1f181c11df0ccc5234e494f0",DIST,
        "5952204ba4db34b9c0066988a5994f8eb414b32e970e7d2a03fd7dfe7a91877f",FML,
        "08bbc34eb752f863e37f83ab1c7b0c22f7cb26d0f8fb0a4a4a8c6028ac45b385",GLFW);

    static List<Path> admit(Path manifest,String manifestDigest,boolean old)throws Exception {
        var expected=old?OLD_ROLES:TARGET_ROLES;
        var order=old?List.of(OLD_PROJECTION,OLD_PATCHED,OLD_SRG,OLD_FORGE):List.of(TARGET,RUNTIME);
        require(hexDigest(manifestDigest),"Expected reviewed client classpath manifest digest");
        byte[] descriptor=bounded(physical(manifest),65_536);
        require(digest(descriptor).equals(manifestDigest),"Target client classpath manifest changed");
        String text=new String(descriptor,StandardCharsets.UTF_8);
        require(Arrays.equals(descriptor,text.getBytes(StandardCharsets.UTF_8)),"Target client classpath manifest is not UTF-8");
        var roles=new HashSet<String>();
        OLD_ROLES.values().forEach(roles::addAll);
        TARGET_ROLES.values().forEach(roles::addAll);
        var inputs=new ArrayList<Path>();
        var seen=new HashSet<String>();
        long total=0;
        for(String row:text.lines().toList()){
            var col=row.split("\\t",-1);
            require(col.length==2&&hexDigest(col[0]),"Malformed target client classpath row");
            var p=physical(Path.of(col[1]));
            require(inputs.size()<128&&(total+=Files.size(p))<=512_000_000&&seen.add(col[0])&&sha(p).equals(col[0]),
                "Excessive, duplicate, or changed target client artifact");
            for(Path prior:inputs) require(!Files.isSameFile(prior,p),"Repeated physical target client classpath");
            if(inputs.size()<order.size())require(col[0].equals(order.get(inputs.size())),"Wrong exact client SDK or shared runtime order");
            try(var z=new JarFile(p.toFile(),false)){
                var meta=z.getManifest();
                require(meta==null||(meta.getMainAttributes().getValue("Class-Path")==null&&
                    meta.getEntries().values().stream().noneMatch(x->x.getValue("Class-Path")!=null)),
                    "Implicit target client classpath expansion");
                var found=new HashSet<String>();
                for(var e=z.entries();e.hasMoreElements();){
                    var n=e.nextElement().getName();
                    if(n.startsWith("META-INF/versions/")){
                        int i=n.indexOf('/',"META-INF/versions/".length());
                        require(i<0||!roles.contains(n.substring(i+1)),"Versioned target key binding class role shadow");
                    }
                    if(roles.contains(n)) require(found.add(n),"Duplicate target key binding role");
                }
                Set<String> wanted=expected.getOrDefault(col[0],Set.of());
                require(wanted.equals(found),"Unexpected, foreign, or incomplete "+(old?"old":"target")+" client class role in "
                    +p.getFileName()+": expected "+new TreeSet<>(wanted)+", found "+new TreeSet<>(found));
                if(col[0].equals(RUNTIME)){
                    require(meta!=null&&"modporter.forge1192.client.runtime".equals(meta.getMainAttributes().getValue("Automatic-Module-Name")),
                        "Wrong shared runtime logical identity");
                    try(var in=z.getInputStream(z.getJarEntry(BRIDGE_PATH))){
                        require(digest(in.readNBytes(8_193)).equals(BRIDGE_SHA),"Shared runtime bridge class identity changed");
                    }
                }
            }
            inputs.add(p);
        }
        require(inputs.size()>=order.size()&&seen.containsAll(expected.keySet()),"Incomplete verified client key binding compiler closure");
        return List.copyOf(inputs);
    }
    private static Set<String> union(Set<String> a,Set<String> b){
        var out=new HashSet<String>(a);out.addAll(b);return Set.copyOf(out);
    }
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)
            &&p.toRealPath().equals(p),"Nonphysical target client classpath input");
        return p;
    }
    private static byte[] bounded(Path p,int max)throws IOException {
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            byte[] b=in.readNBytes(max+1);
            require(b.length<=max,"Excessive target classpath manifest");
            return b;
        }
    }
    private static String sha(Path p)throws Exception {
        var d=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var buf=new byte[128*1024];
            for(int got;(got=in.read(buf))!=-1;)d.update(buf,0,got);
        }
        return HexFormat.of().formatHex(d.digest());
    }
    private static String digest(byte[] b)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
    private static boolean hexDigest(String s){return s.matches("[0-9a-f]{64}");}
    private static void require(boolean b,String message){if(!b)throw new IllegalArgumentException(message);}
}
