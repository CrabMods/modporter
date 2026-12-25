package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.BlockStmt;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/** Side checks in an FML-owned mod-construction phase, not arbitrary use of the lifecycle APIs. */
final class NeoBackportLoadedDist {
    private static final String LOADER = "net.neoforged.fml.loading.FMLLoader";
    private static final String MOD = "net.neoforged.fml.common.Mod";
    private static final String CONTAINER = "net.neoforged.fml.ModContainer";
    private static final String BUS = "net.neoforged.bus.api.IEventBus";
    private static final String DIST = "net.neoforged.api.distmarker.Dist";
    private static final Set<String> CONSTRUCTOR_TYPES = Set.of(CONTAINER, BUS, DIST);

    record Result(String source, int edits) {}

    record UnitFacts(String pkg, Set<String> topLevelTypes, Set<String> constructedTypes, Set<String> entryTypes,
                     boolean unscopedLifecycle) {}

    static UnitFacts facts(String source) {
        var u = parse(source);
        var tops = new HashSet<String>();
        var constructions = new HashSet<String>();
        var entries = new HashSet<String>();
        u.getTypes().forEach(t -> {
            tops.add(t.getNameAsString());
            if (t.getAnnotations().stream().anyMatch(a -> nativeMod(a, u.getImports()))) entries.add(t.getNameAsString());
        });
        u.findAll(ObjectCreationExpr.class).forEach(n -> constructions.add(n.getType().getNameAsString()));
        u.findAll(MethodReferenceExpr.class).stream().filter(n -> n.getIdentifier().equals("new")).forEach(n -> {
            String name = n.getScope().toString();
            constructions.add(name.substring(name.lastIndexOf('.') + 1));
        });
        boolean unscoped = u.getImports().stream().anyMatch(i -> i.getNameAsString().startsWith("java.lang.reflect") ||
            i.getNameAsString().startsWith("java.lang.invoke")) ||
            u.findAll(MethodCallExpr.class).stream().anyMatch(c -> c.getNameAsString().matches(
                "forName|loadClass|getConstructor|getConstructors|getDeclaredConstructor|getDeclaredConstructors|newInstance|findConstructor|unreflectConstructor|close") &&
                (!c.getNameAsString().equals("close") || c.getScope().map(Expression::toString).orElse("").contains(LOADER)));
        return new UnitFacts(u.getPackageDeclaration().map(p -> p.getNameAsString()).orElse(""),
            Set.copyOf(tops), Set.copyOf(constructions), Set.copyOf(entries), unscoped);
    }

    /** The caller must establish the target loader, stage, and complete same-package class ownership. */
    static Result project(String source, String route, String metadataModId, Set<String> visibleSamePackageTypes) {
        require(route.equals("neoforge-26.1.2-to-neoforge-1.21.1"), "wrong loaded-dist route");
        if (!source.contains("getCurrent")) return new Result(source, 0);
        var unit = parse(source);
        var bound = Getters.direct(unit);
        if (bound.isEmpty()) return new Result(source, 0);
        require(!visibleSamePackageTypes.contains("net") && unit.getImports().stream().noneMatch(i ->
            i.isAsterisk() || i.getName().getIdentifier().equals("net")), "ambiguous package-root binding");
        require(unit.findAll(SimpleName.class).stream().noneMatch(n ->
            n.asString().equals("net") && n.getParentNode().map(p ->
                p instanceof VariableDeclarator || p instanceof Parameter || p instanceof TypeDeclaration<?> ||
                    p instanceof com.github.javaparser.ast.type.TypeParameter ||
                    p instanceof com.github.javaparser.ast.body.EnumConstantDeclaration).orElse(false)),
            "shadowed package-root binding");

        for (var current : bound) {
            var dist = current.getParentNode().orElseThrow();
            require(dist instanceof MethodCallExpr && dist.getParentNode().orElse(null) instanceof BinaryExpr,
                "distribution must be used by a direct branch");
            var comparison = (BinaryExpr)dist.getParentNode().orElseThrow();
            require(comparison.getOperator() == BinaryExpr.Operator.EQUALS ||
                comparison.getOperator() == BinaryExpr.Operator.NOT_EQUALS, "not an exact distribution equality");
            Expression lhs = comparison.getLeft(), rhs = comparison.getRight();
            Expression other = lhs == dist ? rhs : rhs == dist ? lhs : null;
            require(other != null && Set.of(DIST + ".CLIENT", DIST + ".DEDICATED_SERVER").contains(other.toString()),
                "unbound distribution constant");
            require(comparison.getParentNode().orElse(null) instanceof IfStmt statement &&
                statement.getCondition() == comparison, "not the direct loaded-mod branch condition");

            Node at = comparison;
            while (!(at instanceof ConstructorDeclaration) && at.getParentNode().isPresent()) {
                require(!(at instanceof MethodDeclaration), "distribution call outside FML construction");
                require(!(at instanceof LambdaExpr) && !(at instanceof TypeDeclaration<?>) &&
                    !(at instanceof ObjectCreationExpr), "deferred or nested distribution context");
                at = at.getParentNode().orElseThrow();
            }
            require(at instanceof ConstructorDeclaration, "distribution call outside FML construction");
            var ctor = (ConstructorDeclaration)at;
            var branch = (IfStmt)comparison.getParentNode().orElseThrow();
            require(branch.getParentNode().orElse(null) == ctor.getBody(),
                "distribution is not an immediate synchronous constructor branch");
            require(ctor.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration,
                "no direct Java mod class");
            var mod = (ClassOrInterfaceDeclaration)ctor.getParentNode().orElseThrow();
            require(noManualEntry(unit, mod.getNameAsString()), "manual construction of this mod entrypoint");
            require(mod.getParentNode().orElse(null) == unit && mod.isPublic() && !mod.isAbstract() &&
                !mod.isInterface() && mod.getExtendedTypes().isEmpty() && mod.getImplementedTypes().isEmpty() &&
                mod.getTypeParameters().isEmpty() && ctor.isPublic() && ctor.getTypeParameters().isEmpty() &&
                !visibleSamePackageTypes.contains("Mod") && mod.findAll(TypeDeclaration.class).stream()
                    .noneMatch(t -> t.getNameAsString().equals("Mod")) &&
                mod.getConstructors().stream().filter(ConstructorDeclaration::isPublic).count() == 1 &&
                mod.getAnnotations().stream().filter(a -> nativeMod(a, unit.getImports())).count() == 1,
                "constructor is not the direct FML Java mod entrypoint");
            var owner = mod.getAnnotations().stream().filter(a -> nativeMod(a, unit.getImports())).findFirst().orElseThrow();
            require(ownerId(owner, mod).equals(metadataModId), "native Java mod annotation does not bind the TOML owner");
            var types = new HashSet<String>();
            String bus = "";
            for (var parameter : ctor.getParameters()) {
                String t = parameter.getType().asString();
                if (!t.contains(".")) {
                    String simple = t;
                    require(!visibleSamePackageTypes.contains(simple), "ambiguous constructor injection type");
                    t = unit.getImports().stream().filter(i -> !i.isStatic() && !i.isAsterisk() &&
                        i.getName().getIdentifier().equals(simple)).map(i -> i.getNameAsString())
                        .findFirst().orElse("");
                    require(mod.findAll(TypeDeclaration.class).stream().noneMatch(n -> n.getNameAsString().equals(simple)),
                        "shadowed constructor injection type");
                }
                require(!parameter.isVarArgs() && CONSTRUCTOR_TYPES.contains(t) && types.add(t), "unsupported injected constructor parameter");
                if (t.equals(BUS)) bus = parameter.getNameAsString();
            }
            require(types.contains(BUS) && !bus.equals("net"), "mod constructor does not bind the real event bus");
            require(branch.getElseStmt().isEmpty(), "unowned else branch");
            var arms = branch.getThenStmt() instanceof BlockStmt bs ? bs.getStatements() :
                new com.github.javaparser.ast.NodeList<>(branch.getThenStmt());
            require(arms.size() == 1 && arms.get(0).isExpressionStmt() &&
                arms.get(0).asExpressionStmt().getExpression() instanceof MethodCallExpr,
                "bound branch must only register one original FML bus listener");
            var registration = (MethodCallExpr)arms.get(0).asExpressionStmt().getExpression();
            require(registration.getScope().isPresent() && registration.getScope().orElseThrow().isNameExpr() &&
                registration.getScope().orElseThrow().asNameExpr().getNameAsString().equals(bus) &&
                registration.getNameAsString().equals("addListener") && registration.getArguments().size() == 1 &&
                registration.getArgument(0) instanceof MethodReferenceExpr ref && ref.getTypeArguments().isEmpty() &&
                !ref.getIdentifier().equals("new"), "branch does not register a direct native FML bus listener");
            var receiver = ((MethodReferenceExpr)registration.getArgument(0)).getScope();
            require(receiver.isThisExpr() || receiver.isTypeExpr()
                || (receiver.isFieldAccessExpr() && receiver.toString().matches("[A-Za-z_$][A-Za-z0-9_$.]*")),
                "listener reference receiver is not an ordinary owner");
        }
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int i=0;i<source.length();i++)
            if (source.charAt(i) == '\n' || source.charAt(i) == '\r' && (i+1==source.length() || source.charAt(i+1)!='\n'))
                starts.add(i+1);
        var removals = new ArrayList<int[]>();
        for (var current : bound) {
            var scopeEnd = current.getScope().orElseThrow().getRange().orElseThrow().end;
            var end = current.getRange().orElseThrow().end;
            int a=starts.get(scopeEnd.line-1)+scopeEnd.column, b=starts.get(end.line-1)+end.column;
            require(a<=b && source.substring(a,b).equals(".getCurrent()"), "not the exact movable method token span");
            removals.add(new int[]{a,b});
        }
        var out = new StringBuilder(source);
        removals.sort(Comparator.comparingInt((int[] x) -> x[0]).reversed());
        for (var cut : removals) out.delete(cut[0],cut[1]);
        require(new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
            .parse(out.toString()).isSuccessful(), "projected Java failed to reparse");
        return new Result(out.toString(), removals.size());
    }

    private static com.github.javaparser.ast.CompilationUnit parse(String source) {
        var result = new JavaParser(new ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)).parse(source);
        require(result.isSuccessful() && result.getResult().isPresent(), "could not parse FML distribution source");
        return result.getResult().orElseThrow();
    }

    private static final class Getters {
        static ArrayList<MethodCallExpr> direct(com.github.javaparser.ast.CompilationUnit unit) {
            var bound = new ArrayList<MethodCallExpr>();
            boolean imported = unit.getImports().stream().anyMatch(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(LOADER));
            for (var current : unit.findAll(MethodCallExpr.class)) {
                if (!current.getNameAsString().equals("getCurrent")) continue;
                String caller = current.getScope().map(Expression::toString).orElse("");
                if (!(caller.equals(LOADER) || (caller.equals("FMLLoader") && imported) ||
                    (caller.isEmpty() && unit.getImports().stream().anyMatch(i -> i.isStatic() &&
                        ((i.isAsterisk() && i.getNameAsString().equals(LOADER)) ||
                            i.getNameAsString().equals(LOADER + ".getCurrent")))))) continue;
                require(caller.equals(LOADER) && current.getParentNode().orElse(null) instanceof MethodCallExpr dist &&
                    dist.getScope().orElse(null) == current && dist.getNameAsString().equals("getDist") &&
                    current.getArguments().isEmpty() && current.getTypeArguments().isEmpty() &&
                    dist.getArguments().isEmpty() && dist.getTypeArguments().isEmpty(), "unproven FML loader lifecycle or alias");
                bound.add(current);
            }
            for (var ref : unit.findAll(MethodReferenceExpr.class)) {
                require(!ref.getIdentifier().equals("getCurrent") || !(ref.getScope().toString().equals(LOADER) ||
                    (imported && ref.getScope().toString().equals("FMLLoader"))), "FML loader method reference lacks a proved lifecycle");
            }
            return bound;
        }
    }

    private static boolean noManualEntry(com.github.javaparser.ast.CompilationUnit unit, String name) {
        return unit.findAll(ObjectCreationExpr.class).stream().noneMatch(e -> e.getType().getNameAsString().equals(name)) &&
            unit.findAll(MethodReferenceExpr.class).stream().noneMatch(e ->
                e.getIdentifier().equals("new") && (e.getScope().toString().equals(name) || e.getScope().toString().endsWith("." + name)));
    }

    private static boolean nativeMod(AnnotationExpr a, Iterable<com.github.javaparser.ast.ImportDeclaration> imports) {
        if (a.getNameAsString().equals(MOD)) return true;
        if (!a.getNameAsString().equals("Mod")) return false;
        for (var i : imports) if (!i.isAsterisk() && !i.isStatic() && i.getNameAsString().equals(MOD)) return true;
        return false;
    }

    static String ownerId(AnnotationExpr annotation, ClassOrInterfaceDeclaration type) {
        Expression value = null;
        if (annotation.isSingleMemberAnnotationExpr()) value = annotation.asSingleMemberAnnotationExpr().getMemberValue();
        if (annotation.isNormalAnnotationExpr() && annotation.asNormalAnnotationExpr().getPairs().size() == 1) {
            MemberValuePair pair = annotation.asNormalAnnotationExpr().getPairs().get(0);
            if (pair.getNameAsString().equals("value")) value = pair.getValue();
        }
        require(value != null, "untethered Java mod annotation");
        if (value.isStringLiteralExpr()) return value.asStringLiteralExpr().asString();
        String reference = value.toString();
        String prefix = type.getNameAsString() + ".";
        String field = reference.startsWith(prefix) ? reference.substring(prefix.length()) : reference;
        require(field.matches("[A-Za-z_$][A-Za-z0-9_$]*"), "Java mod id is not a direct owned constant");
        var owned = type.getFields().stream().filter(f -> f.isFinal() && f.isStatic()).flatMap(f -> f.getVariables().stream())
            .filter(v -> v.getNameAsString().equals(field) && Set.of("java.lang.String", "String").contains(v.getTypeAsString()))
            .toList();
        require(owned.size() == 1 && owned.get(0).getInitializer().filter(Expression::isStringLiteralExpr).isPresent(),
            "Java mod id is not a unique literal constant");
        return owned.get(0).getInitializer().orElseThrow().asStringLiteralExpr().asString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
