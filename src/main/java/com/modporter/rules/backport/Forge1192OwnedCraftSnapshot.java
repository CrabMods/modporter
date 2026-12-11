package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public final class Forge1192OwnedCraftSnapshot {
    private static final String CRAFT=OwnedCraftSnapshotShape.CRAFT,TRANSIENT=OwnedCraftSnapshotShape.TRANSIENT,
        STACK="net.minecraft.world.item.ItemStack",MENU="net.minecraft.world.inventory.AbstractContainerMenu";
    private static final String INDEX="$modporter$craftIndex";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy,int snapshotStart,int snapshotEnd) { }
    private Forge1192OwnedCraftSnapshot() {}

    public static List<Owner> owners(List<Artifact> artifacts,boolean target) {
        return (target?List.of(CRAFT,STACK,MENU):List.of(CRAFT,TRANSIENT,STACK,MENU)).stream()
            .map(o->new Owner(o,artifacts.get(0).sha256())).toList();
    }
    public static Plan stage(String file,String source) {
        if(source.indexOf('\r')>=0||source.contains("\\u")||source.contains(INDEX))
            throw new IllegalArgumentException("Owned crafting snapshot needs LF Java without Unicode escapes or index name collision");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        if(!parsed.isSuccessful())throw new IllegalArgumentException("Invalid owned crafting snapshot Java");
        var unit=parsed.getResult().orElseThrow();
        var matches=OwnedCraftSnapshotShape.scan(unit);
        if(matches.size()!=1)throw new IllegalArgumentException("Expected one owned crafting constructor and closed shallow snapshot");
        var m=matches.get(0);
        int a=at(source,m.factory().getBegin().orElseThrow()), b=at(source,m.factory().getEnd().orElseThrow())+1;
        int typeA=at(source,m.factory().getType().getBegin().orElseThrow()),typeB=at(source,m.factory().getType().getEnd().orElseThrow())+1;
        int c=at(source,m.snapshots().getBegin().orElseThrow()),d=at(source,m.snapshots().getEnd().orElseThrow())+1;
        int e=at(source,m.empty().getBegin().orElseThrow()),f=at(source,m.empty().getName().getEnd().orElseThrow())+1;
        int getterEnd=at(source,m.snapshots().getName().getEnd().orElseThrow())+1;
        if(!(a<typeA&&typeA<typeB&&typeB<b&&b<c&&c<getterEnd&&getterEnd<d&&d<e&&e<f))
            throw new IllegalArgumentException("Unexpected owned crafting snapshot positions");
        String prefix=source.substring(0,a);
        var imports=unit.getImports().stream().filter(i->!i.isStatic()&&!i.isAsterisk()&&i.getNameAsString().equals(TRANSIENT)).toList();
        if(imports.size()>1)throw new IllegalArgumentException("Ambiguous original crafting constructor import");
        if(!imports.isEmpty()) {
            var i=imports.get(0);int start=at(source,i.getBegin().orElseThrow()),end=at(source,i.getEnd().orElseThrow())+1;
            if(end>a)throw new IllegalArgumentException("Crafting import/source order");
            prefix=source.substring(0,start)+source.substring(end,a);
        }
        String ctor=source.substring(a,typeA)+CRAFT+source.substring(typeB,b);
        String receiver=m.snapshots().getScope().orElseThrow().toString();
        String size=receiver+".getContainerSize",item=receiver+".getItem";
        String opening="java.util.List.copyOf(java.util.stream.IntStream.range(0, ";
        String preItem="()).mapToObj("+INDEX+" -> ";
        String snapshot=opening+size+preItem+item+"("+INDEX+")).toList())";
        String replacement=prefix+ctor+source.substring(b,c)+snapshot+source.substring(d);
        int tc=prefix.length()+ctor.length()+c-b;
        int si=tc+opening.length(), itemAt=si+size.length()+preItem.length(), ef=tc+snapshot.length()+e-d;
        String rawHash=sha(source),outHash=sha(replacement);
        var src=List.of(Probe.constructor(file,rawHash,a,source.substring(a,b),TRANSIENT,List.of(MENU,"int","int")),
            instance(file,rawHash,source,c,getterEnd,CRAFT,"getItems",List.of()),
            instance(file,rawHash,source,e,f,STACK,"isEmpty",List.of()));
        var dst=List.of(Probe.constructor(file,outHash,prefix.length(),ctor,CRAFT,List.of(MENU,"int","int")),
            instance(file,outHash,replacement,si,si+size.length(),CRAFT,"getContainerSize",List.of()),
            instance(file,outHash,replacement,itemAt,itemAt+item.length(),CRAFT,"getItem",List.of("int")),
            instance(file,outHash,replacement,ef,ef+f-e,STACK,"isEmpty",List.of()));
        return new Plan(replacement,m.snapshots().getBegin().orElseThrow().line,src,dst,tc,tc+snapshot.length());
    }
    private static Probe instance(String f,String h,String s,int a,int b,String owner,String op,List<String> parameters) {
        return new Probe(f,h,a,b,s.substring(a,b),owner,op,true,false,parameters);
    }
    private static int at(String s,Position p) {
        int i=0;
        for(int n=1;n<p.line;n++){int x=s.indexOf('\n',i);if(x<0)throw new IllegalArgumentException("Invalid source positions");i=x+1;}
        return i+p.column-1;
    }
    private static String sha(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
