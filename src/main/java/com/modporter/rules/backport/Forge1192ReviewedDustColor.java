package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;

public final class Forge1192ReviewedDustColor {
    public static final String DUST="net.minecraft.core.particles.DustParticleOptions";
    public static final String JOML="org.joml.Vector3f";
    public static final String LEGACY="com.mojang.math.Vector3f";
    private record Site(ObjectCreationExpr dust,ObjectCreationExpr color) {}
    private record Edit(int start,int end,String text) {}
    public record Plan(String source,int firstLine,List<Probe> modern,List<Probe> target) {}
    private Forge1192ReviewedDustColor() {}

    private static CompilationUnit parse(String text) {
        require(text.indexOf('\r')<0 && !text.contains("\\u"),"Invalid dust color source spelling");
        var parsed=new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(text);
        require(parsed.isSuccessful(),"Invalid dust color Java source");
        return parsed.getResult().orElseThrow();
    }

    private static List<Site> sites(CompilationUnit unit,String vectorName,boolean unqualified) {
        var result=new ArrayList<Site>();
        for (var outer:unit.findAll(ObjectCreationExpr.class)) {
            String owner=outer.getType().getNameWithScope();
            if (!owner.equals(DUST) && !owner.equals("DustParticleOptions")) continue;
            require(outer.getAnonymousClassBody().isEmpty() && outer.getScope().isEmpty()
                && outer.getTypeArguments().isEmpty() && outer.getType().getTypeArguments().isEmpty()
                && outer.getArguments().size()==2,"Open or unsupported dust constructor");
            require(outer.getArgument(0) instanceof ObjectCreationExpr,"Dust color escapes the immediate constructor scope");
            var color=(ObjectCreationExpr)outer.getArgument(0);
            var form=color.getType().getNameWithScope();
            require((form.equals(vectorName) || (unqualified && form.equals("Vector3f")))
                && color.getScope().isEmpty() && color.getAnonymousClassBody().isEmpty()
                && color.getTypeArguments().isEmpty() && color.getType().getTypeArguments().isEmpty()
                && color.getArguments().size()==3,"Dust color requires the native fresh three-float vector constructor");
            result.add(new Site(outer,color));
        }
        return List.copyOf(result);
    }

    public static void checkUnselected(String text) {
        require(parse(text).findAll(ObjectCreationExpr.class).stream().noneMatch(n ->
            n.getType().getNameWithScope().equals(DUST)||n.getType().getNameWithScope().equals("DustParticleOptions")),
            "Unselected dust constructor file");
    }

    public static Plan stage(String file,String before) {
        var unit=parse(before);
        var imports=unit.getImports().stream().filter(x->!x.isAsterisk() && !x.isStatic() &&
            x.getNameAsString().equals(JOML)).toList();
        require(imports.size()<=1,"Ambiguous dust vector import");
        var s=sites(unit,JOML,!imports.isEmpty());
        require(!s.isEmpty() && s.size()<=32,"Expected bounded verified dust-color construction sites");
        var found=new HashSet<Integer>();
        var edits=new ArrayList<Edit>();
        for (var site:s) {
            var type=site.color.getType();
            var a=start(before,type); var b=end(before,type);
            require(before.substring(a,b).equals(type.getNameWithScope()),"Dust color type contains an opaque source token");
            found.add(start(before,type.getName()));
            edits.add(new Edit(a,b,LEGACY));
        }
        if (!imports.isEmpty()) {
            var declaration=imports.get(0);
            var a=start(before,declaration); var b=end(before,declaration);
            require(before.substring(a,b).equals("import "+JOML+";"),"Opaque dust color import");
            for (var name:unit.findAll(SimpleName.class)) if (name.asString().equals("Vector3f")) {
                int n=start(before,name);
                require(found.contains(n) || n>=a && n<b,"JOML vector import is used outside the selected color constructors");
            }
            edits.add(new Edit(a,b,""));
        }
        edits.sort(Comparator.comparingInt(Edit::start));
        var output=new StringBuilder();
        int old=0;
        for(var e:edits) {
            require(e.start>=old,"Overlapping dust color inputs");
            output.append(before,old,e.start).append(e.text);
            old=e.end;
        }
        String projected=output.append(before,old,before.length()).toString();
        var staged=sites(parse(projected),LEGACY,false);
        require(staged.size()==s.size(),"Incomplete native target dust scope");
        return new Plan(projected,s.get(0).dust.getBegin().orElseThrow().line,
            probes(file,before,s,JOML),probes(file,projected,staged,LEGACY));
    }

    private static List<Probe> probes(String file,String text,List<Site> s,String color) {
        var list=new ArrayList<Probe>(); var h=sha(text);
        for(var site:s) {
            int a=start(text,site.dust), b=end(text,site.dust);
            list.add(Probe.constructor(file,h,a,text.substring(a,b),DUST,List.of(color,"float")));
            a=start(text,site.color); b=end(text,site.color);
            list.add(Probe.constructor(file,h,a,text.substring(a,b),color,List.of("float","float","float")));
        }
        return List.copyOf(list);
    }
    private static int start(String s,Node n){return at(s,n.getBegin().orElseThrow());}
    private static int end(String s,Node n){return at(s,n.getEnd().orElseThrow())+1;}
    private static int at(String s,Position p){int a=0;for(int i=1;i<p.line;i++){a=s.indexOf('\n',a)+1;require(a>0,"Invalid dust source span");}return a+p.column-1;}
    private static String sha(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}
