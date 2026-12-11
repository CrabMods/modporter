package com.modporter.rules.backport;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import java.util.*;

final class GuardedStackIdentityShape {
    static final String ITEM_STACK="net.minecraft.world.item.ItemStack";
    record Match(MethodCallExpr leftEmpty,MethodCallExpr rightEmpty,MethodCallExpr comparison,
                 NameExpr left,NameExpr right) { }
    static List<Match> scan(CompilationUnit unit) {
        var out=new ArrayList<Match>();
        for(var b:unit.findAll(BlockStmt.class)) {
            for(int n=2;n+1<b.getStatements().size();n++) {
                if(!(b.getStatement(n) instanceof IfStmt guard) || guard.getElseStmt().isPresent() || !returns(guard.getThenStmt())
                    || !(guard.getCondition() instanceof BinaryExpr cond) || cond.getOperator()!=BinaryExpr.Operator.OR
                    || !(cond.getLeft() instanceof MethodCallExpr l) || !(cond.getRight() instanceof MethodCallExpr r)
                    || !noarg(l,"isEmpty") || !noarg(r,"isEmpty")
                    || !(l.getScope().orElse(null) instanceof NameExpr left)
                    || !(r.getScope().orElse(null) instanceof NameExpr right)
                    || left.getNameAsString().equals(right.getNameAsString())
                    || !closedLocal(unit,b.getStatement(n-2),left.getNameAsString())
                    || !closedLocal(unit,b.getStatement(n-1),right.getNameAsString())) continue;
                int next=n+1;
                if (pureIntInit(b.getStatement(next))) next++;
                if (next>=b.getStatements().size() || !(b.getStatement(next) instanceof IfStmt branch)
                    || !(branch.getCondition() instanceof UnaryExpr not) || not.getOperator()!=UnaryExpr.Operator.LOGICAL_COMPLEMENT
                    || !(not.getExpression() instanceof MethodCallExpr same)
                    || !same.getNameAsString().equals("isSameItem") || same.getTypeArguments().isPresent()
                    || same.getArguments().size()!=2 || same.getScope().isEmpty()
                    || !isItemStack(unit,same.getScope().orElseThrow().toString())
                    || !same.getArgument(0).equals(left) || !same.getArgument(1).equals(right)
                    || !same.getAllContainedComments().isEmpty()) continue;
                out.add(new Match(l,r,same,left,right));
            }
        }
        return List.copyOf(out);
    }
    private static boolean noarg(MethodCallExpr c,String name) {
        return c.getNameAsString().equals(name)&&c.getArguments().isEmpty()&&c.getTypeArguments().isEmpty();
    }
    private static boolean returns(Statement s) {
        return s instanceof ReturnStmt || s instanceof BlockStmt b&&b.getStatements().size()==1&&b.getStatement(0) instanceof ReturnStmt;
    }
    private static boolean closedLocal(CompilationUnit unit,Statement s,String name) {
        if (!(s instanceof ExpressionStmt e) || !(e.getExpression() instanceof VariableDeclarationExpr d)
            || d.getVariables().size()!=1) return false;
        VariableDeclarator v=d.getVariable(0);
        return v.getNameAsString().equals(name)&&v.getInitializer().isPresent()&&isItemStack(unit,v.getTypeAsString());
    }
    private static boolean pureIntInit(Statement s) {
        return s instanceof ExpressionStmt e && e.getExpression() instanceof VariableDeclarationExpr d && d.getVariables().size()==1
            && d.getVariable(0).getTypeAsString().equals("int") && d.getVariable(0).getInitializer().orElse(null) instanceof IntegerLiteralExpr;
    }
    private static boolean isItemStack(CompilationUnit unit,String x) {
        return x.equals(ITEM_STACK) || x.equals("ItemStack") && unit.getImports().stream()
            .filter(i->!i.isStatic()&&!i.isAsterisk()&&i.getName().getIdentifier().equals("ItemStack")).map(i->i.getNameAsString()).toList().equals(List.of(ITEM_STACK));
    }
}
