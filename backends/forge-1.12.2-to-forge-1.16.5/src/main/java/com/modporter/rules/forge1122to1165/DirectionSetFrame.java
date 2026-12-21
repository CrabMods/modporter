package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** A six-bit enum set is not an integer field. Preserve the live view, mutation order,
 * ordinal codec, and exact backing table reached by the iterator. */
final class DirectionSetFrame {
    private static final String OLD = "net.minecraft.util.EnumFacing", NEW = "net.minecraft.util.Direction";
    private static final String SET = "java.util.Set";
    private static final List<String> ORDER = List.of("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST");
    private static final Set<String> COMMANDS = Set.of("add", "remove", "toggle", "set", "clear");
    private static final Set<String> VIEWS = Set.of("view", "contains");

    /** Presence of a table declaration alone must never grant an AT or edit a disconnected API. */
    static final class Inventory {
        private final Set<TypeElement> tables = new HashSet<>(), used = new HashSet<>();
        private final Set<ExecutableElement> commands = new HashSet<>(), implemented = new HashSet<>();

        void finish() {
            require(!used.isEmpty() && !implemented.isEmpty() && used.equals(tables) && commands.equals(implemented),
                "A direction codec must bind every command interface and every native ordinal table");
        }
    }

    static boolean applies(Unit u, boolean old) {
        return u.declarations().getImports().stream().anyMatch(i ->
            i.getQualifiedIdentifier().toString().equals(old ? OLD : NEW));
    }

    private final Unit unit;
    private final ClassTree tree;
    private final TypeElement owner, face;
    private final boolean old;
    private final Inventory inventory;
    private final List<Edit> edits;
    private final List<String> proof;
    private final Set<String> methods = new HashSet<>();
    private final Set<ExecutableElement> commands = new HashSet<>();
    private VariableElement field;
    private ExecutableElement reader, writer, dirty;

    DirectionSetFrame(Unit unit, ClassTree tree, TypeElement owner, boolean old,
                      Inventory inventory, List<Edit> edits, List<String> proof) {
        this.unit = unit;
        this.tree = tree;
        this.owner = owner;
        this.old = old;
        this.inventory = inventory;
        this.edits = edits;
        this.proof = proof;
        face = unit.binary(old ? OLD : NEW);
        require(face.getKind() == ElementKind.ENUM && face.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.ENUM_CONSTANT).map(e -> e.getSimpleName().toString())
            .toList().equals(ORDER), "The six direction ordinals changed");
        require(owner.getTypeParameters().isEmpty() && tree.getModifiers().getAnnotations().isEmpty() &&
            owner.getModifiers().contains(Modifier.PUBLIC), "Expected a public direction declaration");
        proof.add("direction-owner:" + owner.getQualifiedName());
    }

    boolean supportDeclaration() {
        if (tree.getKind() == Tree.Kind.INTERFACE) {
            inspectImports(null, null);
            require(owner.getInterfaces().isEmpty() && tree.getMembers().size() == COMMANDS.size(),
                "Expected a complete source direction command interface");
            var names = new HashSet<String>();
            int[] shapes = new int[3];
            for (var item : tree.getMembers()) {
                require(item instanceof MethodTree, "Direction interface may contain commands only");
                var method = (MethodTree) item;
                var op = (ExecutableElement) unit.element(method);
                var args = op.getParameters();
                require(plain(method, op) && method.getBody() == null &&
                    method.getModifiers().getAnnotations().isEmpty() &&
                    op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) &&
                    op.getReturnType().getKind() == TypeKind.VOID && names.add(op.getSimpleName().toString()) &&
                    args.size() <= 2 && (args.isEmpty() || same(args.get(0).asType(), face)) &&
                    (args.size() < 2 || args.get(1).asType().getKind() == TypeKind.BOOLEAN),
                    "Unexpected direction command descriptor");
                shapes[args.size()]++;
                inventory.commands.add(op);
                proof.add("command:" + op.getSimpleName() + ":" + args.size());
            }
            require(Arrays.equals(shapes, new int[] {1, 3, 1}), "Direction command inventory changed");
            return true;
        }
        require(tree.getKind() == Tree.Kind.CLASS, "Unsupported direction declaration");
        if (tree.getExtendsClause() != null || !tree.getImplementsClause().isEmpty()) return false;
        var table = StockDirectionTableAttribution.inspect(unit.task(), unit.trees(), unit.declarations(),
            unit.source(), old);
        require(table.evidence().contains("shared-direction"), "Expected the shared native ordinal table");
        inventory.tables.add(owner);
        table.edits().forEach(e -> edits.add(new Edit(e.start(), e.end(), e.line(), e.before(), e.after())));
        proof.addAll(table.evidence());
        return true;
    }

    private void inspectImports(TypeElement tag, TypeElement buffer) {
        var seen = new HashSet<TypeElement>();
        for (var imp : unit.declarations().getImports()) {
            var id = imp.getQualifiedIdentifier();
            require(!imp.isStatic() && unit.element(id) instanceof TypeElement, "Require direct direction imports");
            var type = (TypeElement) unit.element(id);
            require(seen.add(type) && (type.equals(face) || tag != null && (type.equals(tag) || type.equals(buffer) ||
                unit.trees().getPath(type) != null || Set.of(SET, "java.util.EnumSet", "java.util.Collections",
                    "com.google.common.collect.Iterators").contains(type.getQualifiedName().toString()) &&
                    type.equals(unit.binary(type.toString())))), "Unsupported direction dependency");
            if (old && type.equals(face)) edits.add(unit.span(id, OLD, NEW));
            if (old && type.equals(tag)) edits.add(unit.span(id, tag.toString(), "net.minecraft.nbt.CompoundNBT"));
        }
        require(seen.contains(face) && (tag == null || seen.contains(tag) && seen.contains(buffer)),
            "Missing a native direction, tag or buffer import");
        new TreePathScanner<Void, Void>() {
            @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                if (face.equals(unit.trees().getElement(getCurrentPath()))) {
                    if (old) edits.add(unit.span(node, "EnumFacing", "Direction"));
                    proof.add("direction-token");
                }
                return super.visitIdentifier(node, unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                require(!face.equals(unit.trees().getElement(getCurrentPath())), "Only directly imported direction types");
                return super.visitMemberSelect(node, unused);
            }
        }.scan(unit.trees().getPath(owner), null);
    }

    Plan result() {
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(proof));
    }

    private boolean same(TypeMirror type, TypeElement expected) {
        return unit.task().getTypes().isSameType(type, expected.asType());
    }

    private boolean parameterized(TypeMirror type, String base, TypeElement argument) {
        return type instanceof DeclaredType t && t.asElement().equals(unit.binary(base)) &&
            t.getTypeArguments().size() == 1 && same(t.getTypeArguments().get(0), argument);
    }

    private boolean plain(MethodTree method, ExecutableElement op) {
        return !op.isVarArgs() && op.getTypeParameters().isEmpty() && method.getReceiverParameter() == null &&
            method.getDefaultValue() == null && op.getThrownTypes().isEmpty() &&
            method.getParameters().stream().allMatch(p -> p.getModifiers().getAnnotations().isEmpty());
    }

    void inspectCarrier(TypeElement tag, TypeElement buffer) {
        inspectImports(tag, buffer);
        require(owner.getModifiers().equals(Set.of(Modifier.PUBLIC)) && owner.getInterfaces().size() == 3,
            "Expected a concrete direction carrier and its command, bit and value contracts");
        for (var iface : owner.getInterfaces()) {
            var ref = (DeclaredType) iface;
            var type = (TypeElement) ref.asElement();
            require(unit.trees().getPath(type) != null && type.getTypeParameters().size() == ref.getTypeArguments().size(),
                "Direction contracts must be fully applied source types");
            if (ref.getTypeArguments().isEmpty()) {
                for (var member : type.getEnclosedElements()) if (member instanceof ExecutableElement method)
                    commands.add(method);
            } else require(ref.getTypeArguments().size() == 1 && (same(ref.getTypeArguments().get(0), face) ||
                parameterized(ref.getTypeArguments().get(0), SET, face)), "Unsupported direction contract binding");
            proof.add("parent:" + type.getQualifiedName());
        }
        require(commands.size() == COMMANDS.size(), "Missing the direction commands");
        for (var item : tree.getMembers()) {
            if (item instanceof VariableTree decl) {
                var variable = (VariableElement) unit.element(decl);
                require(field == null && variable.getModifiers().equals(Set.of(Modifier.PRIVATE)) &&
                    decl.getModifiers().getAnnotations().isEmpty() && parameterized(variable.asType(), SET, face) &&
                    decl.getInitializer() instanceof MethodInvocationTree init &&
                    direct(init, unit.binary("java.util.EnumSet"), "noneOf", 1) &&
                    init.getArguments().get(0) instanceof MemberSelectTree token &&
                    token.getIdentifier().contentEquals("class") && ref(token.getExpression(), face),
                    "Expected one private, initially empty direction set");
                field = variable;
            } else {
                require(item instanceof MethodTree, "No nested direction state or initializers");
                var op = (ExecutableElement) unit.element(item);
                if (!op.getModifiers().equals(Set.of(Modifier.PRIVATE))) continue;
                if (op.getReturnType().getKind() == TypeKind.INT && op.getParameters().isEmpty()) {
                    require(writer == null, "Ambiguous direction encoder");
                    writer = op;
                } else {
                    require(reader == null && op.getReturnType().getKind() == TypeKind.VOID &&
                        op.getParameters().size() == 1 && op.getParameters().get(0).asType().getKind() == TypeKind.INT,
                        "Ambiguous direction decoder");
                    reader = op;
                }
            }
        }
        require(field != null && reader != null && writer != null, "Missing direction storage or one of its codecs");
        proof.add("directions:" + field.getSimpleName() + ":" + reader.getSimpleName() + ":" + writer.getSimpleName());
    }

    private boolean ref(ExpressionTree node, Element target) {
        return node instanceof IdentifierTree && target.equals(unit.element(node));
    }

    private boolean direct(MethodInvocationTree call, TypeElement target, String name, int arity) {
        return call.getMethodSelect() instanceof MemberSelectTree m && ref(m.getExpression(), target) &&
            m.getIdentifier().contentEquals(name) && call.getTypeArguments().isEmpty() &&
            call.getArguments().size() == arity && unit.element(m) instanceof ExecutableElement op &&
            op.getEnclosingElement().equals(target) && op.getModifiers().contains(Modifier.STATIC) && !op.isVarArgs();
    }

    private boolean setCall(Tree expression, String action, VariableElement arg) {
        return expression instanceof MethodInvocationTree call && call.getMethodSelect() instanceof MemberSelectTree m &&
            ref(m.getExpression(), field) && m.getIdentifier().contentEquals(action) &&
            unit.element(m).getEnclosingElement().equals(unit.binary(SET)) && call.getTypeArguments().isEmpty() &&
            (arg == null ? call.getArguments().isEmpty() : call.getArguments().size() == 1 &&
                ref(call.getArguments().get(0), arg));
    }

    private static ExpressionTree expression(StatementTree statement) {
        require(statement instanceof ExpressionStatementTree, "Expected a single set operation");
        return ((ExpressionStatementTree) statement).getExpression();
    }

    private void notifyChange(StatementTree statement) {
        require(expression(statement) instanceof MethodInvocationTree, "Expected a direct dirty notification");
        var call = (MethodInvocationTree) expression(statement);
        var op = (ExecutableElement) unit.element(call.getMethodSelect());
        require(call.getMethodSelect() instanceof IdentifierTree && call.getTypeArguments().isEmpty() &&
            call.getArguments().isEmpty() && op.getParameters().isEmpty() && op.getReturnType().getKind() == TypeKind.VOID &&
            op.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
            op.getEnclosingElement().equals(unit.task().getTypes().asElement(owner.getSuperclass())) &&
            (dirty == null || op.equals(dirty)), "Unverified direction notification or dispatch");
        if (dirty == null) {
            var body = unit.trees().getTree(op).getBody();
            var source = new Unit(unit.task(), unit.trees(), unit.trees().getPath(op).getCompilationUnit(), "");
            require(body != null && body.getStatements().size() == 1 &&
                expression(body.getStatements().get(0)) instanceof AssignmentTree set &&
                set.getVariable() instanceof IdentifierTree && source.element(set.getVariable()) instanceof VariableElement v &&
                v.getKind() == ElementKind.FIELD && v.getEnclosingElement().equals(op.getEnclosingElement()) &&
                v.asType().getKind() == TypeKind.BOOLEAN && !v.getModifiers().contains(Modifier.STATIC) &&
                set.getExpression() instanceof LiteralTree value && Boolean.TRUE.equals(value.getValue()),
                "Direction mutation must set its inherited dirty bit");
            dirty = op;
            proof.add("notification:" + op.getEnclosingElement() + "." + op.getSimpleName());
        }
    }

    void inspectOperation(MethodTree method, ExecutableElement op) {
        require(plain(method, op) && method.getBody() != null, "Unverified direction-set operation");
        var steps = method.getBody().getStatements();
        var args = op.getParameters();
        var annotations = method.getModifiers().getAnnotations();
        if (op.getKind() == ElementKind.CONSTRUCTOR) {
            require(annotations.isEmpty() && steps.size() == 1 && args.isEmpty() &&
                expression(steps.get(0)) instanceof MethodInvocationTree call && call.getArguments().isEmpty() &&
                call.getMethodSelect() instanceof IdentifierTree id && id.getName().contentEquals("super"),
                "Constructor work may replace live storage");
            return;
        }
        if (op.equals(reader)) {
            require(annotations.isEmpty() && steps.size() == 2 && setCall(expression(steps.get(0)), "clear", null) &&
                expression(steps.get(1)) instanceof MethodInvocationTree, "The decoder must clear and refill in place");
            var fill = (MethodInvocationTree) expression(steps.get(1));
            require(direct(fill, unit.binary("com.google.common.collect.Iterators"), "addAll", 2) &&
                ref(fill.getArguments().get(0), field) && fill.getArguments().get(1) instanceof MethodInvocationTree,
                "Direction iterator must fill the live set");
            var factory = (MethodInvocationTree) fill.getArguments().get(1);
            require(factory.getArguments().size() == 1 && ref(factory.getArguments().get(0), args.get(0)),
                "Direction input must reach the same iterator factory unmodified");
            var decoder = DirectionBitEncoding.bind(unit, factory);
            require(parameterized(decoder.getReturnType(), "java.util.Iterator", face),
                "Decoder must return an iterator over the native enum");
            DirectionBitEncoding.checkMask(unit, decoder);
            inventory.used.add((TypeElement) decoder.getEnclosingElement());
            proof.add("six-bit:" + decoder.getEnclosingElement() + "." + decoder.getSimpleName());
            return;
        }
        if (op.equals(writer)) {
            require(annotations.isEmpty() && steps.size() == 1 && steps.get(0) instanceof ReturnTree ret &&
                ret.getExpression() instanceof MethodInvocationTree call && call.getArguments().size() == 1 &&
                ref(call.getArguments().get(0), field), "Expected ordinal encoding of the same live set");
            var encoder = DirectionBitEncoding.bind(unit,
                (MethodInvocationTree) ((ReturnTree) steps.get(0)).getExpression());
            DirectionBitEncoding.checkOrdinals(unit, encoder);
            proof.add("encode:" + encoder.getEnclosingElement() + "." + encoder.getSimpleName());
            return;
        }
        require(op.getModifiers().equals(Set.of(Modifier.PUBLIC)) && annotations.size() == 1 &&
            unit.element(annotations.get(0).getAnnotationType()).equals(unit.binary("java.lang.Override")),
            "Direction operations must implement source contracts");
        String role = operation(steps, op);
        require(methods.add(role), "Duplicate direction operation");
        var targets = commands.stream().filter(c -> unit.task().getElements().overrides(op, c, owner)).toList();
        if (COMMANDS.contains(role)) {
            require(op.getReturnType().getKind() == TypeKind.VOID && targets.size() == 1,
                "Unbound direction command");
            inventory.implemented.add(targets.get(0));
        } else require(VIEWS.contains(role) && targets.isEmpty(), "Direction view cannot implement a mutator");
        proof.add(role + ":" + op.getSimpleName());
    }

    private String operation(List<? extends StatementTree> steps, ExecutableElement op) {
        var args = op.getParameters();
        if (steps.size() == 1 && steps.get(0) instanceof ReturnTree ret) {
            if (args.isEmpty()) {
                require(parameterized(op.getReturnType(), SET, face) &&
                    ret.getExpression() instanceof MethodInvocationTree view &&
                    direct(view, unit.binary("java.util.Collections"), "unmodifiableSet", 1) &&
                    ref(view.getArguments().get(0), field), "Expected a read-only live view, not a copy");
                return "view";
            }
            require(op.getReturnType().getKind() == TypeKind.BOOLEAN && args.size() == 1 &&
                same(args.get(0).asType(), face) && setCall(ret.getExpression(), "contains", args.get(0)),
                "Expected a direct direction membership read");
            return "contains";
        }
        require(steps.size() == 1 || steps.size() == 2, "Unexpected direction mutation sequence");
        if (steps.size() == 2) notifyChange(steps.get(1));
        if (args.isEmpty()) {
            require(steps.size() == 2 && setCall(expression(steps.get(0)), "clear", null),
                "An unconditional clear must preserve the set and notify");
            return "clear";
        }
        var key = args.get(0);
        require(same(key.asType(), face) && steps.get(0) instanceof IfTree, "Expected a guarded set mutation");
        var branch = (IfTree) steps.get(0);
        var test = branch.getCondition();
        while (test instanceof ParenthesizedTree parens) test = parens.getExpression();
        if (args.size() == 2) {
            require(steps.size() == 2 && args.get(1).asType().getKind() == TypeKind.BOOLEAN &&
                ref(test, args.get(1)) && branch.getElseStatement() != null &&
                setCall(expression(branch.getThenStatement()), "add", key) &&
                setCall(expression(branch.getElseStatement()), "remove", key), "Expected the original boolean setter");
            return "set";
        }
        require(args.size() == 1 && branch.getElseStatement() == null, "Unexpected conditional direction mutation");
        if (steps.size() == 1) {
            notifyChange(branch.getThenStatement());
            if (setCall(test, "add", key)) return "add";
            require(setCall(test, "remove", key), "Expected dirty-on-change add or remove");
            return "remove";
        }
        require(test instanceof UnaryTree not && test.getKind() == Tree.Kind.LOGICAL_COMPLEMENT &&
            setCall(not.getExpression(), "remove", key) && setCall(expression(branch.getThenStatement()), "add", key),
            "Expected remove-or-add toggle");
        return "toggle";
    }

    record Transfer(boolean read, ExpressionTree invocation) {}

    Transfer transfer(MethodTree method) {
        var steps = method.getBody().getStatements();
        require(steps.size() == 1 && expression(steps.get(0)) instanceof MethodInvocationTree,
            "A direction transfer must have exactly one operation");
        var root = (MethodInvocationTree) expression(steps.get(0));
        if (ref(root.getMethodSelect(), reader)) {
            require(root.getTypeArguments().isEmpty() && root.getArguments().size() == 1, "Expected one native byte");
            return new Transfer(true, root.getArguments().get(0));
        }
        return new Transfer(false, root);
    }

    void verifyWrite(ExpressionTree expression, boolean packet) {
        if (!packet) {
            require(expression instanceof TypeCastTree cast && cast.getType() instanceof PrimitiveTypeTree primitive &&
                primitive.getPrimitiveTypeKind() == TypeKind.BYTE, "A byte tag needs the original narrowing");
            expression = ((TypeCastTree) expression).getExpression();
        }
        require(expression instanceof MethodInvocationTree call && ref(call.getMethodSelect(), writer) &&
            call.getTypeArguments().isEmpty() && call.getArguments().isEmpty(), "Expected the original ordinal encoder");
    }

    void finish() {
        require(methods.size() == COMMANDS.size() + VIEWS.size() && methods.containsAll(COMMANDS) &&
            methods.containsAll(VIEWS), "Missing live direction operations");
    }
}
