package com.modporter.rules.forge1182to1192;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Bounded digest of all Java sources, separate from the changed-file preimages. */
final class OriginalRegistrySourceFingerprint {
    private static final int LIMIT=4_000_000;
    private OriginalRegistrySourceFingerprint(){}
    static String fromExactSnapshots(Path root,Map<Path,String> verifiedSourceSha)throws Exception{
        var m=MessageDigest.getInstance("SHA-256");
        if(verifiedSourceSha.isEmpty()||verifiedSourceSha.size()>2500)throw new IOException("incorrect Java graph width");
        var sorted=new TreeMap<String,String>();
        for(var row:verifiedSourceSha.entrySet()){
            var p=row.getKey();var rel=root.relativize(p);
            if(!p.startsWith(root)||rel.isAbsolute()||!rel.normalize().equals(rel)||!row.getValue().matches("[a-f0-9]{64}"))
                throw new IOException("unverified source snapshot row");
            var n=rel.toString();
            if(n.contains("\r")||n.contains("\n")||n.contains("\t")||sorted.put(n,row.getValue())!=null)
                throw new IOException("noncanonical Java snapshot row");
        }
        for(var row:sorted.entrySet()){
            m.update(row.getKey().getBytes(StandardCharsets.UTF_8));m.update((byte)0);
            m.update(row.getValue().getBytes(StandardCharsets.US_ASCII));m.update((byte)'\n');
        }
        return HexFormat.of().formatHex(m.digest());
    }
    static String capture(Path root)throws Exception{
        if(!root.isAbsolute()||!root.toRealPath().equals(root)||!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("ambiguous original Java graph");
        var rows=new LinkedHashMap<Path,String>();long budget=0;
        var opts=Set.<OpenOption>of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
        try(var walk=Files.walk(root)){
            var entries=walk.sorted().limit(12001).toList();
            if(entries.size()>12000)throw new IOException("original Java graph exceeds entry budget");
            for(var p:entries){
                if(Files.isSymbolicLink(p))throw new IOException("symbolic source graph");
                if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||!p.toString().endsWith(".java"))continue;
                if(!p.toRealPath().equals(p))throw new IOException("aliased Java source");
                byte[] raw;
                try(var f=Files.newByteChannel(p,opts)){
                    raw=Channels.newInputStream(f).readNBytes(LIMIT+1);
                }
                budget+=raw.length;
                if(raw.length>LIMIT||budget>32_000_000||rows.size()>=2500)throw new IOException("oversized original Java input");
                var decoded=new String(raw,StandardCharsets.UTF_8);
                if(!Arrays.equals(raw,decoded.getBytes(StandardCharsets.UTF_8)))throw new IOException("invalid original Java UTF-8");
                rows.put(p,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)));
            }
        }
        return fromExactSnapshots(root,rows);
    }
}
