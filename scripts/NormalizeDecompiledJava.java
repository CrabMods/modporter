import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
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
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration;
import com.github.javaparser.resolution.types.ResolvedPrimitiveType;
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
        int emptyEnums = 0;
        int rawPropertyEnums = 0;
        int genericLengths = 0;
        int rawPrimitiveCasts = 0;
        int narrowedAssigns = 0;
        int wildcardArgs = 0;
        int innerCtorScopes = 0;

        for (Path file : javaFiles) {
            String original = Files.readString(file, StandardCharsets.UTF_8);
            int[] enumCounter = new int[1];
            String preNormalized = normalizeEmptyEnums(original, enumCounter);
            CompilationUnit cu;
            try {
                cu = StaticJavaParser.parse(preNormalized);
            } catch (Exception ex) {
                continue;
            }
            int sCount = normalizeSwitchScopes(cu);
            int rCount = normalizeRawForEach(cu);
            int nCount = normalizeWidenedLocals(cu);
            int pCount = normalizeRawPropertyEnums(cu);
            int gLenCount = normalizeGenericArrayLength(cu);
            int primCount = normalizeRawPrimitiveCasts(cu);
            int assignCount = normalizeNarrowedAssignments(cu);
            int wildCount = normalizeWildcardMethodArgs(cu);
            int innerCount = normalizeInnerCtorOuterThis(cu);
            int astTotal = sCount + rCount + nCount + pCount + gLenCount + primCount + assignCount + wildCount + innerCount;
            if (enumCounter[0] + astTotal > 0) {
                String updated = astTotal > 0 ? cu.toString() : preNormalized;
                if (!updated.equals(original)) {
                    Files.writeString(file, updated, StandardCharsets.UTF_8);
                    normalizedFiles++;
                    emptyEnums += enumCounter[0];
                    switchBlocks += sCount;
                    rawForeach += rCount;
                    narrowedLocals += nCount;
                    rawPropertyEnums += pCount;
                    genericLengths += gLenCount;
                    rawPrimitiveCasts += primCount;
                    narrowedAssigns += assignCount;
                    wildcardArgs += wildCount;
                    innerCtorScopes += innerCount;
                }
            }
        }

        System.out.println(
            "normalized_files=" + normalizedFiles
                + " switch_blocks=" + switchBlocks
                + " raw_foreach=" + rawForeach
                + " narrowed_locals=" + narrowedLocals
                + " empty_enums=" + emptyEnums
                + " raw_property_enums=" + rawPropertyEnums
                + " generic_lengths=" + genericLengths
                + " raw_primitive_casts=" + rawPrimitiveCasts
                + " narrowed_assigns=" + narrowedAssigns
                + " wildcard_args=" + wildcardArgs
                + " inner_ctor_scopes=" + innerCtorScopes
        );
    }

    private static final Set<String> ENUM_MEMBER_START_KEYWORDS = Set.of(
        "public", "protected", "private", "static", "final", "abstract",
        "strictfp", "synchronized", "native", "transient", "volatile", "default",
        "void", "boolean", "byte", "short", "int", "long", "char", "float", "double"
    );

    private static String normalizeEmptyEnums(String src, int[] counter) {
        List<Integer> insertOffsets = new ArrayList<>();
        int n = src.length();
        int i = 0;
        while (i < n) {
            int next = skipCommentOrLiteral(src, i);
            if (next > i) {
                i = next;
                continue;
            }
            char ch = src.charAt(i);
            if (Character.isJavaIdentifierStart(ch)) {
                int end = i + 1;
                while (end < n && Character.isJavaIdentifierPart(src.charAt(end))) {
                    end++;
                }
                String word = src.substring(i, end);
                if ("enum".equals(word) && (i == 0 || src.charAt(i - 1) != '.')) {
                    int cursor = skipWsAndComments(src, end);
                    if (cursor < n && Character.isJavaIdentifierStart(src.charAt(cursor))) {
                        while (cursor < n && Character.isJavaIdentifierPart(src.charAt(cursor))) {
                            cursor++;
                        }
                        int bracePos = findEnumOpenBrace(src, cursor);
                        if (bracePos >= 0) {
                            int bodyStart = bracePos + 1;
                            if (enumBodyNeedsSemicolon(src, bodyStart)) {
                                insertOffsets.add(bodyStart);
                                counter[0]++;
                            }
                        }
                    }
                }
                i = end;
            } else {
                i++;
            }
        }
        if (insertOffsets.isEmpty()) {
            return src;
        }
        StringBuilder out = new StringBuilder(src.length() + insertOffsets.size() * 2);
        int prev = 0;
        for (int off : insertOffsets) {
            out.append(src, prev, off);
            out.append("\n   ;");
            prev = off;
        }
        out.append(src, prev, n);
        return out.toString();
    }

    private static int skipCommentOrLiteral(String s, int i) {
        int n = s.length();
        char ch = s.charAt(i);
        if (ch == '/' && i + 1 < n) {
            char next = s.charAt(i + 1);
            if (next == '/') {
                int j = i + 2;
                while (j < n && s.charAt(j) != '\n') {
                    j++;
                }
                return j;
            }
            if (next == '*') {
                int j = i + 2;
                while (j + 1 < n && !(s.charAt(j) == '*' && s.charAt(j + 1) == '/')) {
                    j++;
                }
                return Math.min(n, j + 2);
            }
        } else if (ch == '"' || ch == '\'') {
            int j = i + 1;
            while (j < n) {
                char c = s.charAt(j);
                if (c == '\\') {
                    j += 2;
                } else if (c == ch) {
                    return j + 1;
                } else {
                    j++;
                }
            }
            return n;
        }
        return i;
    }

    private static int skipWsAndComments(String s, int i) {
        int n = s.length();
        while (i < n) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (ch == '/' && i + 1 < n && (s.charAt(i + 1) == '/' || s.charAt(i + 1) == '*')) {
                i = skipCommentOrLiteral(s, i);
                continue;
            }
            break;
        }
        return i;
    }

    private static int findEnumOpenBrace(String s, int i) {
        int n = s.length();
        int angleDepth = 0;
        while (i < n) {
            int next = skipCommentOrLiteral(s, i);
            if (next > i) {
                i = next;
                continue;
            }
            char ch = s.charAt(i);
            if (ch == '<') {
                angleDepth++;
                i++;
            } else if (ch == '>' && angleDepth > 0) {
                angleDepth--;
                i++;
            } else if (ch == '{' && angleDepth == 0) {
                return i;
            } else if (angleDepth == 0 && (ch == ';' || ch == ')' || ch == '=')) {
                return -1;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static boolean enumBodyNeedsSemicolon(String s, int bodyStart) {
        int n = s.length();
        int p = skipLeadingAnnotations(s, bodyStart);
        if (p >= n) {
            return false;
        }
        char ch = s.charAt(p);
        if (ch == ';' || ch == '}') {
            return false;
        }
        if (ch == '<' || ch == '{') {
            return true;
        }
        if (!Character.isJavaIdentifierStart(ch)) {
            return false;
        }
        int tokEnd = p + 1;
        while (tokEnd < n && Character.isJavaIdentifierPart(s.charAt(tokEnd))) {
            tokEnd++;
        }
        String tok = s.substring(p, tokEnd);
        if (ENUM_MEMBER_START_KEYWORDS.contains(tok)) {
            return true;
        }
        int after = skipWsAndComments(s, tokEnd);
        if (after >= n) {
            return false;
        }
        char nextCh = s.charAt(after);
        return nextCh == '<' || nextCh == '[' || nextCh == '.' || Character.isJavaIdentifierStart(nextCh);
    }

    private static int skipLeadingAnnotations(String s, int i) {
        int n = s.length();
        while (true) {
            i = skipWsAndComments(s, i);
            if (i >= n || s.charAt(i) != '@') {
                return i;
            }
            i++;
            while (i < n) {
                i = skipWsAndComments(s, i);
                if (i < n && Character.isJavaIdentifierStart(s.charAt(i))) {
                    while (i < n && Character.isJavaIdentifierPart(s.charAt(i))) {
                        i++;
                    }
                    int dotPos = skipWsAndComments(s, i);
                    if (dotPos < n && s.charAt(dotPos) == '.') {
                        i = dotPos + 1;
                        continue;
                    }
                }
                break;
            }
            i = skipWsAndComments(s, i);
            if (i < n && s.charAt(i) == '(') {
                int depth = 0;
                while (i < n) {
                    int next = skipCommentOrLiteral(s, i);
                    if (next > i) {
                        i = next;
                        continue;
                    }
                    char ch = s.charAt(i);
                    if (ch == '(') {
                        depth++;
                    } else if (ch == ')') {
                        depth--;
                        if (depth == 0) {
                            i++;
                            break;
                        }
                    }
                    i++;
                }
            }
        }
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
            if (varType.isWildcardType() || varType.isVarType()) {
                continue;
            }
            String varTypeStr;
            if (varType.isPrimitiveType()) {
                varTypeStr = "java.lang." + varType.asPrimitiveType().toBoxedType().asString();
            } else {
                varTypeStr = varType.asString();
                if ("Object".equals(varTypeStr) || "java.lang.Object".equals(varTypeStr)) {
                    continue;
                }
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
            Optional<ResolvedReferenceTypeDeclaration> declOpt = rrt.getTypeDeclaration();
            if (declOpt.isEmpty()) {
                continue;
            }
            ResolvedReferenceTypeDeclaration decl = declOpt.get();
            if (decl.getTypeParameters().isEmpty() || !implementsIterable(decl)) {
                continue;
            }
            boolean isErased = rrt.isRawType();
            if (!isErased) {
                List<ResolvedType> tpv = rrt.typeParametersValues();
                if (tpv.size() == 1 && isJavaLangObject(tpv.get(0))) {
                    isErased = true;
                }
            }
            if (!isErased) {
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

    private static int normalizeRawPropertyEnums(CompilationUnit cu) {
        int count = 0;
        boolean importsPropertyEnum = cu.getImports().stream().anyMatch(imp -> !imp.isStatic() && (
            "net.minecraft.block.properties.PropertyEnum".equals(imp.getNameAsString())
                || (imp.isAsterisk() && "net.minecraft.block.properties".equals(imp.getNameAsString()))
        ));
        for (VariableDeclarator vd : cu.findAll(VariableDeclarator.class)) {
            Node parent = vd.getParentNode().orElse(null);
            int siblingCount = parent instanceof FieldDeclaration
                ? ((FieldDeclaration) parent).getVariables().size()
                : (parent instanceof VariableDeclarationExpr ? ((VariableDeclarationExpr) parent).getVariables().size() : 0);
            if (siblingCount != 1 || !vd.getType().isClassOrInterfaceType() || vd.getInitializer().isEmpty()) {
                continue;
            }
            ClassOrInterfaceType declType = vd.getType().asClassOrInterfaceType();
            if (!"PropertyEnum".equals(declType.getNameAsString()) || declType.getTypeArguments().isPresent()) {
                continue;
            }
            boolean isPropertyEnumType = importsPropertyEnum
                || declType.getScope().map(s -> "net.minecraft.block.properties".equals(s.asString())).orElse(false);
            if (!isPropertyEnumType) {
                try {
                    ResolvedType resolved = declType.resolve();
                    if (resolved.isReferenceType()
                        && "net.minecraft.block.properties.PropertyEnum".equals(resolved.asReferenceType().getQualifiedName())) {
                        isPropertyEnumType = true;
                    }
                } catch (Exception ignored) {
                }
            }
            if (!isPropertyEnumType) {
                continue;
            }

            Expression init = vd.getInitializer().get();
            if (init.isMethodCallExpr()) {
                MethodCallExpr call = init.asMethodCallExpr();
                boolean validScope = call.getScope()
                    .map(s -> "PropertyEnum".equals(s.toString()) || "net.minecraft.block.properties.PropertyEnum".equals(s.toString()))
                    .orElse(false);
                if (validScope && "create".equals(call.getNameAsString())
                    && call.getArguments().size() >= 2 && call.getArguments().get(1).isClassExpr()) {
                    Type argType = call.getArguments().get(1).asClassExpr().getType();
                    if (argType.isClassOrInterfaceType()) {
                        declType.setTypeArguments(new NodeList<>(argType.asClassOrInterfaceType().clone()));
                        count++;
                    }
                }
            } else if (init.isObjectCreationExpr()) {
                ObjectCreationExpr oce = init.asObjectCreationExpr();
                if ("PropertyEnum".equals(oce.getType().getNameAsString())
                    && oce.getArguments().size() >= 2 && oce.getArguments().get(1).isClassExpr()) {
                    Type argType = oce.getArguments().get(1).asClassExpr().getType();
                    if (argType.isClassOrInterfaceType()) {
                        ClassOrInterfaceType enumType = argType.asClassOrInterfaceType().clone();
                        declType.setTypeArguments(new NodeList<>(enumType));
                        if (oce.getType().getTypeArguments().isEmpty()) {
                            oce.getType().setTypeArguments(new NodeList<>(enumType.clone()));
                        }
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static boolean isJavaLangObject(ResolvedType type) {
        return type.isReferenceType() && "java.lang.Object".equals(type.asReferenceType().getQualifiedName());
    }

    private static String boxedName(ResolvedPrimitiveType pt) {
        switch (pt) {
            case INT: return "java.lang.Integer";
            case LONG: return "java.lang.Long";
            case FLOAT: return "java.lang.Float";
            case DOUBLE: return "java.lang.Double";
            case SHORT: return "java.lang.Short";
            case BYTE: return "java.lang.Byte";
            case CHAR: return "java.lang.Character";
            case BOOLEAN: return "java.lang.Boolean";
            default: return null;
        }
    }

    private static int normalizeGenericArrayLength(CompilationUnit cu) {
        int count = 0;
        for (FieldAccessExpr fa : new ArrayList<>(cu.findAll(FieldAccessExpr.class))) {
            if (!"length".equals(fa.getNameAsString())) {
                continue;
            }
            ResolvedType scopeType;
            try {
                scopeType = fa.getScope().calculateResolvedType();
            } catch (Exception ex) {
                continue;
            }
            if (scopeType.isArray() || scopeType.isPrimitive()) {
                continue;
            }
            boolean needsArrayCast = scopeType.isTypeVariable() || isJavaLangObject(scopeType);
            if (!needsArrayCast) {
                continue;
            }
            try {
                Expression wrapped = StaticJavaParser.parseExpression("((java.lang.Object[]) (" + fa.getScope() + "))");
                fa.setScope(wrapped);
                count++;
            } catch (Exception ignored) {
            }
        }
        return count;
    }

    private static int normalizeRawPrimitiveCasts(CompilationUnit cu) {
        int count = 0;
        for (ArrayAccessExpr ae : new ArrayList<>(cu.findAll(ArrayAccessExpr.class))) {
            Expression index = ae.getIndex();
            try {
                ResolvedType idxType = index.calculateResolvedType();
                if (isJavaLangObject(idxType)) {
                    ae.setIndex(StaticJavaParser.parseExpression("((java.lang.Integer) (" + index + "))"));
                    count++;
                }
            } catch (Exception ignored) {
            }
        }
        for (AssignExpr assign : new ArrayList<>(cu.findAll(AssignExpr.class))) {
            AssignExpr.Operator op = assign.getOperator();
            if (op != AssignExpr.Operator.PLUS
                && op != AssignExpr.Operator.MINUS
                && op != AssignExpr.Operator.MULTIPLY
                && op != AssignExpr.Operator.DIVIDE
                && op != AssignExpr.Operator.REMAINDER) {
                continue;
            }
            try {
                ResolvedType lhs = assign.getTarget().calculateResolvedType();
                ResolvedType rhs = assign.getValue().calculateResolvedType();
                if (lhs.isPrimitive() && lhs.asPrimitive() != ResolvedPrimitiveType.BOOLEAN && isJavaLangObject(rhs)) {
                    String boxed = boxedName(lhs.asPrimitive());
                    if (boxed != null) {
                        assign.setValue(StaticJavaParser.parseExpression("((" + boxed + ") (" + assign.getValue() + "))"));
                        count++;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        for (BinaryExpr bin : new ArrayList<>(cu.findAll(BinaryExpr.class))) {
            BinaryExpr.Operator op = bin.getOperator();
            boolean isEquality = op == BinaryExpr.Operator.EQUALS || op == BinaryExpr.Operator.NOT_EQUALS;
            boolean isOrdering = op == BinaryExpr.Operator.LESS
                || op == BinaryExpr.Operator.GREATER
                || op == BinaryExpr.Operator.LESS_EQUALS
                || op == BinaryExpr.Operator.GREATER_EQUALS;
            if (!isEquality && !isOrdering) {
                continue;
            }
            try {
                ResolvedType lt = bin.getLeft().calculateResolvedType();
                ResolvedType rt = bin.getRight().calculateResolvedType();
                if (lt.isPrimitive()
                    && (isEquality || lt.asPrimitive() != ResolvedPrimitiveType.BOOLEAN)
                    && !bin.getRight().isNullLiteralExpr()
                    && isJavaLangObject(rt)) {
                    String boxed = boxedName(lt.asPrimitive());
                    if (boxed != null) {
                        bin.setRight(StaticJavaParser.parseExpression("((" + boxed + ") (" + bin.getRight() + "))"));
                        count++;
                    }
                } else if (rt.isPrimitive()
                    && (isEquality || rt.asPrimitive() != ResolvedPrimitiveType.BOOLEAN)
                    && !bin.getLeft().isNullLiteralExpr()
                    && isJavaLangObject(lt)) {
                    String boxed = boxedName(rt.asPrimitive());
                    if (boxed != null) {
                        bin.setLeft(StaticJavaParser.parseExpression("((" + boxed + ") (" + bin.getLeft() + "))"));
                        count++;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return count;
    }

    private static Expression maybeWrapWideExpr(ResolvedType targetType, Expression val) {
        if (val.isNullLiteralExpr()
            || val.isCastExpr()
            || val.isLambdaExpr()
            || val.isMethodReferenceExpr()
            || val.isArrayInitializerExpr()
            || !targetType.isReferenceType()) {
            return null;
        }
        ResolvedReferenceType tRef = targetType.asReferenceType();
        String tName = tRef.getQualifiedName();
        if ("java.lang.Object".equals(tName) || "java.lang.Comparable".equals(tName)) {
            return null;
        }
        Optional<ResolvedReferenceTypeDeclaration> tDeclOpt = tRef.getTypeDeclaration();
        if (tDeclOpt.isEmpty() || tDeclOpt.get().isAnonymousClass()) {
            return null;
        }
        boolean assignableFromWide = false;
        try {
            ResolvedType valType = val.calculateResolvedType();
            if (valType.isReferenceType()) {
                ResolvedReferenceType vRef = valType.asReferenceType();
                String vName = vRef.getQualifiedName();
                if (("java.lang.Object".equals(vName) || "java.lang.Comparable".equals(vName))
                    && !tRef.isAssignableBy(vRef) && vRef.isAssignableBy(tRef)) {
                    assignableFromWide = true;
                }
            } else if (valType.isTypeVariable()) {
                if (!tRef.isAssignableBy(valType)) {
                    assignableFromWide = true;
                }
            }
        } catch (Exception unresolvedEx) {
            if (val.isMethodCallExpr()) {
                MethodCallExpr mc = val.asMethodCallExpr();
                if (mc.getScope().isPresent() && mc.getArguments().size() == 1) {
                    try {
                        ResolvedType scopeType = mc.getScope().get().calculateResolvedType();
                        ResolvedType argType = mc.getArgument(0).calculateResolvedType();
                        if (scopeType.isReferenceType() && argType.isReferenceType()) {
                            ResolvedReferenceType argRef = argType.asReferenceType();
                            boolean argRawOrTypeVar = argRef.isRawType()
                                || argRef.typeParametersValues().stream().anyMatch(tp -> tp.isTypeVariable() || tp.isWildcard());
                            if (argRawOrTypeVar) {
                                boolean tIsComparable = tRef.getAllAncestors().stream()
                                    .anyMatch(a -> "java.lang.Comparable".equals(a.getQualifiedName()));
                                for (ResolvedMethodDeclaration m : scopeType.asReferenceType().getAllMethods()) {
                                    if (!m.getName().equals(mc.getNameAsString()) || m.getNumberOfParams() != 1) {
                                        continue;
                                    }
                                    ResolvedType retType = m.getReturnType();
                                    if (retType.isTypeVariable()) {
                                        if (tIsComparable || retType.asTypeParameter().getBounds().isEmpty()) {
                                            assignableFromWide = true;
                                            break;
                                        }
                                    } else if (retType.isReferenceType()) {
                                        String rName = retType.asReferenceType().getQualifiedName();
                                        if ("java.lang.Object".equals(rName)
                                            || ("java.lang.Comparable".equals(rName) && tIsComparable)) {
                                            assignableFromWide = true;
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return assignableFromWide ? StaticJavaParser.parseExpression("((" + tName + ") (" + val + "))") : null;
    }

    private static int normalizeNarrowedAssignments(CompilationUnit cu) {
        int count = 0;
        for (AssignExpr assign : new ArrayList<>(cu.findAll(AssignExpr.class))) {
            if (assign.getOperator() != AssignExpr.Operator.ASSIGN) {
                continue;
            }
            try {
                Expression wrapped = maybeWrapWideExpr(assign.getTarget().calculateResolvedType(), assign.getValue());
                if (wrapped != null) {
                    assign.setValue(wrapped);
                    count++;
                }
            } catch (Exception ignored) {
            }
        }
        for (VariableDeclarator vd : new ArrayList<>(cu.findAll(VariableDeclarator.class))) {
            if (vd.getInitializer().isEmpty()) {
                continue;
            }
            try {
                Expression wrapped = maybeWrapWideExpr(vd.getType().resolve(), vd.getInitializer().get());
                if (wrapped != null) {
                    vd.setInitializer(wrapped);
                    count++;
                }
            } catch (Exception ignored) {
            }
        }
        return count;
    }

    private static String extractFirstTypeVarName(ResolvedType t) {
        if (t.isTypeVariable()) {
            return t.asTypeParameter().getName();
        }
        if (t.isReferenceType()) {
            for (ResolvedType arg : t.asReferenceType().typeParametersValues()) {
                if (arg.isTypeVariable()) {
                    return arg.asTypeParameter().getName();
                }
            }
        }
        return null;
    }

    private static int normalizeWildcardMethodArgs(CompilationUnit cu) {
        int count = 0;
        for (MethodCallExpr call : new ArrayList<>(cu.findAll(MethodCallExpr.class))) {
            NodeList<Expression> args = call.getArguments();
            if (args.size() < 2) {
                continue;
            }
            List<ResolvedType> argTypes = new ArrayList<>(args.size());
            boolean hasWildcardRef = false;
            boolean hasObjectArg = false;
            for (Expression arg : args) {
                try {
                    ResolvedType at = arg.calculateResolvedType();
                    argTypes.add(at);
                    if (at.isReferenceType()) {
                        if ("java.lang.Object".equals(at.asReferenceType().getQualifiedName())) {
                            hasObjectArg = true;
                        }
                        if (at.asReferenceType().typeParametersValues().stream().anyMatch(ResolvedType::isWildcard)) {
                            hasWildcardRef = true;
                        }
                    }
                } catch (Exception ex) {
                    argTypes.add(null);
                }
            }
            if (!hasWildcardRef || !hasObjectArg) {
                continue;
            }

            Set<ResolvedMethodDeclaration> candidates = new HashSet<>();
            try {
                if (call.getScope().isPresent()) {
                    ResolvedType sc = call.getScope().get().calculateResolvedType();
                    if (sc.isReferenceType() && sc.asReferenceType().getTypeDeclaration().isPresent()) {
                        for (ResolvedMethodDeclaration m : sc.asReferenceType().getTypeDeclaration().get().getDeclaredMethods()) {
                            if (m.getName().equals(call.getNameAsString()) && m.getNumberOfParams() == args.size()) {
                                candidates.add(m);
                            }
                        }
                    }
                } else {
                    call.findAncestor(TypeDeclaration.class).ifPresent(td -> {
                        try {
                            for (ResolvedMethodDeclaration m : td.resolve().getDeclaredMethods()) {
                                if (m.getName().equals(call.getNameAsString()) && m.getNumberOfParams() == args.size()) {
                                    candidates.add(m);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    });
                }
            } catch (Exception ignored) {
            }
            if (candidates.isEmpty()) {
                continue;
            }

            for (int i = 0; i < args.size(); i++) {
                ResolvedType at = argTypes.get(i);
                if (at == null || !at.isReferenceType()) {
                    continue;
                }
                ResolvedReferenceType art = at.asReferenceType();
                if (art.typeParametersValues().stream().noneMatch(ResolvedType::isWildcard)) {
                    continue;
                }
                final int wildIdx = i;
                boolean pairsWithObject = candidates.stream().anyMatch(m -> {
                    try {
                        String wildTv = extractFirstTypeVarName(m.getParam(wildIdx).getType());
                        if (wildTv == null) {
                            return false;
                        }
                        for (int j = 0; j < args.size(); j++) {
                            if (j == wildIdx) continue;
                            ResolvedType jt = argTypes.get(j);
                            if (jt != null && isJavaLangObject(jt)) {
                                String otherTv = extractFirstTypeVarName(m.getParam(j).getType());
                                if (wildTv.equals(otherTv)) {
                                    return true;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    return false;
                });
                if (pairsWithObject) {
                    try {
                        String rawQname = art.getQualifiedName();
                        Expression argExpr = args.get(i);
                        call.setArgument(i, StaticJavaParser.parseExpression("((" + rawQname + ") (" + argExpr + "))"));
                        count++;
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return count;
    }

    private static int normalizeInnerCtorOuterThis(CompilationUnit cu) {
        int count = 0;
        for (ObjectCreationExpr oce : new ArrayList<>(cu.findAll(ObjectCreationExpr.class))) {
            if (oce.getScope().isPresent() || oce.getArguments().isEmpty()) {
                continue;
            }
            ResolvedType innerType;
            try {
                innerType = oce.getType().resolve();
            } catch (Exception ex) {
                continue;
            }
            if (!innerType.isReferenceType()) {
                continue;
            }
            Optional<ResolvedReferenceTypeDeclaration> innerDeclOpt = innerType.asReferenceType().getTypeDeclaration();
            if (innerDeclOpt.isEmpty()) {
                continue;
            }
            ResolvedReferenceTypeDeclaration innerDecl = innerDeclOpt.get();
            if (!innerDecl.isClass() || innerDecl.isAnonymousClass()) {
                continue;
            }
            Optional<ResolvedReferenceTypeDeclaration> outerDeclOpt;
            try {
                outerDeclOpt = innerDecl.containerType();
            } catch (Exception ex) {
                continue;
            }
            if (outerDeclOpt.isEmpty()) {
                continue;
            }
            ResolvedReferenceTypeDeclaration outerDecl = outerDeclOpt.get();
            Expression firstArg = oce.getArguments().get(0);
            ResolvedType firstArgType;
            try {
                firstArgType = firstArg.calculateResolvedType();
                if (!outerDecl.isAssignableBy(firstArgType)) {
                    continue;
                }
            } catch (Exception ex) {
                continue;
            }
            int argCount = oce.getArguments().size();
            boolean hasSyntheticOuterField = false;
            try {
                String outerQName = outerDecl.getQualifiedName();
                hasSyntheticOuterField = innerDecl.getDeclaredFields().stream().anyMatch(f -> {
                    if (f.isStatic()) return false;
                    String fn = f.getName();
                    if (!fn.startsWith("this$") && !fn.startsWith("field_")) return false;
                    try {
                        ResolvedType ft = f.getType();
                        return ft.isReferenceType() && ft.asReferenceType().getQualifiedName().equals(outerQName);
                    } catch (Exception ex) {
                        return false;
                    }
                });
            } catch (Exception ignored) {
            }
            boolean matchSourceInner = false;
            boolean matchBytecodeInner = false;
            try {
                List<ResolvedConstructorDeclaration> ctors = innerDecl.getConstructors();
                if (hasSyntheticOuterField) {
                    matchBytecodeInner = ctors.stream().anyMatch(c ->
                        c.getNumberOfParams() == argCount
                            && c.getParam(0).getType().isReferenceType()
                            && c.getParam(0).getType().asReferenceType().getQualifiedName().equals(outerDecl.getQualifiedName())
                    );
                } else {
                    boolean hasExact = ctors.stream().anyMatch(c -> c.getNumberOfParams() == argCount);
                    boolean hasMinusOne = ctors.stream().anyMatch(c -> c.getNumberOfParams() == argCount - 1);
                    matchSourceInner = !hasExact && hasMinusOne;
                }
            } catch (Exception ignored) {
            }
            if (!matchSourceInner && !matchBytecodeInner) {
                continue;
            }
            Expression scopeExpr = firstArg.clone();
            oce.getArguments().remove(0);
            oce.setScope(scopeExpr);
            count++;
        }
        return count;
    }
}
