package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Boolean climate presence only; never projects temperature or position-dependent precipitation type. */
public final class Forge1192BiomePrecipitationRead {
    static final String BIOME="net.minecraft.world.level.biome.Biome";
    static final String PRECIP=BIOME+"$Precipitation";
    private static final String NONE=BIOME+".Precipitation.NONE";
    private static final String READ="hasPrecipitation";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private record Site(int start,int memberEnd,int end,int line,String receiver) {}
    private Forge1192BiomePrecipitationRead() {}

    private static CompilationUnit parsed(String source) {
        if (source.indexOf('\r')>=0||source.contains("\\u"))
            throw new IllegalArgumentException("Biome precipitation read requires LF Java without Unicode escapes");
        var parsed=new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        if(!parsed.isSuccessful()) throw new IllegalArgumentException("Invalid reviewed Biome precipitation Java");
        return parsed.getResult().orElseThrow();
    }
    public static void checkDecls(String source,boolean selected) {
        var u=parsed(source);
        if(u.findAll(MethodDeclaration.class).stream().anyMatch(x->x.getNameAsString().equals(READ)))
            throw new IllegalArgumentException("Authored precipitation accessor is outside the native read scope");
        if(u.findAll(MethodReferenceExpr.class).stream().anyMatch(x->x.getIdentifier().equals(READ)))
            throw new IllegalArgumentException("Precipitation method reference is outside the verified native read scope");
        if(!selected&&u.findAll(MethodCallExpr.class).stream().anyMatch(x->x.getNameAsString().equals(READ)))
            throw new IllegalArgumentException("Unselected precipitation accessor call");
    }
    public static Plan stage(String file,String source) {
        var calls=parsed(source).findAll(MethodCallExpr.class).stream()
            .filter(x->x.getNameAsString().equals(READ)).toList();
        if(calls.isEmpty()||calls.size()>16)
            throw new IllegalArgumentException("Expected bounded native Biome precipitation reads");
        var sites=new ArrayList<Site>();
        for(var call:calls) {
            var recv=call.getScope().orElseThrow(()->new IllegalArgumentException("Precipitation read requires an explicit receiver"));
            if(!recv.isNameExpr()||!call.getArguments().isEmpty()||call.getTypeArguments().isPresent())
                throw new IllegalArgumentException("Unsupported precipitation receiver or setter");
            int a=at(source,recv.getBegin().orElseThrow());
            int b=at(source,call.getName().getEnd().orElseThrow())+1;
            int end=at(source,call.getEnd().orElseThrow())+1;
            String receiver=recv.asNameExpr().getNameAsString();
            if(!source.substring(a,end).equals(receiver+"."+READ+"()"))
                throw new IllegalArgumentException("Opaque spelling in Biome precipitation read");
            sites.add(new Site(a,b,end,call.getBegin().orElseThrow().line,receiver));
        }
        sites.sort(Comparator.comparingInt(Site::start));
        var target=new StringBuilder(source);
        for(int i=sites.size()-1;i>=0;i--){
            Site s=sites.get(i);
            if(i>0&&sites.get(i-1).end>s.start)throw new IllegalArgumentException("Overlapping precipitation reads");
            target.replace(s.start,s.end,rewrite(s.receiver));
        }
        String text=target.toString(), before=sha(source), after=sha(text);
        var a=new ArrayList<Probe>(); var b=new ArrayList<Probe>(); int shift=0;
        for(Site s:sites){
            a.add(new Probe(file,before,s.start,s.memberEnd,source.substring(s.start,s.memberEnd),BIOME,READ,true,false,List.of()));
            String call=s.receiver+".getPrecipitation";
            int start=s.start+shift+1;
            b.add(new Probe(file,after,start,start+call.length(),call,BIOME,"getPrecipitation",true,false,List.of()));
            b.add(Probe.qualifiedNativeEnumConstant(file,after,start+call.length()+6,NONE,PRECIP,"NONE"));
            shift+=rewrite(s.receiver).length()-(s.end-s.start);
        }
        return new Plan(text,sites.get(0).line,List.copyOf(a),List.copyOf(b));
    }
    private static String rewrite(String receiver) {
        return "("+receiver+".getPrecipitation() != "+NONE+")";
    }
    private static int at(String s,Position p) {
        int start=0;
        for(int i=1;i<p.line;i++){int e=s.indexOf('\n',start);
            if(e<0)throw new IllegalArgumentException("Invalid precipitation read source offsets");
            start=e+1;
        }
        return start+p.column-1;
    }
    private static String sha(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
