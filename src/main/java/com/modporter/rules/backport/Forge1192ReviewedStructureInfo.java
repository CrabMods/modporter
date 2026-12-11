package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

public final class Forge1192ReviewedStructureInfo {
    public static final String OWNER = "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate$StructureBlockInfo";
    private static final String SOURCE_OWNER = OWNER.replace('$','.');
    public static final Map<String,String> COMPONENT_TYPES = Map.of("pos","net.minecraft.core.BlockPos",
        "state","net.minecraft.world.level.block.state.BlockState","nbt","net.minecraft.nbt.CompoundTag");
    private static final List<String> CONSTRUCTOR = List.of(COMPONENT_TYPES.get("pos"),COMPONENT_TYPES.get("state"),COMPONENT_TYPES.get("nbt"));
    private record Deletion(int start,int end) {}
    private record Scan(List<Probe> probes,List<Deletion> deletions,int firstLine) {}
    public record Plan(String source,int firstLine,List<Probe> modern,List<Probe> target) {}
    private Forge1192ReviewedStructureInfo() {}

    private static boolean isInfo(ObjectCreationExpr c) {
        var name=c.getType().getNameWithScope();
        return name.equals("StructureBlockInfo")||name.equals("StructureTemplate.StructureBlockInfo")||name.equals(SOURCE_OWNER);
    }
    private static CompilationUnit parse(String text) {
        require(text.indexOf('\r')<0&&!text.contains("\\u"),"Invalid structure carrier source spelling");
        var parsed=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)).parse(text);
        require(parsed.isSuccessful(),"Invalid structure carrier Java source");
        return parsed.getResult().orElseThrow();
    }
    public static void checkUnselected(String text) {
        require(parse(text).findAll(ObjectCreationExpr.class).stream().noneMatch(Forge1192ReviewedStructureInfo::isInfo),
            "Unselected structure carrier allocation");
    }
    public static Plan stage(String file,String input) {
        var a=scan(file,input,true);
        var output=new StringBuilder(input);
        int limit=input.length();
        for(var e:a.deletions.stream().sorted(Comparator.comparingInt(Deletion::start).reversed()).toList()){
            require(e.end<=limit,"Overlapping structure carrier reads");
            output.delete(e.start,e.end);
            limit=e.start;
        }
        var projected=output.toString();
        var b=scan(file,projected,false);
        require(a.probes.size()==b.probes.size(),"Incomplete projected structure carrier read scope");
        return new Plan(projected,a.firstLine,a.probes,b.probes);
    }
    private static Scan scan(String file,String text,boolean modern) {
        var unit=parse(text);
        var nativeNews=unit.findAll(ObjectCreationExpr.class).stream().filter(Forge1192ReviewedStructureInfo::isInfo).toList();
        require(!nativeNews.isEmpty()&&nativeNews.size()<=16,"Expected a bounded native structure carrier scope");
        var probes=new ArrayList<Probe>();
        var deletions=new ArrayList<Deletion>();
        String digest=sha(text);
        for(var ctor:nativeNews){
            require(ctor.getArguments().size()==3&&ctor.getScope().isEmpty()&&ctor.getAnonymousClassBody().isEmpty() &&
                ctor.getTypeArguments().isEmpty()&&ctor.getType().getTypeArguments().isEmpty(),"Unexpected native structure carrier allocation");
            require(ctor.getParentNode().orElse(null) instanceof VariableDeclarator,"Structure carrier must be a fresh final method local");
            var v=(VariableDeclarator)ctor.getParentNode().orElseThrow();
            require(v.getParentNode().orElse(null) instanceof VariableDeclarationExpr d && d.isFinal() &&
                d.getVariables().size()==1 && d.getParentNode().orElse(null) instanceof ExpressionStmt,
                "Structure carrier must be a fresh final method local");
            var stmt=v.getParentNode().orElseThrow().getParentNode().orElseThrow();
            Node methodNode=stmt.getParentNode().orElseThrow();
            methodNode=methodNode.getParentNode().orElseThrow();
            require(methodNode instanceof MethodDeclaration, "Structure carrier must be declared in an owning method");
            var method=(MethodDeclaration)methodNode;
            require(method.getBody().orElseThrow()==stmt.getParentNode().orElse(null),"Structure carrier must be declared in the owning method's root body");
            String receiver=v.getNameAsString();
            require(method.findAll(VariableDeclarator.class).stream().filter(x->x.getNameAsString().equals(receiver)).count()==1
                && method.findAll(Parameter.class).stream().noneMatch(x->x.getNameAsString().equals(receiver)),
                "Potentially shadowed structure carrier receiver");
            int a=start(text,ctor);
            probes.add(Probe.constructor(file,digest,a,text.substring(a,end(text,ctor)),OWNER,CONSTRUCTOR));
            var uses=method.findAll(NameExpr.class).stream().filter(n->n.getNameAsString().equals(receiver)).toList();
            require(!uses.isEmpty()&&uses.size()<=64,"Expected bounded structure carrier reads");
            for(var n:uses) {
                require(start(text,n)>end(text,stmt),"Structure carrier read before initialization");
                Node parent=n.getParentNode().orElseThrow();
                String name; int b;
                if(modern) {
                    require(parent instanceof MethodCallExpr m && m.getScope().orElse(null)==n
                        && m.getArguments().isEmpty()&&m.getTypeArguments().isEmpty(),"Structure carrier escapes or uses record behavior");
                    var m=(MethodCallExpr)parent;
                    name=m.getNameAsString(); b=end(text,m.getName());
                    require(text.substring(b,end(text,m)).equals("()"),"Opaque component-call token");
                    deletions.add(new Deletion(b,b+2));
                } else {
                    require(parent instanceof FieldAccessExpr f && f.getScope()==n,"Structure carrier escapes or uses record behavior");
                    var f=(FieldAccessExpr)parent;
                    name=f.getNameAsString(); b=end(text,f.getName());
                }
                require(COMPONENT_TYPES.containsKey(name),"Only exact position/state/NBT reads are supported");
                a=start(text,n);
                probes.add(new Probe(file,digest,a,b,text.substring(a,b),OWNER,name,modern,false,List.of()));
            }
        }
        return new Scan(List.copyOf(probes),List.copyOf(deletions),nativeNews.get(0).getBegin().orElseThrow().line);
    }
    private static int start(String s,Node n){return at(s,n.getBegin().orElseThrow());}
    private static int end(String s,Node n){return at(s,n.getEnd().orElseThrow())+1;}
    private static int at(String s,Position p){int a=0;for(int i=1;i<p.line;i++){a=s.indexOf('\n',a)+1;require(a>0,"Invalid structure carrier source span");}return a+p.column-1;}
    private static String sha(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}
