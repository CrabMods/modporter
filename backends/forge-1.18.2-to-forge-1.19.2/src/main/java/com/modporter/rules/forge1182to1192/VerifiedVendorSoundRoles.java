package com.modporter.rules.forge1182to1192;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Native registration evidence is paired to exact publisher bytes and reviewed field identities. */
final class VerifiedVendorSoundRoles {
    record Evidence(List<Path> oldClasspath,List<Path> targetClasspath,VerifiedVendorSoundHolder.Holder old,
                    VerifiedVendorSoundHolder.Holder target){}
    private static final String OLD_VENDOR="f4c4f0c934b4fb73c2b8b316820aec866f8d8279f2ead2ebeb63435ad9640267";
    private static final String TARGET_VENDOR="1319174ffff5087db8370289a383208c95f1171362dffbb9bdc4ba3b91a9fda8";
    private static final String OLD_REGISTERED_HOLDER="e8196d2a0dbba047ae0f084411b2c9b7e374e5a2e2a941890ef033847a4b2558";
    private static final String TARGET_REGISTERED_HOLDER="5b5bb6a3a99b1a10e52f5cd699de40d2d6ea7468c9cf6988dc3bd9ab52dfcf1b";
    private static final Set<String> REGISTERED_BINDINGS=Set.of(
        "259c97a434cf250f95797a9d57e7fac0c2fdd08a37cb946d610137496fadb60d",
        "a307de45f5883fa7389ddca6e6d2556b00890b4ccf67609ccac6f9228cb20d2b",
        "e0c23408185a7683635bfd4bcda74665328d34f41742bb2eb7e801ea74af2f84");
    private static final Set<String> SDK_CLASSES=Set.of("net/minecraft/sounds/SoundEvent.class",
        "net/minecraft/sounds/SoundSource.class","net/minecraft/world/level/Level.class");

    static Evidence admit(String property)throws Exception{
        var row=property.split("\\t",-1);
        require(row.length==6,"Expected old/target SDK manifests and two external holder owners");
        var historical=CommittedBlockRoundTripClasspath.admit(Path.of(row[0]),row[1],true);
        var target=CommittedBlockRoundTripClasspath.admit(Path.of(row[2]),row[3],false);
        Path oldVendor=extract(historical,OLD_VENDOR), targetVendor=extract(target,TARGET_VENDOR);
        require(OLD_REGISTERED_HOLDER.equals(holderDigest(oldVendor,row[4]))&&
            TARGET_REGISTERED_HOLDER.equals(holderDigest(targetVendor,row[5])),
            "Selected holder bytes were not the native registered role");
        var old=VerifiedVendorSoundHolder.read(oldVendor,row[4]);
        var current=VerifiedVendorSoundHolder.read(targetVendor,row[5]);
        verifyRoles(historical,oldVendor,old,current);
        verifyRoles(target,targetVendor,current,old);
        require(!old.owner().equals(current.owner()),"No dependency authority relocation");
        var retainedHistorical=reviewed(old);
        var retainedTarget=reviewed(current);
        require(retainedHistorical.ordered().equals(retainedTarget.ordered())&&retainedHistorical.ordered().size()==REGISTERED_BINDINGS.size(),
            "Native registered selector catalog does not match this authority");
        return new Evidence(historical,target,retainedHistorical,retainedTarget);
    }

    private static VerifiedVendorSoundHolder.Holder reviewed(VerifiedVendorSoundHolder.Holder holder)throws Exception{
        var fields=new ArrayList<VerifiedVendorSoundHolder.SoundField>();
        for(var entry:holder.ordered()){
            var sha=MessageDigest.getInstance("SHA-256").digest((entry.name()+"\0"+entry.id()).getBytes(StandardCharsets.UTF_8));
            if(REGISTERED_BINDINGS.contains(HexFormat.of().formatHex(sha)))fields.add(entry);
        }
        return new VerifiedVendorSoundHolder.Holder(holder.owner(),holder.namespaceFactoryOwner(),List.copyOf(fields));
    }
    private static Path extract(List<Path> list,String expected)throws Exception{
        Path match=null;
        for(var p:list)if(expected.equals(digest(p))){
            require(match==null,"Duplicate native-registered vendor role");
            match=p;
        }
        require(match!=null,"Required native-registered vendor artifact isn't an exact compiler operand");
        return match;
    }
    private static void verifyRoles(List<Path> files,Path vendor,VerifiedVendorSoundHolder.Holder present,
                                    VerifiedVendorSoundHolder.Holder absent)throws Exception{
        var owned=Set.of(present.owner()+".class",present.namespaceFactoryOwner()+".class");
        var watched=new HashSet<>(SDK_CLASSES);
        watched.addAll(owned);watched.add(absent.owner()+".class");
        watched.add(absent.namespaceFactoryOwner()+".class");
        for(var path:files){
            var actual=new HashSet<String>();
            try(var jar=new JarFile(path.toFile(),false)){
                var entries=jar.entries();
                while(entries.hasMoreElements()){
                    var name=entries.nextElement().getName();
                    if(watched.contains(name))require(actual.add(name),"Duplicate native vendor role class");
                    if(name.startsWith("META-INF/versions/")){
                        int i=name.indexOf('/',"META-INF/versions/".length());
                        require(i<0||!watched.contains(name.substring(i+1)),"Versioned vendor authority shadow");
                    }
                }
            }
            require(actual.equals(path.equals(vendor)?owned:path.equals(files.get(0))?SDK_CLASSES:Set.of()),
                "Unexpected vendor holder, helper, or native classpath role");
        }
    }
    private static String holderDigest(Path jar,String owner)throws Exception{
        require(owner.matches("[a-zA-Z0-9_$/]+")&&!owner.startsWith("/")&&!owner.endsWith("/"),
            "Invalid native vendor holder role path");
        try(var f=new JarFile(jar.toFile(),true)){
            var entry=f.getJarEntry(owner+".class");
            require(entry!=null,"Missing native registered holder");
            try(var in=f.getInputStream(entry)){
                var bytes=in.readNBytes(400_001);
                require(bytes.length<=400_000,"Native registered holder exceeds evidence limit");
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            }
        }
    }
    private static String digest(Path p)throws Exception{
        var md=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var b=new byte[131072];for(int n;(n=in.read(b))>=0;)md.update(b,0,n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
    private static void require(boolean condition,String error){if(!condition)throw new IllegalArgumentException(error);}
}

