package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class Forge1192PrivateGridConstructor {
    static final String OLD="net.minecraft.world.inventory.CraftingContainer";
    static final String MODERN="net.minecraft.world.inventory.TransientCraftingContainer";
    static final String MENU="net.minecraft.world.inventory.AbstractContainerMenu";
    private static final List<String> ARGS=List.of(MENU,"int","int");
    private record Edit(int a,int b,String text) {}
    private record Site(int a,int b) {}
    private record Use(int a,int b,String method,String sourceOwner,List<String> parameters) {}
    private static final String CONTAINER="net.minecraft.world.Container";
    private static final Map<String,List<String>> SAFE=Map.of(
        "getWidth",List.of(),"getHeight",List.of(),"getContainerSize",List.of(),"isEmpty",List.of(),
        "getItem",List.of("int"),"setItem",List.of("int","net.minecraft.world.item.ItemStack"),"clearContent",List.of());
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private Forge1192PrivateGridConstructor() {}

    private static CompilationUnit parse(String source) {
        require(source.indexOf('\r')<0&&!source.contains("\\u"),"Private grid needs LF Java without Unicode escapes");
        var p=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)).parse(source);
        require(p.isSuccessful(),"Invalid reviewed private grid Java");
        return p.getResult().orElseThrow();
    }
    private static boolean isModern(String name) {
        return name.equals(MODERN)||name.equals("TransientCraftingContainer");
    }
    public static void checkDecls(String source,boolean selected) {
        if(!selected && parse(source).findAll(ClassOrInterfaceType.class).stream().anyMatch(x->isModern(x.toString())))
            throw new IllegalArgumentException("Unselected transient crafting type stays outside the private constructor scope");
    }
    public static Plan stage(String file,String source) {
        var unit=parse(source);
        var parts=unit.findAll(ClassOrInterfaceType.class).stream().filter(t->isModern(t.toString())).toList();
        require(!parts.isEmpty()&&parts.size()<=12,"Expected bounded private transient crafting constructors");
        var edits=new ArrayList<Edit>();var sites=new ArrayList<Site>();
        var uses=new ArrayList<Use>();var fields=new HashSet<String>();int line=0;
        for(var type:parts) {
            require(type.getParentNode().orElse(null) instanceof ObjectCreationExpr,
                "Transient crafting type escapes a native allocation");
            var ctor=(ObjectCreationExpr)type.getParentNode().orElseThrow();
            require(ctor.getParentNode().orElse(null) instanceof VariableDeclarator,
                "Transient crafting constructor requires a direct private field initializer");
            var v=(VariableDeclarator)ctor.getParentNode().orElseThrow();
            require(v.getParentNode().orElse(null) instanceof FieldDeclaration,
                "Transient crafting constructor requires a direct private field initializer");
            var field=(FieldDeclaration)v.getParentNode().orElseThrow();
            require(field.isPrivate()&&field.isFinal()&&!field.isStatic()&&field.getVariables().size()==1&&
                Set.of(OLD,"CraftingContainer").contains(v.getType().toString()),
                "Only private final native CraftingContainer fields are supported");
            require(ctor.getType()==type&&ctor.getScope().isEmpty()&&ctor.getAnonymousClassBody().isEmpty()&&
                ctor.getTypeArguments().isEmpty()&&ctor.getArguments().size()==3&&
                ctor.getArgument(0).isThisExpr()&&ctor.getArgument(0).asThisExpr().getTypeName().isEmpty()&&
                positive(ctor.getArgument(1))&&positive(ctor.getArgument(2)),
                "Expected native crafting constructor with this menu and two positive integer dimensions");
            int a=at(source,ctor.getBegin().orElseThrow()), b=at(source,ctor.getEnd().orElseThrow())+1;
            int x=at(source,type.getBegin().orElseThrow()),y=at(source,type.getEnd().orElseThrow())+1;
            require(isModern(source.substring(x,y))&&source.substring(a,x).matches("new\\s+"),
                "Opaque transient crafting allocation spelling");
            line=line==0?ctor.getBegin().orElseThrow().line:Math.min(line,ctor.getBegin().orElseThrow().line);
            require(fields.add(v.getNameAsString()),"Ambiguous private crafting field identity");
            sites.add(new Site(a,b)); edits.add(new Edit(x,y,OLD));
            TypeDeclaration<?> kind=enclosingType(field);
            String name=v.getNameAsString();
            for(var read:unit.findAll(NameExpr.class))if(read.getNameAsString().equals(name)){
                require(enclosingType(read)==kind,"Grid access escapes the declaring menu source type");
                uses.add(use(source,read));
            }
            for(var read:unit.findAll(FieldAccessExpr.class))if(read.getNameAsString().equals(name)){
                require(enclosingType(read)==kind,"Grid access escapes the declaring menu source type");
                require(read.getScope().isThisExpr()&&read.getScope().asThisExpr().getTypeName().isEmpty(),
                    "Grid access is not owned by this menu");
                uses.add(use(source,read));
            }
        }
        long imports=unit.getImports().stream().filter(x->x.getNameAsString().equals(MODERN)).count();
        require(imports<=1,"Ambiguous transient crafting imports");
        for(var i:unit.getImports()){
            if(!i.getNameAsString().equals(MODERN))continue;
            require(!i.isStatic()&&!i.isAsterisk(),"Unsupported transient crafting import");
            int a=at(source,i.getBegin().orElseThrow()),b=at(source,i.getEnd().orElseThrow())+1;
            require(source.substring(a,b).matches("import[ \\t]+"+java.util.regex.Pattern.quote(MODERN)+"[ \\t]*;"),
                "Opaque transient crafting import");
            if(a==0||source.charAt(a-1)=='\n')if(b<source.length()&&source.charAt(b)=='\n')b++;
            edits.add(new Edit(a,b,""));
        }
        edits.sort(Comparator.comparingInt(Edit::a));
        var target=new StringBuilder(source);
        for(int i=edits.size()-1;i>=0;i--){
            var e=edits.get(i);require(i==0||edits.get(i-1).b<=e.a,"Overlapping private grid source spans");
            target.replace(e.a,e.b,e.text);
        }
        String t=target.toString(), h=sha(source), k=sha(t);
        var src=new ArrayList<Probe>();var dst=new ArrayList<Probe>();
        for(Site s:sites){
            int a=map(edits,s.a),b=map(edits,s.b);
            src.add(Probe.constructor(file,h,s.a,source.substring(s.a,s.b),MODERN,ARGS));
            dst.add(Probe.constructor(file,k,a,t.substring(a,b),OLD,ARGS));
        }
        for(Use u:uses){
            int a=map(edits,u.a), b=map(edits,u.b);
            src.add(new Probe(file,h,u.a,u.b,source.substring(u.a,u.b),u.sourceOwner,u.method,true,false,u.parameters));
            dst.add(new Probe(file,k,a,b,t.substring(a,b),OLD,u.method,true,false,u.parameters));
        }
        return new Plan(t,line,List.copyOf(src),List.copyOf(dst));
    }
    private static TypeDeclaration<?> enclosingType(Node node){
        for(Node n=node;n!=null;n=n.getParentNode().orElse(null))
            if(n instanceof TypeDeclaration<?> type)return type;
        throw new IllegalArgumentException("Grid access has no declaring menu source type");
    }
    private static Use use(String source,Node receiver) {
        require(receiver.getParentNode().orElse(null) instanceof MethodCallExpr,
            "Private crafting grid must not escape to another operation");
        var call=(MethodCallExpr)receiver.getParentNode().orElseThrow();
        var args=SAFE.get(call.getNameAsString());
        require(call.getScope().orElse(null)==receiver&&args!=null&&args.size()==call.getArguments().size()&&
            call.getTypeArguments().isEmpty(),"Private crafting grid use is not a reviewed native method");
        int a=at(source,receiver.getBegin().orElseThrow()),b=at(source,call.getName().getEnd().orElseThrow())+1;
        String name=call.getNameAsString();
        require(source.substring(a,b).equals(receiver+"."+name),"Opaque private grid method span");
        return new Use(a,b,name,Set.of("getWidth","getHeight").contains(name)?OLD:CONTAINER,args);
    }
    private static boolean positive(Expression x){
        if(!x.isIntegerLiteralExpr())return false;
        String value=x.asIntegerLiteralExpr().getValue();
        if(!value.matches("[1-9][0-9]{0,8}"))return false;
        return Integer.parseInt(value)>0;
    }
    private static int map(List<Edit> edits,int offset) {
        int delta=0;
        for(Edit e:edits) {if(e.b>offset)break;delta+=e.text.length()-(e.b-e.a);}
        return offset+delta;
    }
    private static int at(String s,Position p) {
        int start=0;
        for(int i=1;i<p.line;i++){int e=s.indexOf('\n',start);require(e>=0,"Invalid private grid source offset");start=e+1;}
        return start+p.column-1;
    }
    private static String sha(String s){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
