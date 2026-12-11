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

public final class Forge1192RotationSegment {
    private static final String SEGMENT=RotationSegmentShape.OWNER;
    private static final String DIRECTION="net.minecraft.core.Direction";
    private static final String FOR_SWITCH="(switch (";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private Forge1192RotationSegment() {}

    public static List<Owner> owners(List<Artifact> artifacts,boolean target) {
        return (target?List.of(DIRECTION):List.of(DIRECTION,SEGMENT)).stream()
            .map(n->new Owner(n,artifacts.get(0).sha256())).toList();
    }
    public static Plan stage(String file,String source) {
        if(source.indexOf('\r')>=0||source.contains("\\u"))
            throw new IllegalArgumentException("Rotation segment needs LF Java without Unicode escapes");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        if(!parsed.isSuccessful()) throw new IllegalArgumentException("Invalid reviewed rotation segment Java");
        var unit=parsed.getResult().orElseThrow();
        var matches=RotationSegmentShape.scan(unit);
        if(matches.size()!=1) throw new IllegalArgumentException("Expected one closed wall/standing rotation segment pair");
        var p=matches.get(0);
        int a=at(source,p.segment().getBegin().orElseThrow()), b=at(source,p.segment().getEnd().orElseThrow())+1;
        int x=at(source,p.opposite().getBegin().orElseThrow()), y=at(source,p.opposite().getEnd().orElseThrow())+1;
        int xe=at(source,p.opposite().getName().getEnd().orElseThrow())+1;
        int c=at(source,p.degrees().getBegin().orElseThrow()), d=at(source,p.degrees().getEnd().orElseThrow())+1;
        int ca=at(source,p.segment().getName().getEnd().orElseThrow())+1;
        int cc=at(source,p.degrees().getName().getEnd().orElseThrow())+1;
        if(!(a<ca && ca<x && x<xe && xe<y && y<b && b<c && c<cc && cc<d))
            throw new IllegalArgumentException("Unexpected rotation source positions");
        var obsolete=unit.getImports().stream().filter(n->!n.isAsterisk()&&!n.isStatic()&&n.getNameAsString().equals(SEGMENT)).toList();
        if(obsolete.size()>1) throw new IllegalArgumentException("Ambiguous original native rotation import");
        String prefix=source.substring(0,a);
        if(!obsolete.isEmpty()){
            var dec=obsolete.get(0);
            int i=at(source,dec.getBegin().orElseThrow()),j=at(source,dec.getEnd().orElseThrow())+1;
            if(j>a)throw new IllegalArgumentException("Rotation import/source order");
            prefix=source.substring(0,i)+source.substring(j,a);
        }
        String rotation=p.degrees().getArgument(0).toString();
        // Both replacements evaluate their operand once. The switch remains inside the original
        // ternary branch; the integer mask retains the original signed result even after int wrap.
        String output=prefix+FOR_SWITCH+source.substring(x,y)
          +") { case DOWN, UP, SOUTH -> 0; case WEST -> 4; case NORTH -> 8; case EAST -> 12; })"
          +source.substring(b,c)+"((("+rotation+" + 8) & 15) - 8) * 22.5F"+source.substring(d);
        var old=sha(source);var target=sha(output);
        var call=source.substring(x,xe);
        int targetIndex=prefix.length()+FOR_SWITCH.length();
        List<Probe> original=List.of(
            Probe.qualifiedStatic(file,old,a,source.substring(a,ca),SEGMENT,"convertToSegment",List.of(DIRECTION)),
            new Probe(file,old,x,xe,call,DIRECTION,"getOpposite",true,false,List.of()),
            Probe.qualifiedStatic(file,old,c,source.substring(c,cc),SEGMENT,"convertToDegrees",List.of("int")));
        List<Probe> legacy=List.of(
            new Probe(file,target,targetIndex,targetIndex+call.length(),call,DIRECTION,"getOpposite",true,false,List.of()));
        return new Plan(output,p.segment().getBegin().orElseThrow().line,original,legacy);
    }
    private static int at(String s,Position p) {
        int i=0;
        for(int n=1;n<p.line;n++){int e=s.indexOf('\n',i);if(e<0)throw new IllegalArgumentException("Invalid source positions");i=e+1;}
        return i+p.column-1;
    }
    private static String sha(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
