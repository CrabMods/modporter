package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Source label only: the JVM owner, member and descriptor are unchanged. */
public final class Forge1192ArmorSlotAccessor {
    private static final String OWNER = "net.minecraft.world.item.ArmorItem";
    private static final String ORIGINAL = "getEquipmentSlot", LEGACY = "getSlot";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) { }
    private record Site(int start,int end,int line) { }
    private Forge1192ArmorSlotAccessor() {}

    private static CompilationUnit parsed(String source) {
        if (source.indexOf('\r')>=0 || source.contains("\\u"))
            throw new IllegalArgumentException("ArmorItem slot accessor requires LF Java without Unicode escapes");
        var parsed = new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        if (!parsed.isSuccessful()) throw new IllegalArgumentException("Invalid reviewed ArmorItem slot Java");
        return parsed.getResult().orElseThrow();
    }
    public static void checkDecls(String source, boolean selected) {
        var unit=parsed(source);
        if (unit.findAll(MethodDeclaration.class).stream().anyMatch(x->x.getNameAsString().equals(ORIGINAL)
                    || x.getNameAsString().equals(LEGACY)))
            throw new IllegalArgumentException("Authored armor slot getter declaration is outside the verified native call scope");
        if (unit.findAll(MethodReferenceExpr.class).stream().anyMatch(x->x.getIdentifier().equals(ORIGINAL)
                    || x.getIdentifier().equals(LEGACY)))
            throw new IllegalArgumentException("Armor slot getter method reference is outside the verified native call scope");
        if (!selected && unit.findAll(MethodCallExpr.class).stream().anyMatch(x->x.getNameAsString().equals(ORIGINAL)))
            throw new IllegalArgumentException("Unselected original armor slot getter call");
    }
    public static Plan stage(String file,String source) {
        var candidates=parsed(source).findAll(MethodCallExpr.class).stream()
            .filter(x->x.getNameAsString().equals(ORIGINAL)).toList();
        if (candidates.isEmpty() || candidates.size()>16)
            throw new IllegalArgumentException("Expected a bounded set of native armor slot getter calls");
        var sites=new ArrayList<Site>();
        for (var call:candidates) {
            var scoped=call.getScope().orElseThrow(()->new IllegalArgumentException("Armor slot getter requires an explicit receiver"));
            if ((!scoped.isNameExpr()&&!scoped.isThisExpr()&&
                 !(scoped instanceof FieldAccessExpr f && f.getScope().isThisExpr()))
                 || !call.getArguments().isEmpty() || call.getTypeArguments().isPresent())
                throw new IllegalArgumentException("Unsupported armor slot getter receiver or overload");
            int a=at(source,scoped.getBegin().orElseThrow());
            int b=at(source,call.getName().getEnd().orElseThrow())+1;
            if (!source.substring(a,b).endsWith("."+ORIGINAL))
                throw new IllegalArgumentException("Unsupported native armor slot getter spelling");
            sites.add(new Site(a,b,call.getBegin().orElseThrow().line));
        }
        sites.sort(Comparator.comparingInt(Site::start));
        var target=new StringBuilder(source);
        for (int i=sites.size()-1;i>=0;i--) {
            var s=sites.get(i);
            if (i>0 && sites.get(i-1).end>s.start) throw new IllegalArgumentException("Overlapping native armor slot reads");
            target.replace(s.end-ORIGINAL.length(),s.end,LEGACY);
        }
        String result=target.toString(), before=sha(source), after=sha(result);
        var a=new ArrayList<Probe>(); var b=new ArrayList<Probe>();
        int shift=0, n=LEGACY.length()-ORIGINAL.length();
        for (var s:sites) {
            a.add(probe(file,before,source,s.start,s.end,ORIGINAL));
            b.add(probe(file,after,result,s.start+shift,s.end+shift+n,LEGACY));
            shift+=n;
        }
        return new Plan(result,sites.get(0).line,List.copyOf(a),List.copyOf(b));
    }
    private static Probe probe(String file,String hash,String source,int a,int b,String name) {
        return new Probe(file,hash,a,b,source.substring(a,b),OWNER,name,true,false,List.of());
    }
    private static int at(String source,Position p) {
        int start=0;
        for (int i=1;i<p.line;i++) {
            int e=source.indexOf('\n',start);
            if (e<0) throw new IllegalArgumentException("Invalid armor slot getter source positions");
            start=e+1;
        }
        return start+p.column-1;
    }
    private static String sha(String source) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));}
        catch (NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
}
