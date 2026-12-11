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

public final class Forge1192OwnedEyeOffsetCenter {
    private static final String ENTITY="net.minecraft.world.entity.Entity", BLOCK="net.minecraft.core.BlockPos",
        VEC="net.minecraft.world.phys.Vec3", POS="net.minecraft.core.Vec3i", POSITION="net.minecraft.core.Position";
    private static final String EYE="$modporter$eyeOnce";
    public record Plan(String target, int firstLine, List<Probe> original, List<Probe> legacy) {}
    private Forge1192OwnedEyeOffsetCenter() {}

    public static List<Owner> owners(List<Artifact> artifacts, boolean target) {
        return List.of(ENTITY,BLOCK,VEC,POS,POSITION).stream().map(t->new Owner(t,artifacts.get(0).sha256())).toList();
    }
    public static Plan stage(String file,String source) {
        if(source.indexOf('\r')>=0 || source.contains(EYE) || source.contains("\\u"))
            throw new IllegalArgumentException("Eye-offset center requires LF Java without Unicode escapes and an unused local name");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        if(!parsed.isSuccessful()) throw new IllegalArgumentException("Invalid reviewed eye-offset center source");
        var matches=OwnedOffsetCenterShape.scan(parsed.getResult().orElseThrow());
        if(matches.size()!=1) throw new IllegalArgumentException("Expected one owned final-native-eye/offset center lineage");
        var p=matches.get(0);
        if(!p.factory().getAllContainedComments().isEmpty() || !p.center().getAllContainedComments().isEmpty())
            throw new IllegalArgumentException("Embedded annotations/comments in replaced eye-offset expression are outside this scope");
        int a=offset(source,p.declaration().getBegin().orElseThrow());
        int b=offset(source,p.factory().getBegin().orElseThrow()), c=offset(source,p.factory().getEnd().orElseThrow())+1;
        int d=offset(source,p.center().getBegin().orElseThrow()), e=offset(source,p.center().getEnd().orElseThrow())+1;
        int i=offset(source,p.eye().getBegin().orElseThrow()), j=offset(source,p.eye().getEnd().orElseThrow())+1;
        int ie=offset(source,p.eye().getName().getEnd().orElseThrow())+1;
        int fc=offset(source,p.factory().getName().getEnd().orElseThrow())+1;
        int os=offset(source,p.offset().getName().getEnd().orElseThrow())+1;
        int ce=offset(source,p.center().getName().getEnd().orElseThrow())+1;
        if(!(a<=b&&b<i&&i<ie&&ie<j&&j<c&&c<os&&os<d&&d<ce&&ce<e))
            throw new IllegalArgumentException("Unexpected eye-offset center AST positions");
        String eye=source.substring(i,j);
        String temp="final "+VEC+" "+EYE+" = ";
        String inserted=temp+eye+"; ";
        String ctor="new "+BLOCK+"("+EYE+")";
        String center=VEC+".atCenterOf";
        String changed=source.substring(0,a)+inserted+source.substring(a,b)+ctor+source.substring(c,d)
           +center+"("+p.center().getScope().orElseThrow()+")"+source.substring(e);
        int te=a+temp.length(), tb=b+inserted.length(), td=d+inserted.length()+ctor.length()-(c-b);
        String old=sha(source), target=sha(changed);
        var original=List.of(
            instance(file,old,source,i,ie,ENTITY,"getEyePosition",List.of()),
            Probe.qualifiedStatic(file,old,b,source.substring(b,fc),BLOCK,"containing",List.of(POSITION)),
            instance(file,old,source,b,os,BLOCK,"offset",List.of(POS)),
            instance(file,old,source,d,ce,BLOCK,"getCenter",List.of()));
        var legacy=List.of(
            instance(file,target,changed,te,te+ie-i,ENTITY,"getEyePosition",List.of()),
            Probe.constructor(file,target,tb,ctor,BLOCK,List.of(VEC)),
            instance(file,target,changed,tb,tb+ctor.length()+os-c,BLOCK,"offset",List.of(POS)),
            Probe.qualifiedStatic(file,target,td,center,VEC,"atCenterOf",List.of(POS)));
        return new Plan(changed,p.declaration().getBegin().orElseThrow().line,original,legacy);
    }
    private static Probe instance(String file,String h,String s,int start,int end,String owner,String name,List<String> parameters) {
        return new Probe(file,h,start,end,s.substring(start,end),owner,name,true,false,parameters);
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
