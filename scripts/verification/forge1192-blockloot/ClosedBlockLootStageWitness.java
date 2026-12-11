package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

public final class ClosedBlockLootStageWitness {
    private static final String FILE="src/main/java/blockloot/staged/Slice.java";
    private static Artifact artifact(String s) throws Exception {
        var p=Path.of(s); try(var f=Files.newInputStream(p)){
            var d=new java.security.DigestInputStream(f,MessageDigest.getInstance("SHA-256"));
            d.transferTo(java.io.OutputStream.nullOutputStream());
            return new Artifact(p,HexFormat.of().formatHex(d.getMessageDigest().digest()));
        }
    }
    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[0]);
        String source="""
package blockloot.staged;
final class Slice extends net.minecraft.data.loot.BlockLootSubProvider {
    Slice(java.util.Set<net.minecraft.world.item.Item> resistant) {
        super(resistant, net.minecraft.world.flag.FeatureFlags.REGISTRY.allFlags());
    }
    @Override protected void generate() {
        this.add(net.minecraft.world.level.block.Blocks.OAK_SLAB, this::createSlabItemTable);
        this.add(net.minecraft.world.level.block.Blocks.STONE_SLAB, this::createSlabItemTable);
    }
    @Override protected Iterable<net.minecraft.world.level.block.Block> getKnownBlocks() {
        return java.util.List.of(net.minecraft.world.level.block.Blocks.OAK_SLAB, net.minecraft.world.level.block.Blocks.STONE_SLAB);
    }
}
""";
        String[][] negatives={
            {"final class Slice","public final class Slice"},
            {"FeatureFlags.REGISTRY.allFlags()","FeatureFlags.DEFAULT_FLAGS"},
            {"this::createSlabItemTable","other::createSlabItemTable"},
            {"return java.util.List.of(net.minecraft.world.level.block.Blocks.OAK_SLAB, net.minecraft.world.level.block.Blocks.STONE_SLAB)",
              "return java.util.List.of(net.minecraft.world.level.block.Blocks.STONE_SLAB)"},
        };
        var staged=Forge1192BlockLootStage.stage(FILE,source);
        var original=new ArrayList<Artifact>();var target=new ArrayList<Artifact>();
        for(int i=1;i<args.length;i++) {
            if(i<5) original.add(artifact(args[i]));
            else target.add(artifact(args[i]));
        }
        var desired=List.of(original.get(0).sha256(),target.get(0).sha256());
        var proof=new ArrayList<VerifiedJavaNativeSpans.Result>();
        for(int side=0;side!=2;side++){
            Path where=root.resolve(side==0?"original":"target");Path file=where.resolve(FILE);
            Files.createDirectories(file.getParent());
            Files.writeString(file,side==0?source:staged.output(),StandardOpenOption.CREATE_NEW);
            var probes=side==0?staged.sourceProbes():staged.targetProbes();
            String pinned=desired.get(side);
            var owners=probes.stream().map(p->p.ownerBinaryName()).distinct().map(n->new Owner(n,pinned)).toList();
            proof.add(VerifiedJavaNativeSpans.prove(where,List.of(where.resolve("src/main/java")),side==0?original:target,owners,probes));
        }
        staged.checkCompiler(proof.get(0),proof.get(1));
        System.out.println("TRUE_CLOSED_SLAB_REFERENCE_STAGE "+proof.get(0).proven().size()+" "+proof.get(1).proven().size());
        for(String[] n:negatives){
            try {Forge1192BlockLootStage.stage(FILE,source.replace(n[0],n[1]));throw new AssertionError(n[0]);}
            catch(IllegalArgumentException expected){System.out.println("REFUSED "+n[0]+": "+expected.getMessage());}
        }
    }
}
