package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Bind a direction-pair cache and its signed basis in a single attributed graph. */
final class SignedFrameAttribution {
    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                  Set<Path> selected, boolean legacy) throws IOException {
        var bases = new HashSet<TypeElement>();
        var used = new HashSet<TypeElement>();
        var result = session.compile(binaries, sources, selected, legacy, (unit, source) -> {
            var owner = unit.declarations().getTypeDecls().get(0);
            if (owner.getKind() == Tree.Kind.ENUM) {
                bases.add((TypeElement) unit.element(owner));
                return SignedAxisAttribution.prove(unit, source);
            }
            return consume(unit, source, used);
        }, (unit, source) -> SignedAxisAttribution.passive(unit, selected));
        require(!used.isEmpty() && bases.equals(used), "Every frame must consume a verified local basis");
        return result;
    }

    static Plan consume(Unit unit, boolean legacy, Set<TypeElement> used) {
        var frame = new SignedFrameAttribution(unit, legacy);
        var plan = frame.prove();
        used.add(frame.basis);
        return plan;
    }

    private final Unit unit;
    private final boolean legacy;
    private final TypeElement owner, face, tableType, tableFactory;
    private final ClassTree type;
    private final String faceName;
    private TypeElement basis;
    private ExecutableElement decoder, cross;
    private Element table, coordinate;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<Element> roles = new LinkedHashSet<>();

    private SignedFrameAttribution(Unit unit, boolean legacy) {
        this.unit = unit;
        this.legacy = legacy;
        this.type = (ClassTree) unit.declarations().getTypeDecls().get(0);
        this.owner = (TypeElement) unit.element(type);
        faceName = legacy ? "EnumFacing" : "Direction";
        face = unit.binary("net.minecraft.util." + faceName);
        tableType = unit.binary("com.google.common.collect.Table");
        tableFactory = unit.binary("com.google.common.collect.HashBasedTable");
    }

    private Plan prove() {
        require(type.getKind() == Tree.Kind.CLASS && type.getImplementsClause().isEmpty() &&
            type.getTypeParameters().isEmpty() && type.getExtendsClause() == null &&
            type.getModifiers().getAnnotations().isEmpty() &&
            (owner.getModifiers().equals(Set.of(Modifier.PUBLIC)) ||
                owner.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL))),
            "Expected a complete direction frame declaration");
        var imports = new HashSet<Element>();
        for (var imp : unit.declarations().getImports()) {
            var node = imp.getQualifiedIdentifier();
            var binding = unit.element(node);
            require(!imp.isStatic() && imports.add(binding), "Unexpected frame import");
            if (binding.equals(face)) replace(node, face.getQualifiedName().toString(), "net.minecraft.util.Direction");
        }
        require(imports.equals(Set.of(face, tableType, tableFactory)), "Frame imports must bind the native types");
        evidence.add("frame:" + owner.getQualifiedName());
        MethodTree constructor = null, getter = null;
        BlockTree init = null;
        for (var member : type.getMembers()) {
            if (member instanceof VariableTree field) field(field);
            else if (member instanceof MethodTree method) {
                var symbol = unit.element(method);
                if (symbol.getKind() == ElementKind.CONSTRUCTOR) {
                    require(constructor == null, "Only one constructor");
                    constructor = method;
                } else {
                    require(getter == null, "Only one frame lookup");
                    getter = method;
                }
            } else {
                require(member instanceof BlockTree b && b.isStatic() && init == null && table != null,
                    "Expected one cache initializer after its declaration");
                init = (BlockTree) member;
            }
        }
        require(roles.size() == 6 && init != null && table != null && constructor != null && getter != null,
            "Incomplete frame");
        constructor(constructor);
        fill(init);
        getter(getter);
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void replace(Tree node, String from, String to) {
        Edit edit = unit.span(node, from, to);
        if (legacy) edits.add(edit);
    }

    private void identifier(Tree node, Element expected) {
        require(node instanceof IdentifierTree && expected.equals(unit.element(node)),
            "Foreign frame operand or evaluated qualifier");
    }

    private void nativeType(Tree node) {
        identifier(node, face);
        replace(node, faceName, "Direction");
    }

    private void field(VariableTree field) {
        var binding = unit.element(field);
        var flags = binding.getModifiers();
        require(field.getModifiers().getAnnotations().isEmpty(), "Unproved frame annotation");
        if (!flags.contains(Modifier.STATIC)) {
            require(flags.equals(Set.of(Modifier.PUBLIC, Modifier.FINAL)) && field.getInitializer() == null &&
                roles.add(binding), "Require final constructor-bound directions");
            nativeType(field.getType());
            return;
        }
        require(table == null && flags.equals(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)) &&
            field.getType() instanceof ParameterizedTypeTree && field.getInitializer() instanceof MethodInvocationTree,
            "Require one private static final direction table");
        var tableDecl = (ParameterizedTypeTree) field.getType();
        identifier(tableDecl.getType(), tableType);
        var types = tableDecl.getTypeArguments();
        require(types.size() == 3, "Incomplete table type");
        nativeType(types.get(0));
        nativeType(types.get(1));
        identifier(types.get(2), owner);
        var make = (MethodInvocationTree) field.getInitializer();
        var factory = call(make, tableFactory, "create", 0, true);
        identifier(factory.getExpression(), tableFactory);
        table = binding;
        evidence.add("cache:" + binding.getSimpleName());
    }

    private MemberSelectTree call(MethodInvocationTree invocation, TypeElement expected, String method,
                                  int arity, boolean isStatic) {
        require(invocation.getMethodSelect() instanceof MemberSelectTree &&
            invocation.getArguments().size() == arity && invocation.getTypeArguments().isEmpty(),
            "Frame call must use a direct receiver");
        var select = (MemberSelectTree) invocation.getMethodSelect();
        var callee = (ExecutableElement) unit.element(select);
        require(callee.getEnclosingElement().equals(expected) && callee.getParameters().size() == arity &&
            !callee.isVarArgs() && callee.getModifiers().contains(Modifier.STATIC) == isStatic &&
            (method == null || callee.getSimpleName().contentEquals(method)), "Unexpected frame method");
        return select;
    }

    private void parameters(MethodTree method, Set<Modifier> flags) {
        require(method.getModifiers().getAnnotations().isEmpty() && method.getTypeParameters().isEmpty() &&
            method.getReceiverParameter() == null && method.getThrows().isEmpty() && method.getBody() != null &&
            unit.element(method).getModifiers().equals(flags) && method.getParameters().size() == 2,
            "Unexpected frame method declaration");
        for (var parameter : method.getParameters()) {
            require(parameter.getModifiers().getAnnotations().isEmpty(), "Unproved parameter annotation");
            nativeType(parameter.getType());
        }
    }

    private void constructor(MethodTree ctor) {
        parameters(ctor, Set.of(Modifier.PRIVATE));
        var first = unit.element(ctor.getParameters().get(0));
        var second = unit.element(ctor.getParameters().get(1));
        var body = ctor.getBody().getStatements();
        require(body.size() == 9 && unit.trees().getSourcePositions()
            .getEndPosition(unit.declarations(), body.get(0)) < 0, "Only implicit super and frame initialization");
        identifier(write(body.get(1), "first"), first);
        opposite(write(body.get(2), "opposite-first"), first);
        identifier(write(body.get(3), "second"), second);
        opposite(write(body.get(4), "opposite-second"), second);
        var a = decode(body.get(5), first);
        var b = decode(body.get(6), second);
        product(write(body.get(7), "first-cross-second"), a, b);
        product(write(body.get(8), "second-cross-first"), b, a);
        require(roles.isEmpty(), "Every direction must be assigned once");
        evidence.add("basis:" + basis.getQualifiedName() + ":" + decoder.getSimpleName() + ":" +
            cross.getSimpleName() + ":" + coordinate.getSimpleName());
    }

    private ExpressionTree write(StatementTree node, String role) {
        require(node instanceof ExpressionStatementTree statement && statement.getExpression() instanceof AssignmentTree,
            "Expected a direct frame assignment");
        var assignment = (AssignmentTree) ((ExpressionStatementTree) node).getExpression();
        var field = assignment.getVariable();
        require(field instanceof MemberSelectTree select && select.getExpression() instanceof IdentifierTree ref &&
            ref.getName().contentEquals("this") && roles.remove(unit.element(field)),
            "Do not redirect frame writes or repeat fields");
        evidence.add("field:" + unit.element(field).getSimpleName() + ":" + role);
        return assignment.getExpression();
    }

    private void opposite(ExpressionTree value, Element parameter) {
        require(value instanceof MethodInvocationTree, "Expected the native opposite");
        var invocation = (MethodInvocationTree) value;
        var select = call(invocation, face, "getOpposite", 0, false);
        identifier(select.getExpression(), parameter);
    }

    private Element decode(StatementTree node, Element parameter) {
        require(node instanceof VariableTree variable &&
            variable.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)) &&
            variable.getModifiers().getAnnotations().isEmpty() && variable.getInitializer() instanceof MethodInvocationTree,
            "Require a local final signed basis selector");
        var local = (VariableTree) node;
        var axis = unit.element(local.getType());
        require(axis.getKind() == ElementKind.ENUM && unit.trees().getPath(axis) != null,
            "Basis must come from the same source graph");
        if (basis == null) basis = (TypeElement) axis;
        identifier(local.getType(), basis);
        var invocation = (MethodInvocationTree) local.getInitializer();
        var select = call(invocation, basis, null, 1, true);
        identifier(select.getExpression(), basis);
        identifier(invocation.getArguments().get(0), parameter);
        var callee = (ExecutableElement) unit.element(select);
        require(same(callee.getParameters().get(0), face) && (decoder == null || decoder.equals(callee)),
            "Both axes must use the same audited native decoder");
        decoder = callee;
        return unit.element(local);
    }

    private boolean same(Element symbol, TypeElement expected) {
        return unit.task().getTypes().isSameType(symbol.asType(), expected.asType());
    }

    private void product(ExpressionTree value, Element a, Element b) {
        require(value instanceof MemberSelectTree access && access.getExpression() instanceof MethodInvocationTree,
            "Require an axis product followed by its native direction field");
        var field = unit.element(value);
        require(field.getEnclosingElement().equals(basis) && field.getKind() == ElementKind.FIELD &&
            !field.getModifiers().contains(Modifier.STATIC) && same(field, face) &&
            (coordinate == null || coordinate.equals(field)), "Foreign signed-axis projection");
        coordinate = field;
        var invocation = (MethodInvocationTree) ((MemberSelectTree) value).getExpression();
        var select = call(invocation, basis, null, 1, false);
        identifier(select.getExpression(), a);
        identifier(invocation.getArguments().get(0), b);
        var callee = (ExecutableElement) unit.element(select);
        // A proved signed enum admits a unary instance method taking another local
        // axis only as a direct delegate to its ordered two-axis table lookup.
        require(same(callee.getParameters().get(0), basis) && (cross == null || cross.equals(callee)),
            "Require the same audited ordered product");
        cross = callee;
    }

    private ExpressionTree unwrap(ExpressionTree value) {
        return value instanceof ParenthesizedTree parens ? parens.getExpression() : value;
    }

    private StatementTree single(StatementTree node) {
        if (!(node instanceof BlockTree block)) return node;
        require(block.getStatements().size() == 1, "Unexpected cache side effect");
        return block.getStatements().get(0);
    }

    private EnhancedForLoopTree loop(StatementTree node) {
        var first = single(node);
        require(first instanceof EnhancedForLoopTree, "Expected native direction iteration");
        var loop = (EnhancedForLoopTree) first;
        var binding = loop.getVariable();
        require(binding.getModifiers().getAnnotations().isEmpty(), "Unverified loop annotation");
        nativeType(binding.getType());
        var source = loop.getExpression();
        var array = unit.element(source);
        String name = legacy ? "VALUES" : "BY_INDEX";
        require(source instanceof MemberSelectTree select && select.getExpression() instanceof IdentifierTree &&
            face.equals(unit.element(select.getExpression())) && array.getKind() == ElementKind.FIELD &&
            array.getEnclosingElement().equals(face) && array.getSimpleName().contentEquals(name) &&
            array.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL, Modifier.PUBLIC)) &&
            unit.task().getTypes().isSameType(array.asType(), unit.task().getTypes().getArrayType(face.asType())),
            "Iterate the native shared direction table twice; never clone its values");
        replace(source, faceName + "." + name, "Direction.BY_INDEX");
        return loop;
    }

    private void axis(ExpressionTree operand, Element direction) {
        require(operand instanceof MethodInvocationTree, "Expected a native axis read");
        var select = call((MethodInvocationTree) operand, face, "getAxis", 0, false);
        identifier(select.getExpression(), direction);
        // Some mapped JARs keep a pre-remap InnerClasses simple name. Bind
        // getAxis() by its declared JVM return owner, not a source spelling.
        var type = ((ExecutableElement) unit.element(select)).getReturnType();
        var owner = unit.task().getTypes().asElement(type);
        require(owner instanceof TypeElement axis && owner.getKind() == ElementKind.ENUM &&
            owner.getModifiers().contains(Modifier.PUBLIC) && unit.trees().getPath(owner) == null &&
            (legacy
                ? owner.getEnclosingElement().equals(face.getEnclosingElement()) &&
                    axis.getQualifiedName().contentEquals(face.getQualifiedName() + "$Axis")
                : owner.getEnclosingElement().equals(face) &&
                    axis.getQualifiedName().contentEquals(face.getQualifiedName() + ".Axis")) &&
            unit.task().getElements().getBinaryName(axis).contentEquals(face.getQualifiedName() + "$Axis") &&
            unit.task().getTypes().isSameType(type, axis.asType()),
            "Require the native coordinate axis identity");
    }

    private void fill(BlockTree init) {
        var outer = loop(init);
        var inner = loop(outer.getStatement());
        var a = unit.element(outer.getVariable());
        var b = unit.element(inner.getVariable());
        var body = single(inner.getStatement());
        require(body instanceof IfTree condition && condition.getElseStatement() == null, "Require one axis filter");
        var filter = (IfTree) body;
        var test = unwrap(filter.getCondition());
        require(test.getKind() == Tree.Kind.NOT_EQUAL_TO, "Cache only perpendicular direction pairs");
        axis(((BinaryTree) test).getLeftOperand(), b);
        axis(((BinaryTree) test).getRightOperand(), a);
        var insert = single(filter.getThenStatement());
        require(insert instanceof ExpressionStatementTree entry && entry.getExpression() instanceof MethodInvocationTree,
            "Expected a single table insertion");
        var invocation = (MethodInvocationTree) ((ExpressionStatementTree) insert).getExpression();
        identifier(call(invocation, tableType, "put", 3, false).getExpression(), table);
        var args = invocation.getArguments();
        identifier(args.get(0), a);
        identifier(args.get(1), b);
        require(args.get(2) instanceof NewClassTree create && create.getEnclosingExpression() == null &&
            create.getClassBody() == null && create.getArguments().size() == 2 && create.getTypeArguments().isEmpty(),
            "Construct the direct frame value for each pair");
        var create = (NewClassTree) args.get(2);
        identifier(create.getIdentifier(), owner);
        identifier(create.getArguments().get(0), a);
        identifier(create.getArguments().get(1), b);
        evidence.add("pairs:outer-inner:shared:perpendicular");
    }

    private void getter(MethodTree get) {
        parameters(get, Set.of(Modifier.PUBLIC, Modifier.STATIC));
        identifier(get.getReturnType(), owner);
        var result = single(get.getBody());
        require(result instanceof ReturnTree ret && ret.getExpression() instanceof MethodInvocationTree,
            "Return the existing cached frame or null");
        var lookup = (MethodInvocationTree) ((ReturnTree) result).getExpression();
        identifier(call(lookup, tableType, "get", 2, false).getExpression(), table);
        identifier(lookup.getArguments().get(0), unit.element(get.getParameters().get(0)));
        identifier(lookup.getArguments().get(1), unit.element(get.getParameters().get(1)));
        evidence.add("lookup:" + get.getName());
    }
}
