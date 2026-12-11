package com.modporter.rules.backport;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import java.util.*;

final class RotationSegmentShape {
    static final String OWNER="net.minecraft.world.level.block.state.properties.RotationSegment";
    record Match(MethodCallExpr segment,MethodCallExpr opposite,MethodCallExpr degrees) {}
    private RotationSegmentShape() {}
    static List<Match> scan(CompilationUnit unit) {
        var out=new ArrayList<Match>();
        for(var b:unit.findAll(BlockStmt.class)) {
            for(int n=0;n+1<b.getStatements().size();n++) {
                var v=one(b.getStatement(n),"int");
                var comp=one(b.getStatement(n+1),"float");
                if(v.isEmpty()||comp.isEmpty()
                   || !(v.get().getInitializer().orElse(null) instanceof ConditionalExpr cond)
                   || !(cond.getThenExpr() instanceof MethodCallExpr direction)
                   || !nativeCall(unit,direction,"convertToSegment")
                   || !(direction.getArgument(0) instanceof MethodCallExpr opposite)
                   || !opposite.getNameAsString().equals("getOpposite") || !opposite.getArguments().isEmpty()
                   || opposite.getTypeArguments().isPresent() || opposite.getScope().isEmpty()
                   || !(comp.get().getInitializer().orElse(null) instanceof MethodCallExpr degrees)
                   || !nativeCall(unit,degrees,"convertToDegrees")
                   || !(degrees.getArgument(0) instanceof NameExpr id)
                   || !id.getNameAsString().equals(v.get().getNameAsString())) continue;
                if(!direction.getAllContainedComments().isEmpty() || !degrees.getAllContainedComments().isEmpty()) continue;
                out.add(new Match(direction,opposite,degrees));
            }
        }
        return List.copyOf(out);
    }
    private static Optional<VariableDeclarator> one(Statement s,String type) {
        if(!(s instanceof ExpressionStmt e) || !(e.getExpression() instanceof VariableDeclarationExpr d)
           || d.getVariables().size()!=1 || !d.getVariable(0).getTypeAsString().equals(type)) return Optional.empty();
        return Optional.of(d.getVariable(0));
    }
    private static boolean nativeCall(CompilationUnit unit,MethodCallExpr m,String name) {
        if(!m.getNameAsString().equals(name)||m.getArguments().size()!=1||m.getScope().isEmpty()||m.getTypeArguments().isPresent())
           return false;
        String x=m.getScope().orElseThrow().toString();
        return x.equals(OWNER) || x.equals("RotationSegment")&&unit.getImports().stream()
              .filter(i->!i.isStatic()&&!i.isAsterisk()&&i.getName().getIdentifier().equals("RotationSegment")).map(i->i.getNameAsString()).toList().equals(List.of(OWNER));
    }
}
