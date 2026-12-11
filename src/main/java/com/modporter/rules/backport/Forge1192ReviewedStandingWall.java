package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

public final class Forge1192ReviewedStandingWall {
    public static final String ITEM = "net.minecraft.world.item.StandingAndWallBlockItem";
    public static final String DIRECTION = "net.minecraft.core.Direction";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String PROPS = "net.minecraft.world.item.Item.Properties";
    private static final String HELPER = "__mpStandingDirection1192";
    private static final String IMPLEMENTATION = """
            private static net.minecraft.world.item.Item.Properties __mpStandingDirection1192(
                    net.minecraft.world.item.Item.Properties properties,
                    net.minecraft.core.Direction originalDirection) {
                return properties;
            }
        """;
    private record Edit(int start,int end,String replacement) {}
    public record Plan(String source,int firstLine,List<Probe> modern,List<Probe> target) {}
    private Forge1192ReviewedStandingWall() {}

    private static CompilationUnit parse(String source) {
        require(source.indexOf('\r')<0 && !source.contains("\\u"),"Invalid standing/wall source spelling");
        var p=new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(source);
        require(p.isSuccessful(),"Invalid standing/wall Java source");
        return p.getResult().orElseThrow();
    }
    private static boolean item(String n) {return n.equals(ITEM)||n.equals("StandingAndWallBlockItem");}
    private static List<ObjectCreationExpr> allocations(CompilationUnit u) {
        return u.findAll(ObjectCreationExpr.class).stream().filter(n->item(n.getType().getNameWithScope())).toList();
    }
    private static void rejectSubclass(CompilationUnit u) {
        require(u.findAll(ClassOrInterfaceDeclaration.class).stream().noneMatch(c->
            c.getExtendedTypes().stream().anyMatch(t->item(t.getNameWithScope()))),
            "Standing/wall subclasses can override the modern placement helper");
    }
    public static void checkUnselected(String text) {
        var u=parse(text);
        rejectSubclass(u);
        require(!text.contains(HELPER) && allocations(u).isEmpty(),"Unselected standing/wall allocation or helper collision");
    }
    public static Plan stage(String file,String text) {
        var u=parse(text);
        rejectSubclass(u);
        require(!text.contains(HELPER) && u.getTypes().size()==1 &&
            u.getType(0) instanceof ClassOrInterfaceDeclaration c && !c.isInterface() &&
            u.getPackageDeclaration().isPresent(),"Standing/wall requires one owned class and an unoccupied private helper");
        var old=allocations(u);
        require(!old.isEmpty()&&old.size()<=16,"Expected bounded fresh standing/wall item constructions");
        var source=new ArrayList<Probe>();
        var edits=new ArrayList<Edit>();
        for (var call:old) {
            for (Node parent=call.getParentNode().orElse(null); parent!=null && parent!=u.getType(0); parent=parent.getParentNode().orElse(null))
                require(!(parent instanceof TypeDeclaration<?>) &&
                    (!(parent instanceof ObjectCreationExpr o) || o.getAnonymousClassBody().isEmpty()),
                    "Standing/wall argument helper cannot cross a nested class owner");
            require(call.getAnonymousClassBody().isEmpty() && call.getScope().isEmpty() &&
                call.getTypeArguments().isEmpty() && call.getType().getTypeArguments().isEmpty()
                && call.getArguments().size()==4,"Open standing/wall item construction");
            var dir=call.getArgument(3);
            require(dir instanceof FieldAccessExpr f && f.getNameAsString().equals("DOWN"),
                "Only the exact native Direction.DOWN placement role is supported");
            source.add(ctor(file,text,call,true));
            source.add(direction(file,text,dir));
            int a=start(text,call.getArgument(2)), b=end(text,dir);
            edits.add(new Edit(a,b,HELPER+"("+text.substring(a,b)+")"));
        }
        int end=end(text,u.getType(0))-1;
        int line=text.lastIndexOf('\n',end-1)+1;
        require(text.charAt(end)=='}' && text.substring(line,end).isBlank(),"Cannot safely insert standing/wall helper");
        edits.add(new Edit(line,line,IMPLEMENTATION));
        edits.sort(Comparator.comparingInt(Edit::start));
        var output=new StringBuilder(); int last=0;
        for(var e:edits) {
            require(e.start>=last,"Nested or overlapping standing/wall arguments");
            output.append(text,last,e.start).append(e.replacement);
            last=e.end;
        }
        String projected=output.append(text,last,text.length()).toString();
        var rerun=allocations(parse(projected));
        require(rerun.size()==old.size(),"Incomplete target standing/wall constructors");
        var target=new ArrayList<Probe>();
        for(var call:rerun) {
            require(call.getArguments().size()==3&&call.getArgument(2) instanceof MethodCallExpr,
                "Incomplete target standing/wall argument order");
            var helper=(MethodCallExpr)call.getArgument(2);
            require(helper.getNameAsString().equals(HELPER)&&helper.getArguments().size()==2,
                "Expected exact argument-evaluation helper");
            target.add(ctor(file,projected,call,false));
            target.add(direction(file,projected,helper.getArgument(1)));
        }
        return new Plan(projected,old.get(0).getBegin().orElseThrow().line,List.copyOf(source),List.copyOf(target));
    }
    private static Probe ctor(String file,String s,ObjectCreationExpr n,boolean modern) {
        int a=start(s,n);
        return Probe.constructor(file,sha(s),a,s.substring(a,end(s,n)),ITEM,
            modern?List.of(BLOCK,BLOCK,PROPS,DIRECTION):List.of(BLOCK,BLOCK,PROPS));
    }
    private static Probe direction(String file,String s,Node n) {
        int a=start(s,n);
        return Probe.qualifiedNativeEnumConstant(file,sha(s),a,s.substring(a,end(s,n)),DIRECTION,"DOWN");
    }
    private static int start(String s,Node n){return at(s,n.getBegin().orElseThrow());}
    private static int end(String s,Node n){return at(s,n.getEnd().orElseThrow())+1;}
    private static int at(String s,Position p){int a=0;for(int i=1;i<p.line;i++){a=s.indexOf('\n',a)+1;require(a>0,"Invalid placement source span");}return a+p.column-1;}
    private static String sha(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}
