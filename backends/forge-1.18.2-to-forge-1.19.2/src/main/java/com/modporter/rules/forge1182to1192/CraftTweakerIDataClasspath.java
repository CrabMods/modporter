package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import org.objectweb.asm.*;

/** Owner pinning for this read-only vendor API review. The native runtime tests remain separate. */
final class CraftTweakerIDataClasspath {
    private static final String OLD_SDK="3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5";
    private static final String NEW_SDK="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b";
    private static final String OLD_CT="4ed5f6d9d5901562c43cb94825a570bf6dfaca2e6f47f16c994911bf0ffa4307";
    private static final String NEW_CT="08b13ff6198c0080b682b4bd3470f1e76a5983b8dfc5f484a39b8b37f1df76b9";
    private static final String ZEN="org/openzen/zencode/java/ZenCodeType";
    private static final String REGISTER="com/blamejared/crafttweaker/api/annotation/ZenRegister.class";
    private static final String OLD=TypedCraftTweakerIDataReview.OLD.replace('.','/')+".class";
    private static final String NEW=TypedCraftTweakerIDataReview.TARGET.replace('.','/')+".class";
    private static final String NAME=ZEN+"$Name.class",METHOD=ZEN+"$Method.class";
    private static final Set<String> TYPES=Set.of("net/minecraft/nbt/Tag.class","net/minecraft/nbt/CompoundTag.class");
    private static final Set<String> WATCHED=Set.of(OLD,NEW,NAME,METHOD,REGISTER);
    static List<Path> admit(Path manifest,String expected,boolean old)throws Exception{
        var physical=physical(manifest);
        require(Files.size(physical)<=65_536,"Oversized IData manifest");
        var sha=MessageDigest.getInstance("SHA-256");
        byte[] content;
        try(var in=Files.newInputStream(physical,LinkOption.NOFOLLOW_LINKS)){content=in.readNBytes(65_537);}
        require(content.length<=65_536 && expected.equals(HexFormat.of().formatHex(sha.digest(content))),
                "IData compiler manifest digest mismatch");
        var text=new String(content,StandardCharsets.UTF_8);
        require(Arrays.equals(text.getBytes(StandardCharsets.UTF_8),content)&&text.endsWith("\n")&&text.indexOf('\r')<0,
                "Malformed IData compiler manifest");
        var lines=text.lines().toList();
        require(lines.size()>=2&&lines.size()<=100,"Unexpected IData compiler operand count");
        var files=new ArrayList<Path>();long bytes=0;
        var vendor=Set.of(old?OLD:NEW,NAME,METHOD,REGISTER);
        for(int i=0;i<lines.size();i++){
            var pair=lines.get(i).split("\t",-1);
            require(pair.length==2&&pair[0].matches("[0-9a-f]{64}"),"Malformed IData compiler row");
            var path=physical(Path.of(pair[1]));
            for(var seen:files)require(!Files.isSameFile(path,seen),"Duplicate IData compiler operand");
            bytes+=Files.size(path);
            require(bytes<500_000_000&&pair[0].equals(hash(path)),"Unverified IData compiler bytes");
            if(i==0)require(pair[0].equals(old?OLD_SDK:NEW_SDK),"Invalid exact IData Minecraft SDK role");
            if(i==1)require(pair[0].equals(old?OLD_CT:NEW_CT),"Invalid exact CraftTweaker vendor role");
            try(var jar=new JarFile(path.toFile(),false)){
                var metadata=jar.getManifest();
                require(metadata==null||metadata.getMainAttributes().getValue("Class-Path")==null,
                        "Implicit IData compiler operands are forbidden");
                var found=new HashSet<String>();
                for(var entry:Collections.list(jar.entries())){
                    var name=entry.getName();
                    var versioned=name.split("/",4);
                    if(name.startsWith("META-INF/versions/")&&versioned.length==4)
                        require(!WATCHED.contains(versioned[3])&&!TYPES.contains(versioned[3]),
                                "Versioned IData binary owner is forbidden");
                    if(WATCHED.contains(name)||TYPES.contains(name))
                        require(found.add(name),"Duplicate IData binary owner");
                }
                require(found.equals(i==0?TYPES:i==1?vendor:Set.of()),"Missing or shadowed IData binary role");
                if(i==1)verifyVendor(jar,old?OLD:NEW);
            }
            files.add(path);
        }
        return List.copyOf(files);
    }
    private static void verifyVendor(JarFile jar,String owner)throws Exception{
        int[] markers={0,0};
        try(var in=jar.getInputStream(jar.getJarEntry(owner))){
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9){
                @Override public AnnotationVisitor visitAnnotation(String desc, boolean visible){
                    if(!visible||!desc.equals("L"+ZEN+"$Name;"))return null;
                    return new AnnotationVisitor(Opcodes.ASM9){
                        @Override public void visit(String field,Object value){
                            if(field.equals("value")&&"crafttweaker.api.data.IData".equals(value))markers[0]++;
                        }
                    };
                }
                @Override public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] ex){
                    if((access&Opcodes.ACC_ABSTRACT)!=0&&name.equals("getInternal")&&desc.equals("()Lnet/minecraft/nbt/Tag;"))
                        markers[1]++;
                    return null;
                }
            },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        }
        require(markers[0]==1&&markers[1]==1,"Unverified public Zen name or IData.getInternal descriptor");
    }
    private static Path physical(Path p)throws Exception{
        require(p.isAbsolute()&&p.normalize().equals(p)&&p.toRealPath().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS),
                "Linked or invalid IData compiler input");
        return p;
    }
    private static String hash(Path file)throws Exception{
        var sha=MessageDigest.getInstance("SHA-256");
        try(var in=new DigestInputStream(Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS),sha)){
            in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha.digest());
    }
    private static void require(boolean value,String explanation){ if(!value)throw new IllegalArgumentException(explanation); }
}
