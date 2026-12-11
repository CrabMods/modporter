package com.modporter.compat.forge1192.loot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Deployment-side activation policy, not an evidence issuer or a signer. No
 * pack content or manifest controls this permission. A missing property keeps
 * the installed compatibility artifact entirely inactive.
 */
public final class NamedChestOwnerResourcePlan {
    public static final String LAUNCHER_PROPERTY="modporter.forge1192.namedChest.ownerPlan";
    private static final String HEADER="schema\tmodporter-forge435-named-chest-owner-resources-v1";

    private NamedChestOwnerResourcePlan() {}
    private static final class Installed {
        static final Map<ResourceLocation,ReviewedLootReload1192.ApprovedFile> PLAN=readDeployment();
    }

    public static Map<ResourceLocation,ReviewedLootReload1192.ApprovedFile> installed() {
        return Installed.PLAN;
    }

    private static Map<ResourceLocation,ReviewedLootReload1192.ApprovedFile> readDeployment() {
        String config=System.getProperty(LAUNCHER_PROPERTY);
        if(config==null)return Map.of();
        try {
            return read(Path.of(config),Path.of("").toRealPath());
        } catch(IOException e) {
            throw new IllegalArgumentException("Cannot activate independently selected named chest runtime",e);
        }
    }

    static Map<ResourceLocation,ReviewedLootReload1192.ApprovedFile> read(Path file,Path serverRoot) throws IOException {
        require(file.isAbsolute()&&file.normalize().equals(file)&&file.toRealPath().equals(file)&&
            !file.startsWith(serverRoot.toRealPath())&&Files.isRegularFile(file,NOFOLLOW_LINKS),
            "Named chest permission must be physical and outside server/source");
        Path directory=file.getParent();
        String uid=ProcessHandle.current().info().user().orElseThrow(
            ()->new IllegalArgumentException("Cannot determine the runtime operator owner"));
        var before=Files.readAttributes(file,BasicFileAttributes.class,NOFOLLOW_LINKS);
        require(Files.getOwner(file,NOFOLLOW_LINKS).getName().equals(uid)&&
            Files.getOwner(directory,NOFOLLOW_LINKS).getName().equals(uid)&&
            Files.getPosixFilePermissions(file,NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rw-------"))&&
            Files.getPosixFilePermissions(directory,NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rwx------"))&&
            before.size()>0&&before.size()<=16384,"Named chest operator permission must use private 0600/0700 ownership");
        byte[] data;
        try(var input=Files.newInputStream(file,NOFOLLOW_LINKS)){data=input.readNBytes(16385);}
        var after=Files.readAttributes(file,BasicFileAttributes.class,NOFOLLOW_LINKS);
        require(data.length==before.size()&&data.length==after.size()&&
            java.util.Objects.equals(before.fileKey(),after.fileKey())&&before.lastModifiedTime().equals(after.lastModifiedTime()),
            "Named chest operator permission changed during read");
        String text=new String(data,StandardCharsets.US_ASCII);
        require(java.util.Arrays.equals(data,text.getBytes(StandardCharsets.US_ASCII))&&text.endsWith("\n")&&!text.contains("\r"),
            "Not canonical owner permission syntax");
        var rows=text.lines().toList();
        require(rows.size()>=2&&rows.size()<=65&&rows.get(0).equals(HEADER),"Invalid named chest operator permission");
        var loaded=new LinkedHashMap<ResourceLocation,ReviewedLootReload1192.ApprovedFile>();
        String previous="";
        for(var row:rows.subList(1,rows.size())){
            String[] t=row.split("\t",-1);
            require(t.length==4&&t[0].equals("table")&&t[1].compareTo(previous)>0
                &&t[2].matches("[A-Za-z0-9_.$:/-]{1,128}"),"Unrecognized or unordered named chest resource record");
            ResourceLocation id=ResourceLocation.tryParse(t[1]);
            require(id!=null&&id.toString().equals(t[1])&&id.getPath().startsWith("chests/")&&
                java.util.Arrays.stream(id.getPath().split("/",-1)).noneMatch(x->x.isEmpty()||x.equals(".")||x.equals("..")),
                "Expected a canonical reviewed chest resource");
            loaded.put(id,new ReviewedLootReload1192.ApprovedFile(t[2],t[3]));
            previous=t[1];
        }
        return Map.copyOf(loaded);
    }

    private static void require(boolean value,String message){
        if(!value)throw new IllegalArgumentException(message);
    }
}
