package com.modporter.rules.backport;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ForEachStmt;
import java.util.*;

final class BetweenClosedCenterShape {
    private static final String OWNER="net.minecraft.core.BlockPos";
    record Candidate(ForEachStmt loop, MethodCallExpr iterable, MethodCallExpr center) {}
    static List<Candidate> inspect(CompilationUnit source) {
        var matches = new ArrayList<Candidate>();
        for (var loop : source.findAll(ForEachStmt.class)) {
            if (!(loop.getIterable() instanceof MethodCallExpr from)
                || !from.getNameAsString().equals("betweenClosed") || from.getArguments().size()!=6
                || from.getTypeArguments().isPresent() || from.getScope().isEmpty()
                || !ownerSyntax(source,from.getScope().orElseThrow().toString())
                || loop.getVariable().getVariables().size()!=1) continue;
            var local=loop.getVariableDeclarator();
            if(!ownerSyntax(source,local.getTypeAsString())) continue;
            String it=local.getNameAsString();
            if (loop.getBody().findAll(AssignExpr.class).stream().anyMatch(a->writes(a.getTarget(),it))) continue;
            if (loop.getBody().findAll(UnaryExpr.class).stream().anyMatch(u->same(u.getExpression(),it)&&u.getOperator().isPostfix())) continue;
            for (var call : loop.getBody().findAll(MethodCallExpr.class)) {
                if (!call.getNameAsString().equals("getCenter") || !call.getArguments().isEmpty()
                    || call.getTypeArguments().isPresent() || call.getScope().isEmpty()
                    || !same(call.getScope().orElseThrow(),it) || !sameLexicalLoop(call,loop)) continue;
                matches.add(new Candidate(loop,from,call));
            }
        }
        return List.copyOf(matches);
    }

    private static boolean writes(Expression exp,String it) {
        while (exp instanceof EnclosedExpr e) exp=e.getInner();
        return same(exp,it);
    }
    private static boolean same(Expression exp,String it) {
        return exp instanceof NameExpr n&&n.getNameAsString().equals(it);
    }
    private static boolean sameLexicalLoop(Node child,ForEachStmt owner) {
        for (Node p=child.getParentNode().orElse(null);p!=null;p=p.getParentNode().orElse(null)) {
            if (p==owner) return true;
            if (p instanceof ForEachStmt || p instanceof LambdaExpr || p instanceof BodyDeclaration<?>
                || p instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isPresent()) return false;
        }
        return false;
    }
    private static boolean ownerSyntax(CompilationUnit root,String token) {
        if (token.equals(OWNER))return true;
        return token.equals("BlockPos") && root.getImports().stream().filter(i->!i.isAsterisk()&&!i.isStatic())
            .filter(i->i.getName().getIdentifier().equals("BlockPos")).map(i->i.getNameAsString()).toList().equals(List.of(OWNER));
    }
}
