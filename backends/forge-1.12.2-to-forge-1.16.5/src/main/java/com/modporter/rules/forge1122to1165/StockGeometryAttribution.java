package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;

/**
 * Attribute a complete Java 8 source set. Compare only supported geometry contracts;
 * the caller supplies the exact postimages of disjoint, independently verified roles.
 */
final class StockGeometryAttribution {
    private static final String MATH = "net.minecraft.util.math.";
    private static final String D = MATH + "Vec3d", I = MATH + "Vec3i", F = "net.minecraft.util.EnumFacing";
    private static final String BLOCK = MATH + "BlockPos", FLOOR = MATH + "MathHelper";
    private static final Map<String,String> MOVES = Map.of(
        D, MATH + "vector.Vector3d", I, MATH + "vector.Vector3i", F, "net.minecraft.util.Direction");
    private static final List<String> FACES = List.of("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST");
    private static final List<String> AXES = List.of("x", "y", "z");
    private static final Set<String> READS = Set.of("getX", "getY", "getZ");

    private StockGeometryAttribution() {}

    public record Edit(int start, int end, int line, String before, String after) {}
    public record Plan(List<Edit> edits, List<String> evidence) {}

    static Map<Path, Plan> inspect(List<Path> binaries, Map<Path, String> input, Set<Path> selected,
                                   boolean legacy, boolean shared) throws IOException {
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, binaries);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var sources = new ArrayList<JavaFileObject>();
            input.forEach((path, text) -> sources.add(new SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored) { return text; }
            }));
            var task = (JavacTask) compiler.getTask(null, fm, diagnostics,
                List.of("--release", "8", "-proc:none", "-implicit:none"), null, sources);
            var parsed = task.parse();
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) require(d.getKind() != Diagnostic.Kind.ERROR,
                (legacy ? "Source" : "Target") + " geometry attribution: " + d.getMessage(Locale.ROOT));
            var trees = Trees.instance(task);
            var nativeTypes = new HashMap<TypeElement, String>();
            for (String old : List.of(D, I, F, BLOCK, FLOOR)) {
                String name = legacy ? old : MOVES.getOrDefault(old, old);
                TypeElement type = task.getElements().getTypeElement(name);
                require(type != null && trees.getPath(type) == null && type.getModifiers().contains(Modifier.PUBLIC),
                    "Not a public binary geometry owner: " + name);
                if (old.equals(F)) require(type.getEnclosedElements().stream()
                    .filter(e -> e.getKind() == ElementKind.ENUM_CONSTANT).map(e -> e.getSimpleName().toString())
                    .toList().equals(FACES), "Different native direction constants");
                nativeTypes.put(type, old);
            }
            // Inferred or reference-based escapes need not spell the old type anywhere.
            // A caller can observe an unchanged-looking Object, class name or overload.
            for (var unit : parsed) {
                new TreePathScanner<Void,Void>() {
                    private boolean moves(javax.lang.model.type.TypeMirror type) {
                        if (shared && type instanceof javax.lang.model.type.ArrayType array)
                            return moves(array.getComponentType());
                        if (shared && type instanceof javax.lang.model.type.DeclaredType generic &&
                                generic.getTypeArguments().stream().anyMatch(this::moves)) return true;
                        var t = task.getTypes().asElement(task.getTypes().erasure(type));
                        return MOVES.containsKey(nativeTypes.getOrDefault(t, ""));
                    }
                    private void boundary(Tree site) {
                        var symbol = trees.getElement(getCurrentPath());
                        if (!(symbol instanceof ExecutableElement method)) return;
                        if (site instanceof MethodInvocationTree &&
                            method.getSimpleName().contentEquals("getDirectionVec") &&
                            F.equals(nativeTypes.get(method.getEnclosingElement())) && selected.contains(path(unit))) return;
                        require(!moves(method.getReturnType()) &&
                            method.getParameters().stream().noneMatch(p -> moves(p.asType())),
                            "A caller crosses an unbound vector or direction boundary");
                    }
                    private Path path(CompilationUnitTree inputUnit) { return Path.of(inputUnit.getSourceFile().toUri()); }
                    @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                        boundary(node);
                        return super.visitMethodInvocation(node,unused);
                    }
                    @Override public Void visitNewClass(NewClassTree node, Void unused) {
                        var parent = getCurrentPath().getParentPath();
                        if (parent.getLeaf() instanceof VariableTree &&
                                trees.getElement(parent).getKind() == ElementKind.ENUM_CONSTANT &&
                                selected.contains(path(unit))) {
                            var constructor = (ExecutableElement) trees.getElement(getCurrentPath());
                            require(node.getClassBody() == null && !node.getArguments().isEmpty() &&
                                constructor.getParameters().size() == node.getArguments().size() &&
                                constructor.getParameters().stream().allMatch(p ->
                                    F.equals(nativeTypes.get(task.getTypes().asElement(p.asType())))) &&
                                node.getArguments().stream().allMatch(a -> a instanceof MemberSelectTree &&
                                    trees.getElement(new TreePath(getCurrentPath(), a)).getKind() == ElementKind.ENUM_CONSTANT),
                                "Only literal native directions can construct a geometry enum");
                        } else {
                            boundary(node);
                        }
                        return super.visitNewClass(node,unused);
                    }
                    private void fieldBoundary() {
                        if (shared && !selected.contains(path(unit))) {
                            var member = trees.getElement(getCurrentPath());
                            if (member instanceof VariableElement field) require(!moves(field.asType()),
                                "An unselected peer uses a direction table or migrated value");
                        }
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                        fieldBoundary();
                        return super.visitMemberSelect(node, unused);
                    }
                    @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                        fieldBoundary();
                        return super.visitIdentifier(node, unused);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                        boundary(node);
                        return super.visitMemberReference(node,unused);
                    }
                }.scan(unit,null);
            }
            var result = new LinkedHashMap<Path, Plan>();
            for (var unit : parsed) {
                Path path = Path.of(unit.getSourceFile().toUri());
                if (!selected.contains(path)) continue;
                if (shared && unit.getTypeDecls().size() == 1 &&
                    unit.getTypeDecls().get(0).getKind() == Tree.Kind.CLASS &&
                    unit.getImports().stream().anyMatch(i -> i.getQualifiedIdentifier().toString()
                        .equals(legacy ? F : MOVES.get(F)))) {
                    result.put(path, StockDirectionTableAttribution.inspect(task, trees, unit, input.get(path), legacy));
                    continue;
                }
                var check = new Check(task, trees, unit, nativeTypes, input.get(path), legacy);
                check.scan(unit, null);
                result.put(path, check.finish());
            }
            require(result.keySet().equals(selected), "Incomplete geometry source inventory");
            return result;
        }
    }

    private static final class Check extends TreePathScanner<Void,Void> {
        final JavacTask task;
        final Trees trees;
        final CompilationUnitTree unit;
        final Map<TypeElement,String> roles;
        final String source;
        final boolean legacy;
        final Map<String, Integer> uses = new HashMap<>();
        final Set<Tree> proven = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Element> inputs = new HashSet<>();
        final Set<Element> offsets = new HashSet<>();
        final List<Edit> edits = new ArrayList<>();
        final List<String> evidence = new ArrayList<>();

        Check(JavacTask task, Trees trees, CompilationUnitTree unit, Map<TypeElement,String> roles,
              String source, boolean legacy) {
            this.task = task; this.trees = trees; this.unit = unit; this.roles = roles;
            this.source = source; this.legacy = legacy;
            require(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                "Expected a self-contained geometry declaration");
            var declaration = (ClassTree) unit.getTypeDecls().get(0);
            var owner = (TypeElement) symbol(declaration);
            require((owner.getKind() == ElementKind.CLASS || owner.getKind() == ElementKind.ENUM) &&
                declaration.getExtendsClause() == null && declaration.getTypeParameters().isEmpty() &&
                owner.getInterfaces().stream().allMatch(i -> canonical(i).equals("java.lang.Cloneable")),
                "A geometry owner must not inherit a changed API");
        }

        private TreePath path(Tree node) { return Objects.requireNonNull(TreePath.getPath(unit, node)); }
        private Element symbol(Tree node) { return trees.getElement(path(node)); }
        private String type(Tree node) {
            var element = task.getTypes().asElement(trees.getTypeMirror(path(node)));
            return roles.getOrDefault(element, "");
        }
        private String name(Element element) {
            if (element instanceof TypeElement owner) return roles.getOrDefault(owner, owner.getQualifiedName().toString());
            return element.toString();
        }
        private String canonical(javax.lang.model.type.TypeMirror type) {
            var erased = task.getTypes().erasure(type);
            var owner = task.getTypes().asElement(erased);
            return owner instanceof TypeElement ? name(owner) : erased.toString();
        }
        private void record(ExecutableElement call) {
            var owner = name(call.getEnclosingElement());
            var method = call.getSimpleName().toString();
            var signature = call.getParameters().stream().map(a -> canonical(a.asType())).toList();
            var output = canonical(call.getReturnType());
            var key = owner + "." + method + signature + ":" + output;
            if (owner.startsWith("net.minecraft.")) {
                boolean permitted = switch (owner) {
                    case D -> method.equals("<init>") && signature.equals(List.of("double","double","double"));
                    case I -> READS.contains(method) && signature.isEmpty() && output.equals("int");
                    case F -> method.equals("getDirectionVec") && signature.isEmpty() && output.equals(I);
                    case BLOCK -> method.equals("<init>") && signature.equals(List.of("int","int","int"));
                    case FLOOR -> method.equals("floor") && signature.equals(List.of("double")) &&
                        output.equals("int") && call.getModifiers().contains(Modifier.STATIC);
                    default -> false;
                };
                require(permitted && call.getModifiers().contains(Modifier.PUBLIC), "Unproved stock geometry call: " + key);
            }
            evidence.add("call:" + key + ":" + call.getModifiers().contains(Modifier.STATIC));
        }
        private void change(Tree node, String role, boolean full) {
            String before = role, after = MOVES.get(role);
            if (!full) {
                before = before.substring(before.lastIndexOf('.') + 1);
                after = after.substring(after.lastIndexOf('.') + 1);
            }
            var positions = trees.getSourcePositions();
            int start = Math.toIntExact(positions.getStartPosition(unit,node));
            int end = Math.toIntExact(positions.getEndPosition(unit,node));
            require(start >= 0 && end > start && source.substring(start,end).equals(legacy ? before : after),
                "Noncanonical geometry token or embedded comment");
            evidence.add((full ? "import:" : "type:") + role);
            if (legacy) edits.add(new Edit(start,end,Math.toIntExact(unit.getLineMap().getLineNumber(start)),before,after));
        }

        @Override public Void visitClass(ClassTree declaration, Void unused) {
            require(declaration == unit.getTypeDecls().get(0), "Nested geometry owners are not supported");
            return super.visitClass(declaration, unused);
        }

        @Override public Void visitImport(ImportTree imp, Void unused) {
            var selected = imp.getQualifiedIdentifier();
            String imported = selected.toString();
            for (String old : MOVES.keySet()) {
                String owner = legacy ? old : MOVES.get(old);
                if (imported.equals(owner)) {
                    require(!imp.isStatic() && uses.put(old,0) == null && old.equals(roles.get(symbol(selected))),
                        "Ambiguous geometry import");
                    change(selected,old,true);
                    return null;
                }
            }
            require(!imported.endsWith(".*") && !imp.isStatic() &&
                (!imported.startsWith("net.minecraft.") || imported.equals(BLOCK) || imported.equals(FLOOR)),
                "Unsupported or wildcard import in geometry owner");
            return null;
        }

        @Override public Void visitMethod(MethodTree method, Void unused) {
            if (method.getReturnType() != null && D.equals(type(method.getReturnType()))) {
                var statements = Objects.requireNonNull(method.getBody()).getStatements();
                require(statements.size() == 1 && statements.get(0) instanceof ReturnTree ret &&
                    ret.getExpression() instanceof NewClassTree, "A geometry factory must return its own fresh vector");
                var creation = (NewClassTree)((ReturnTree)statements.get(0)).getExpression();
                require(creation.getClassBody() == null && D.equals(type(creation)) && creation.getArguments().size() == 3,
                    "Expected a direct three-component vector factory");
                for (var arg : creation.getArguments()) {
                    TypeKind kind = trees.getTypeMirror(path(arg)).getKind();
                    require(Set.of(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG).contains(kind),
                        "A floating vector argument can preserve negative zero only on the target");
                }
                proven.add(method.getReturnType());
                proven.add(creation.getIdentifier());
            }
            for (var parameter : method.getParameters()) {
                String role = type(parameter.getType());
                if (role.equals(D)) {
                    floorCarrier(method,parameter);
                    proven.add(parameter.getType());
                    inputs.add(symbol(parameter));
                }
                if (role.equals(F)) {
                    require(method.getReturnType() == null &&
                        symbol(method).getEnclosingElement().getKind() == ElementKind.ENUM &&
                        method.getParameters().stream().allMatch(p -> F.equals(type(p.getType()))),
                        "Direction parameters must be private to a literal enum constructor");
                    inputs.add(symbol(parameter));
                    proven.add(parameter.getType());
                }
            }
            return super.visitMethod(method,unused);
        }

        private void floorCarrier(MethodTree method, VariableTree parameter) {
            require(method.getReturnType() == null && method.getParameters().size() == 1 &&
                method.getBody().getStatements().size() == 1, "Expected a direct vector constructor");
            var action = method.getBody().getStatements().get(0);
            require(action instanceof ExpressionStatementTree statement &&
                statement.getExpression() instanceof MethodInvocationTree, "Expected delegation to an owned floor constructor");
            var delegate = (MethodInvocationTree)((ExpressionStatementTree)action).getExpression();
            require(delegate.getMethodSelect().toString().equals("this") && delegate.getArguments().size() == 3,
                "Require a three-axis delegation");
            var target = (ExecutableElement)symbol(delegate);
            require(target.getEnclosingElement().equals(symbol(method).getEnclosingElement()) &&
                target.getParameters().stream().map(p -> p.asType().getKind()).toList()
                    .equals(List.of(TypeKind.DOUBLE,TypeKind.DOUBLE,TypeKind.DOUBLE)), "Different floor overload");
            var sink = trees.getTree(target);
            var statements = sink.getBody().getStatements();
            require(statements.size() == 4 && statements.get(0) instanceof ExpressionStatementTree first &&
                first.getExpression() instanceof MethodInvocationTree init && init.getMethodSelect().toString().equals("super") &&
                init.getArguments().isEmpty(), "Unexpected floor constructor initialization");
            var seen = new HashSet<Element>();
            for (int i = 0; i < 3; i++) {
                var read = delegate.getArguments().get(i);
                require(read instanceof MemberSelectTree field && field.getIdentifier().contentEquals(AXES.get(i)) &&
                    field.getExpression() instanceof IdentifierTree && symbol(field.getExpression()).equals(symbol(parameter)) &&
                    symbol(field).getModifiers().contains(Modifier.FINAL) && D.equals(roles.get(symbol(field).getEnclosingElement())),
                    "Only ordered final vector axes can enter the floor constructor");
                var line = statements.get(i+1);
                require(line instanceof ExpressionStatementTree statement && statement.getExpression() instanceof AssignmentTree,
                    "Unexpected work in the floor constructor");
                var assign = (AssignmentTree)((ExpressionStatementTree)line).getExpression();
                var field = symbol(assign.getVariable());
                require(field.getKind() == ElementKind.FIELD && field.getModifiers().contains(Modifier.FINAL) &&
                    field.getEnclosingElement().equals(target.getEnclosingElement()) && field.asType().getKind() == TypeKind.INT &&
                    seen.add(field) && assign.getExpression() instanceof MethodInvocationTree floor &&
                    floor.getMethodSelect() instanceof MemberSelectTree select && FLOOR.equals(roles.get(symbol(select.getExpression()))) &&
                    floor.getArguments().size() == 1 && floor.getArguments().get(0) instanceof IdentifierTree &&
                    symbol(floor.getArguments().get(0)).equals(target.getParameters().get(i)), "Noncanonical floor assignment");
            }
        }

        @Override public Void visitVariable(VariableTree variable, Void unused) {
            var element = symbol(variable);
            if (element.getKind() == ElementKind.LOCAL_VARIABLE && I.equals(type(variable.getType()))) {
                require(element.getModifiers().contains(Modifier.FINAL) &&
                    variable.getInitializer() instanceof MethodInvocationTree call &&
                    call.getMethodSelect() instanceof MemberSelectTree select && select.getIdentifier().contentEquals("getDirectionVec") &&
                    select.getExpression() instanceof IdentifierTree && inputs.contains(symbol(select.getExpression())),
                    "Only direct final direction offsets are supported");
                proven.add(variable.getType());
                proven.add(variable.getInitializer());
                offsets.add(element);
            }
            return super.visitVariable(variable,unused);
        }

        @Override public Void visitIdentifier(IdentifierTree id, Void unused) {
            var element = trees.getElement(getCurrentPath());
            var role = roles.get(element);
            if (role != null && MOVES.containsKey(role)) {
                require(uses.containsKey(role) && proven.contains(id), "Unsupported native geometry type use: " + role);
                uses.put(role,uses.get(role)+1);
                change(id,role,false);
            }
            if (inputs.contains(element) || offsets.contains(element)) {
                var parent = getCurrentPath().getParentPath().getLeaf();
                require(parent instanceof MemberSelectTree member && member.getExpression() == id,
                    "A direction or vector value escapes the checked geometry shape");
                var attr = ((MemberSelectTree)parent).getIdentifier().toString();
                require(offsets.contains(element) ? READS.contains(attr) :
                    type(id).equals(D) ? AXES.contains(attr) : attr.equals("getDirectionVec"),
                    "Unsupported geometry value consumer");
            }
            return super.visitIdentifier(id,unused);
        }

        @Override public Void visitMemberSelect(MemberSelectTree selection, Void unused) {
            var member = trees.getElement(getCurrentPath());
            if (member instanceof TypeElement t && MOVES.containsKey(roles.getOrDefault(t,""))) {
                throw new IllegalArgumentException("Geometry owners require one ordinary explicit import");
            }
            if (member instanceof VariableElement variable && roles.containsKey(variable.getEnclosingElement())) {
                var role = roles.get(variable.getEnclosingElement());
                if (role.equals(F)) {
                    var enclosing = getCurrentPath().getParentPath();
                    require(variable.getKind() == ElementKind.ENUM_CONSTANT && FACES.contains(variable.getSimpleName().toString()) &&
                        selection.getExpression() instanceof IdentifierTree && F.equals(roles.get(symbol(selection.getExpression()))) &&
                        enclosing.getLeaf() instanceof NewClassTree creation && creation.getArguments().contains(selection) &&
                        enclosing.getParentPath().getLeaf() instanceof VariableTree &&
                        trees.getElement(enclosing.getParentPath()).getKind() == ElementKind.ENUM_CONSTANT,
                        "Only native direction literals bound to enum constants are supported");
                    proven.add(selection.getExpression());
                } else {
                    require(role.equals(D) && AXES.contains(selection.getIdentifier().toString()) &&
                        inputs.contains(symbol(selection.getExpression())), "Unsupported geometry field");
                }
                evidence.add("field:" + role + "." + variable.getSimpleName());
            }
            return super.visitMemberSelect(selection,unused);
        }

        @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            var method = (ExecutableElement) trees.getElement(getCurrentPath());
            if (F.equals(roles.get(method.getEnclosingElement()))) {
                require(proven.contains(call), "A borrowed direction vector must not escape its local offset");
            }
            record(method);
            return super.visitMethodInvocation(call,unused);
        }

        @Override public Void visitNewClass(NewClassTree call, Void unused) {
            record((ExecutableElement)trees.getElement(getCurrentPath()));
            return super.visitNewClass(call,unused);
        }

        @Override public Void visitMemberReference(MemberReferenceTree reference, Void unused) {
            throw new IllegalArgumentException("Method references require a separate geometry proof");
        }

        Plan finish() {
            require(!uses.isEmpty() && uses.values().stream().allMatch(n -> n > 0) &&
                (!uses.containsKey(F) || uses.containsKey(I) && !offsets.isEmpty()),
                "Unused or incomplete geometry import");
            edits.sort(Comparator.comparingInt(Edit::start));
            return new Plan(List.copyOf(edits),List.copyOf(evidence));
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
}
