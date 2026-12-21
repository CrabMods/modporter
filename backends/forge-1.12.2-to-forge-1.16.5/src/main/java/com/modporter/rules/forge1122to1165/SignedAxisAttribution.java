package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * Signed-axis enums initialized by native direction constants. Prove the bijection, the
 * constructor's component reads and the authored lookup tables, rather than replacing
 * enum ordinals, table cells or public values arrays with engine-owned state.
 */
final class SignedAxisAttribution {
    private static final List<String> DOMAIN = List.of("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST");

    private record Vector(int x, int y, int z) {
        private Vector invert() { return new Vector(-x, -y, -z); }
        private Vector cross(Vector b) {
            return new Vector(y*b.z - z*b.y, z*b.x - x*b.z, x*b.y - y*b.x);
        }
    }
    private static final Map<String, Vector> VECTORS = Map.of(
        "WEST", new Vector(-1, 0, 0), "EAST", new Vector(1, 0, 0),
        "DOWN", new Vector(0, -1, 0), "UP", new Vector(0, 1, 0),
        "NORTH", new Vector(0, 0, -1), "SOUTH", new Vector(0, 0, 1));
    private static final Vector ZERO = new Vector(0, 0, 0);
    private final Unit unit;
    private final boolean legacy;
    private final TypeElement axis, face;
    private final String oldName;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Map<Element,Vector> vectors = new LinkedHashMap<>();
    private final Map<Element,Integer> tables = new LinkedHashMap<>();
    private final Set<Element> zeroes = new HashSet<>();
    private final Set<Element> fields = new HashSet<>();

    static Map<Path,Plan> inspect(Session session, List<Path> binaries, Map<Path,String> sources,
                                  Set<Path> selected, boolean legacy) throws IOException {
        return session.compile(binaries, sources, selected, legacy,
            SignedAxisAttribution::prove,
            (unit, source) -> passive(unit, selected));
    }

    static Plan prove(Unit unit, boolean legacy) {
        return new SignedAxisAttribution(unit, legacy).check();
    }

    /** Expose just the already checked enum identities and axis dimensions to a coupled consumer. */
    static Plan dimensions(Unit unit, boolean legacy, Map<TypeElement, Map<Element, Integer>> inventory) {
        var signed = new SignedAxisAttribution(unit, legacy);
        var plan = signed.check();
        var result = new HashMap<Element, Integer>();
        signed.vectors.forEach((symbol, v) ->
            result.put(symbol, v.x() != 0 ? 0 : v.y() != 0 ? 1 : 2));
        require(inventory.put(signed.axis, Map.copyOf(result)) == null, "Duplicate signed basis");
        return plan;
    }

    // Direct symbolic consumers are rejected by Session. Also exclude dynamic discovery
    // (class loading, reflection, foreign factories) anywhere outside the selected units.
    static void passive(Unit unit, Set<Path> selected) {
        if (selected.contains(Path.of(unit.declarations().getSourceFile().toUri()))) return;
        new com.sun.source.util.TreeScanner<Void, Void>() {
            private void target(Tree node) {
                var symbol = unit.element(node);
                var owner = symbol.getEnclosingElement();
                require(unit.trees().getPath(owner) != null || (owner.equals(unit.binary("java.lang.Object")) &&
                    symbol.getKind() == ElementKind.CONSTRUCTOR), "Unverified call in a companion source");
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                target(node);
                return super.visitMethodInvocation(node, unused);
            }

            @Override public Void visitNewClass(NewClassTree node, Void unused) {
                target(node);
                return super.visitNewClass(node, unused);
            }

            @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                throw new IllegalArgumentException("Unverified method handle in a companion source");
            }

            @Override public Void visitMethod(MethodTree node, Void unused) {
                require(!node.getModifiers().getFlags().contains(Modifier.NATIVE), "Native companion entry point");
                return super.visitMethod(node, unused);
            }

            @Override public Void visitAnnotation(AnnotationTree node, Void unused) {
                require(unit.element(node.getAnnotationType()).getEnclosingElement() instanceof PackageElement pkg &&
                    pkg.getQualifiedName().contentEquals("java.lang"), "Unverified companion annotation");
                return super.visitAnnotation(node, unused);
            }
        }.scan(unit.declarations(), null);
    }

    private SignedAxisAttribution(Unit unit, boolean legacy) {
        this.unit = unit;
        this.legacy = legacy;
        oldName = legacy ? "EnumFacing" : "Direction";
        face = unit.binary("net.minecraft.util." + oldName);
        var node = (ClassTree) unit.declarations().getTypeDecls().get(0);
        axis = (TypeElement) unit.element(node);
        require(node.getKind() == Tree.Kind.ENUM && node.getImplementsClause().isEmpty() &&
            node.getModifiers().getAnnotations().isEmpty() && axis.getModifiers().contains(Modifier.PUBLIC),
            "Require a public axis enum with no attached implementation");
    }

    private void replace(Tree tree, String before, String after) {
        var edit = unit.span(tree, before, after);
        if (legacy && !before.equals(after)) edits.add(edit);
    }

    private void nativeType(Tree tree) {
        require(tree instanceof IdentifierTree && unit.element(tree).equals(face), "Expected the native direction type");
        replace(tree, oldName, "Direction");
    }

    private Plan check() {
        var file = unit.declarations();
        var imports = file.getImports();
        require(imports.size() == 1 && !imports.get(0).isStatic() &&
            unit.element(imports.get(0).getQualifiedIdentifier()).equals(face),
            "Require just the native direction import");
        replace(imports.get(0).getQualifiedIdentifier(), face.getQualifiedName().toString(), "net.minecraft.util.Direction");
        require(face.getKind() == ElementKind.ENUM && face.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.ENUM_CONSTANT).map(e -> e.getSimpleName().toString())
            .toList().equals(DOMAIN), "Unexpected native direction inventory");
        evidence.add("axis:" + axis.getQualifiedName());
        var methods = new ArrayList<MethodTree>();
        var node = (ClassTree) file.getTypeDecls().get(0);
        for (var member : node.getMembers()) {
            require(member instanceof VariableTree || member instanceof MethodTree,
                "No extra initializer, subtype or nested owner");
            var symbol = unit.element(member);
            if (member instanceof VariableTree field) {
                require(field.getModifiers().getAnnotations().isEmpty(), "Unproven field annotation");
                if (symbol.getKind() == ElementKind.ENUM_CONSTANT) constant(field, symbol);
                else if (symbol.getModifiers().contains(Modifier.STATIC)) table(field, symbol);
                else {
                    require(symbol.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL)) &&
                        field.getInitializer() == null, "Only final constructor-bound data");
                    fields.add(symbol);
                    if (symbol.asType().toString().equals(face.getQualifiedName().toString())) nativeType(field.getType());
                }
            } else methods.add((MethodTree) member);
        }
        require(vectors.size() == 6 && Set.copyOf(vectors.values()).equals(Set.copyOf(VECTORS.values())) &&
            fields.size() == 5, "Expected six signed axes, three coordinates, a name and a native direction");
        verifyMethods(methods);
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void constant(VariableTree field, Element symbol) {
        require(field.getInitializer() instanceof NewClassTree, "Expected enum initialization");
        var init = (NewClassTree) field.getInitializer();
        var args = init.getArguments();
        require(init.getClassBody() == null && args.size() == 2 && args.get(0).getKind() == Tree.Kind.STRING_LITERAL &&
            args.get(1) instanceof MemberSelectTree, "Require a string and a direct native constant per axis");
        var source = (MemberSelectTree) args.get(1);
        nativeType(source.getExpression());
        var binding = unit.element(source);
        require(binding.getKind() == ElementKind.ENUM_CONSTANT && binding.getEnclosingElement().equals(face),
            "Foreign axis initializer");
        vectors.put(symbol, VECTORS.get(binding.getSimpleName().toString()));
        evidence.add("local:" + symbol.getSimpleName() + ":" + args.get(0) + ":" + binding.getSimpleName());
    }

    private void table(VariableTree field, Element symbol) {
        var init = field.getInitializer();
        require(vectors.size() == 6 && init != null && symbol.getModifiers().contains(Modifier.FINAL),
            "Only initialized final tables after all six constants");
        var type = symbol.asType().toString();
        var own = axis.getQualifiedName().toString();
        if (type.equals(own) && init.getKind() == Tree.Kind.NULL_LITERAL) {
            require(symbol.getModifiers().contains(Modifier.PRIVATE), "Null sentinel must remain private");
            zeroes.add(symbol);
            evidence.add("zero:" + symbol.getSimpleName());
            return;
        }
        if (type.equals(own + "[]") && init instanceof MethodInvocationTree call) {
            var factory = unit.element(call.getMethodSelect());
            require(factory.getEnclosingElement().equals(axis) && factory.getSimpleName().contentEquals("values") &&
                call.getMethodSelect() instanceof IdentifierTree && call.getArguments().isEmpty() &&
                symbol.getModifiers().contains(Modifier.PUBLIC), "Only the local values() array may be exposed");
            evidence.add("values:" + symbol.getSimpleName());
            return;
        }
        require(symbol.getModifiers().contains(Modifier.PRIVATE) &&
            (type.equals(own + "[]") || type.equals(own + "[][]")), "Unexpected initializer or exposed table");
        var order = List.copyOf(vectors.values());
        int arity = type.equals(own + "[]") ? 1 : 2;
        require(!tables.containsValue(arity), "Duplicate lookup table");
        tables.put(symbol, arity);
        var entries = array(init);
        for (int i = 0; i < 6; i++) {
            var first = order.get(i);
            if (arity == 1) checkValue(entries.get(i), first.invert());
            else {
                var row = array(entries.get(i));
                for (int j = 0; j < 6; j++) checkValue(row.get(j), first.cross(order.get(j)));
            }
        }
        evidence.add("lookup:" + symbol.getSimpleName() + ":" + arity);
    }

    private List<? extends ExpressionTree> array(ExpressionTree expression) {
        require(expression instanceof NewArrayTree, "Expected literal axis table");
        var array = (NewArrayTree) expression;
        var values = array.getInitializers();
        require(array.getDimensions().isEmpty() && values != null && values.size() == 6 &&
            array.getAnnotations().isEmpty() && array.getDimAnnotations().stream().allMatch(List::isEmpty),
            "Axis table dimensions must follow the six authored ordinals");
        return values;
    }

    private void checkValue(ExpressionTree expression, Vector expected) {
        if (expression.getKind() == Tree.Kind.NULL_LITERAL) {
            require(expected.equals(ZERO), "Only parallel axes yield null");
            return;
        }
        require(expression instanceof IdentifierTree, "Only a direct local axis or a null sentinel");
        var binding = unit.element(expression);
        require(expected.equals(zeroes.contains(binding) ? ZERO : vectors.get(binding)), "Unexpected signed-axis table cell");
    }

    private void verifyMethods(List<MethodTree> methods) {
        int constructors = 0;
        int selectors = 0;
        var lookups = new HashMap<Element,Integer>();
        var wrappers = new ArrayList<MethodTree>();
        for (var method : methods) {
            var symbol = (ExecutableElement) unit.element(method);
            require(method.getModifiers().getAnnotations().isEmpty() && method.getTypeParameters().isEmpty() &&
                !symbol.isVarArgs() && method.getThrows().isEmpty() && method.getReceiverParameter() == null &&
                method.getBody() != null && method.getParameters().stream()
                    .allMatch(p -> p.getModifiers().getAnnotations().isEmpty()), "Unexpected executable contract");
            if (symbol.getKind() == ElementKind.CONSTRUCTOR) {
                constructor(method);
                constructors++;
                continue;
            }
            var flags = symbol.getModifiers();
            require(unit.task().getTypes().isSameType(symbol.getReturnType(), axis.asType()) &&
                method.getBody().getStatements().size() == 1 && (flags.equals(Set.of(Modifier.PUBLIC)) ||
                flags.equals(Set.of(Modifier.PUBLIC, Modifier.STATIC))), "Expected only direct axis operations");
            var body = method.getBody().getStatements().get(0);
            if (!flags.contains(Modifier.STATIC)) wrappers.add(method);
            else if (body instanceof SwitchTree dispatch) {
                selector(method, dispatch);
                selectors++;
            } else lookups.put(symbol, lookup(method));
        }
        require(constructors == 1 && selectors == 1 && lookups.size() == tables.size() &&
            new HashSet<>(lookups.values()).equals(new HashSet<>(tables.values())),
            "Require one constructor, one native decoder and one lookup for each table");
        for (var method : wrappers) wrapper(method, lookups);
    }

    private void constructor(MethodTree method) {
        var params = method.getParameters();
        var body = method.getBody().getStatements();
        require(method.getModifiers().getFlags().contains(Modifier.PRIVATE) && params.size() == 2 &&
            unit.element(params.get(0)).asType().toString().equals("java.lang.String") &&
            body.size() == 6 && unit.trees().getSourcePositions().getEndPosition(unit.declarations(), body.get(0)) < 0,
            "Expected a private (String, direction) constructor and implicit super");
        nativeType(params.get(1).getType());
        var label = unit.element(params.get(0));
        var direction = unit.element(params.get(1));
        var pending = new HashSet<>(fields);
        var roles = new HashSet<String>();
        for (var statement : body.subList(1, body.size())) {
            require(statement instanceof ExpressionStatementTree e && e.getExpression() instanceof AssignmentTree,
                "Unexpected constructor statement");
            var assignment = (AssignmentTree) ((ExpressionStatementTree) statement).getExpression();
            var target = assignment.getVariable();
            var field = unit.element(target);
            require(target instanceof MemberSelectTree f && isThis(f.getExpression()) && pending.remove(field),
                "Initialize each axis field exactly once");
            var value = assignment.getExpression();
            String role;
            if (value instanceof IdentifierTree) {
                var binding = unit.element(value);
                require((binding.equals(label) || binding.equals(direction)) &&
                    unit.task().getTypes().isSameType(binding.asType(), field.asType()), "Unexpected native field alias");
                role = binding.equals(label) ? "label" : "face";
            } else {
                require(field.asType().getKind() == TypeKind.INT && value instanceof MethodInvocationTree,
                    "Expected a direct native coordinate read");
                role = offset((MethodInvocationTree) value, direction);
            }
            require(roles.add(role), "Duplicate coordinate");
            evidence.add("field:" + field.getSimpleName() + ":" + role);
        }
        require(pending.isEmpty() && roles.equals(Set.of("X", "Y", "Z", "label", "face")),
            "Missing axis field assignment");
    }

    private String offset(MethodInvocationTree call, Element direction) {
        require(call.getMethodSelect() instanceof MemberSelectTree && call.getArguments().isEmpty() &&
            call.getTypeArguments().isEmpty(), "No custom coordinate producer");
        var select = (MemberSelectTree) call.getMethodSelect();
        var receiver = select.getExpression();
        var symbol = (ExecutableElement) unit.element(select);
        require(receiver instanceof IdentifierTree && direction.equals(unit.element(receiver)) &&
            symbol.getEnclosingElement().equals(face) && symbol.getReturnType().getKind() == TypeKind.INT &&
            !symbol.getModifiers().contains(Modifier.STATIC) && symbol.getParameters().isEmpty(),
            "Require native direction getter on the constructor parameter");
        String method = symbol.getSimpleName().toString();
        for (String component : List.of("X", "Y", "Z")) {
            String replacement = "get" + component + "Offset";
            if (method.equals(legacy ? "getFrontOffset" + component : replacement)) {
                String prefix = direction.getSimpleName() + ".";
                replace(select, prefix + method, prefix + replacement);
                return component;
            }
        }
        throw new IllegalArgumentException("Unexpected direction getter");
    }

    private void selector(MethodTree method, SwitchTree dispatch) {
        var params = method.getParameters();
        require(params.size() == 1, "Expected a single native decoder parameter");
        nativeType(params.get(0).getType());
        var direction = unit.element(params.get(0));
        var selector = dispatch.getExpression();
        while (selector instanceof ParenthesizedTree parens) selector = parens.getExpression();
        require(selector instanceof IdentifierTree && direction.equals(unit.element(selector)),
            "Switch directly on the native direction");
        boolean fallback = false;
        var keys = new HashSet<String>();
        for (var arm : dispatch.getCases()) {
            var labels = arm.getExpressions();
            var statements = arm.getStatements();
            require(arm.getCaseKind() == CaseTree.CaseKind.STATEMENT && labels.size() <= 1 &&
                statements != null && statements.size() == 1, "No grouped or fall-through direction cases");
            var only = statements.get(0);
            if (labels.isEmpty()) {
                require(!fallback && only instanceof ThrowTree, "Expected one explicit invalid-direction fallback");
                var thrown = ((ThrowTree) only).getExpression();
                require(thrown instanceof NewClassTree construction && construction.getClassBody() == null &&
                    construction.getEnclosingExpression() == null &&
                    unit.element(construction.getIdentifier()).equals(unit.binary("java.lang.IllegalArgumentException")) &&
                    construction.getArguments().size() == 1 &&
                    construction.getArguments().get(0) instanceof MethodInvocationTree render &&
                    render.getArguments().isEmpty() && render.getTypeArguments().isEmpty() &&
                    render.getMethodSelect() instanceof MemberSelectTree call && call.getIdentifier().contentEquals("toString") &&
                    call.getExpression() instanceof IdentifierTree && direction.equals(unit.element(call.getExpression())),
                    "Keep the native default exception and direction diagnostic");
                fallback = true;
            } else {
                var label = unit.element(labels.get(0));
                var key = label.getSimpleName().toString();
                require(label.getKind() == ElementKind.ENUM_CONSTANT && label.getEnclosingElement().equals(face) &&
                    only instanceof ReturnTree && keys.add(key), "Unexpected direction arm");
                var result = ((ReturnTree) only).getExpression();
                checkValue(result, VECTORS.get(key));
                evidence.add("case:" + key + ":" + unit.element(result).getSimpleName());
            }
        }
        require(fallback && keys.equals(Set.copyOf(DOMAIN)), "Require all six directions and an explicit fallback");
        evidence.add("decode:" + method.getName() + ":null-switch");
    }

    private ExpressionTree returned(MethodTree method) {
        var statement = method.getBody().getStatements().get(0);
        require(statement instanceof ReturnTree, "Only direct lookup results may escape");
        return ((ReturnTree) statement).getExpression();
    }

    private int lookup(MethodTree method) {
        var params = method.getParameters();
        int dimension = params.size();
        require(dimension == 1 || dimension == 2, "Unexpected signed-axis arity");
        var value = returned(method);
        for (int i = dimension - 1; i >= 0; i--) {
            var binding = unit.element(params.get(i));
            require(unit.task().getTypes().isSameType(binding.asType(), axis.asType()) &&
                value instanceof ArrayAccessTree access &&
                access.getIndex() instanceof MethodInvocationTree call && call.getArguments().isEmpty() &&
                call.getTypeArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree select &&
                select.getIdentifier().contentEquals("ordinal") && select.getExpression() instanceof IdentifierTree &&
                unit.element(select).getEnclosingElement().equals(unit.binary("java.lang.Enum")) &&
                binding.equals(unit.element(select.getExpression())), "Require local axis ordinals in declared order");
            value = ((ArrayAccessTree) value).getExpression();
        }
        require(value instanceof IdentifierTree && Integer.valueOf(dimension).equals(tables.get(unit.element(value))),
            "Read only the validated lookup table");
        evidence.add("operation:" + method.getName() + ":" + dimension);
        return dimension;
    }

    private static boolean isThis(ExpressionTree expression) {
        return expression instanceof IdentifierTree id && id.getName().contentEquals("this");
    }

    private void wrapper(MethodTree method, Map<Element,Integer> lookups) {
        var value = returned(method);
        var params = method.getParameters();
        require(value instanceof MethodInvocationTree, "No opaque axis operation");
        var call = (MethodInvocationTree) value;
        var args = call.getArguments();
        var target = unit.element(call.getMethodSelect());
        require(call.getTypeArguments().isEmpty() && call.getMethodSelect() instanceof IdentifierTree &&
            Integer.valueOf(args.size()).equals(lookups.get(target)) && args.size() == params.size() + 1 &&
            isThis(args.get(0)), "Delegate directly to an audited static lookup");
        if (!params.isEmpty()) {
            var param = unit.element(params.get(0));
            require(unit.task().getTypes().isSameType(param.asType(), axis.asType()) &&
                args.get(1) instanceof IdentifierTree && param.equals(unit.element(args.get(1))),
                "Do not transform the second signed axis");
        }
        evidence.add("wrapper:" + method.getName() + ":" + target.getSimpleName() + ":" + args.size());
    }
}
