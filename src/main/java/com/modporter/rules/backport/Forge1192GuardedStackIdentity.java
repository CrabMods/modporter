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

public final class Forge1192GuardedStackIdentity {
    private static final String STACK=GuardedStackIdentityShape.ITEM_STACK;
    private static final String ITEM="net.minecraft.world.item.Item";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) { }
    private Forge1192GuardedStackIdentity() {}

    public static List<Owner> owners(List<Artifact> artifacts,boolean target) {
        return List.of(STACK,ITEM).stream().map(o->new Owner(o,artifacts.get(0).sha256())).toList();
    }
    public static Plan stage(String file,String source) {
        if(source.indexOf('\r')>=0||source.contains("\\u"))
            throw new IllegalArgumentException("Guarded stack identity needs LF Java without Unicode escapes");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        if(!parsed.isSuccessful())throw new IllegalArgumentException("Invalid guarded stack identity Java");
        var candidates=GuardedStackIdentityShape.scan(parsed.getResult().orElseThrow());
        if(candidates.size()!=1)throw new IllegalArgumentException("Expected one native stack identity with a closed empty guard");
        var m=candidates.get(0);
        int a=at(source,m.leftEmpty().getBegin().orElseThrow()),b=at(source,m.leftEmpty().getName().getEnd().orElseThrow())+1;
        int c=at(source,m.rightEmpty().getBegin().orElseThrow()),d=at(source,m.rightEmpty().getName().getEnd().orElseThrow())+1;
        int e=at(source,m.comparison().getBegin().orElseThrow()),f=at(source,m.comparison().getEnd().orElseThrow())+1;
        int fc=at(source,m.comparison().getName().getEnd().orElseThrow())+1;
        if(!(a<b&&b<c&&c<d&&d<e&&e<fc&&fc<f))throw new IllegalArgumentException("Unexpected guarded comparison source positions");
        String left=m.left().getNameAsString(),right=m.right().getNameAsString();
        String opened=left+".is", read=right+".getItem";
        String rewritten=source.substring(0,e)+opened+"("+read+"())"+source.substring(f);
        String sourceHash=sha(source),targetHash=sha(rewritten);
        var first=List.of(instance(file,sourceHash,source,a,b,"isEmpty",List.of()),
            instance(file,sourceHash,source,c,d,"isEmpty",List.of()),
            Probe.qualifiedStatic(file,sourceHash,e,source.substring(e,fc),STACK,"isSameItem",List.of(STACK,STACK)));
        var last=List.of(instance(file,targetHash,rewritten,a,b,"isEmpty",List.of()),
            instance(file,targetHash,rewritten,c,d,"isEmpty",List.of()),
            instance(file,targetHash,rewritten,e,e+opened.length(),"is",List.of(ITEM)),
            instance(file,targetHash,rewritten,e+opened.length()+1,e+opened.length()+1+read.length(),"getItem",List.of()));
        return new Plan(rewritten,m.comparison().getBegin().orElseThrow().line,first,last);
    }
    private static Probe instance(String f,String h,String s,int a,int b,String op,List<String> parameters) {
        return new Probe(f,h,a,b,s.substring(a,b),STACK,op,true,false,parameters);
    }
    private static int at(String s,Position p) {
        int i=0;
        for(int n=1;n<p.line;n++) {int x=s.indexOf('\n',i);if(x<0)throw new IllegalArgumentException("Invalid source positions");i=x+1;}
        return i+p.column-1;
    }
    private static String sha(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
