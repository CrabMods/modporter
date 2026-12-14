import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.ContinueStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.SwitchStmt;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Applies generic pure-Java source normalizations to decompiled bytecode output before
 * downstream AST migration (switch-case local scoping, raw foreach iterables, and LVT-widened locals).
 */
public final class NormalizeDecompiledJava {
    private NormalizeDecompiledJava() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: NormalizeDecompiledJava <srcJavaDir> [externalLibJar...]");
            System.exit(2);
        }
        Path srcDir = Path.of(args[0]).toAbsolutePath().normalize();
        if (!Files.isDirectory(srcDir)) {
            throw new IllegalArgumentException("Source directory does not exist: " + srcDir);
        }

        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new ReflectionTypeSolver(false));
        solver.add(new JavaParserTypeSolver(srcDir));
        for (int i = 1; i < args.length; i++) {
            Path jar = Path.of(args[i]).toAbsolutePath().normalize();
            if (Files.isRegularFile(jar)) {
                solver.add(new JarTypeSolver(jar));
            }
        }

        ParserConfiguration config = new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            .setSymbolResolver(new JavaSymbolSolver(solver));
        StaticJavaParser.setConfiguration(config);

        List<Path> javaFiles = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(srcDir)) {
            tree.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                .sorted(Comparator.naturalOrder())
                .forEach(javaFiles::add);
        }

        int normalizedFiles = 0;
        int switchBlocks = 0;
        int rawForeach = 0;
        int narrowedLocals = 0;

        for (Path file : javaFiles) {
            String original = Files.readString(file, StandardCharsets.UTF_8);
            CompilationUnit cu;
            try {
                cu = StaticJavaParser.parse(file);
            } catch (Exception ex) {
                continue;
            }
            int sCount = normalizeSwitchScopes(cu);
            int rCount = normalizeRawForEach(cu);
            int nCount = normalizeWidenedLocals(cu);
            if (sCount + rCount + nCount > 0) {
                String updated = cu.toString();
                if (!updated.equals(original)) {
                    Files.writeString(file, updated, StandardCharsets.UTF_8);
                    normalizedFiles++;
                    switchBlocks += sCount;
                    rawForeach += rCount;
                    narrowedLocals += nCount;
                }
            }
        }

        System.out.println(
            "normalized_files=" + normalizedFiles
                + " switch_blocks=" + switchBlocks
                + " raw_foreach=" + rawForeach
                + " narrowed_locals=" + narrowedLocals
        );
    }

    private static int normalizeSwitchScopes(CompilationUnit cu) {
        int wrapped = 0;
        for (SwitchStmt sw : cu.findAll(SwitchStmt.class)) {
            Map<String, Integer> nameOccurrences = new HashMap<>();
            Map<SwitchEntry, Set<String>> entryDeclNames = new HashMap<>();
            for (SwitchEntry entry : sw.getEntries()) {
                Set<String> names = new HashSet<>();
                for (Statement stmt : entry.getStatements()) {
                    if (stmt instanceof ExpressionStmt && ((ExpressionStmt) stmt).getExpression() instanceof VariableDeclarationExpr) {
                        VariableDeclarationExpr decl = (VariableDeclarationExpr) ((ExpressionStmt) stmt).getExpression();
                        for (VariableDeclarator vd : decl.getVariables()) {
                            names.add(vd.getNameAsString());
                        }
                    }
                }
                if (!names.isEmpty()) {
                    entryDeclNames.put(entry, names);
                    for (String name : names) {
                        nameOccurrences.merge(name, 1, Integer::sum);
                    }
                }
            }
            if (nameOccurrences.values().stream().noneMatch(c -> c >= 2)) {
                continue;
            }
            List<SwitchEntry> entries = sw.getEntries();
            for (int idx = 0; idx < entries.size(); idx++) {
                SwitchEntry entry = entries.get(idx);
                Set<String> names = entryDeclNames.get(entry);
                if (names == null || names.stream().noneMatch(n -> nameOccurrences.getOrDefault(n, 0) >= 2)) {
                    continue;
                }
                NodeList<Statement> stmts = entry.getStatements();
                if (stmts.isEmpty() || (stmts.size() == 1 && stmts.get(0) instanceof BlockStmt)) {
                    continue;
                }
                Statement last = stmts.get(stmts.size() - 1);
                boolean isLastEntry = idx == entries.size() - 1;
                boolean completesAbruptly = last instanceof BreakStmt
                    || last instanceof ReturnStmt
                    || last instanceof ThrowStmt
                    || last instanceof ContinueStmt;
                if (!completesAbruptly && !isLastEntry) {
                    continue;
                }
                BlockStmt block = new BlockStmt();
                for (Statement stmt : new ArrayList<>(stmts)) {
                    block.addStatement(stmt.clone());
                }
                entry.setStatements(new NodeList<>(block));
                wrapped++;
            }
        }
        return wrapped;
    }

    private static int normalizeRawForEach(CompilationUnit cu) {
        int rewritten = 0;
        for (ForEachStmt fe : cu.findAll(ForEachStmt.class)) {
            Type varType = fe.getVariable().getCommonType();
            if (varType.isPrimitiveType() || varType.isWildcardType() || varType.isVarType()) {
                continue;
            }
            String varTypeStr = varType.asString();
            if ("Object".equals(varTypeStr) || "java.lang.Object".equals(varTypeStr)) {
                continue;
            }
            Expression iterable = fe.getIterable();
            ResolvedType resolvedIter;
            try {
                resolvedIter = iterable.calculateResolvedType();
            } catch (Exception ex) {
                continue;
            }
            if (!resolvedIter.isReferenceType()) {
                continue;
            }
            ResolvedReferenceType rrt = resolvedIter.asReferenceType();
            if (!rrt.isRawType()) {
                continue;
            }
            Optional<ResolvedReferenceTypeDeclaration> declOpt = rrt.getTypeDeclaration();
            if (declOpt.isEmpty()) {
                continue;
            }
            ResolvedReferenceTypeDeclaration decl = declOpt.get();
            if (decl.getTypeParameters().isEmpty() || !implementsIterable(decl)) {
                continue;
            }
            try {
                Expression replacement = StaticJavaParser.parseExpression(
                    "((java.lang.Iterable<? extends " + varTypeStr + ">) (" + iterable + "))"
                );
                iterable.replace(replacement);
                rewritten++;
            } catch (Exception ignored) {
            }
        }
        return rewritten;
    }

    private static boolean implementsIterable(ResolvedReferenceTypeDeclaration decl) {
        if ("java.lang.Iterable".equals(decl.getQualifiedName())) {
            return true;
        }
        try {
            for (ResolvedReferenceType anc : decl.getAllAncestors()) {
                if ("java.lang.Iterable".equals(anc.getQualifiedName())) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static int normalizeWidenedLocals(CompilationUnit cu) {
        int narrowed = 0;
        for (VariableDeclarationExpr vde : cu.findAll(VariableDeclarationExpr.class)) {
            if (vde.getVariables().size() != 1) {
                continue;
            }
            VariableDeclarator vd = vde.getVariable(0);
            if (!(vd.getType() instanceof ClassOrInterfaceType) || vd.getInitializer().isEmpty()) {
                continue;
            }
            Optional<Node> parentOpt = vde.getParentNode();
            if (parentOpt.isEmpty() || !(parentOpt.get() instanceof ExpressionStmt)) {
                continue;
            }
            Optional<BlockStmt> blockOpt = vde.findAncestor(BlockStmt.class);
            if (blockOpt.isEmpty()) {
                continue;
            }
            Expression init = vd.getInitializer().get();
            ResolvedType declaredResolved;
            ResolvedType initResolved;
            try {
                declaredResolved = vd.getType().resolve();
                initResolved = init.calculateResolvedType();
            } catch (Exception ex) {
                continue;
            }
            if (!declaredResolved.isReferenceType() || !initResolved.isReferenceType()) {
                continue;
            }
            ResolvedReferenceType superRef = declaredResolved.asReferenceType();
            ResolvedReferenceType subRef = initResolved.asReferenceType();
            if (superRef.getQualifiedName().equals(subRef.getQualifiedName())) {
                continue;
            }
            Optional<ResolvedReferenceTypeDeclaration> subDeclOpt = subRef.getTypeDeclaration();
            if (subDeclOpt.isEmpty() || subDeclOpt.get().isAnonymousClass()) {
                continue;
            }
            try {
                if (!superRef.isAssignableBy(subRef)) {
                    continue;
                }
            } catch (Exception ex) {
                continue;
            }

            String varName = vd.getNameAsString();
            BlockStmt scopeBlock = blockOpt.get();
            boolean hasIncompatibleWrite = false;
            boolean hasNarrowerTargetAssign = false;

            for (AssignExpr assign : scopeBlock.findAll(AssignExpr.class)) {
                if (assign.getTarget().isNameExpr() && assign.getTarget().asNameExpr().getNameAsString().equals(varName)) {
                    Expression rhs = assign.getValue();
                    if (!rhs.isNullLiteralExpr()) {
                        try {
                            ResolvedType rhsType = rhs.calculateResolvedType();
                            if (!subRef.isAssignableBy(rhsType)) {
                                hasIncompatibleWrite = true;
                                break;
                            }
                        } catch (Exception ex) {
                            hasIncompatibleWrite = true;
                            break;
                        }
                    }
                }
                if (assign.getOperator() == AssignExpr.Operator.ASSIGN
                    && assign.getValue().isNameExpr()
                    && assign.getValue().asNameExpr().getNameAsString().equals(varName)) {
                    try {
                        ResolvedType lhsType = assign.getTarget().calculateResolvedType();
                        if (lhsType.isReferenceType()
                            && lhsType.isAssignableBy(subRef)
                            && !lhsType.isAssignableBy(superRef)) {
                            hasNarrowerTargetAssign = true;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            if (hasIncompatibleWrite || !hasNarrowerTargetAssign) {
                continue;
            }

            ResolvedReferenceTypeDeclaration subDecl = subDeclOpt.get();
            String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
            String qName = subDecl.getQualifiedName();
            String simple = subDecl.getName();
            boolean canUseSimple = subDecl.getPackageName().equals("java.lang")
                || subDecl.getPackageName().equals(pkg)
                || cu.getImports().stream().anyMatch(imp -> !imp.isStatic() && (
                    imp.getNameAsString().equals(qName)
                        || (imp.isAsterisk() && imp.getNameAsString().equals(subDecl.getPackageName()))
                ));
            try {
                Type parsedSub = StaticJavaParser.parseType(canUseSimple ? simple : qName);
                vd.setType(parsedSub);
                narrowed++;
            } catch (Exception ignored) {
            }
        }
        return narrowed;
    }
}
