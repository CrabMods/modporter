package com.modporter.rules.forge1122to1165;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

/** Read the effective compiler class bytes, never execute the candidate or infer access from its file name. */
final class NativeLootAccessClassWitness {
    private static final String OWNER="net/minecraft/loot/LootTables";
    private static final String TYPE="Lnet/minecraft/util/ResourceLocation;";
    private static final Set<String> relevant=Set.of("("+TYPE+")"+TYPE,"(Ljava/lang/String;)"+TYPE,
        "getReadOnlyLootTables()Ljava/util/Set;");

    record Access(boolean publicExact,boolean privateNeighbor,boolean liveView){}
    static Access readJar(Path archive)throws IOException{
        if(!archive.isAbsolute()||!archive.toRealPath().equals(archive)||!Files.isRegularFile(archive,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Noncanonical native compiler artifact");
        try(var jar=new JarFile(archive.toFile(),false)){
            if(jar.getManifest()!=null&&jar.getManifest().getMainAttributes().getValue(Attributes.Name.CLASS_PATH)!=null)
                throw new IOException("Compiler owner must not extend its pinned classpath");
            var entries=jar.stream().filter(e->!e.isDirectory()&&(e.getName().equals(OWNER+".class")||
                (e.getName().startsWith("META-INF/versions/")&&e.getName().endsWith("/"+OWNER+".class")))).toList();
            if(entries.size()!=1||!entries.get(0).getName().equals(OWNER+".class")||entries.get(0).getSize()<=0||entries.get(0).getSize()>300000)
                throw new IOException("Expected exactly one canonical stock LootTables class");
            try(var input=new DataInputStream(jar.getInputStream(entries.get(0)))){
                return read(input);
            }
        }
    }

    private static Access read(DataInputStream in)throws IOException{
        if(in.readInt()!=0xCAFEBABE)throw malformed();
        in.readUnsignedShort();in.readUnsignedShort();
        int pool=in.readUnsignedShort();var utf=new String[pool];var classes=new int[pool];
        for(int i=1;i<pool;i++){
            switch(in.readUnsignedByte()){
                case 1 -> utf[i]=in.readUTF();
                case 3,4 -> in.skipNBytes(4);
                case 5,6 -> {in.skipNBytes(8);i++;}
                case 7 -> classes[i]=in.readUnsignedShort();
                case 8,16,19,20 -> in.skipNBytes(2);
                case 9,10,11,12,17,18 -> in.skipNBytes(4);
                case 15 -> in.skipNBytes(3);
                default -> throw malformed();
            }
        }
        in.readUnsignedShort();int definition=in.readUnsignedShort();in.readUnsignedShort();
        if(definition==0||definition>=pool||!OWNER.equals(at(utf,classes[definition])))throw malformed();
        in.skipNBytes(2L*in.readUnsignedShort());
        int fields=in.readUnsignedShort();for(int i=0;i<fields;i++){in.skipNBytes(6);skipAttributes(in);}
        var access=new HashMap<String,Integer>();
        int methods=in.readUnsignedShort();
        for(int i=0;i<methods;i++){
            int flags=in.readUnsignedShort();
            String name=at(utf,in.readUnsignedShort()),desc=at(utf,in.readUnsignedShort());
            String key=name.equals("register")?desc:name+desc;
            if(relevant.contains(key)&&access.putIfAbsent(key,flags)!=null)throw malformed();
            skipAttributes(in);
        }
        skipAttributes(in);
        if(in.read()!=-1||access.size()!=3)throw malformed();
        return new Access(access.get("("+TYPE+")"+TYPE)==0x0009,
                          access.get("(Ljava/lang/String;)"+TYPE)==0x000a,
                          access.get("getReadOnlyLootTables()Ljava/util/Set;")==0x0009);
    }
    private static void skipAttributes(DataInputStream in)throws IOException{
        int attrs=in.readUnsignedShort();
        for(int i=0;i<attrs;i++){in.readUnsignedShort();in.skipNBytes(Integer.toUnsignedLong(in.readInt()));}
    }
    private static String at(String[] pool,int i)throws IOException{
        if(i<=0||i>=pool.length||pool[i]==null)throw malformed();
        return pool[i];
    }
    private static IOException malformed(){return new IOException("Unrecognized stock LootTables class shape");}
}
