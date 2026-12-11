package com.modporter.rules.backport;

import com.github.javaparser.*;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public final class Forge1192ArmorMaterialFieldCodec {
    public static final String ARMOR="net.minecraft.world.item.ArmorMaterials";
    public static final String EXTRA="net.minecraft.util.ExtraCodecs";
    public static final String CODEC="com.mojang.serialization.Codec";
    public static final String MAP="com.mojang.serialization.MapCodec";
    public static final String RECORD="com.mojang.serialization.codecs.RecordCodecBuilder";
    private static final String HELPER="modporter1192ArmorMaterialCodec";
    private static final String METHOD="""

        private static com.mojang.serialization.Codec<net.minecraft.world.item.ArmorMaterials> modporter1192ArmorMaterialCodec() {
            final var values = net.minecraft.world.item.ArmorMaterials.values();
            return net.minecraft.util.ExtraCodecs.orCompressed(net.minecraft.util.ExtraCodecs.stringResolverCodec(material -> material.getName(), name -> {
                for (var material : values) if (material.getName().equals(name)) return material;
                return null;
            }), net.minecraft.util.ExtraCodecs.idResolverCodec(net.minecraft.world.item.ArmorMaterials::ordinal,
                ordinal -> ordinal >= 0 && ordinal < values.length ? values[ordinal] : null, -1));
        }

    """;
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private record Use(FieldAccessExpr field,MethodCallExpr fieldOf,MethodCallExpr getter,MethodCallExpr create) {}
    private Forge1192ArmorMaterialFieldCodec() {}

    private static CompilationUnit parse(String text) {
        demand(!text.contains("\\u")&&text.indexOf('\r')<0,"Armor codec needs LF Java without Unicode escapes");
        var p=new JavaParser(new ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(text);
        demand(p.isSuccessful(),"Invalid reviewed armor codec Java");
        return p.getResult().orElseThrow();
    }
    private static boolean nativeField(FieldAccessExpr f) {
        return f.getNameAsString().equals("CODEC") && Set.of("ArmorMaterials",ARMOR).contains(f.getScope().toString());
    }
    public static void checkOther(String text) {
        demand(parse(text).findAll(FieldAccessExpr.class).stream().noneMatch(Forge1192ArmorMaterialFieldCodec::nativeField),
            "Unselected ArmorMaterials.CODEC use");
    }
    private static MethodCallExpr useAs(Node n,String wanted){
        Node p=n.getParentNode().orElseThrow();
        demand(p instanceof MethodCallExpr m && m.getNameAsString().equals(wanted) && m.getScope().orElse(null)==n,
            "Armor material codec requires direct native "+wanted+" consumption");
        return (MethodCallExpr)p;
    }
    private static MethodCallExpr record(MethodCallExpr getter,ClassOrInterfaceDeclaration owner){
        Node ancestor=getter.getParentNode().orElse(null);
        while(ancestor!=null && !(ancestor instanceof LambdaExpr)) ancestor=ancestor.getParentNode().orElse(null);
        demand(ancestor instanceof LambdaExpr,"Armor material field needs one enclosing initialization lambda");
        var lambda=(LambdaExpr)ancestor;
        Node invocation=lambda.getParentNode().orElseThrow();
        demand(invocation instanceof MethodCallExpr m && m.getNameAsString().equals("create") &&
            m.getArguments().size()==1 && m.getArgument(0)==lambda &&
            m.getScope().map(Node::toString).filter(x->Set.of("RecordCodecBuilder",RECORD).contains(x)).isPresent(),
            "Armor material field must remain in a native RecordCodecBuilder initializer");
        var factory=(MethodCallExpr)invocation;
        demand(factory.getParentNode().orElse(null) instanceof VariableDeclarator var &&
            var.getInitializer().orElse(null)==factory && var.getParentNode().orElse(null) instanceof FieldDeclaration f &&
            f.isStatic() && f.isFinal() && f.getParentNode().orElse(null)==owner,
            "Only ordinary single-evaluation static codec initialization is reviewed");
        return factory;
    }
    private static Use shape(FieldAccessExpr f,ClassOrInterfaceDeclaration owner) {
        var fieldOf=useAs(f,"fieldOf");
        demand(fieldOf.getArguments().size()==1 && fieldOf.getArgument(0).isStringLiteralExpr(),
            "Armor material field needs an exact literal name");
        var getter=useAs(fieldOf,"forGetter");
        demand(getter.getArguments().size()==1 && getter.getArgument(0).isLambdaExpr(),
            "Armor material field needs an immediate RecordCodecBuilder getter lambda");
        return new Use(f,fieldOf,getter,record(getter,owner));
    }
    public static Plan stage(String file,String before) {
        var u=parse(before);
        demand(!before.contains(HELPER) && u.getTypes().size()==1 && u.getType(0) instanceof ClassOrInterfaceDeclaration c &&
            !c.isInterface(),"Armor codec needs one owned class and unoccupied generated name");
        var owner=(ClassOrInterfaceDeclaration)u.getType(0);
        var fields=u.findAll(FieldAccessExpr.class).stream().filter(Forge1192ArmorMaterialFieldCodec::nativeField).toList();
        demand(fields.size()==1,"Exactly one witnessed ArmorMaterials.CODEC access is allowed");
        var use=shape(fields.get(0),owner);
        int f0=at(before,use.field.getBegin().orElseThrow()), f1=at(before,use.field.getEnd().orElseThrow())+1;
        int end=at(before,owner.getEnd().orElseThrow());
        int insert=before.lastIndexOf('\n',end-1)+1;
        demand(end>f1 && before.charAt(end)=='}' && before.substring(insert,end).isBlank() &&
            before.substring(f0,f1).equals(use.field.toString()), "Opaque armor codec lexical boundary");
        String stage=before.substring(0,f0)+HELPER+"()"+before.substring(f1,insert)+METHOD+before.substring(insert);
        var a=new ArrayList<Probe>(); var b=new ArrayList<Probe>();
        a.add(Probe.qualifiedStaticField(file,sha(before),f0,use.field.toString(),ARMOR,"CODEC"));
        codecProbes(a,file,before,use.fieldOf,use.getter,use.create);
        var v=parse(stage); var edited=v.getType(0).asClassOrInterfaceDeclaration();
        var helper=edited.getMethodsByName(HELPER).stream().findFirst().orElseThrow();
        var call=v.findAll(MethodCallExpr.class).stream().filter(x->x.getNameAsString().equals(HELPER)).findFirst().orElseThrow();
        var outField=useAs(call,"fieldOf");var outGetter=useAs(outField,"forGetter");
        codecProbes(b,file,stage,outField,outGetter,record(outGetter,edited));
        for(var m:helper.findAll(MethodCallExpr.class)){
            var arguments=switch(m.getNameAsString()){
                case "orCompressed" -> List.of(CODEC,CODEC);
                case "stringResolverCodec" -> List.of("java.util.function.Function","java.util.function.Function");
                case "idResolverCodec" -> List.of("java.util.function.ToIntFunction","java.util.function.IntFunction","int");
                default -> List.<String>of();
            };
            if(!arguments.isEmpty())b.add(select(file,stage,m,EXTRA,arguments,true));
            else if(m.getNameAsString().equals("getName"))b.add(select(file,stage,m,ARMOR,List.of(),false));
        }
        demand(b.size()==8,"Incomplete native target armor codec plan");
        return new Plan(stage,use.field.getBegin().orElseThrow().line,List.copyOf(a),List.copyOf(b));
    }
    private static void codecProbes(List<Probe> probes,String file,String text,MethodCallExpr a,MethodCallExpr b,MethodCallExpr c){
        probes.add(select(file,text,a,CODEC,List.of("java.lang.String"),false));
        probes.add(select(file,text,b,MAP,List.of("java.util.function.Function"),false));
        probes.add(select(file,text,c,RECORD,List.of("java.util.function.Function"),true));
    }
    private static Probe select(String file,String text,MethodCallExpr c,String owner,List<String> args,boolean stat){
        int a=at(text,c.getBegin().orElseThrow()), b=at(text,c.getName().getEnd().orElseThrow())+1;
        return new Probe(file,sha(text),a,b,text.substring(a,b),owner,c.getNameAsString(),true,stat,args,stat);
    }
    private static int at(String text,Position p){
        int q=0;for(int i=1;i<p.line;i++){q=text.indexOf('\n',q)+1;demand(q>0,"Invalid armor codec offsets");}return q+p.column-1;
    }
    private static String sha(String text){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void demand(boolean condition,String reason){if(!condition)throw new IllegalArgumentException(reason);}
}
