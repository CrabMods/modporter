package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class Forge1192GuardedBlockPosition {
    static final String BLOCK="net.minecraft.core.BlockPos";
    static final String POSITION="net.minecraft.core.Position";
    public record Plan(String target,int firstLine,List<Probe> original,List<Probe> legacy) {}
    private record Site(int start,int selectEnd,int end,int line,String rewritten) {}
    private Forge1192GuardedBlockPosition() {}
    private static CompilationUnit parsed(String source) {
        if(source.indexOf('\r')>=0||source.contains("\\u"))
            throw new IllegalArgumentException("Guarded Position needs LF Java without Unicode escapes");
        var p=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)).parse(source);
        if(!p.isSuccessful())throw new IllegalArgumentException("Invalid reviewed guarded Position Java");
        return p.getResult().orElseThrow();
    }
    private static boolean recognized(MethodCallExpr call) {
        return call.getNameAsString().equals("containing")&&
            call.getScope().map(Node::toString).filter(x->x.equals("BlockPos")||x.equals(BLOCK)).isPresent() &&
            call.getArguments().size()==1;
    }
    public static void checkDecls(String source,boolean selected) {
        var u=parsed(source);
        if(u.findAll(MethodReferenceExpr.class).stream().anyMatch(r->r.getIdentifier().equals("containing")&&
            Set.of("BlockPos",BLOCK).contains(r.getScope().toString())))
            throw new IllegalArgumentException("Position factory method reference is outside the reviewed direct call scope");
        if(!selected && u.findAll(MethodCallExpr.class).stream().anyMatch(Forge1192GuardedBlockPosition::recognized))
            throw new IllegalArgumentException("Unselected Position factory call");
    }
    public static Plan stage(String file,String source) {
        var calls=parsed(source).findAll(MethodCallExpr.class).stream().filter(Forge1192GuardedBlockPosition::recognized).toList();
        require(!calls.isEmpty()&&calls.size()<=16,"Expected bounded direct Position factory calls");
        var sites=new ArrayList<Site>();
        for(var call:calls) {
            var arg=call.getArgument(0);
            require(arg.isNameExpr()&&!call.getTypeArguments().isPresent(),"Position factory needs one local argument");
            String name=arg.asNameExpr().getNameAsString(), type=guardedLocal(arg,name);
            int a=at(source,call.getBegin().orElseThrow());
            int b=at(source,call.getName().getEnd().orElseThrow())+1;
            int e=at(source,call.getEnd().orElseThrow())+1;
            String q=call.getScope().orElseThrow().toString();
            require(source.substring(a,e).equals(q+".containing("+name+")"),"Opaque Position factory call spelling");
            var cast=Set.of(POSITION,"Position").contains(type)?"":"("+POSITION+") ";
            sites.add(new Site(a,b,e,call.getBegin().orElseThrow().line,"new "+BLOCK+"("+cast+name+")"));
        }
        sites.sort(Comparator.comparingInt(Site::start));
        var newSource=new StringBuilder(source);
        for(int i=sites.size()-1;i>=0;i--) {
            var s=sites.get(i);
            require(i==0||sites.get(i-1).end<=s.start,"Overlapping Position factory calls");
            newSource.replace(s.start,s.end,s.rewritten);
        }
        String after=newSource.toString(), a=sha(source), b=sha(after);
        var src=new ArrayList<Probe>();var dst=new ArrayList<Probe>();int shift=0;
        for(var s:sites) {
            src.add(Probe.qualifiedStatic(file,a,s.start,source.substring(s.start,s.selectEnd),BLOCK,"containing",List.of(POSITION)));
            dst.add(Probe.constructor(file,b,s.start+shift,s.rewritten,BLOCK,List.of(POSITION)));
            shift+=s.rewritten.length()-(s.end-s.start);
        }
        return new Plan(after,sites.get(0).line,List.copyOf(src),List.copyOf(dst));
    }
    private static String guardedLocal(Node arg,String name) {
        MethodDeclaration method=arg.findAncestor(MethodDeclaration.class)
            .orElseThrow(()->new IllegalArgumentException("Position factory requires a direct method-local binding"));
        long declarations=method.getParameters().stream().filter(p->p.getNameAsString().equals(name)).count()+
            method.findAll(VariableDeclarator.class).stream().filter(p->p.getNameAsString().equals(name)).count()+
            method.findAll(CatchClause.class).stream().filter(p->p.getParameter().getNameAsString().equals(name)).count()+
            method.findAll(LambdaExpr.class).stream().flatMap(l->l.getParameters().stream())
                .filter(p->p.getNameAsString().equals(name)).count();
        require(declarations==1 &&
            method.findAll(AssignExpr.class).stream().noneMatch(a->isName(a.getTarget(),name)) &&
            method.findAll(UnaryExpr.class).stream().noneMatch(x->isName(x.getExpression(),name)&&
                Set.of(UnaryExpr.Operator.POSTFIX_INCREMENT,UnaryExpr.Operator.POSTFIX_DECREMENT,
                    UnaryExpr.Operator.PREFIX_INCREMENT,UnaryExpr.Operator.PREFIX_DECREMENT).contains(x.getOperator())),
            "Position local is unbound, shadowed, or reassigned");
        boolean guard=false;
        String type=null;
        Node child=arg;
        while(child!=method) {
            Node parent=child.getParentNode().orElseThrow();
            require(!(parent instanceof LambdaExpr)&&!(parent instanceof TypeDeclaration<?>)&&
                !(parent instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isPresent()),
                "Position use escapes the guard's direct execution");
            if(parent instanceof IfStmt f && child==f.getThenStmt() && nonNull(f.getCondition(),name))guard=true;
            if(type==null && parent instanceof BlockStmt b) {
                for(var statement:b.getStatements()) {
                    if(statement==child)break;
                    if(statement instanceof ExpressionStmt e && e.getExpression().isVariableDeclarationExpr()) {
                        for(var var:e.getExpression().asVariableDeclarationExpr().getVariables()) {
                            if(var.getNameAsString().equals(name)) {
                                require(var.getInitializer().isPresent(),"Position local requires an initialized direct declaration");
                                type=var.getType().toString();
                            }
                        }
                    }
                }
            }
            child=parent;
        }
        if(type==null)
            type=method.getParameters().stream().filter(p->p.getNameAsString().equals(name)&&!p.isVarArgs())
                .map(p->p.getType().toString()).findFirst().orElse(null);
        require(type!=null&&guard,"Position factory requires a local under an explicit nonnull then-guard");
        return type;
    }
    private static Expression unparen(Expression e) { while(e.isEnclosedExpr())e=e.asEnclosedExpr().getInner();return e; }
    private static boolean nonNull(Expression e,String n) {
        if(!(unparen(e) instanceof BinaryExpr b))return false;
        if(b.getOperator()==BinaryExpr.Operator.AND)return nonNull(b.getLeft(),n);
        return b.getOperator()==BinaryExpr.Operator.NOT_EQUALS&&
            (isName(b.getLeft(),n)&&unparen(b.getRight()).isNullLiteralExpr() ||
                isName(b.getRight(),n)&&unparen(b.getLeft()).isNullLiteralExpr());
    }
    private static boolean isName(Expression e,String n) {
        return unparen(e).isNameExpr()&&unparen(e).asNameExpr().getNameAsString().equals(n);
    }
    private static int at(String source,Position p) {
        int start=0;
        for(int i=1;i<p.line;i++){
            int x=source.indexOf('\n',start);require(x>=0,"Invalid Position source offsets");start=x+1;
        }
        return start+p.column-1;
    }
    private static String sha(String text) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
