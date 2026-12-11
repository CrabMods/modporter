package com.modporter.rules.backport;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import java.util.*;

final class OwnedOffsetCenterShape {
    static final String BLOCK="net.minecraft.core.BlockPos";
    record Plan(ExpressionStmt declaration, MethodCallExpr eye, MethodCallExpr factory,
                MethodCallExpr offset, MethodCallExpr center) {}
    static List<Plan> scan(CompilationUnit unit) {
        var out=new ArrayList<Plan>();
        for(var v:unit.findAll(VariableDeclarator.class)) {
            if(!(v.getParentNode().orElse(null) instanceof VariableDeclarationExpr d)
                || d.getVariables().size()!=1
                || !(d.getParentNode().orElse(null) instanceof ExpressionStmt stmt)
                || !(stmt.getParentNode().orElse(null) instanceof BlockStmt block)
                || !nativeSyntax(unit,v.getTypeAsString())
                || !(v.getInitializer().orElse(null) instanceof MethodCallExpr offset)
                || !member(offset,"offset",1)
                || !(offset.getScope().orElse(null) instanceof MethodCallExpr f)
                || !member(f,"containing",1) || !nativeSyntax(unit,f.getScope().map(Object::toString).orElse(""))
                || !(f.getArgument(0) instanceof MethodCallExpr eye)
                || !member(eye,"getEyePosition",0)
                || !(eye.getScope().orElse(null) instanceof ThisExpr t) || t.getTypeName().isPresent()) continue;
            String local=v.getNameAsString();
            var tail=block.getStatements().subList(block.getStatements().indexOf(stmt)+1,block.getStatements().size());
            if (tail.stream().flatMap(s->s.findAll(AssignExpr.class).stream()).anyMatch(a->local(a.getTarget(),local)))
                continue;
            for(var term:tail) for(var center:term.findAll(MethodCallExpr.class)) {
                if (member(center,"getCenter",0)&&center.getScope().filter(x->local(x,local)).isPresent()
                    && noDeferredBoundary(center,block)) out.add(new Plan(stmt,eye,f,offset,center));
            }
        }
        return List.copyOf(out);
    }
    static boolean member(MethodCallExpr m,String name,int arity) {
        return m.getNameAsString().equals(name)&&m.getArguments().size()==arity&&m.getTypeArguments().isEmpty();
    }
    static boolean noDeferredBoundary(Node n,BlockStmt owner) {
        for(Node x=n.getParentNode().orElse(null);x!=null;x=x.getParentNode().orElse(null)) {
            if(x==owner)return true;
            if(x instanceof BodyDeclaration<?> || x instanceof LambdaExpr
                || x instanceof ObjectCreationExpr o&&o.getAnonymousClassBody().isPresent()) return false;
        }
        return false;
    }
    static boolean local(Expression x,String name) {
        while(x instanceof EnclosedExpr e)x=e.getInner();
        return x instanceof NameExpr n&&n.getNameAsString().equals(name);
    }
    static boolean nativeSyntax(CompilationUnit unit,String s) {
        if(s.equals(BLOCK))return true;
        return s.equals("BlockPos")&&unit.getImports().stream().filter(i->!i.isAsterisk()&&!i.isStatic())
            .filter(i->i.getName().getIdentifier().equals("BlockPos")).map(i->i.getNameAsString()).toList().equals(List.of(BLOCK));
    }
}
