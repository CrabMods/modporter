package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Reconstructs the native category constructor argument without touching recipe callbacks. */
final class NeoBackportCustomRecipeCategory {
    private static final String OWNER = "net.minecraft.world.item.crafting.CustomRecipe";
    private static final String CATEGORY = "net.minecraft.world.item.crafting.CraftingBookCategory";
    private NeoBackportCustomRecipeCategory() {}

    static List<NeoBackportItemPredicateOwner.Edit> edits(String source, CompilationUnit unit) {
        var out = new ArrayList<NeoBackportItemPredicateOwner.Edit>();
        for (var type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.isInterface() || type.getExtendedTypes().size() != 1) continue;
            if (!nativeType(unit, type.getExtendedTypes().get(0).getNameWithScope(), OWNER)) continue;
            if (type.getConstructors().isEmpty() ||
                type.getConstructors().stream().allMatch(c -> !c.getBody().getStatements().isEmpty() &&
                    c.getBody().getStatement(0) instanceof ExplicitConstructorInvocationStmt s &&
                    !s.isThis() && s.getArguments().size() == 1)) continue; // Native category already supplied.
            require(type.getParentNode().orElse(null) == unit &&
                type.getExtendedTypes().get(0).getTypeArguments().isEmpty(),
                "CustomRecipe category needs a direct top-level owner");
            require(unit.getPackageDeclaration().map(p -> !p.getNameAsString().matches("net(?:\\..*)?")).orElse(false) &&
                unit.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() ||
                    i.getName().getIdentifier().equals("CraftingBookCategory") && !i.getNameAsString().equals(CATEGORY) ||
                    i.getName().getIdentifier().equals("CustomRecipe") && !i.getNameAsString().equals(OWNER)),
                "CustomRecipe category has unresolved import ownership");
            require(unit.findAll(SimpleName.class).stream().noneMatch(n -> Set.of("net", "CustomRecipe", "CraftingBookCategory")
                .contains(n.asString()) && n.getParentNode().map(p -> p instanceof TypeDeclaration<?> ||
                p instanceof TypeParameter || p instanceof VariableDeclarator || p instanceof Parameter ||
                p instanceof EnumConstantDeclaration).orElse(false)), "CustomRecipe category has shadowed names");
            require(type.getConstructors().size() == 1, "CustomRecipe category needs one unambiguous constructor");
            var ctor = type.getConstructors().get(0);
            require(ctor.getParameters().size() == 1 && !ctor.getParameter(0).isVarArgs() &&
                nativeType(unit, ctor.getParameter(0).getTypeAsString(), CATEGORY), "CustomRecipe category is not an exact parameter");
            var parameter = ctor.getParameter(0).getNameAsString();
            var body = ctor.getBody();
            require(body.getStatements().size() == 2 &&
                body.getStatement(0) instanceof ExplicitConstructorInvocationStmt s && !s.isThis() &&
                s.getExpression().isEmpty() && s.getTypeArguments().isEmpty() && s.getArguments().isEmpty() &&
                body.getStatement(1).isExpressionStmt() && body.getStatement(1).asExpressionStmt().getExpression().isAssignExpr(),
                "CustomRecipe category needs the untouched native super plus field storage");
            var call = (ExplicitConstructorInvocationStmt) body.getStatement(0);
            var assign = body.getStatement(1).asExpressionStmt().getExpression().asAssignExpr();
            require(assign.getOperator() == AssignExpr.Operator.ASSIGN && name(assign.getValue(), parameter) &&
                assign.getTarget().isFieldAccessExpr() && assign.getTarget().asFieldAccessExpr().getScope().isThisExpr() &&
                assign.getTarget().asFieldAccessExpr().getScope().asThisExpr().getTypeName().isEmpty(),
                "CustomRecipe category flow is not the exact supplied parameter");
            var fieldName = assign.getTarget().asFieldAccessExpr().getNameAsString();
            var fields = type.getFields().stream().filter(f -> f.getVariables().stream()
                .anyMatch(v -> v.getNameAsString().equals(fieldName))).toList();
            require(fields.size() == 1 && fields.get(0).isPrivate() && fields.get(0).isFinal() &&
                !fields.get(0).isStatic() && fields.get(0).getVariables().size() == 1 &&
                nativeType(unit, fields.get(0).getVariable(0).getTypeAsString(), CATEGORY) &&
                fields.get(0).getVariable(0).getInitializer().isEmpty(), "CustomRecipe category is not a single private final field");
            var getters = type.getMethodsByName("category");
            require(getters.size() == 1 && getters.get(0).getParameters().isEmpty() &&
                getters.get(0).isPublic() && !getters.get(0).isStatic() &&
                nativeType(unit, getters.get(0).getTypeAsString(), CATEGORY), "CustomRecipe category is not a single native accessor");
            var getter = getters.get(0).getBody().orElseThrow();
            require(getter.getStatements().size() == 1 && getter.getStatement(0).isReturnStmt() &&
                getter.getStatement(0).asReturnStmt().getExpression().filter(e ->
                    e.isFieldAccessExpr() && e.asFieldAccessExpr().getNameAsString().equals(fieldName) &&
                    e.asFieldAccessExpr().getScope().isThisExpr() &&
                    e.asFieldAccessExpr().getScope().asThisExpr().getTypeName().isEmpty()).isPresent(),
                "CustomRecipe category accessor does not return the stored parameter");
            var begin = call.getBegin().orElseThrow();
            var end = call.getEnd().orElseThrow();
            var starts = new ArrayList<Integer>();
            starts.add(0);
            for (int i = 0; i < source.length(); i++)
                if (source.charAt(i) == '\n' || source.charAt(i) == '\r' &&
                    (i + 1 == source.length() || source.charAt(i + 1) != '\n')) starts.add(i + 1);
            int offset = starts.get(begin.line - 1) + begin.column - 1;
            int finish = starts.get(end.line - 1) + end.column;
            require(parameter.matches("[A-Za-z_$][A-Za-z0-9_$]*") && source.substring(offset, finish).equals("super();"),
                "CustomRecipe category cannot preserve constructor source lexemes");
            out.add(new NeoBackportItemPredicateOwner.Edit(offset, "super();", "super(" + parameter + ");"));
        }
        return List.copyOf(out);
    }

    private static boolean nativeType(CompilationUnit unit, String spelling, String expected) {
        return spelling.equals(expected) || spelling.equals(expected.substring(expected.lastIndexOf('.') + 1)) &&
            unit.getImports().stream().filter(i -> !i.isAsterisk() && !i.isStatic() &&
                i.getName().getIdentifier().equals(spelling)).map(i -> i.getNameAsString()).toList().equals(List.of(expected));
    }

    private static boolean name(Expression e, String expected) {
        return e.isNameExpr() && e.asNameExpr().getNameAsString().equals(expected);
    }

    private static void require(boolean accepted, String reason) {
        if (!accepted) throw new IllegalArgumentException(reason);
    }
}
