package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Closed numeric transforms, retaining the legacy double-vector allocation boundary. */
final class VectorTransformAttribution extends TreeScanner<Void, Void> {
    private static final String OLD = "net.minecraft.util.math.Vec3d";
    private static final String NEXT = "net.minecraft.util.math.vector.Vector3d";
    private static final String OLD_I = "net.minecraft.util.math.Vec3i";
    private static final String NEXT_I = "net.minecraft.util.math.vector.Vector3i";
    private static final String OLD_TAG = "net.minecraft.nbt.NBTTagCompound";
    private static final String NEXT_TAG = "net.minecraft.nbt.CompoundNBT";
    private static final String MATH = "net.minecraft.util.math.MathHelper";
    private static final String MAKE = "modporter$vector";
    private static final String YAW = "modporter$yaw";
    private static final String MAKE_BODY =
        "private static Vector3d " + MAKE + "(double x, double y, double z) {\n" +
        "        return new Vector3d(x == 0.0D ? 0.0D : x, y == 0.0D ? 0.0D : y, z == 0.0D ? 0.0D : z);\n" +
        "    }";
    private static final String YAW_BODY =
        "private static Vector3d " + YAW + "(Vector3d value, float angle) {\n" +
        "        Vector3d result = value.rotateYaw(angle);\n" +
        "        if (result == null || (java.lang.Double.doubleToRawLongBits(result.x) != java.lang.Long.MIN_VALUE &&\n" +
        "            java.lang.Double.doubleToRawLongBits(result.y) != java.lang.Long.MIN_VALUE &&\n" +
        "            java.lang.Double.doubleToRawLongBits(result.z) != java.lang.Long.MIN_VALUE)) return result;\n" +
        "        return " + MAKE + "(result.x, result.y, result.z);\n" +
        "    }";

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                   Set<Path> selected, boolean legacy) throws IOException {
        return session.compile(binaries, sources, selected, legacy, (u, old) -> new VectorTransformAttribution(u, old).verify());
    }

    private final Unit unit;
    private final boolean legacy;
    private final ClassTree declaration;
    private final TypeElement owner;
    private final TypeElement point, cell, tag;
    private final Map<TypeElement, String> names;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<String> helpers = new HashSet<>();
    private final Map<String, String> stored = new LinkedHashMap<>(), loaded = new LinkedHashMap<>();
    private final Set<Tree> tagSites = Collections.newSetFromMap(new IdentityHashMap<>());
    private TypeElement axis;
    private int creations, rotations;

    private VectorTransformAttribution(Unit unit, boolean legacy) {
        this.unit = unit;
        this.legacy = legacy;
        declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
        owner = (TypeElement) unit.element(declaration);
        point = unit.binary(legacy ? OLD : NEXT);
        cell = unit.binary(legacy ? OLD_I : NEXT_I);
        tag = unit.binary(legacy ? OLD_TAG : NEXT_TAG);
        names = Map.of(point, NEXT, cell, NEXT_I, tag, NEXT_TAG, unit.binary(MATH), MATH);
    }

    private Plan verify() {
        require(declaration.getKind() == Tree.Kind.CLASS && declaration.getExtendsClause() == null &&
            declaration.getImplementsClause().isEmpty() && declaration.getTypeParameters().isEmpty() &&
            declaration.getModifiers().getAnnotations().isEmpty() && !owner.getModifiers().contains(Modifier.ABSTRACT),
            "Expected a standalone vector producer");
        evidence.add("owner:" + owner.getQualifiedName());
        var imports = new HashSet<Element>();
        for (var entry : unit.declarations().getImports()) {
            var id = entry.getQualifiedIdentifier();
            var e = unit.element(id);
            require(!entry.isStatic() && imports.add(e) && names.containsKey(e), "Unexpected vector import");
            if (legacy && !names.get(e).equals(MATH)) edits.add(unit.span(id, e.toString(), names.get(e)));
        }
        require(imports.contains(point), "Missing double-vector import");
        for (var member : declaration.getMembers()) if (member instanceof ClassTree nested) verifyEnum(nested);
        for (var member : declaration.getMembers()) {
            if (member instanceof ClassTree) continue;
            require(member instanceof MethodTree, "Stateful vector utilities are not covered");
            var method = (MethodTree) member;
            var op = (ExecutableElement) unit.element(method);
            if (op.getKind() == ElementKind.CONSTRUCTOR) {
                require(end(member) < 0, "Explicit constructors are not covered");
                continue;
            }
            String name = op.getSimpleName().toString();
            if (name.equals(MAKE) || name.equals(YAW)) {
                String expected = name.equals(MAKE) ? MAKE_BODY : YAW_BODY;
                require(!legacy && helpers.add(name) && raw(method).equals(expected), "Unexpected vector helper");
                verifyHelper(method, name);
                continue;
            }
            require(op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) && method.getBody() != null &&
                !op.isVarArgs() && method.getThrows().isEmpty() && op.getTypeParameters().isEmpty() &&
                method.getModifiers().getAnnotations().isEmpty() && method.getReceiverParameter() == null,
                "Only typed public static transforms are covered");
            evidence.add("method:" + signature(op));
            var params = op.getParameters();
            boolean output = same(op.getReturnType(), tag);
            boolean input = params.stream().anyMatch(p -> same(p.asType(), tag));
            require(params.stream().anyMatch(p -> same(p.asType(), point) || same(p.asType(), cell)) || input,
                "Only vector transforms or a coordinate decoder are covered");
            if (output || input) validateCompound(method, op, output);
            scan(method.getReturnType(), null);
            scan(method.getParameters(), null);
            scan(method.getBody(), null);
        }
        require(tagSites.isEmpty(), "Unvisited compound operation");
        require(creations > 0 && rotations > 0, "Both construction and native yaw must be closed");
        require(stored.equals(loaded) && (stored.isEmpty() || stored.size() == 3),
            "Compound reads and writes must form one complete coordinate round trip");
        if (legacy) {
            int last = end(declaration) - 1;
            edit(last, last + 1, "}", "\n    " + MAKE_BODY + "\n\n    " + YAW_BODY + "\n}");
        } else {
            require(helpers.equals(Set.of(MAKE, YAW)), "Missing canonical-zero helpers");
        }
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void verifyHelper(MethodTree method, String name) {
        // Even a byte-perfect generated source can be rebound by a peer named "java".
        var operations = new ArrayList<String>();
        new TreeScanner<Void, Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree call, Void ignored) {
                var symbol = (ExecutableElement) unit.element(call);
                var binding = symbol.getEnclosingElement();
                require(binding.equals(point) || binding.equals(owner) || binding.equals(unit.binary("java.lang.Double")),
                    "Unexpected helper call owner");
                operations.add(symbol.getSimpleName().toString());
                return super.visitMethodInvocation(call, ignored);
            }
            @Override public Void visitMemberSelect(MemberSelectTree tree, Void ignored) {
                if (tree.getIdentifier().contentEquals("MIN_VALUE"))
                    require(unit.element(tree).getEnclosingElement().equals(unit.binary("java.lang.Long")),
                        "The signed-zero sentinel was rebound");
                return super.visitMemberSelect(tree, ignored);
            }
            @Override public Void visitNewClass(NewClassTree tree, Void ignored) {
                require(unit.element(tree).getEnclosingElement().equals(point), "Unexpected helper constructor");
                operations.add("<init>");
                return super.visitNewClass(tree, ignored);
            }
        }.scan(method.getBody(), null);
        require(operations.equals(name.equals(MAKE) ? List.of("<init>") :
            List.of("rotateYaw", "doubleToRawLongBits", "doubleToRawLongBits", "doubleToRawLongBits", MAKE)),
            "Incomplete vector helper bindings");
    }

    private void verifyEnum(ClassTree nested) {
        require(axis == null && nested.getKind() == Tree.Kind.ENUM && nested.getImplementsClause().isEmpty() &&
            nested.getModifiers().getAnnotations().isEmpty(), "Only one plain selector enum is allowed");
        axis = (TypeElement) unit.element(nested);
        for (var member : nested.getMembers()) {
            var binding = unit.element(member);
            if (binding.getKind() == ElementKind.CONSTRUCTOR && end(member) < 0) continue;
            require(binding.getKind() == ElementKind.ENUM_CONSTANT && member instanceof VariableTree variable &&
                variable.getInitializer() instanceof NewClassTree value && value.getArguments().isEmpty() &&
                value.getClassBody() == null && variable.getModifiers().getAnnotations().isEmpty(),
                "Selector enum may not have state or behavior");
            evidence.add("selector:" + binding.getSimpleName());
        }
    }

    private void validateCompound(MethodTree method, ExecutableElement op, boolean encode) {
        var args = op.getParameters();
        var body = method.getBody().getStatements();
        require(args.size() == 1 && same(args.get(0).asType(), encode ? point : tag) &&
            same(op.getReturnType(), encode ? tag : point) && body.size() == (encode ? 5 : 1) &&
            body.get(body.size() - 1) instanceof ReturnTree, "Only fresh three-double compounds are covered");
        var result = ((ReturnTree) body.get(body.size() - 1)).getExpression();
        if (encode) {
            require(body.get(0) instanceof VariableTree variable && variable.getInitializer() instanceof NewClassTree &&
                same(unit.element(variable).asType(), tag) && direct(result, unit.element(variable)),
                "Return the original fresh compound");
            var local = unit.element(body.get(0));
            tagSites.add(((VariableTree) body.get(0)).getInitializer());
            for (int i = 1; i <= 3; ++i) {
                require(body.get(i) instanceof ExpressionStatementTree, "No additional tag reads or writes");
                var call = (MethodInvocationTree) ((ExpressionStatementTree) body.get(i)).getExpression();
                require(direct(receiver(call), local) && call.getArguments().size() == 2 &&
                    call.getArguments().get(1) instanceof MemberSelectTree read &&
                    direct(read.getExpression(), args.get(0)), "Only direct coordinate writes are supported");
                var read = (MemberSelectTree) call.getArguments().get(1);
                tagSites.add(call);
                require(stored.put(key(call), read.getIdentifier().toString()) == null, "Duplicate tag key");
            }
        } else {
            List<? extends ExpressionTree> coords;
            if (legacy) {
                require(result instanceof NewClassTree, "A fresh vector is required");
                coords = ((NewClassTree) result).getArguments();
            } else {
                require(result instanceof MethodInvocationTree call && call.getMethodSelect().toString().equals(MAKE),
                    "Expected a canonical vector constructor");
                coords = ((MethodInvocationTree) result).getArguments();
            }
            require(coords.size() == 3, "Expected three coordinate reads");
            for (int i = 0; i < 3; ++i) {
                require(coords.get(i) instanceof MethodInvocationTree, "Only direct tag reads are supported");
                var read = (MethodInvocationTree) coords.get(i);
                tagSites.add(read);
                require(direct(receiver(read), args.get(0)) && read.getArguments().size() == 1 &&
                    loaded.put(key(read), "xyz".substring(i, i + 1)) == null, "Invalid or duplicate coordinate read");
            }
        }
    }

    private String key(MethodInvocationTree call) {
        var argument = call.getArguments().get(0);
        require(argument instanceof LiteralTree key && key.getValue() instanceof String, "Constant tag key required");
        return (String) ((LiteralTree) argument).getValue();
    }

    private boolean direct(ExpressionTree ref, Element expected) {
        return ref instanceof IdentifierTree && unit.element(ref).equals(expected);
    }

    private ExpressionTree receiver(MethodInvocationTree node) {
        require(node.getMethodSelect() instanceof MemberSelectTree, "Direct receiver required");
        return ((MemberSelectTree) node.getMethodSelect()).getExpression();
    }

    private int start(Tree t) {
        return Math.toIntExact(unit.trees().getSourcePositions().getStartPosition(unit.declarations(), t));
    }

    private int end(Tree t) {
        return Math.toIntExact(unit.trees().getSourcePositions().getEndPosition(unit.declarations(), t));
    }

    private String raw(Tree t) { return unit.source().substring(start(t), end(t)); }

    private void edit(int a, int b, String old, String replacement) {
        require(legacy && unit.source().substring(a, b).equals(old), "Noncanonical vector span or embedded comment");
        edits.add(new Edit(a, b, Math.toIntExact(unit.declarations().getLineMap().getLineNumber(a)), old, replacement));
    }

    private boolean same(TypeMirror type, TypeElement owner) {
        return owner != null && unit.task().getTypes().isSameType(type, owner.asType());
    }

    private String canonical(TypeMirror type) {
        if (Set.of(TypeKind.INT, TypeKind.FLOAT, TypeKind.DOUBLE).contains(type.getKind())) return type.toString();
        for (var item : names.entrySet()) if (same(type, item.getKey())) return item.getValue();
        if (same(type, axis) || same(type, unit.binary("java.lang.Double")) || same(type, unit.binary("java.lang.String")))
            return type.toString();
        if (type.getKind() == TypeKind.VOID) return "void";
        throw new IllegalArgumentException("Unsupported vector carrier: " + type);
    }

    private String signature(ExecutableElement symbol) {
        return symbol.getSimpleName() + ":" + symbol.getParameters().stream()
            .map(p -> canonical(p.asType())).toList() + "->" + canonical(symbol.getReturnType());
    }

    @Override public Void scan(Tree node, Void ignored) {
        if (node == null) return null;
        switch (node.getKind()) {
            case BLOCK, VARIABLE, MODIFIERS, IDENTIFIER, PRIMITIVE_TYPE, RETURN, EXPRESSION_STATEMENT,
                 METHOD_INVOCATION, NEW_CLASS, MEMBER_SELECT, PARENTHESIZED, TYPE_CAST,
                 INT_LITERAL, FLOAT_LITERAL, DOUBLE_LITERAL, NULL_LITERAL, STRING_LITERAL,
                 PLUS, MINUS, MULTIPLY, DIVIDE, UNARY_MINUS, UNARY_PLUS, DIVIDE_ASSIGNMENT,
                 SWITCH, CASE, BREAK -> { return super.scan(node, ignored); }
            default -> throw new IllegalArgumentException("Open vector expression: " + node.getKind());
        }
    }

    @Override public Void visitVariable(VariableTree variable, Void ignored) {
        var binding = unit.element(variable);
        require((binding.getKind() == ElementKind.PARAMETER || binding.getKind() == ElementKind.LOCAL_VARIABLE) &&
            variable.getModifiers().getAnnotations().isEmpty() &&
            !binding.getSimpleName().toString().startsWith("modporter$"), "Invalid local vector binding");
        evidence.add("binding:" + canonical(binding.asType()));
        return super.visitVariable(variable, ignored);
    }

    @Override public Void visitIdentifier(IdentifierTree tree, Void ignored) {
        var e = unit.element(tree);
        if (names.containsKey(e)) {
            require(!e.equals(unit.binary(MATH)), "A math utility is not a value");
            var mapped = names.get(e);
            if (legacy) edits.add(unit.span(tree, e.getSimpleName().toString(),
                mapped.substring(mapped.lastIndexOf('.') + 1)));
        } else {
            require(e.equals(axis) || e.equals(unit.binary("java.lang.Double")) ||
                e.getKind() == ElementKind.PARAMETER || e.getKind() == ElementKind.LOCAL_VARIABLE ||
                (e.getKind() == ElementKind.ENUM_CONSTANT && e.getEnclosingElement().equals(axis)),
                "Foreign vector symbol");
        }
        return null;
    }

    @Override public Void visitMemberSelect(MemberSelectTree tree, Void ignored) {
        var field = unit.element(tree);
        require(point.equals(field.getEnclosingElement()) && field.getKind() == ElementKind.FIELD &&
            field.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL)) &&
            field.asType().getKind() == TypeKind.DOUBLE && Set.of("x","y","z").contains(tree.getIdentifier().toString()),
            "Only the native immutable coordinate fields are supported");
        evidence.add("field:" + field.getSimpleName());
        return scan(tree.getExpression(), ignored);
    }

    @Override public Void visitNewClass(NewClassTree ctor, Void ignored) {
        var method = (ExecutableElement) unit.element(ctor);
        var role = method.getEnclosingElement();
        require(ctor.getIdentifier() instanceof IdentifierTree && ctor.getClassBody() == null &&
            ctor.getTypeArguments().isEmpty() && ctor.getEnclosingExpression() == null &&
            method.getModifiers().contains(Modifier.PUBLIC) && !method.isVarArgs(), "Unexpected constructor");
        var args = method.getParameters().stream().map(p -> p.asType().getKind()).toList();
        if (role.equals(point)) {
            require(legacy && args.equals(List.of(TypeKind.DOUBLE, TypeKind.DOUBLE, TypeKind.DOUBLE)),
                "Expected a canonical three-double constructor");
            edit(start(ctor), end(ctor.getIdentifier()), "new Vec3d", MAKE);
            evidence.add("vector:make");
            creations++;
        } else {
            require((role.equals(cell) && args.size() == 3 && new HashSet<>(args).size() == 1 &&
                Set.of(TypeKind.INT, TypeKind.DOUBLE).contains(args.get(0))) ||
                (role.equals(tag) && args.isEmpty() && tagSites.remove(ctor)), "Foreign vector allocation");
            evidence.add("create:" + names.get(role) + args);
            scan(ctor.getIdentifier(), ignored);
        }
        return scan(ctor.getArguments(), ignored);
    }

    @Override public Void visitMethodInvocation(MethodInvocationTree node, Void ignored) {
        var method = (ExecutableElement) unit.element(node);
        var role = method.getEnclosingElement();
        var name = method.getSimpleName().toString();
        var args = node.getArguments();
        require(node.getTypeArguments().isEmpty() && !method.isVarArgs() &&
            args.size() == method.getParameters().size(), "Unexpected call descriptor");
        if (role.equals(owner)) {
            require(node.getMethodSelect() instanceof IdentifierTree && method.getModifiers().contains(Modifier.STATIC),
                "Foreign transform receiver");
            if (name.equals(MAKE) || name.equals(YAW)) {
                require(!legacy && method.getModifiers().contains(Modifier.PRIVATE) &&
                    same(method.getReturnType(), point), "Forged vector helper");
                if (name.equals(MAKE)) {
                    require(args.size() == 3 && method.getParameters().stream()
                        .allMatch(p -> p.asType().getKind() == TypeKind.DOUBLE), "Invalid canonical creation");
                    evidence.add("vector:make");
                    creations++;
                } else {
                    require(args.size() == 2 && same(method.getParameters().get(0).asType(), point) &&
                        method.getParameters().get(1).asType().getKind() == TypeKind.FLOAT &&
                        args.get(0) instanceof IdentifierTree, "Invalid canonical rotation");
                    evidence.add("vector:yaw");
                    rotations++;
                }
            } else {
                require(method.getModifiers().contains(Modifier.PUBLIC), "Unverified transform helper");
                evidence.add("internal:" + signature(method));
            }
        } else {
            var ref = receiver(node);
            require(method.getModifiers().contains(Modifier.PUBLIC), "Native method is not public");
            if (method.getModifiers().contains(Modifier.STATIC)) {
                require(ref instanceof IdentifierTree && role.equals(unit.element(ref)) &&
                    ((role.equals(unit.binary("java.lang.Math")) &&
                        Set.of("floor", "cos", "sin", "acos", "toDegrees", "toRadians").contains(name)) ||
                        (role.equals(unit.binary(MATH)) && Set.of("cos", "sin").contains(name))),
                    "Unknown or value-qualified static math call");
                evidence.add("math:" + role + ":" + signature(method));
            } else if (role.equals(point) && name.equals("rotateYaw")) {
                require(legacy && ref instanceof IdentifierTree && args.size() == 1 &&
                    method.getParameters().get(0).asType().getKind() == TypeKind.FLOAT &&
                    same(method.getReturnType(), point), "Expected native yaw of an existing vector");
                edit(start(node), start(args.get(0)), raw(ref) + ".rotateYaw(", YAW + "(" + raw(ref) + ", ");
                evidence.add("vector:yaw");
                rotations++;
                scan(ref, ignored);
            } else {
                require(!role.equals(tag) || tagSites.remove(node), "Compound operation outside the verified codec");
                String output = name;
                if (role.equals(tag) && name.equals(legacy ? "setDouble" : "putDouble")) {
                    output = "putDouble";
                    if (legacy) {
                        int last = end(node.getMethodSelect());
                        edit(last - name.length(), last, name, output);
                    }
                } else {
                    require((role.equals(point) && Set.of("dotProduct", "length").contains(name)) ||
                        (role.equals(cell) && Set.of("getX", "getY", "getZ").contains(name)) ||
                        (role.equals(tag) && name.equals("getDouble")), "Unverified native vector operation");
                }
                evidence.add("operation:" + names.get(role) + ":" + output +
                    signature(method).substring(name.length()));
                scan(ref, ignored);
            }
        }
        return scan(args, ignored);
    }
}
