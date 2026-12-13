package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * Closed face projections. A face picks a local 2D transform and two exhaustive
 * switches convert coordinates. Preserve the original map, matrix aliases and
 * evaluation order. The old vector constructor, unlike its mapped counterpart,
 * converts negative zero to positive zero.
 */
final class PlanarDirectionAttribution extends TreePathScanner<Void, Void> {
    private static final String OLD_FACE = "net.minecraft.util.EnumFacing";
    private static final String NEW_FACE = "net.minecraft.util.Direction";
    private static final String OLD_POINT = "net.minecraft.util.math.Vec3d";
    private static final String NEW_POINT = "net.minecraft.util.math.vector.Vector3d";
    private static final Set<String> SIDES = Set.of("UP", "DOWN", "WEST", "EAST", "NORTH", "SOUTH");

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                   Set<Path> selected, boolean legacy) throws IOException {
        var matrices = new HashSet<TypeElement>();
        var result = session.compile(binaries, sources, selected, legacy, (unit, old) -> {
            var inspection = new PlanarDirectionAttribution(unit, old);
            var plan = inspection.prove();
            matrices.add(inspection.matrix);
            return plan;
        });
        session.compile(binaries, sources, Set.of(), legacy, (unit, old) -> {
            throw new AssertionError("No second migration");
        }, (unit, old) -> {
            if (selected.contains(Path.of(unit.declarations().getSourceFile().toUri()))) return;
            if (unit.declarations().getTypeDecls().size() == 1 &&
                unit.declarations().getTypeDecls().get(0) instanceof ClassTree declaration &&
                matrices.contains(unit.element(declaration))) matrixSource(unit, declaration);
            else SignedAxisAttribution.passive(unit, selected);
        });
        return result;
    }

    private final Unit unit;
    private final boolean legacy;
    private final ClassTree declaration;
    private final TypeElement owner, face, point, map, entry, enumMap, factory;
    private TypeElement builder, matrix, triple;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<Tree> spatial = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Tree> faceExpressions = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Element> controls = new HashSet<>();
    private final Map<Element, Set<Element>> coordinates = new HashMap<>();
    private int switches, reads, tables, allocations, projections, inverse;

    private PlanarDirectionAttribution(Unit unit, boolean legacy) {
        this.unit = unit;
        this.legacy = legacy;
        declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
        owner = (TypeElement) unit.element(declaration);
        face = unit.binary(legacy ? OLD_FACE : NEW_FACE);
        point = unit.binary(legacy ? OLD_POINT : NEW_POINT);
        map = unit.binary("java.util.Map");
        entry = unit.binary("java.util.Map.Entry");
        enumMap = unit.binary("java.util.EnumMap");
        factory = unit.binary("com.google.common.collect.Maps");
    }

    private boolean is(TypeMirror t, TypeElement kind) {
        return t instanceof DeclaredType d && d.asElement().equals(kind);
    }

    private String canonical(TypeMirror type) {
        return type.toString().replace(NEW_FACE, OLD_FACE).replace(NEW_POINT, OLD_POINT);
    }

    private void token(Tree node, String before, String after) {
        var delta = unit.span(node, legacy ? before : after, after);
        if (legacy) edits.add(delta);
        evidence.add("binding:" + before);
    }

    private static void plain(ClassTree type) {
        require(type.getKind() == Tree.Kind.CLASS && type.getTypeParameters().isEmpty() &&
            type.getExtendsClause() == null && type.getImplementsClause().isEmpty() &&
            type.getModifiers().getAnnotations().isEmpty(), "Unverified inherited coordinate contract");
    }

    private static void matrixSource(Unit unit, ClassTree type) {
        plain(type);
        var value = unit.element(type);
        var object = unit.binary("java.lang.Object");
        var arithmetic = unit.binary("java.lang.ArithmeticException");
        var hash = unit.binary("com.google.common.base.Objects");
        var fields = new HashSet<Element>();
        for (var member : type.getMembers()) {
            if (member instanceof VariableTree variable) {
                var e = unit.element(variable);
                require(e.asType().getKind() == TypeKind.DOUBLE && !e.getModifiers().contains(Modifier.STATIC),
                    "Matrix state must consist of double components");
                fields.add(e);
            } else require(member instanceof MethodTree m && m.getBody() != null &&
                m.getTypeParameters().isEmpty(), "Unverified matrix member");
        }
        require(fields.size() == 4, "Expected a two-dimensional matrix");
        new TreeScanner<Void, Void>() {
            @Override public Void visitClass(ClassTree nested, Void unused) {
                require(nested == type, "Unverified nested matrix type");
                return super.visitClass(nested, unused);
            }
            @Override public Void visitNewClass(NewClassTree node, Void unused) {
                var target = unit.element(node).getEnclosingElement();
                require(target.equals(value) || target.equals(arithmetic), "External construction in matrix");
                return super.visitNewClass(node, unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                var target = unit.element(node);
                var where = target.getEnclosingElement();
                require(where.equals(value) ||
                    (where.equals(object) && target.getKind() == ElementKind.CONSTRUCTOR) ||
                    (where.equals(hash) && target.getSimpleName().contentEquals("hashCode")),
                    "Unexpected matrix operation");
                return super.visitMethodInvocation(node, unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                throw new IllegalArgumentException("Unverified matrix handle");
            }
            @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void unused) {
                throw new IllegalArgumentException("Unverified matrix callback");
            }
            @Override public Void visitAnnotation(AnnotationTree node, Void unused) {
                require(unit.element(node.getAnnotationType()).equals(unit.binary("java.lang.Override")),
                    "Unexpected matrix annotation");
                return super.visitAnnotation(node, unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                var target = unit.element(node);
                if (target.getKind().isField()) require(fields.contains(target), "External matrix field");
                return super.visitMemberSelect(node, unused);
            }
        }.scan(type, null);
    }

    private void observeMap(TypeMirror t, Set<TypeElement> kinds) {
        require(t instanceof DeclaredType, "Missing coordinate map type");
        var d = (DeclaredType) t;
        var params = d.getTypeArguments();
        require(kinds.contains(d.asElement()) && params.size() == 2 && is(params.get(0), face) &&
            params.get(1) instanceof DeclaredType, "Expected native face to matrix map");
        var bound = (DeclaredType) params.get(1);
        var candidate = (TypeElement) bound.asElement();
        require(candidate.getNestingKind() == NestingKind.TOP_LEVEL && unit.trees().getPath(candidate) != null &&
            bound.getTypeArguments().isEmpty() && !candidate.equals(owner) &&
            (matrix == null || candidate.equals(matrix)), "The local matrix owner must be unique");
        matrix = candidate;
    }

    private Plan prove() {
        plain(declaration);
        require(owner.getModifiers().contains(Modifier.PUBLIC), "Unverified projection producer");
        var imports = new HashSet<Element>();
        for (var imp : unit.declarations().getImports()) {
            var node = imp.getQualifiedIdentifier();
            var binding = unit.element(node);
            require(!imp.isStatic() && imports.add(binding), "Unverified face projection import");
            if (binding.equals(face)) token(node, OLD_FACE, NEW_FACE);
            if (binding.equals(point)) token(node, OLD_POINT, NEW_POINT);
        }
        require(imports.equals(Set.of(face, point, map, enumMap, factory)), "Unexpected face projection imports");
        int maps = 0;
        for (var member : declaration.getMembers()) {
            if (member instanceof VariableTree field && !unit.element(field).getModifiers().contains(Modifier.STATIC)) {
                observeMap(unit.element(field).asType(), Set.of(map, enumMap));
                maps++;
            }
        }
        require(maps == 2, "Require projection and inverse map");
        for (var member : declaration.getMembers()) {
            if (!(member instanceof ClassTree inner)) continue;
            plain(inner);
            var child = (TypeElement) unit.element(inner);
            require(child.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.PUBLIC)),
                "Unexpected projection helper");
            var values = inner.getMembers().stream().filter(VariableTree.class::isInstance)
                .map(unit::element).toList();
            if (values.size() == 1) {
                require(builder == null, "More than one builder");
                observeMap(values.get(0).asType(), Set.of(map, enumMap));
                builder = child;
            } else {
                require(triple == null && values.size() == 3 && values.stream().allMatch(e ->
                    e.asType().getKind() == TypeKind.DOUBLE && e.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL))),
                    "Expected three final projection coordinates");
                triple = child;
            }
        }
        require(builder != null && triple != null, "Unclosed face functions");
        scan(TreePath.getPath(unit.declarations(), declaration), null);
        require(switches == 2 && reads == 1 && tables == 1 && allocations == 1 &&
            inverse == 1 && projections == 1 && coordinates.size() == 2, "Incomplete bidirectional face mapping");
        edits.sort(Comparator.comparingInt(Edit::start));
        // Multiple declarators can share a single javac type token. Retain both
        // attributed bindings above, but replace the identical source span once.
        // Nonidentical or partially overlapping edits still fail at installation.
        return new Plan(edits.stream().distinct().toList(), List.copyOf(evidence));
    }

    private void allowed(TypeMirror kind) {
        if (kind.getKind() == TypeKind.DOUBLE || kind.getKind() == TypeKind.VOID) return;
        if (kind instanceof DeclaredType named) {
            if (Set.of(map, entry, enumMap).contains(named.asElement())) {
                observeMap(kind, Set.of(map, entry, enumMap));
                return;
            }
            if (Set.of(face, point, owner, builder, matrix, triple).contains(named.asElement()) &&
                named.getTypeArguments().isEmpty()) return;
        }
        throw new IllegalArgumentException("Unverified type in plane projection: " + kind);
    }

    private Element enclosing(Tree.Kind kind) {
        var path = getCurrentPath();
        while (path != null && path.getLeaf().getKind() != kind) path = path.getParentPath();
        require(path != null, "Unbound face expression");
        return unit.element(path.getLeaf());
    }

    @Override public Void visitClass(ClassTree tree, Void unused) {
        require(Set.of(owner, builder, triple).contains(unit.element(tree)), "Unbound nested declaration");
        for (var member : tree.getMembers())
            require(member instanceof ClassTree || member instanceof MethodTree ||
                member instanceof VariableTree, "Unverified initializer");
        return super.visitClass(tree, unused);
    }

    @Override public Void visitMethod(MethodTree tree, Void unused) {
        var symbol = (ExecutableElement) unit.element(tree);
        var location = symbol.getEnclosingElement();
        var result = symbol.getReturnType();
        var params = symbol.getParameters();
        require(tree.getBody() != null && tree.getThrows().isEmpty() && tree.getTypeParameters().isEmpty() &&
            tree.getReceiverParameter() == null && !symbol.isVarArgs(), "Unverified projection method");
        allowed(result);
        for (var p : params) allowed(p.asType());
        evidence.add("member:" + location + "." + symbol.getSimpleName() + canonical(symbol.asType()));
        if (symbol.getKind() == ElementKind.CONSTRUCTOR) {
            require(location.equals(triple) ?
                params.size() == 3 && params.stream().allMatch(p -> p.asType().getKind() == TypeKind.DOUBLE)
                : symbol.getModifiers().equals(Set.of(Modifier.PRIVATE)) &&
                params.stream().allMatch(p -> is(p.asType(), map) || is(p.asType(), enumMap)),
                "Unexpected coordinate constructor");
        } else if (is(result, point) || is(result, triple)) {
            require(location.equals(owner) && symbol.getModifiers().contains(Modifier.PUBLIC) &&
                !symbol.getModifiers().contains(Modifier.STATIC) &&
                params.size() == 4 && is(params.get(0).asType(), face) &&
                params.subList(1, 4).stream().allMatch(p -> p.asType().getKind() == TypeKind.DOUBLE),
                "Expected a face and three double inputs");
            if (is(result, point)) inverse++;
            else projections++;
            controls.add(params.get(0));
        } else {
            require((location.equals(owner) && is(result, builder) && params.isEmpty()) ||
                (location.equals(builder) && (is(result, owner) && params.isEmpty() ||
                    is(result, builder) && params.size() == 1 && is(params.get(0).asType(), face))),
                "Unexpected projection helper method");
        }
        return super.visitMethod(tree, unused);
    }

    @Override public Void visitVariable(VariableTree tree, Void unused) {
        var e = unit.element(tree);
        allowed(e.asType());
        if (e.getKind() == ElementKind.FIELD) {
            var flags = e.getModifiers();
            if (!e.getEnclosingElement().equals(triple)) {
                require(flags.containsAll(Set.of(Modifier.PRIVATE, Modifier.FINAL)),
                    "Externally mutable face state");
                if (flags.contains(Modifier.STATIC))
                    require(is(e.asType(), matrix), "Unexpected shared coordinate state");
                else observeMap(e.asType(), Set.of(map, enumMap));
            }
        } else if (e.getKind() == ElementKind.LOCAL_VARIABLE) {
            require(e.getModifiers().contains(Modifier.FINAL) ||
                getCurrentPath().getParentPath().getLeaf() instanceof EnhancedForLoopTree,
                "Unexpected mutable local binding");
            require(!is(e.asType(), point), "Unproved vector alias");
        }
        evidence.add("slot:" + e.getKind() + ":" + e.getSimpleName() + ":" + canonical(e.asType()));
        return super.visitVariable(tree, unused);
    }

    @Override public Void visitSwitch(SwitchTree tree, Void unused) {
        var method = enclosing(Tree.Kind.METHOD);
        var value = tree.getExpression();
        while (value instanceof ParenthesizedTree paren) value = paren.getExpression();
        require(value instanceof IdentifierTree && controls.contains(unit.element(value)) &&
            unit.element(value).getEnclosingElement().equals(method), "Expected switch over the direct face input");
        faceExpressions.add(value);
        var seen = new HashSet<String>();
        Set<Element> assigned = null;
        boolean otherwise = false;
        for (var arm : tree.getCases()) {
            var lines = arm.getStatements();
            require(lines != null && !otherwise, "Unexpected modern or interleaved switch");
            if (arm.getExpressions().isEmpty()) {
                require(lines.size() == 1 && lines.get(0) instanceof ThrowTree,
                    "Only a closed failing switch default is supported");
                otherwise = true;
                continue;
            }
            var label = arm.getExpressions().get(0);
            var name = unit.element(label);
            require(arm.getExpressions().size() == 1 && name.getKind() == ElementKind.ENUM_CONSTANT &&
                name.getEnclosingElement().equals(face) && seen.add(name.getSimpleName().toString()),
                "Unexpected face label");
            faceExpressions.add(label);
            require(lines.size() == 4 && lines.get(3) instanceof BreakTree exit && exit.getLabel() == null,
                "Face projection requires three assignments and a break");
            var writes = new LinkedHashSet<Element>();
            for (int i = 0; i != 3; ++i) {
                require(lines.get(i) instanceof ExpressionStatementTree statement &&
                    statement.getExpression() instanceof AssignmentTree, "Unverified switch side effect");
                var assignment = (AssignmentTree) ((ExpressionStatementTree) lines.get(i)).getExpression();
                var local = unit.element(assignment.getVariable());
                require(assignment.getVariable() instanceof IdentifierTree &&
                    local.getKind() == ElementKind.LOCAL_VARIABLE && local.getModifiers().contains(Modifier.FINAL) &&
                    local.asType().getKind() == TypeKind.DOUBLE && writes.add(local),
                    "Only final scalar coordinates may receive face assignments");
                evidence.add("case:" + name.getSimpleName() + ":" + local.getSimpleName());
            }
            if (assigned == null) assigned = writes;
            else require(assigned.equals(writes), "Face arms produce different coordinate tuples");
        }
        require(seen.equals(SIDES) && otherwise && assigned != null &&
            coordinates.put(method, Set.copyOf(assigned)) == null, "Require one exhaustive six-way coordinate dispatch");
        switches++;
        return super.visitSwitch(tree, unused);
    }

    private void coordinate(ExpressionTree arg, Set<Element> available) {
        IdentifierTree local;
        if (legacy) {
            require(arg instanceof IdentifierTree, "Vector components must have been fully evaluated");
            local = (IdentifierTree) arg;
        } else {
            require(arg instanceof ConditionalExpressionTree test && test.getCondition() instanceof BinaryTree eq &&
                eq.getKind() == Tree.Kind.EQUAL_TO && eq.getLeftOperand() instanceof IdentifierTree &&
                test.getFalseExpression() instanceof IdentifierTree &&
                unit.element(eq.getLeftOperand()).equals(unit.element(test.getFalseExpression())),
                "Missing the old constructor's signed-zero normalization");
            local = (IdentifierTree) ((ConditionalExpressionTree) arg).getFalseExpression();
        }
        var name = local.getName().toString();
        var symbol = unit.element(local);
        require(available.remove(symbol), "Duplicate, foreign or unproved output component");
        token(arg, name, name + " == 0.0D ? 0.0D : " + name);
    }

    @Override public Void visitNewClass(NewClassTree node, Void unused) {
        var constructor = (ExecutableElement) unit.element(node);
        var type = constructor.getEnclosingElement();
        require(node.getClassBody() == null && node.getTypeArguments().isEmpty() &&
            node.getEnclosingExpression() == null && node.getIdentifier() instanceof IdentifierTree,
            "Require direct non-generic allocation");
        if (type.equals(point)) {
            var method = (ExecutableElement) enclosing(Tree.Kind.METHOD);
            require(is(method.getReturnType(), point) && coordinates.containsKey(method) &&
                getCurrentPath().getParentPath().getLeaf() instanceof ReturnTree &&
                constructor.getParameters().size() == 3 &&
                constructor.getParameters().stream().allMatch(p -> p.asType().getKind() == TypeKind.DOUBLE),
                "Expected one native vector returned directly after inverse selection");
            spatial.add(node.getIdentifier());
            var available = new HashSet<>(coordinates.get(method));
            for (var arg : node.getArguments()) coordinate(arg, available);
            require(available.isEmpty(), "Missing output component");
            allocations++;
        } else {
            require(Set.of(builder, owner, triple, unit.binary("java.lang.IllegalArgumentException")).contains(type),
                "Foreign face projection construction");
            if (type.equals(triple)) {
                var method = (ExecutableElement) enclosing(Tree.Kind.METHOD);
                require(is(method.getReturnType(), triple) && coordinates.containsKey(method) &&
                    getCurrentPath().getParentPath().getLeaf() instanceof ReturnTree,
                    "Unbound plane coordinates");
            }
        }
        return super.visitNewClass(node, unused);
    }

    private TypeMirror mirror(Tree expression) {
        return unit.trees().getTypeMirror(TreePath.getPath(unit.declarations(), expression));
    }

    private Tree parent() {
        return getCurrentPath().getParentPath().getLeaf();
    }

    @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
        var callee = (ExecutableElement) unit.element(tree);
        var target = callee.getEnclosingElement();
        var name = callee.getSimpleName().toString();
        var args = tree.getArguments();
        require(tree.getTypeArguments().isEmpty(), "Unverified generic invocation");
        if (target.equals(unit.binary("java.lang.Object"))) {
            require(callee.getKind() == ElementKind.CONSTRUCTOR && args.isEmpty(), "Unverified Object call");
        } else {
            require(tree.getMethodSelect() instanceof MemberSelectTree, "Expected a qualified projection call");
            var member = (MemberSelectTree) tree.getMethodSelect();
            var receiver = member.getExpression();
            if (target.equals(map) || target.equals(enumMap)) {
                observeMap(mirror(receiver), Set.of(map, enumMap));
                switch (name) {
                    case "get", "put" -> {
                        require(args.size() == (name.equals("get") ? 1 : 2) && is(mirror(args.get(0)), face),
                            "Unbound face-map key");
                        if (name.equals("put")) require(is(mirror(args.get(1)), matrix), "Foreign matrix store");
                        faceExpressions.add(args.get(0));
                    }
                    case "entrySet" -> require(args.isEmpty() && parent() instanceof EnhancedForLoopTree,
                        "Face-map entries must remain local");
                    default -> throw new IllegalArgumentException("Unverified map operation: " + name);
                }
            } else if (target.equals(entry)) {
                observeMap(mirror(receiver), Set.of(entry));
                require((name.equals("getKey") && args.isEmpty() && faceExpressions.contains(tree)) ||
                    (name.equals("getValue") && args.isEmpty()) ||
                    (name.equals("setValue") && args.size() == 1 && is(mirror(args.get(0)), matrix)),
                    "Unverified entry operation");
            } else if (target.equals(factory)) {
                require(name.equals("newEnumMap") && callee.getModifiers().contains(Modifier.STATIC) &&
                    unit.element(receiver).equals(factory) && args.size() == 1, "Unverified enum-map factory");
                observeMap(mirror(tree), Set.of(enumMap));
                var value = args.get(0);
                if (value instanceof MemberSelectTree literal && literal.getIdentifier().contentEquals("class")) {
                    require(literal.getExpression() instanceof IdentifierTree &&
                        unit.element(literal.getExpression()).equals(face), "Foreign direction token");
                    spatial.add(literal);
                    tables++;
                } else observeMap(mirror(value), Set.of(map, enumMap));
            } else if (target.equals(matrix)) {
                require((callee.getModifiers().contains(Modifier.STATIC) && unit.element(receiver).equals(matrix)) ||
                    (!callee.getModifiers().contains(Modifier.STATIC) && is(mirror(receiver), matrix)),
                    "Unverified matrix dispatch");
                for (var parameter : callee.getParameters())
                    require(is(parameter.asType(), matrix) || parameter.asType().getKind() == TypeKind.DOUBLE,
                        "Native value escaped to companion");
                require(callee.getReturnType().getKind() == TypeKind.DOUBLE ||
                    is(callee.getReturnType(), matrix), "Unverified matrix return");
            } else {
                require(target.equals(face) && name.equals("toString") && args.isEmpty() &&
                    receiver instanceof IdentifierTree && controls.contains(unit.element(receiver)) &&
                    parent() instanceof NewClassTree n && unit.element(n).getEnclosingElement()
                        .equals(unit.binary("java.lang.IllegalArgumentException")), "Unverified face operation");
                faceExpressions.add(receiver);
            }
        }
        evidence.add("call:" + canonical(target.asType()) + "." + name + canonical(callee.asType()));
        return super.visitMethodInvocation(tree, unused);
    }

    @Override public Void visitEnhancedForLoop(EnhancedForLoopTree loop, Void unused) {
        var collection = loop.getExpression();
        var symbol = unit.element(loop.getVariable());
        if (is(symbol.asType(), face)) {
            require(collection instanceof MemberSelectTree table &&
                table.getExpression() instanceof IdentifierTree && unit.element(table.getExpression()).equals(face) &&
                enclosing(Tree.Kind.CLASS).equals(builder) && enclosing(Tree.Kind.METHOD).getKind() == ElementKind.CONSTRUCTOR,
                "The native table must be an unaliased builder initializer");
            var source = unit.element(collection);
            require(source.getEnclosingElement().equals(face) && source.getKind() == ElementKind.FIELD &&
                source.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)) &&
                source.asType() instanceof javax.lang.model.type.ArrayType array && is(array.getComponentType(), face),
                "Unverified shared face table");
            token(collection, "EnumFacing.VALUES", "Direction.BY_INDEX");
            spatial.add(collection);
            reads++;
        } else {
            observeMap(symbol.asType(), Set.of(entry));
            require(collection instanceof MethodInvocationTree, "Unverified map iterator");
        }
        return super.visitEnhancedForLoop(loop, unused);
    }

    @Override public Void visitIdentifier(IdentifierTree tree, Void unused) {
        var symbol = unit.element(tree);
        if (symbol.equals(face)) {
            require(parent() instanceof VariableTree variable && variable.getType() == tree ||
                parent() instanceof ParameterizedTypeTree generic && generic.getTypeArguments().contains(tree) ||
                spatial.contains(parent()), "Unexpected face type use");
            token(tree, "EnumFacing", "Direction");
        } else if (symbol.equals(point)) {
            require(spatial.contains(tree) || parent() instanceof MethodTree method && method.getReturnType() == tree,
                "Unexpected vector type use");
            token(tree, "Vec3d", "Vector3d");
        } else if (symbol instanceof VariableElement variable && is(variable.asType(), face)) {
            require(faceExpressions.contains(tree), "Direction value escaped a checked operation");
        } else if (symbol instanceof TypeElement type) {
            require(Set.of(map, enumMap, entry, owner, builder, matrix, triple, factory,
                unit.binary("java.lang.IllegalArgumentException")).contains(type), "Unknown expression owner");
        } else if (symbol.getKind().isField()) {
            require(Set.of(owner, builder, triple).contains(symbol.getEnclosingElement()), "Foreign field access");
        }
        return super.visitIdentifier(tree, unused);
    }

    @Override public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
        if (spatial.contains(tree)) {
            if (tree.getIdentifier().contentEquals("class"))
                return super.visitMemberSelect(tree, unused);
            return null; // Qualified table access is one edit, never two overlapping tokens.
        }
        var symbol = unit.element(tree);
        if (symbol.getKind().isField())
            require(Set.of(owner, builder, triple).contains(symbol.getEnclosingElement()), "Unverified projection field");
        else if (symbol instanceof TypeElement nested)
            require(nested.equals(entry) && unit.element(tree.getExpression()).equals(map), "Unverified nested owner");
        else require(symbol.getKind() == ElementKind.METHOD, "Unverified field expression");
        return super.visitMemberSelect(tree, unused);
    }

    @Override public Void visitAnnotation(AnnotationTree tree, Void unused) {
        throw new IllegalArgumentException("No projection annotation contract");
    }

    @Override public Void visitLambdaExpression(LambdaExpressionTree tree, Void unused) {
        throw new IllegalArgumentException("Unverified projection callback");
    }

    @Override public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
        throw new IllegalArgumentException("Unverified projection method reference");
    }

    @Override public Void visitTypeCast(TypeCastTree tree, Void unused) {
        throw new IllegalArgumentException("Unverified projection cast");
    }

    @Override public Void visitNewArray(NewArrayTree tree, Void unused) {
        throw new IllegalArgumentException("Unverified projection array");
    }
}
