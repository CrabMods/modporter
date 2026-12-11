package com.modporter.rules.backport;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import java.util.Optional;
import java.util.List;
import java.util.Set;

/** Shape guard only; both native compiler-owner graphs must still verify. */
public final class SoundLineageSyntax {
    static final String LOADER="net.minecraft.core.registries.BuiltInRegistries";
    static final String LEGACY="net.minecraft.core.Registry";
    static final String SOUND="net.minecraft.sounds.SoundEvent";
    static final String HOLDER="net.minecraft.core.Holder";

    record Plan(List<FieldAccessExpr> fields, List<MethodCallExpr> nativeCalls, Expression unchangedLocation) {}

    static Optional<Plan> inspect(CompilationUnit unit, MethodDeclaration method) {
        if(!method.isPrivate() || !method.isStatic() || method.getBody().isEmpty()
            || !typedHolder(unit,method) || method.getBody().orElseThrow().getStatements().size()!=3) return Optional.empty();
        var statements=method.getBody().orElseThrow().getStatements();
        var value=oneLocal(statements.get(0));
        if(value.isEmpty() || !(value.get().getInitializer().orElse(null) instanceof MethodCallExpr get)
            || get.getArguments().size()!=1) return Optional.empty();
        String sound=value.get().getNameAsString();
        if(!(statements.get(1) instanceof IfStmt outer) || outer.getElseStmt().isPresent()
            || !outer.getCondition().equals(StaticJavaParser.parseExpression(sound+" != null"))
            || !(outer.getThenStmt() instanceof BlockStmt body) || body.getStatements().size()!=2
            || !(statements.get(2) instanceof ReturnStmt last)
            || !(last.getExpression().orElse(null) instanceof NullLiteralExpr)) return Optional.empty();
        var key=oneLocal(body.getStatement(0));
        if(key.isEmpty() || !(key.get().getInitializer().orElse(null) instanceof MethodCallExpr keyCall)
            || keyCall.getArguments().size()!=1 || !keyCall.getArgument(0).equals(new NameExpr(sound))) return Optional.empty();
        String keyName=key.get().getNameAsString();
        if(!(body.getStatement(1) instanceof IfStmt guarded) || guarded.getElseStmt().isPresent()
            || !guarded.getCondition().equals(StaticJavaParser.parseExpression(keyName+".isPresent()"))
            || !((guarded.getThenStmt() instanceof ReturnStmt) || (guarded.getThenStmt() instanceof BlockStmt b&&b.getStatements().size()==1))) return Optional.empty();
        Statement tail=guarded.getThenStmt().isBlockStmt()?guarded.getThenStmt().asBlockStmt().getStatement(0):guarded.getThenStmt();
        if (!(tail instanceof ReturnStmt good)
            || !(good.getExpression().orElse(null) instanceof MethodCallExpr holderCall)
            || holderCall.getArguments().size()!=1
            || !holderCall.getArgument(0).equals(StaticJavaParser.parseExpression(keyName+".get()"))) return Optional.empty();
        var calls=List.of(get,keyCall,holderCall);
        if(!calls.stream().map(MethodCallExpr::getNameAsString).toList().equals(List.of("get","getResourceKey","getHolderOrThrow"))) return Optional.empty();
        var fields=new java.util.ArrayList<FieldAccessExpr>();
        for(var call:calls) {
            if(call.getTypeArguments().isPresent() || !(call.getScope().orElse(null) instanceof FieldAccessExpr f)
                || !f.getNameAsString().equals("SOUND_EVENT")) return Optional.empty();
            var selector=f.getScope().toString();
            if(!selector.equals(LOADER) && !(selector.equals("BuiltInRegistries") && exactImport(unit,LOADER))) return Optional.empty();
            fields.add(f);
        }
        // A qualified field and all three native methods still require immutable owner attribution.
        return Optional.of(new Plan(List.copyOf(fields),calls,get.getArgument(0)));
    }

    private static boolean exactImport(CompilationUnit unit,String owner) {
        return unit.getImports().stream().filter(i->!i.isStatic()&&!i.isAsterisk())
            .filter(i->i.getName().getIdentifier().equals(owner.substring(owner.lastIndexOf('.')+1)))
            .map(i->i.getNameAsString()).toList().equals(List.of(owner));
    }
    private static boolean type(CompilationUnit unit,String got,String full) {
        return got.equals(full) || (got.equals(full.substring(full.lastIndexOf('.')+1))&&exactImport(unit,full));
    }
    private static boolean typedHolder(CompilationUnit unit,MethodDeclaration m) {
        if(!m.getType().isClassOrInterfaceType())return false;
        var t=m.getType().asClassOrInterfaceType();
        return type(unit,t.getNameWithScope(),HOLDER)&&t.getTypeArguments().isPresent()
            && t.getTypeArguments().orElseThrow().size()==1&&type(unit,t.getTypeArguments().orElseThrow().get(0).asString(),SOUND);
    }
    private static Optional<com.github.javaparser.ast.body.VariableDeclarator> oneLocal(Statement stmt) {
        if(!(stmt instanceof ExpressionStmt e) || !(e.getExpression() instanceof VariableDeclarationExpr v)
            || v.getVariables().size()!=1) return Optional.empty();
        return Optional.of(v.getVariable(0));
    }
}
