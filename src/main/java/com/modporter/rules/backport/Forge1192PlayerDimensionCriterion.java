package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Exact native PlayerTrigger construction with a fresh dimension-only predicate. */
public final class Forge1192PlayerDimensionCriterion {
    static final String P="net.minecraft.advancements.critereon.";
    static final String ENTITY=P+"EntityPredicate", BUILDER=ENTITY+"$Builder", COMPOSITE=ENTITY+"$Composite";
    static final String TRIGGER=P+"PlayerTrigger$TriggerInstance", LOCATION=P+"LocationPredicate";
    static final String CONTEXT=P+"ContextAwarePredicate", RL="net.minecraft.resources.ResourceLocation";
    static final String KEY="net.minecraft.resources.ResourceKey";
    private static final String WRAP=ENTITY+".Composite.wrap";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private Forge1192PlayerDimensionCriterion() {}

    private static CompilationUnit parsed(String source) {
        require(source.indexOf('\r')<0&&!source.contains("\\u"),"Dimension criterion needs LF Java without Unicode escapes");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)).parse(source);
        require(parsed.isSuccessful(),"Invalid reviewed native dimension criterion Java");
        return parsed.getResult().orElseThrow();
    }
    private static boolean wrap(MethodCallExpr c) {
        return is(c,"wrap","EntityPredicate",ENTITY);
    }
    public static List<Owner> owners(List<Artifact> cp,boolean target) {
        return List.of(ENTITY,BUILDER,TRIGGER,LOCATION,target?COMPOSITE:CONTEXT)
            .stream().map(o->new Owner(o,cp.get(0).sha256())).toList();
    }
    public static void checkDecls(String source,boolean selected) {
        var unit=parsed(source);
        if(unit.findAll(MethodReferenceExpr.class).stream().anyMatch(x->x.getIdentifier().equals("wrap")&&
            Set.of(ENTITY,"EntityPredicate").contains(x.getScope().toString())))
            throw new IllegalArgumentException("Dimension criterion leaves wrap references held");
        if(!selected&&unit.findAll(MethodCallExpr.class).stream().anyMatch(Forge1192PlayerDimensionCriterion::wrap))
            throw new IllegalArgumentException("Unselected native predicate wrapping call");
    }
    public static Plan stage(String file,String source) {
        var all=parsed(source).findAll(MethodCallExpr.class).stream().filter(Forge1192PlayerDimensionCriterion::wrap).toList();
        require(all.size()==1,"Expected one native dimension predicate wrapping call");
        var wrap=all.get(0);
        require(wrap.getParentNode().orElse(null) instanceof ObjectCreationExpr,
            "Wrapped predicate must be immediately consumed by its native PlayerTrigger constructor");
        var ctor=(ObjectCreationExpr)wrap.getParentNode().orElseThrow();
        require(ctor.getArguments().size()==2 && ctor.getArgument(1)==wrap&&ctor.getScope().isEmpty()&&
                ctor.getAnonymousClassBody().isEmpty()&&ctor.getTypeArguments().isEmpty()&&
                Set.of("PlayerTrigger.TriggerInstance",P+"PlayerTrigger.TriggerInstance","TriggerInstance")
                    .contains(ctor.getType().toString()),
            "Wrapped predicate needs the direct native PlayerTrigger constructor");
        require(wrap.getArguments().size()==1&&wrap.getTypeArguments().isEmpty(),"Expected one dimension predicate in the native wrap");
        var build=method(wrap.getArgument(0),"build",0);
        var located=method(build.getScope().orElseThrow(),"located",1);
        var factory=method(located.getScope().orElseThrow(),"entity",0);
        require(is(factory,"entity","EntityPredicate.Builder",ENTITY+".Builder"),"Unreviewed entity predicate builder owner");
        var dim=method(located.getArgument(0),"inDimension",1);
        require(is(dim,"inDimension","LocationPredicate",LOCATION),"Unreviewed location predicate owner");
        var key=dim.getArgument(0);
        require(key.isNameExpr()||(key instanceof FieldAccessExpr f&&f.getScope().isNameExpr()),
            "Dimension criterion requires an explicit named dimension key");
        int a=at(source,wrap.getBegin().orElseThrow()), b=at(source,wrap.getName().getEnd().orElseThrow())+1;
        require(source.substring(a,b).equals(wrap.getScope().orElseThrow()+".wrap"),"Opaque native predicate wrap spelling");
        String target=source.substring(0,a)+WRAP+source.substring(b);
        String h=sha(source), t=sha(target);int shift=WRAP.length()-(b-a);
        var s=new ArrayList<Probe>();var d=new ArrayList<Probe>();
        int first=at(source,ctor.getBegin().orElseThrow()), end=at(source,ctor.getEnd().orElseThrow())+1;
        s.add(Probe.constructor(file,h,first,source.substring(first,end),TRIGGER,List.of(RL,CONTEXT)));
        d.add(Probe.constructor(file,t,first,target.substring(first,end+shift),TRIGGER,List.of(RL,ENTITY+".Composite")));
        s.add(Probe.qualifiedStatic(file,h,a,source.substring(a,b),ENTITY,"wrap",List.of(ENTITY)));
        d.add(Probe.qualifiedStatic(file,t,a,WRAP,COMPOSITE,"wrap",List.of(ENTITY)));
        both(s,d,file,h,t,source,target,shift,build,BUILDER,false,List.of());
        both(s,d,file,h,t,source,target,shift,located,BUILDER,false,List.of(LOCATION));
        both(s,d,file,h,t,source,target,shift,factory,BUILDER,true,List.of());
        both(s,d,file,h,t,source,target,shift,dim,LOCATION,true,List.of(KEY));
        return new Plan(target,wrap.getBegin().orElseThrow().line,List.copyOf(s),List.copyOf(d));
    }
    private static void both(List<Probe> old,List<Probe> next,String file,String a,String b,String src,String dst,
        int shift,MethodCallExpr call,String owner,boolean qual,List<String> args) {
        int x=at(src,call.getBegin().orElseThrow()), y=at(src,call.getName().getEnd().orElseThrow())+1;
        String name=call.getNameAsString(), text=src.substring(x,y), projected=dst.substring(x+shift,y+shift);
        require(text.equals(projected),"Unexpected staged predicate source span");
        if(qual) {
            old.add(Probe.qualifiedStatic(file,a,x,text,owner,name,args));
            next.add(Probe.qualifiedStatic(file,b,x+shift,projected,owner,name,args));
        }else{
            old.add(new Probe(file,a,x,y,text,owner,name,true,false,args));
            next.add(new Probe(file,b,x+shift,y+shift,projected,owner,name,true,false,args));
        }
    }
    private static MethodCallExpr method(Expression expression,String name,int arity) {
        require(expression instanceof MethodCallExpr,"Unreviewed open entity predicate expression");
        var m=(MethodCallExpr)expression;
        require(m.getNameAsString().equals(name)&&m.getArguments().size()==arity&&m.getTypeArguments().isEmpty(),
            "Unreviewed entity predicate builder shape");
        return m;
    }
    private static boolean is(MethodCallExpr call,String name,String simple,String full) {
        return call.getNameAsString().equals(name)&&call.getScope().map(Node::toString)
            .filter(x->x.equals(simple)||x.equals(full)).isPresent();
    }
    private static int at(String source,Position p){
        int start=0;for(int i=1;i<p.line;i++){int x=source.indexOf('\n',start);require(x>=0,"Invalid criterion offsets");start=x+1;}
        return start+p.column-1;
    }
    private static String sha(String text){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
