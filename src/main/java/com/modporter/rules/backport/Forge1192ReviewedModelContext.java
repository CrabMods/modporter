package com.modporter.rules.backport;

import com.github.javaparser.*;
import com.github.javaparser.ast.*;
import com.github.javaparser.ast.expr.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

public final class Forge1192ReviewedModelContext {
    public static final String SOURCE="net.minecraft.world.item.ItemDisplayContext";
    public static final String TARGET="net.minecraft.client.renderer.block.model.ItemTransforms$TransformType";
    private static final String TARGET_SELECTOR=TARGET.replace('$','.');
    public static final String MODEL="net.minecraftforge.client.model.generators.ModelBuilder";
    public static final String ITEM="net.minecraftforge.client.model.generators.ItemModelBuilder";
    public static final String TRANSFORMS=MODEL+"$TransformsBuilder";
    public static final String VEC=TRANSFORMS+"$TransformVecBuilder";
    private static final String RESOURCE="net.minecraft.resources.ResourceLocation";
    private static final String FILES="net.minecraftforge.common.data.ExistingFileHelper";
    private static final Set<String> ROLES=Set.of("THIRD_PERSON_LEFT_HAND","THIRD_PERSON_RIGHT_HAND",
        "FIRST_PERSON_LEFT_HAND","FIRST_PERSON_RIGHT_HAND","GROUND","GUI","FIXED","HEAD","NONE");
    private record Edit(int a,int b,String replacement){}
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy){}
    private Forge1192ReviewedModelContext(){}

    private static CompilationUnit parse(String s){
        check(!s.contains("\\u")&&s.indexOf('\r')<0,"Model context requires plain LF Java");
        var p=new JavaParser(new ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(s);
        check(p.isSuccessful(),"Invalid reviewed model context source");
        return p.getResult().orElseThrow();
    }
    private static void validate(String file,String text,MethodCallExpr node,boolean legacy,
                                 LinkedHashMap<String,Probe> proofs){
        var receiver=node.getScope().orElseThrow();
        if(node.getNameAsString().equals("transforms")){
            check(node.getArguments().isEmpty()&&receiver.isObjectCreationExpr(),"Model context needs a fresh owned native item builder");
            var c=receiver.asObjectCreationExpr();
            check(c.getScope().isEmpty()&&c.getAnonymousClassBody().isEmpty()&&c.getArguments().size()==2,
                "Model context refuses anonymous or qualified construction");
            var spelling=source(text,c);
            put(proofs,Probe.constructor(file,sha(text),at(text,c.getBegin().orElseThrow()),spelling,ITEM,List.of(RESOURCE,FILES)));
            put(proofs,method(file,text,node,MODEL,List.of()));
            return;
        }
        check(receiver.isMethodCallExpr(),"Model context builder alias or escape");
        var prior=receiver.asMethodCallExpr();
        var name=node.getNameAsString();
        if(name.equals("transform")){
            check(node.getArguments().size()==1&&node.getArgument(0).isFieldAccessExpr()&&
                Set.of("transforms","end").contains(prior.getNameAsString()),"Unreviewed direct model transform selection");
            var enumCall=node.getArgument(0).asFieldAccessExpr();
            var role=enumCall.getNameAsString();
            check(ROLES.contains(role),"Unreviewed native model display role");
            var expected=legacy?Set.of(TARGET_SELECTOR):Set.of("ItemDisplayContext",SOURCE);
            check(expected.contains(enumCall.getScope().toString()),"Unreviewed native model enum qualifier");
            put(proofs,Probe.qualifiedNativeEnumConstant(file,sha(text),at(text,enumCall.getBegin().orElseThrow()),
                source(text,enumCall),legacy?TARGET:SOURCE,role));
            put(proofs,method(file,text,node,TRANSFORMS,List.of(legacy?TARGET_SELECTOR:SOURCE)));
        } else if(name.equals("end")){
            check(node.getArguments().isEmpty()&&Set.of("transform","rotation","translation","scale").contains(prior.getNameAsString()),
                "Unreviewed model transform chain end");
            put(proofs,method(file,text,node,VEC,List.of()));
        } else {
            check(Set.of("rotation","translation","scale").contains(name)&&
                Set.of("transform","rotation","translation","scale").contains(prior.getNameAsString())&&
                (node.getArguments().size()==3||name.equals("scale")&&node.getArguments().size()==1)&&
                node.getArguments().stream().allMatch(Forge1192ReviewedModelContext::numeric),
                "Unreviewed model vector arguments");
            put(proofs,method(file,text,node,VEC,Collections.nCopies(node.getArguments().size(),"float")));
        }
        validate(file,text,prior,legacy,proofs);
    }
    private static boolean numeric(Expression e){
        if(e.isUnaryExpr()){
            var u=e.asUnaryExpr();
            return Set.of(UnaryExpr.Operator.MINUS,UnaryExpr.Operator.PLUS).contains(u.getOperator())&&numeric(u.getExpression());
        }
        return e.isDoubleLiteralExpr()||e.isIntegerLiteralExpr();
    }
    private static List<FieldAccessExpr> sites(CompilationUnit u,boolean legacy){
        return u.findAll(FieldAccessExpr.class).stream().filter(f->(legacy?Set.of(TARGET_SELECTOR):
            Set.of("ItemDisplayContext",SOURCE)).contains(f.getScope().toString())).toList();
    }
    private static List<Probe> proveSites(String file,String text,CompilationUnit u,boolean legacy){
        var roles=sites(u,legacy);
        check(!roles.isEmpty()&&roles.size()<=64,"Expected a bounded stock model display context set");
        var proofs=new LinkedHashMap<String,Probe>();
        for(var f:roles){
            var parent=f.getParentNode().orElseThrow();
            check(parent instanceof MethodCallExpr m&&m.getNameAsString().equals("transform")&&m.getArguments().size()==1&&
                m.getArgument(0)==f,"Model display context escapes native datagen transform");
            var end=(MethodCallExpr)parent;
            while(!end.getNameAsString().equals("end") && end.getParentNode().orElse(null) instanceof MethodCallExpr m &&
                    m.getScope().orElse(null)==end && Set.of("rotation","translation","scale","end").contains(m.getNameAsString())) {
                end=m;
            }
            check(end.getNameAsString().equals("end"),"Expected the native per-display transform end");
            validate(file,text,end,legacy,proofs);
        }
        return List.copyOf(proofs.values());
    }
    public static Plan stage(String file,String before){
        var u=parse(before);
        var original=proveSites(file,before,u,false);
        var mods=new ArrayList<Edit>();
        for(var site:sites(u,false)){
            int a=at(before,site.getBegin().orElseThrow()), b=at(before,site.getEnd().orElseThrow())+1;
            mods.add(new Edit(a,b,TARGET_SELECTOR+"."+site.getNameAsString()));
        }
        for(var item:u.getImports()){
            if(item.getNameAsString().equals(SOURCE)){
                check(!item.isAsterisk()&&!item.isStatic(),"Unsupported model context import");
                int a=at(before,item.getBegin().orElseThrow()),b=at(before,item.getEnd().orElseThrow())+1;
                check(before.substring(a,b).equals("import "+SOURCE+";"),"Unsupported source import statement");
                mods.add(new Edit(a,b<before.length()&&before.charAt(b)=='\n'?b+1:b,""));
            }
        }
        mods.sort(Comparator.comparingInt(Edit::a));
        var out=new StringBuilder();int old=0;
        for(var e:mods){
            check(e.a>=old,"Overlapping stock model context source");
            out.append(before,old,e.a).append(e.replacement);old=e.b;
        }
        String target=out.append(before,old,before.length()).toString();
        var targetProof=proveSites(file,target,parse(target),true);
        return new Plan(target,sites(u,false).get(0).getBegin().orElseThrow().line,original,targetProof);
    }
    private static void put(Map<String,Probe> p,Probe probe){p.putIfAbsent(probe.begin()+":"+probe.end(),probe);}
    private static Probe method(String file,String s,MethodCallExpr m,String owner,List<String> args){
        int a=at(s,m.getBegin().orElseThrow()),b=at(s,m.getName().getEnd().orElseThrow())+1;
        return new Probe(file,sha(s),a,b,s.substring(a,b),owner,m.getNameAsString(),true,false,args);
    }
    private static String source(String s,Node n){return s.substring(at(s,n.getBegin().orElseThrow()),at(s,n.getEnd().orElseThrow())+1);}
    private static int at(String s,Position p){int a=0;for(int i=1;i<p.line;i++){a=s.indexOf('\n',a)+1;check(a>0,"Invalid model source span");}return a+p.column-1;}
    private static String sha(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static void check(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}
