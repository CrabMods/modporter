package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** A native DDD factory with arguments that do not run code before native class initialization. */
public final class Forge1192PrimitiveBlockCoordinates {
    static final String BLOCK="net.minecraft.core.BlockPos";
    private static final List<String> ARGS=List.of("double","double","double");
    private static final Set<String> NUMBERS=Set.of("byte","short","char","int","long","float","double");
    private static final Set<String> NO_INT_CONSTRUCTOR=Set.of("long","float","double");
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private record Site(int start,int selectEnd,int end,int line,String rewritten) {}
    private Forge1192PrimitiveBlockCoordinates() {}

    private static CompilationUnit parsed(String source) {
        require(source.indexOf('\r')<0&&!source.contains("\\u"),"Native coordinates need LF Java without Unicode escapes");
        var p=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)).parse(source);
        require(p.isSuccessful(),"Invalid reviewed coordinate Java");
        return p.getResult().orElseThrow();
    }
    private static boolean selected(MethodCallExpr c) {
        return c.getNameAsString().equals("containing")&&c.getArguments().size()==3&&
            c.getScope().map(Node::toString).filter(x->x.equals("BlockPos")||x.equals(BLOCK)).isPresent();
    }
    public static void checkDecls(String source,boolean targetFile) {
        var u=parsed(source);
        if(u.findAll(MethodReferenceExpr.class).stream().anyMatch(r->r.getIdentifier().equals("containing")&&
            Set.of("BlockPos",BLOCK).contains(r.getScope().toString())))
            throw new IllegalArgumentException("Coordinate factory method reference is outside the direct native call scope");
        if(!targetFile&&u.findAll(MethodCallExpr.class).stream().anyMatch(Forge1192PrimitiveBlockCoordinates::selected))
            throw new IllegalArgumentException("Unselected primitive coordinate factory");
    }
    public static Plan stage(String file,String source) {
        var calls=parsed(source).findAll(MethodCallExpr.class).stream().filter(Forge1192PrimitiveBlockCoordinates::selected).toList();
        require(!calls.isEmpty()&&calls.size()<=16,"Expected bounded direct primitive coordinate factory calls");
        var sites=new ArrayList<Site>();
        for(var c:calls) {
            require(c.getTypeArguments().isEmpty(),"Coordinate factory cannot carry Java type arguments");
            var types=c.getArguments().stream().map(Forge1192PrimitiveBlockCoordinates::type).toList();
            require(types.stream().allMatch(NUMBERS::contains),"Coordinate factory needs three primitive passive arguments");
            int a=at(source,c.getBegin().orElseThrow()), b=at(source,c.getName().getEnd().orElseThrow())+1;
            int e=at(source,c.getEnd().orElseThrow())+1;
            int first=at(source,c.getArgument(0).getBegin().orElseThrow());
            require(source.substring(a,b).equals(c.getScope().orElseThrow()+".containing") &&
                source.substring(b,first).matches("\\s*[(]\\s*"),"Opaque native coordinate factory spelling");
            boolean needsCast=types.stream().noneMatch(NO_INT_CONSTRUCTOR::contains);
            String after="new "+BLOCK+source.substring(b,first)+(needsCast?"(double) ":"")+source.substring(first,e);
            sites.add(new Site(a,b,e,c.getBegin().orElseThrow().line,after));
        }
        sites.sort(Comparator.comparingInt(Site::start)); var output=new StringBuilder(source);
        for(int i=sites.size()-1;i>=0;i--){
            Site s=sites.get(i);require(i==0||sites.get(i-1).end<=s.start,"Overlapping primitive coordinate calls");
            output.replace(s.start,s.end,s.rewritten);
        }
        String after=output.toString(), h=sha(source), t=sha(after);
        int shift=0;var a=new ArrayList<Probe>();var b=new ArrayList<Probe>();
        for(Site s:sites) {
            a.add(Probe.qualifiedStatic(file,h,s.start,source.substring(s.start,s.selectEnd),BLOCK,"containing",ARGS));
            b.add(Probe.constructor(file,t,s.start+shift,s.rewritten,BLOCK,ARGS));
            shift+=s.rewritten.length()-(s.end-s.start);
        }
        return new Plan(after,sites.get(0).line,List.copyOf(a),List.copyOf(b));
    }
    private static String type(Expression x) {
        if(x.isIntegerLiteralExpr())return "int";
        if(x.isLongLiteralExpr())return "long";
        if(x.isCharLiteralExpr())return "char";
        if(x.isDoubleLiteralExpr()){
            String literal=x.asDoubleLiteralExpr().getValue();
            return literal.endsWith("f")||literal.endsWith("F")?"float":"double";
        }
        if(x instanceof UnaryExpr u&&(u.getOperator()==UnaryExpr.Operator.MINUS||u.getOperator()==UnaryExpr.Operator.PLUS)) {
            var e=u.getExpression();
            if(e.isIntegerLiteralExpr()||e.isLongLiteralExpr()||e.isDoubleLiteralExpr())return type(e);
        }
        require(x.isNameExpr(),"Coordinate factory refuses computed, boxed, or effectful arguments");
        String var=x.asNameExpr().getNameAsString();
        MethodDeclaration boundary=x.findAncestor(MethodDeclaration.class).orElseThrow(
            ()->new IllegalArgumentException("Coordinate local has no direct method owner"));
        Node cursor=x;
        while(cursor!=boundary) {
            Node parent=cursor.getParentNode().orElseThrow();
            require(!(parent instanceof LambdaExpr)&&!(parent instanceof TypeDeclaration<?>)&&
                !(parent instanceof ObjectCreationExpr o&&o.getAnonymousClassBody().isPresent()),
                "Coordinate read crosses a deferred or local type boundary");
            if(parent instanceof ForEachStmt loop && cursor==loop.getBody()) {
                var d=decl(loop.getVariable(),var);
                if(d.isPresent())return d.get();
            }
            if(parent instanceof ForStmt loop && cursor==loop.getBody()) {
                for(var expression:loop.getInitialization()){
                    var d=decl(expression,var);if(d.isPresent())return d.get();
                }
            }
            if(parent instanceof BlockStmt b) {
                for(Statement s:b.getStatements()) {
                    if(s==cursor)break;
                    if(s instanceof ExpressionStmt e) {
                        var d=decl(e.getExpression(),var);if(d.isPresent())return d.get();
                    }
                }
            }
            cursor=parent;
        }
        return boundary.getParameters().stream().filter(p->p.getNameAsString().equals(var)&&!p.isVarArgs())
            .map(p->p.getType().toString()).findFirst().orElseThrow(()->new IllegalArgumentException("Coordinate is not a verified local primitive"));
    }
    private static Optional<String> decl(Expression expr,String name) {
        if(!(expr instanceof VariableDeclarationExpr vars))return Optional.empty();
        return vars.getVariables().stream().filter(x->x.getNameAsString().equals(name)).map(x->x.getType().toString()).findFirst();
    }
    private static int at(String source,Position p) {
        int start=0;
        for(int i=1;i<p.line;i++){int x=source.indexOf('\n',start);require(x>=0,"Invalid coordinate offsets");start=x+1;}
        return start+p.column-1;
    }
    private static String sha(String value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
