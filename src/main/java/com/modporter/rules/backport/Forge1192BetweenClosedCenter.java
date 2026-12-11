package com.modporter.rules.backport;

import com.github.javaparser.*;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public final class Forge1192BetweenClosedCenter {
    private static final String BLOCK="net.minecraft.core.BlockPos", VEC="net.minecraft.world.phys.Vec3", POS="net.minecraft.core.Vec3i";
    public record Plan(String target, int firstLine, List<Probe> original, List<Probe> legacy) {}
    private Forge1192BetweenClosedCenter() {}

    public static List<Owner> owners(List<Artifact> artifacts, boolean target) {
        return List.of(BLOCK,BLOCK+"$MutableBlockPos",VEC,POS).stream().map(t->new Owner(t,artifacts.get(0).sha256())).toList();
    }

    public static Plan stage(String file, String source) {
        if (source.indexOf('\r')>=0) throw new IllegalArgumentException("Expected LF Java in reviewed betweenClosed center scope");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(source);
        if(!parsed.isSuccessful()) throw new IllegalArgumentException("Invalid reviewed betweenClosed center source");
        var plans=BetweenClosedCenterShape.inspect(parsed.getResult().orElseThrow());
        if(plans.size()!=1) throw new IllegalArgumentException("Expected one stock six-int betweenClosed center iteration");
        var plan=plans.get(0);
        int start=offset(source,plan.center().getBegin().orElseThrow());
        int end=offset(source,plan.center().getEnd().orElseThrow())+1;
        int tokenEnd=offset(source,plan.center().getName().getEnd().orElseThrow())+1;
        String replacement=VEC+".atCenterOf";
        String rewritten=source.substring(0,start)+replacement+"("+plan.center().getScope().orElseThrow()+")"+source.substring(end);
        int a=offset(source,plan.iterable().getBegin().orElseThrow()), b=offset(source,plan.iterable().getName().getEnd().orElseThrow())+1;
        if(a>=b||b>start)throw new IllegalArgumentException("Unexpected scope nesting in betweenClosed");
        String loop=source.substring(a,b), oldHash=sha(source), targetHash=sha(rewritten);
        var original=List.of(
            Probe.qualifiedStatic(file,oldHash,a,loop,BLOCK,"betweenClosed",Collections.nCopies(6,"int")),
            new Probe(file,oldHash,start,tokenEnd,source.substring(start,tokenEnd),BLOCK,"getCenter",true,false,List.of()));
        var target=List.of(
            Probe.qualifiedStatic(file,targetHash,a,loop,BLOCK,"betweenClosed",Collections.nCopies(6,"int")),
            Probe.qualifiedStatic(file,targetHash,start,replacement,VEC,"atCenterOf",List.of(POS)));
        return new Plan(rewritten,plan.center().getBegin().orElseThrow().line,original,target);
    }

    private static int offset(String s,Position p) {
        int i=0;
        for(int n=1;n<p.line;n++) {int e=s.indexOf('\n',i);if(e<0)throw new IllegalArgumentException("Invalid source positions");i=e+1;}
        return i+p.column-1;
    }
    private static String sha(String s) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
