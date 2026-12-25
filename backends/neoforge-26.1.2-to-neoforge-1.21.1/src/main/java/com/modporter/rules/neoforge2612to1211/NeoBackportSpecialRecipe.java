package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.type.TypeParameter;
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Undo just the special recipe factory's SAM arity change (Neo2612Datagen,
 * special(Function) -> special(Supplier)). Both native builders evaluate the
 * factory during save. .230 supplies MISC, .126's adapter passes MISC explicitly.
 * Keep the entire original expression, including its explicit category and
 * capture, and accept an unused native argument. No eager invocation, category
 * inference, caller rewrite or removal of the helper's public signature.
 */
final class NeoBackportSpecialRecipe {
    private static final String BUILDER = "net.minecraft.data.recipes.SpecialRecipeBuilder";
    private static final String CRAFT = "net.minecraft.world.item.crafting.";
    private static final String CATEGORY = CRAFT + "CraftingBookCategory";
    private static final String FUNCTION = "java.util.function.Function<" + CATEGORY + "," + CRAFT + "Recipe<?>>";
    private static final Set<String> NAMES = Set.of("java", "net", "SpecialRecipeBuilder", "RecipeOutput", "RecipeProvider");
    private NeoBackportSpecialRecipe() {}

    static boolean candidate(String source) {
        return source.contains(BUILDER) && source.contains("special") && source.contains(CATEGORY);
    }

    static List<Edit> edits(String source, CompilationUnit u, List<Integer> starts,
                            Supplier<Collection<CompilationUnit>> project) {
        if (u.getImports().stream().noneMatch(i -> !i.isStatic() && !i.isAsterisk() &&
                i.getNameAsString().equals(BUILDER))) return List.of();
        var result = new ArrayList<Edit>();
        for (var call : u.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals("special") || call.getArguments().size() != 1 ||
                !(call.getScope().orElse(null) instanceof NameExpr factory) ||
                !factory.getNameAsString().equals("SpecialRecipeBuilder") ||
                !(call.getArgument(0) instanceof LambdaExpr lambda) || !lambda.getParameters().isEmpty()) continue;
            if (!(lambda.getExpressionBody().orElse(null) instanceof MethodCallExpr invoke) ||
                invoke.getScope().isEmpty() || !invoke.getNameAsString().equals("apply") || invoke.getArguments().size() != 1 ||
                !invoke.getArgument(0).toString().equals(CATEGORY + ".MISC")) continue;
            require(call.getTypeArguments().isEmpty() && invoke.getTypeArguments().isEmpty() &&
                invoke.getScope().orElse(null) instanceof NameExpr && lambda.isEnclosingParameters(),
                "the category factory is not a named capture");
            require(call.getParentNode().orElse(null) instanceof MethodCallExpr save &&
                save.getScope().orElse(null) == call && save.getTypeArguments().isEmpty() &&
                save.getNameAsString().equals("save") && save.getArguments().size() == 2 &&
                save.getParentNode().orElse(null) instanceof ExpressionStmt stmt &&
                stmt.getExpression() == save && stmt.getParentNode().orElse(null) instanceof
                    com.github.javaparser.ast.stmt.BlockStmt block &&
                block.getStatements().size() == 1 && block.getParentNode().orElse(null) instanceof MethodDeclaration,
                "the builder must be consumed directly by a single save");
            var save = (MethodCallExpr)call.getParentNode().orElseThrow();
            var method = (MethodDeclaration)save.getParentNode().orElseThrow().getParentNode().orElseThrow()
                .getParentNode().orElseThrow();
            var capture = invoke.getScope().orElseThrow().asNameExpr().getNameAsString();
            require(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration owner &&
                owner.getParentNode().orElse(null) == u && !owner.isInterface() &&
                owner.getTypeParameters().isEmpty() && owner.getImplementedTypes().isEmpty() &&
                (owner.getExtendedTypes().isEmpty() || owner.getExtendedTypes().size() == 1 &&
                    owner.getExtendedTypes(0).asString().equals("RecipeProvider") &&
                    imported(u, "net.minecraft.data.recipes.RecipeProvider")) &&
                method.getType().isVoidType() && method.getTypeParameters().isEmpty() &&
                method.getParameters().stream().filter(p -> p.getNameAsString().equals(capture) &&
                    p.getTypeAsString().equals(FUNCTION) && !p.isVarArgs()).count() == 1 &&
                save.getArgument(0) instanceof NameExpr output &&
                method.getParameters().stream().anyMatch(p -> !p.isVarArgs() &&
                    p.getNameAsString().equals(output.getNameAsString()) && p.getTypeAsString().equals("RecipeOutput")) &&
                imported(u, "net.minecraft.data.recipes.RecipeOutput"),
                "factory and output must be the native method parameters");
            require(source.indexOf("\\u") < 0 && source.codePoints().noneMatch(Character::isIdentifierIgnorable) &&
                u.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() ||
                    Set.of("java", "net").contains(i.getName().getIdentifier())) && imported(u, BUILDER) &&
                u.findAll(SimpleName.class).stream().noneMatch(n -> NAMES.contains(n.asString()) &&
                    n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                        p instanceof TypeDeclaration<?> || p instanceof TypeParameter || p instanceof EnumConstantDeclaration ||
                        p instanceof TypePatternExpr).orElse(false)),
                "the native factory or its package is shadowed");
            if (result.isEmpty()) checkProject(project.get());
            var at = lambda.getBegin().orElseThrow();
            int offset = starts.get(at.line - 1) + at.column - 1;
            require(source.startsWith("()", offset), "non-literal supplier parameter list");
            String name = "modporterNativeCategory";
            for (int i = 1; source.contains(name); i++) name = "modporterNativeCategory" + i;
            result.add(new Edit(offset, "()", "(" + name + ")"));
        }
        return result;
    }

    private static void checkProject(Collection<CompilationUnit> project) {
        for (var u : project) {
            var pkg = u.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
            require(!pkg.equals("net") && !pkg.startsWith("net.minecraft") && !pkg.startsWith("java.") &&
                u.getTypes().stream().noneMatch(t -> NAMES.contains(t.getNameAsString())) &&
                u.findAll(AnnotationExpr.class).stream().filter(a -> a.getName().getIdentifier().equals("Mixin"))
                    .allMatch(a -> a instanceof SingleMemberAnnotationExpr m &&
                        m.getMemberValue() instanceof ClassExpr target && target.getType().isClassOrInterfaceType() &&
                        !Set.of("SpecialRecipeBuilder", "CraftingBookCategory", "RecipeOutput").contains(
                            target.getType().asClassOrInterfaceType().getNameAsString())),
                "stock recipe factory ownership is not established");
        }
    }

    private static boolean imported(CompilationUnit u, String type) {
        var name = type.substring(type.lastIndexOf('.') + 1);
        var hits = u.getImports().stream().filter(i -> name.equals(i.getName().getIdentifier())).toList();
        return hits.size() == 1 && hits.get(0).getNameAsString().equals(type);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException("Special recipe: " + message);
    }
}
