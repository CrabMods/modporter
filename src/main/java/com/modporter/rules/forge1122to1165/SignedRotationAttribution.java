package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * A signed basis can have 24 oriented frames. Check exactly the parts whose native
 * types or methods move. The untouched private permutation algebra is not synthesized.
 */
final class SignedRotationAttribution {
    private record Pair(Element first, Element second) {}

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                  Set<Path> selected, boolean legacy, boolean frames) throws IOException {
        var axes = new HashMap<TypeElement, Map<Element, Integer>>();
        var tables = new HashSet<TypeElement>();
        var rotations = new ArrayList<SignedRotationAttribution>();
        var plans = session.compile(binaries, sources, selected, legacy, (unit, source) -> {
            var declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
            if (declaration.getKind() == Tree.Kind.CLASS) {
                require(frames, "A shared frame cache needs the dedicated access profile");
                return SignedFrameAttribution.consume(unit, source, tables);
            }
            if (declaration.getImplementsClause().isEmpty())
                return SignedAxisAttribution.dimensions(unit, source, axes);
            var rotation = new SignedRotationAttribution(unit, source, declaration);
            rotations.add(rotation);
            return rotation.prove();
        }, (unit, source) -> SignedAxisAttribution.passive(unit, selected));
        var used = new HashSet<TypeElement>();
        for (var rotation : rotations) {
            var axis = rotation.basis;
            var inventory = axes.get(axis);
            require(inventory != null, "Rotation without its local signed basis");
            used.add(axis);
            for (var pair : rotation.pairs) {
                var x = inventory.get(pair.first());
                var y = inventory.get(pair.second());
                require(x != null && y != null && !x.equals(y), "Rotation requires perpendicular signed axes");
            }
        }
        require(!used.isEmpty() && axes.keySet().equals(used) && frames == !tables.isEmpty() &&
            used.containsAll(tables), "Detached axis, frame or transformation");
        return plans;
    }

    private final Unit unit;
    private final boolean legacy;
    private final ClassTree declaration;
    private final TypeElement owner, face, contract;
    private TypeElement basis;
    private final Set<Pair> pairs = new HashSet<>();
    private final Set<Tree> approved = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<Element> arrays = new HashSet<>();
    private final Set<Element> sensitive = new HashSet<>();
    private final Map<Element, Element> readers = new HashMap<>();
    private final List<MethodTree> convenience = new ArrayList<>();
    private Element forward, reverse, writer, recorder, key;
    private MethodTree constructor, inverse, bridge, getter;

    private SignedRotationAttribution(Unit unit, boolean legacy, ClassTree declaration) {
        this.unit = unit;
        this.legacy = legacy;
        this.declaration = declaration;
        owner = (TypeElement) unit.element(declaration);
        face = unit.binary("net.minecraft.util." + (legacy ? "EnumFacing" : "Direction"));
        contract = unit.binary("net.minecraft.util.IStringSerializable");
    }

    private void token(Tree node, String source, String target) {
        var edit = unit.span(node, source, target);
        if (legacy) edits.add(edit);
        approved.add(node);
    }

    private void nativeType(Tree node) {
        identifier(node, face);
        token(node, face.getSimpleName().toString(), "Direction");
    }

    private void identifier(Tree node, Element symbol) {
        require(node instanceof IdentifierTree && symbol.equals(unit.element(node)), "Foreign rotation operand");
        approved.add(node);
    }

    private static List<? extends StatementTree> body(MethodTree method, int count) {
        var statements = method.getBody().getStatements();
        require(statements.size() == count, "Unexpected statements in rotation operation");
        return statements;
    }

    private static ExpressionTree returned(MethodTree method) {
        var single = body(method, 1).get(0);
        require(single instanceof ReturnTree, "Only a direct return is allowed");
        return ((ReturnTree) single).getExpression();
    }

    private static ExpressionTree expression(StatementTree statement) {
        require(statement instanceof ExpressionStatementTree, "Expected a direct assignment or dispatch");
        return ((ExpressionStatementTree) statement).getExpression();
    }

    private void simple(MethodTree method, Modifier flag) {
        require(unit.element(method).getModifiers().equals(Set.of(flag)) &&
            method.getModifiers().getAnnotations().isEmpty(), "Unexpected rotation modifiers");
    }

    private Plan prove() {
        var interfaces = declaration.getImplementsClause();
        require(declaration.getKind() == Tree.Kind.ENUM && owner.getModifiers().contains(Modifier.PUBLIC) &&
            interfaces.size() == 1 && declaration.getModifiers().getAnnotations().isEmpty(),
            "Require one public serialized rotation enum");
        identifier(interfaces.get(0), contract);
        var imports = new HashSet<TypeElement>();
        for (var n : List.of("com.google.common.base.Preconditions", "gnu.trove.map.TIntObjectMap",
                "gnu.trove.map.hash.TIntObjectHashMap", "java.util.Locale", "javax.vecmath.Matrix3f",
                "javax.vecmath.Matrix4f")) imports.add(unit.binary(n));
        imports.add(face);
        imports.add(contract);
        for (var node : unit.declarations().getImports()) {
            var type = node.getQualifiedIdentifier();
            require(!node.isStatic() && imports.remove(unit.element(type)), "Unexpected rotation import");
            if (unit.element(type).equals(face))
                token(type, face.getQualifiedName().toString(), "net.minecraft.util.Direction");
        }
        require(imports.isEmpty(), "Incomplete rotation imports");
        evidence.add("rotation:" + owner.getQualifiedName());
        for (var node : declaration.getMembers()) {
            if (node instanceof VariableTree field) field(field);
            else if (node instanceof MethodTree method) method(method);
            else require(node instanceof BlockTree b && b.isStatic(), "Unverified nested owner");
        }
        require(pairs.size() == 24 && arrays.size() == 2 && writer != null && inverse != null &&
            readers.size() == 2 && new HashSet<>(readers.values()).equals(arrays) && convenience.size() == 6 &&
            constructor != null && getter != null, "Incomplete direction permutation");
        require(Set.of(forward, reverse).equals(arrays), "Direction tables must have distinct cursors");
        opposites();
        initialization();
        exports();
        serialization();
        closed();
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private Element axisRef(ExpressionTree expression) {
        require(expression instanceof MemberSelectTree, "Each axis must be named directly");
        var receiver = ((MemberSelectTree) expression).getExpression();
        var axis = unit.element(expression);
        var source = axis.getEnclosingElement();
        if (basis == null && source instanceof TypeElement candidate) basis = candidate;
        require(axis.getKind() == ElementKind.ENUM_CONSTANT && source.equals(basis) &&
            unit.trees().getPath(source) != null, "Mixed or detached signed axes");
        identifier(receiver, basis);
        return axis;
    }

    private void field(VariableTree field) {
        var symbol = unit.element(field);
        require(field.getModifiers().getAnnotations().isEmpty(), "Unverified rotation field annotation");
        if (symbol.getKind() == ElementKind.ENUM_CONSTANT) {
            require(field.getInitializer() instanceof NewClassTree, "Unverified rotation initializer");
            var init = (NewClassTree) field.getInitializer();
            var args = init.getArguments();
            require(init.getClassBody() == null && args.size() == 2, "A rotation requires two direct axes");
            var p = new Pair(axisRef(args.get(0)), axisRef(args.get(1)));
            require(pairs.add(p), "Duplicate rotation");
            evidence.add("pair:" + symbol.getSimpleName() + ":" + p.first().getSimpleName() + ":" +
                p.second().getSimpleName());
            return;
        }
        require(symbol.getModifiers().contains(Modifier.FINAL), "Only final rotation storage");
        if (symbol.asType().toString().equals(face.getQualifiedName() + "[]")) {
            require(symbol.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.FINAL)) &&
                field.getType() instanceof ArrayTypeTree && field.getInitializer() instanceof NewArrayTree,
                "Direction tables must be private final arrays");
            arrays.add(symbol);
            sensitive.add(symbol);
            nativeType(((ArrayTypeTree) field.getType()).getType());
            var init = (NewArrayTree) field.getInitializer();
            nativeType(init.getType());
            var sizes = init.getDimensions();
            require(sizes.size() == 1 && init.getInitializers() == null && sizes.get(0) instanceof MemberSelectTree,
                "Unexpected direction table initializer");
            var size = (MemberSelectTree) sizes.get(0);
            require(size.getIdentifier().contentEquals("length") && size.getExpression() instanceof MethodInvocationTree,
                "Expected native inventory length");
            var call = (MethodInvocationTree) size.getExpression();
            var select = nativeCall(call, "values", face, true);
            nativeType(select.getExpression());
        }
    }

    private boolean type(Element p, TypeElement target) {
        return unit.task().getTypes().isSameType(p.asType(), target.asType());
    }

    private void method(MethodTree method) {
        var symbol = (ExecutableElement) unit.element(method);
        require(method.getBody() != null && method.getThrows().isEmpty() && method.getReceiverParameter() == null &&
            !symbol.isVarArgs() && method.getTypeParameters().isEmpty() &&
            method.getParameters().stream().allMatch(p -> p.getModifiers().getAnnotations().isEmpty()),
            "No opaque or generic rotation methods");
        var params = method.getParameters();
        if (symbol.getKind() == ElementKind.CONSTRUCTOR) {
            simple(method, Modifier.PRIVATE);
            require(constructor == null && params.size() == 2 && params.stream().allMatch(p ->
                type(unit.element(p), basis)), "Expected a private constructor accepting two verified axes");
            constructor = method;
            return;
        }
        boolean direction = unit.task().getTypes().isSameType(symbol.getReturnType(), face.asType());
        if (direction || params.stream().anyMatch(p -> type(unit.element(p), face))) {
            require(params.size() <= 2 && params.stream().allMatch(p -> type(unit.element(p), face)),
                "No additional direction operands");
            sensitive.add(symbol);
            for (var p : params) nativeType(p.getType());
            if (direction) {
                simple(method, Modifier.PUBLIC);
                nativeType(method.getReturnType());
                if (params.isEmpty()) convenience.add(method);
                else {
                    require(params.size() == 1, "A permutation has one input");
                    readers.put(symbol, location(returned(method), unit.element(params.get(0))));
                }
            } else {
                simple(method, Modifier.PRIVATE);
                require(params.size() == 2 && symbol.getReturnType().getKind() == TypeKind.VOID,
                    "Each direction writer has two inputs");
                var body = body(method, 2);
                if (expression(body.get(0)) instanceof AssignmentTree) {
                    require(writer == null, "Duplicate direction writer");
                    writer = symbol;
                    var local = unit.element(params.get(0));
                    var global = unit.element(params.get(1));
                    forward = insertion(body.get(0), local, global);
                    reverse = insertion(body.get(1), global, local);
                    evidence.add("permute:" + forward.getSimpleName() + ":" + reverse.getSimpleName());
                } else {
                    require(inverse == null, "Duplicate inverse writer");
                    inverse = method;
                    recorder = symbol;
                }
            }
            return;
        }
        if (symbol.getSimpleName().contentEquals("getName")) {
            require(getter == null, "Duplicate public serialized name");
            getter = method;
            key = symbol;
        } else if (symbol.getSimpleName().contentEquals("getString")) {
            require(!legacy && bridge == null, "Conflicting serialized-name bridge");
            bridge = method;
        }
    }

    private MemberSelectTree nativeCall(MethodInvocationTree call, String name, TypeElement declaring,
                                        boolean isStatic) {
        var ref = call.getMethodSelect();
        var method = (ExecutableElement) unit.element(ref);
        require(ref instanceof MemberSelectTree && method.getEnclosingElement().equals(declaring) &&
            method.getSimpleName().contentEquals(name) && method.getModifiers().contains(Modifier.STATIC) == isStatic &&
            call.getTypeArguments().isEmpty() && call.getArguments().isEmpty() && method.getParameters().isEmpty(),
            "Expected a direct native " + name);
        approved.add(ref);
        return (MemberSelectTree) ref;
    }

    private Element location(Tree location, Element parameter) {
        require(location instanceof ArrayAccessTree, "Read an existing direction permutation");
        var access = (ArrayAccessTree) location;
        var array = access.getExpression();
        var table = unit.element(array);
        require(arrays.contains(table), "Foreign or late direction table");
        identifier(array, table);
        require(access.getIndex() instanceof MethodInvocationTree, "A permutation requires a native ordinal");
        var ordinal = nativeCall((MethodInvocationTree) access.getIndex(), "ordinal", unit.binary("java.lang.Enum"), false);
        identifier(ordinal.getExpression(), parameter);
        return table;
    }

    private Element insertion(StatementTree statement, Element index, Element value) {
        require(expression(statement) instanceof AssignmentTree, "Expected a direct permutation write");
        var assignment = (AssignmentTree) expression(statement);
        identifier(assignment.getExpression(), value);
        return location(assignment.getVariable(), index);
    }

    private List<? extends ExpressionTree> local(ExpressionTree node, Element method, int count) {
        require(node instanceof MethodInvocationTree, "Direct local permutation call");
        var call = (MethodInvocationTree) node;
        identifier(call.getMethodSelect(), method);
        require(call.getTypeArguments().isEmpty() && call.getArguments().size() == count, "Unexpected arity");
        return call.getArguments();
    }

    private void opposites() {
        var statements = body(inverse, 2);
        var direct = local(expression(statements.get(0)), writer, 2);
        var other = local(expression(statements.get(1)), writer, 2);
        for (int i = 0; i < 2; i++) {
            var param = unit.element(inverse.getParameters().get(i));
            identifier(direct.get(i), param);
            require(other.get(i) instanceof MethodInvocationTree, "Expected the native antipode");
            var call = nativeCall((MethodInvocationTree) other.get(i), "getOpposite", face, false);
            identifier(call.getExpression(), param);
        }
    }

    private AssignmentTree constructorField(StatementTree statement) {
        require(expression(statement) instanceof AssignmentTree, "Expected constructor-bound rotation storage");
        var write = (AssignmentTree) expression(statement);
        var lhs = write.getVariable();
        var field = unit.element(lhs);
        require(lhs instanceof MemberSelectTree member && member.getExpression() instanceof IdentifierTree id &&
            id.getName().contentEquals("this") && field.getEnclosingElement().equals(owner) && type(field, basis) &&
            field.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL)), "Expected an immutable signed axis");
        return write;
    }

    private Element constant(ExpressionTree node) {
        var field = unit.element(node);
        require(node instanceof MemberSelectTree && field.getKind() == ElementKind.ENUM_CONSTANT &&
            field.getEnclosingElement().equals(face), "Expected a direct native direction constant");
        nativeType(((MemberSelectTree) node).getExpression());
        approved.add(node);
        return field;
    }

    private void initialization() {
        var body = constructor.getBody().getStatements();
        require(body.size() >= 7 && unit.trees().getSourcePositions()
            .getEndPosition(unit.declarations(), body.get(0)) < 0, "Require the implicit enum constructor");
        var x = unit.element(constructor.getParameters().get(0));
        var y = unit.element(constructor.getParameters().get(1));
        var first = constructorField(body.get(1));
        var second = constructorField(body.get(2));
        var third = constructorField(body.get(3));
        identifier(first.getExpression(), x);
        identifier(second.getExpression(), y);
        require(third.getExpression() instanceof MethodInvocationTree, "Require the verified signed cross product");
        var product = (MethodInvocationTree) third.getExpression();
        var method = (ExecutableElement) unit.element(product.getMethodSelect());
        require(product.getMethodSelect() instanceof MemberSelectTree && product.getArguments().size() == 1 &&
            product.getTypeArguments().isEmpty() && method.getEnclosingElement().equals(basis) &&
            !method.getModifiers().contains(Modifier.STATIC) &&
            unit.task().getTypes().isSameType(method.getReturnType(), basis.asType()),
            "Only the signed-basis cross product constructs the third axis");
        identifier(((MemberSelectTree) product.getMethodSelect()).getExpression(), x);
        identifier(product.getArguments().get(0), y);
        var z = unit.element(third.getVariable());
        var expected = List.of(x, y, z);
        var positive = List.of("EAST", "UP", "SOUTH");
        for (int i = 0; i < 3; i++) {
            var args = local(expression(body.get(4 + i)), recorder, 2);
            require(constant(args.get(0)).getSimpleName().contentEquals(positive.get(i)),
                "Unexpected local permutation axis");
            var direction = args.get(1);
            var field = unit.element(direction);
            require(direction instanceof MemberSelectTree && field.getEnclosingElement().equals(basis) &&
                field.getKind() == ElementKind.FIELD && type(field, face) &&
                field.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL)), "Expected the native basis field");
            identifier(((MemberSelectTree) direction).getExpression(), expected.get(i));
            approved.add(direction);
        }
        evidence.add("axes:" + unit.element(first.getVariable()).getSimpleName() + ":" +
            unit.element(second.getVariable()).getSimpleName() + ":" + z.getSimpleName() + ":" + method.getSimpleName());
    }

    private void exports() {
        var seen = new HashSet<Element>();
        for (var method : convenience) {
            var value = returned(method);
            require(value instanceof MethodInvocationTree, "Expected an exported direction from local coordinates");
            var get = unit.element(((MethodInvocationTree) value).getMethodSelect());
            require(forward.equals(readers.get(get)), "Never use the inverse for the local cardinal directions");
            var side = constant(local(value, get, 1).get(0));
            require(seen.add(side), "Reused direction accessor");
            evidence.add("export:" + method.getName() + ":" + side.getSimpleName());
        }
    }

    private void serialization() {
        var string = unit.binary("java.lang.String");
        require(getter.getParameters().isEmpty() && getter.getReturnType() instanceof IdentifierTree &&
            unit.element(getter.getReturnType()).equals(string) &&
            key.getModifiers().equals(Set.of(Modifier.PUBLIC)), "Preserve the public name contract");
        var value = returned(getter);
        var field = unit.element(value);
        require(value instanceof IdentifierTree && field.getEnclosingElement().equals(owner) &&
            field.getKind() == ElementKind.FIELD && type(field, string) &&
            field.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.FINAL)),
            "Only a direct read of the immutable serialized value");
        var method = legacy ? getter : bridge;
        require(method != null && method.getParameters().isEmpty() &&
            unit.element(method.getReturnType()).equals(string) &&
            unit.element(method).getModifiers().equals(Set.of(Modifier.PUBLIC)), "Missing native serialized name");
        var methods = contract.getEnclosedElements().stream()
            .filter(m -> m.getKind() == ElementKind.METHOD && m.getModifiers().contains(Modifier.ABSTRACT)).toList();
        var name = legacy ? "getName" : "getString";
        require(methods.size() == 1 && methods.get(0).getSimpleName().contentEquals(name) &&
            unit.task().getElements().overrides((ExecutableElement) unit.element(method),
                (ExecutableElement) methods.get(0), owner), "Require the actual native serialized-name override");
        var annotations = method.getModifiers().getAnnotations();
        require(annotations.size() == 1 && unit.element(annotations.get(0).getAnnotationType())
            .equals(unit.binary("java.lang.Override")), "Unexpected serialization annotation");
        if (legacy) {
            // The new interface method forwards to the original public API. The old getter,
            // including the computation behind it, is not renamed or dropped.
            var type = method.getReturnType();
            var original = unit.span(type, "String", "String");
            var source = unit.source();
            var indent = source.substring(source.lastIndexOf('\n', original.start()) + 1, original.start());
            require(indent.endsWith("public ") && indent.substring(0, indent.length() - 7).isBlank(),
                "Use an unambiguous serialization method declaration");
            var newline = source.contains("\r\n") ? "\r\n" : "\n";
            token(type, "String", "String getString() { return getName(); }" + newline + indent + "String");
        } else {
            require(getter.getModifiers().getAnnotations().isEmpty(), "Stale legacy override");
            local(returned(bridge), key, 0);
        }
        evidence.add("serialized:" + field.getSimpleName());
    }

    private void closed() {
        var allowedCalls = new HashSet<Element>(List.of(owner, basis, face));
        for (var name : List.of("java.lang.String", "java.lang.Enum", "java.lang.NullPointerException",
                "javax.vecmath.Matrix3f", "javax.vecmath.Matrix4f", "com.google.common.base.Preconditions",
                "gnu.trove.map.TIntObjectMap", "gnu.trove.map.hash.TIntObjectHashMap"))
            allowedCalls.add(unit.binary(name));
        sensitive.add(key);
        sensitive.add(face);
        if (!legacy) sensitive.add(unit.element(bridge));
        new TreePathScanner<Void, Void>() {
            private void edge(Tree node) {
                var e = unit.trees().getElement(getCurrentPath());
                if (e == null) return;
                if (sensitive.contains(e) || face.equals(e.getEnclosingElement()) ||
                        (e.getKind() == ElementKind.FIELD && type(e, face)) ||
                        (e instanceof ExecutableElement callee && unit.task().getTypes().isSameType(
                            callee.getReturnType(), face.asType())))
                    require(approved.contains(node), "Unverified native direction or serialization use");
            }

            @Override public Void visitIdentifier(IdentifierTree node, Void ignored) {
                edge(node);
                return super.visitIdentifier(node, ignored);
            }

            @Override public Void visitMemberSelect(MemberSelectTree node, Void ignored) {
                require(!node.getIdentifier().contentEquals("class"), "Class tokens may not escape");
                edge(node);
                return super.visitMemberSelect(node, ignored);
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree node, Void ignored) {
                var method = unit.element(node.getMethodSelect());
                var type = method.getEnclosingElement();
                require(allowedCalls.contains(type), "Unverified helper in rotation graph: " + type);
                if (type.equals(unit.binary("java.lang.String"))) require(
                    method.getSimpleName().contentEquals("toLowerCase"), "Only deterministic string operations");
                if (type.equals(unit.binary("java.lang.Enum"))) require(
                    Set.of("<init>", "ordinal", "name").contains(method.getSimpleName().toString()),
                    "Unknown enum behavior");
                return super.visitMethodInvocation(node, ignored);
            }

            @Override public Void visitNewClass(NewClassTree node, Void ignored) {
                require(node.getClassBody() == null && node.getEnclosingExpression() == null &&
                    allowedCalls.contains(unit.element(node).getEnclosingElement()), "Unverified constructor");
                return super.visitNewClass(node, ignored);
            }

            @Override public Void visitAnnotation(AnnotationTree node, Void ignored) {
                require(unit.element(node.getAnnotationType()).equals(unit.binary("java.lang.Override")),
                    "Unverified annotation");
                return super.visitAnnotation(node, ignored);
            }

            @Override public Void visitClass(ClassTree node, Void ignored) {
                require(node == declaration, "Nested rotation declaration");
                return super.visitClass(node, ignored);
            }

            @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void ignored) {
                throw new IllegalArgumentException("Unverified deferred rotation");
            }

            @Override public Void visitMemberReference(MemberReferenceTree node, Void ignored) {
                throw new IllegalArgumentException("Unverified rotation handle");
            }
        }.scan(com.sun.source.util.TreePath.getPath(unit.declarations(), declaration), null);
    }
}
