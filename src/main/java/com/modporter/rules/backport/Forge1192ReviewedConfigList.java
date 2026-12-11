package com.modporter.rules.backport;

import com.github.javaparser.*;
import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

public final class Forge1192ReviewedConfigList {
    public static final String OWNER="net.minecraftforge.common.ForgeConfigSpec$Builder";
    private static final String HELPER="modporter1192DefineListAllowEmpty";
    private static final String METHOD="""

        private static <T> net.minecraftforge.common.ForgeConfigSpec.ConfigValue<java.util.List<? extends T>>
        modporter1192DefineListAllowEmpty(net.minecraftforge.common.ForgeConfigSpec.Builder __mp1192ConfigBuilder,
                String path, java.util.List<? extends T> value, java.util.function.Predicate<Object> predicate) {
            return __mp1192ConfigBuilder.defineListAllowEmpty(java.util.List.of(path.split("\\\\.", -1)), () -> value, predicate);
        }

    """;
    private static final Set<String> STEPS=Set.of("translation","comment","push");
    private record Edit(int a,int b,String replacement){}
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy){}
    private Forge1192ReviewedConfigList(){}

    private static CompilationUnit parse(String s){
        check(!s.contains("\\u")&&s.indexOf('\r')<0,"Config list proof needs plain LF Java");
        var p=new JavaParser(new ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(s);
        check(p.isSuccessful(),"Invalid reviewed config list Java");
        return p.getResult().orElseThrow();
    }
    private static void receiver(String file,String text,CompilationUnit u,Node site,Expression expr,
                                 LinkedHashMap<String,Probe> proofs){
        if(expr.isMethodCallExpr()){
            var m=expr.asMethodCallExpr();
            var name=m.getNameAsString();
            check(STEPS.contains(name)&&m.getArguments().size()==1&&m.getArgument(0).isStringLiteralExpr(),
                "Unreviewed native config builder fluent step");
            put(proofs,method(file,text,m,List.of("java.lang.String")));
            receiver(file,text,u,site,m.getScope().orElseThrow(),proofs);
            return;
        }
        ObjectCreationExpr newBuilder;
        if(expr.isNameExpr()){
            var name=expr.asNameExpr().getNameAsString();
            var decls=u.findAll(VariableDeclarator.class).stream().filter(v->v.getNameAsString().equals(name)).toList();
            check(decls.size()==1&&u.findAll(Parameter.class).stream().noneMatch(p->p.getNameAsString().equals(name))&&
                  u.findAll(AssignExpr.class).stream().noneMatch(a->a.getTarget().isNameExpr()&&a.getTarget().asNameExpr().getNameAsString().equals(name)),
                  "Config needs a unique owned stable native builder local");
            var local=decls.get(0);
            Node enclosing=site;
            while(enclosing!=null&&!(enclosing instanceof MethodDeclaration))enclosing=enclosing.getParentNode().orElse(null);
            var declaration=local.getParentNode().orElseThrow();
            var stmt=declaration.getParentNode().orElseThrow();
            check(enclosing instanceof MethodDeclaration m&&declaration instanceof VariableDeclarationExpr&&stmt instanceof ExpressionStmt&&
                 stmt.getParentNode().orElse(null)==m.getBody().orElse(null)&&local.getBegin().orElseThrow().isBefore(site.getBegin().orElseThrow()),
                 "Config needs a closed method-local builder");
            var initial=local.getInitializer().orElseThrow();
            check(initial.isObjectCreationExpr(),"Config needs a directly constructed stock native builder");
            newBuilder=initial.asObjectCreationExpr();
        } else {
            check(expr.isObjectCreationExpr(),"Config needs a directly constructed stock native builder");
            newBuilder=expr.asObjectCreationExpr();
        }
        check(newBuilder.getArguments().isEmpty()&&newBuilder.getAnonymousClassBody().isEmpty()&&newBuilder.getScope().isEmpty(),
              "Config refuses anonymous or qualified builder construction");
        put(proofs,Probe.constructor(file,sha(text),at(text,newBuilder.getBegin().orElseThrow()),slice(text,newBuilder),OWNER,List.of()));
    }
    public static Plan stage(String file,String before){
        var u=parse(before);
        check(!before.contains(HELPER)&&u.getTypes().size()==1&&u.getType(0) instanceof ClassOrInterfaceDeclaration owner&& !owner.isInterface(),
            "Config list needs one owned class and unoccupied helper");
        var top=(ClassOrInterfaceDeclaration)u.getType(0);
        var uses=u.findAll(MethodCallExpr.class).stream().filter(m->m.getNameAsString().equals("defineListAllowEmpty")).toList();
        check(!uses.isEmpty()&&uses.size()<=32&&u.findAll(MethodReferenceExpr.class).stream().noneMatch(m->m.getIdentifier().equals("defineListAllowEmpty")),
              "Config list needs only bounded direct call sites");
        var source=new LinkedHashMap<String,Probe>();
        var mods=new ArrayList<Edit>();
        for(var site:uses){
            check(site.getArguments().size()==3&&site.getTypeArguments().isEmpty()&&site.getArgument(0).isStringLiteralExpr()&&
                site.getArgument(0).asStringLiteralExpr().asString().matches("[A-Za-z0-9_-]+(?:[.][A-Za-z0-9_-]+)*"),
                "Config list needs an exact literal dotted path");
            var scope=site.getScope().orElseThrow();
            receiver(file,before,u,site,scope,source);
            put(source,method(file,before,site,List.of("java.lang.String","java.util.List","java.util.function.Predicate")));
            int start=at(before,site.getBegin().orElseThrow()), afterName=at(before,site.getName().getEnd().orElseThrow())+1;
            check(before.charAt(afterName)=='(',"Opaque config call syntax");
            mods.add(new Edit(start,afterName+1,HELPER+"("+slice(before,scope)+", "));
        }
        int end=at(before,top.getEnd().orElseThrow());
        int insert=before.lastIndexOf('\n',end-1)+1;
        check(before.charAt(end)=='}'&&before.substring(insert,end).isBlank(),"Opaque config source closure");
        mods.add(new Edit(insert,insert,METHOD));
        mods.sort(Comparator.comparingInt(Edit::a));
        var out=new StringBuilder();int last=0;
        for(var e:mods){check(e.a>=last,"Overlapping config calls");out.append(before,last,e.a).append(e.replacement);last=e.b;}
        String target=out.append(before,last,before.length()).toString();
        var v=parse(target);var targetProof=new LinkedHashMap<String,Probe>();
        var calls=v.findAll(MethodCallExpr.class).stream().filter(m->m.getNameAsString().equals(HELPER)).toList();
        check(calls.size()==uses.size(),"Incomplete native config stage");
        for(var call:calls)receiver(file,target,v,call,call.getArgument(0),targetProof);
        var nativeCall=v.findAll(MethodCallExpr.class).stream().filter(m->m.getNameAsString().equals("defineListAllowEmpty")).toList();
        check(nativeCall.size()==1,"Expected single native legacy config delegation");
        put(targetProof,method(file,target,nativeCall.get(0),List.of("java.util.List","java.util.function.Supplier","java.util.function.Predicate")));
        return new Plan(target,uses.get(0).getBegin().orElseThrow().line,List.copyOf(source.values()),List.copyOf(targetProof.values()));
    }
    private static void put(Map<String,Probe> p,Probe x){p.putIfAbsent(x.begin()+":"+x.end(),x);}
    private static Probe method(String file,String s,MethodCallExpr m,List<String> args){
        int a=at(s,m.getBegin().orElseThrow()),b=at(s,m.getName().getEnd().orElseThrow())+1;
        return new Probe(file,sha(s),a,b,s.substring(a,b),OWNER,m.getNameAsString(),true,false,args);
    }
    private static String slice(String s,Node n){return s.substring(at(s,n.getBegin().orElseThrow()),at(s,n.getEnd().orElseThrow())+1);}
    private static int at(String s,Position p){int a=0;for(int i=1;i<p.line;i++){a=s.indexOf('\n',a)+1;check(a>0,"Invalid config source span");}return a+p.column-1;}
    private static String sha(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static void check(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}
