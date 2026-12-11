package com.modporter.core.provenance;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;

public final class BlockLootReferenceProof {
 static String hash(byte[] bytes)throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
 public static void main(String[] argv)throws Exception {
    Path roots=Path.of(argv[0]);
    List<Artifact> sdk=new ArrayList<>();
    for(int i=1;i<argv.length;i++){Path p=Path.of(argv[i]);sdk.add(new Artifact(p,hash(Files.readAllBytes(p))));}
    String own="net.minecraft.data.loot.BlockLootSubProvider";
    for(String c:List.of("positive","foreign-receiver","override","wrong-descriptor")){
      Path root=roots.resolve(c);
      String file="src/main/java/blockloot/proof/One.java";
      String input=Files.readString(root.resolve(file));
      String text=c.equals("foreign-receiver")?"other::createSlabItemTable":"this::createSlabItemTable";
      int at=input.indexOf(text);
      var params=List.of(c.equals("wrong-descriptor")?"net.minecraft.world.level.ItemLike":"net.minecraft.world.level.block.Block");
      var plan=c.equals("foreign-receiver")
        ? new Probe(file,hash(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)),at,at+text.length(),text,own,
          "createSlabItemTable",true,false,params,false)
        : Probe.boundThisMethodReference(file,hash(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)),at,own,"createSlabItemTable",params);
      try{
        var proof=VerifiedJavaNativeSpans.prove(root,List.of(root.resolve("src/main/java")),sdk,List.of(new Owner(own,sdk.get(0).sha256())),List.of(plan));
        if(!c.equals("positive")||proof.proven().size()!=1)throw new AssertionError(c);
        System.out.println("ACTUAL_BOUND_NATIVE_THIS_METHOD_REFERENCE "+c+" "+proof.proven().get(0).authenticatedOwnerJarSha256());
      }catch(IllegalArgumentException rejected){
        if(c.equals("positive"))throw rejected;
        System.out.println("REFUSED_BOUND_REFERENCE "+c+" "+rejected.getMessage());
      }
    }
 }
}
