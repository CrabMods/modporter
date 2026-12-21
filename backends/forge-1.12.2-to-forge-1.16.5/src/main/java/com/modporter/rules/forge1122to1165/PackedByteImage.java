package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreeScanner;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * An independently owned byte image has three separate transports. Native tags
 * borrow the live array on write; the reader takes its own clone. Neither the
 * game's packet length nor a source-defined stream prefix is a substitute for
 * the other. The only generated changes are the compound type and its setter.
 */
final class PackedByteImage {
    private static final String INPUT = "java.io.DataInput";
    private static final String OUTPUT = "java.io.DataOutput";
    private static final String ERROR = "java.io.IOException";
    private static final String TARGET = "net.minecraft.nbt.CompoundNBT";
    private static final Set<String> CHANNELS = Set.of("tag-read", "tag-write", "packet-read",
        "packet-write", "stream-read", "stream-write");
    private final Unit u;
    private final boolean old;
    private final TypeElement owner, tag, packet;
    private final Map<TypeElement, Unit> units;
    private final Map<TypeElement, Path> paths;
    private final Set<Path> closure;
    private final Set<String> channels = new HashSet<>();
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private TypeElement prefix;
    private VariableElement field;
    private String key;

    static boolean applies(Unit u, TypeElement owner) {
        if (owner.getKind() != ElementKind.CLASS || !owner.getInterfaces().isEmpty()) return false;
        for (var member : owner.getEnclosedElements())
            if (member instanceof ExecutableElement method && method.getParameters().stream().anyMatch(p ->
                p.asType().toString().equals(INPUT) || p.asType().toString().equals(OUTPUT))) return true;
        return false;
    }

    PackedByteImage(Unit u, boolean old, TypeElement owner, Map<TypeElement, Unit> units,
                    Map<TypeElement, Path> paths, Set<Path> closure) {
        this.u = u;
        this.old = old;
        this.owner = owner;
        this.units = units;
        this.paths = paths;
        this.closure = closure;
        tag = u.binary(old ? "net.minecraft.nbt.NBTTagCompound" : TARGET);
        packet = u.binary("net.minecraft.network.PacketBuffer");
    }

    Plan verify() {
        var type = (ClassTree) u.declarations().getTypeDecls().get(0);
        require(owner.getTypeParameters().isEmpty() && owner.getAnnotationMirrors().isEmpty() &&
            (owner.getModifiers().equals(Set.of(Modifier.PUBLIC)) ||
                owner.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL))) &&
            same(owner.getSuperclass(), u.binary("java.lang.Object")), "Expected an independent byte-image owner");
        var imports = new HashSet<Element>();
        var direct = Set.of(tag, packet, u.binary(INPUT), u.binary(OUTPUT), u.binary(ERROR));
        for (var line : u.declarations().getImports()) {
            var name = line.getQualifiedIdentifier();
            var symbol = u.element(name);
            require(!line.isStatic() && direct.contains(symbol) && imports.add(symbol),
                "Unexpected byte-image import");
            if (old && symbol.equals(tag)) edits.add(u.span(name, tag.toString(), TARGET));
        }
        require(imports.equals(direct), "Use direct native, stream and exception imports");
        for (var member : type.getMembers()) if (member instanceof VariableTree variable) {
            var f = (VariableElement) u.element(variable);
            require(field == null && bytes(f.asType()) && f.getModifiers().equals(Set.of(Modifier.PRIVATE)) &&
                variable.getModifiers().getAnnotations().isEmpty() && variable.getInitializer() == null,
                "A byte image must own one private array without an external initializer");
            field = f;
        }
        require(field != null, "Missing byte-image storage");
        var methods = new HashSet<String>();
        for (var member : type.getMembers()) {
            if (member instanceof VariableTree) continue;
            require(member instanceof MethodTree, "Unexpected initializer or nested type in byte image");
            var method = (MethodTree) member;
            var op = (ExecutableElement) u.element(method);
            require((op.getKind() == ElementKind.CONSTRUCTOR || methods.add(op.getSimpleName().toString())) &&
                method.getBody() != null && method.getReceiverParameter() == null && !op.isVarArgs() &&
                op.getTypeParameters().isEmpty() && method.getModifiers().getAnnotations().isEmpty() &&
                method.getParameters().stream().allMatch(p -> p.getModifiers().getAnnotations().isEmpty()),
                "Ambiguous byte-image method");
            if (op.getParameters().stream().allMatch(p -> p.asType().getKind() == TypeKind.INT)) {
                primitives(method, op);
                continue;
            }
            require(op.getKind() == ElementKind.METHOD && op.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                op.getReturnType().getKind() == TypeKind.VOID && op.getParameters().size() == 1,
                "A byte transfer must be a direct unary instance operation");
            var arg = op.getParameters().get(0);
            var statements = method.getBody().getStatements();
            boolean stream = same(arg.asType(), u.binary(INPUT)) || same(arg.asType(), u.binary(OUTPUT));
            if (stream) {
                require(op.getThrownTypes().size() == 1 && same(op.getThrownTypes().get(0), u.binary(ERROR)),
                    "Keep the declared stream failure contract");
                stream(statements, arg, same(arg.asType(), u.binary(INPUT)));
            } else {
                boolean nbt = same(arg.asType(), tag);
                require((nbt || same(arg.asType(), packet)) && statements.size() == 1 && op.getThrownTypes().isEmpty(),
                    "Expected one native array transfer");
                if (old && nbt) edits.add(u.span(method.getParameters().get(0).getType(),
                    "NBTTagCompound", "CompoundNBT"));
                transfer(expression(statements.get(0)), arg, nbt);
            }
        }
        require(channels.equals(CHANNELS) && prefix != null && key != null && edits.size() == (old ? 4 : 0),
            "Expected matched compound, packet and independent stream reads and writes");
        edits.sort(Comparator.comparingInt(Edit::start));
        var normalized = new StringBuilder(u.source());
        for (int i = edits.size() - 1; i >= 0; --i) {
            var edit = edits.get(i);
            normalized.replace(edit.start(), edit.end(), edit.after());
        }
        evidence.add("byte-image:" + owner + ":" + field + ":borrow-write/clone-read:" + key);
        evidence.add(normalized.toString());
        evidence.add(units.get(prefix).source());
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void transfer(ExpressionTree expression, VariableElement arg, boolean nbt) {
        boolean read = expression instanceof AssignmentTree;
        if (read) {
            var assignment = (AssignmentTree) expression;
            require(ref(assignment.getVariable(), field), "Read into the original array field");
            expression = assignment.getExpression();
            if (nbt) {
                var copy = call(expression, 0);
                var site = (MemberSelectTree) copy.getMethodSelect();
                require(site.getIdentifier().contentEquals("clone"), "A tag read must clone the native array");
                expression = site.getExpression();
            }
        }
        var call = call(expression, (nbt ? 1 : 0) + (read ? 0 : 1));
        var site = (MemberSelectTree) call.getMethodSelect();
        var op = (ExecutableElement) u.element(site);
        String name = nbt ? (read ? "getByteArray" : old ? "setByteArray" : "putByteArray") :
            (read ? "readByteArray" : "writeByteArray");
        require(site.getIdentifier().contentEquals(name) && instance(op, nbt ? tag : packet) &&
            ref(site.getExpression(), arg) && op.getParameters().size() == call.getArguments().size(),
            "Native transfer descriptor or receiver changed");
        if (nbt) {
            var first = call.getArguments().get(0);
            require(first instanceof LiteralTree literal && literal.getValue() instanceof String &&
                same(op.getParameters().get(0).asType(), u.binary("java.lang.String")),
                "A byte-image key must be a literal string");
            String value = (String) ((LiteralTree) first).getValue();
            require(key == null || key.equals(value), "Byte-image read and write keys differ");
            key = value;
            if (old && !read) {
                String scope = ((IdentifierTree) site.getExpression()).getName() + ".";
                edits.add(u.span(site, scope + name, scope + "putByteArray"));
            }
        }
        if (read) require(bytes(op.getReturnType()), "Expected a byte array");
        else require(ref(call.getArguments().get(nbt ? 1 : 0), field) &&
            bytes(op.getParameters().get(nbt ? 1 : 0).asType()) &&
            (nbt ? op.getReturnType().getKind() == TypeKind.VOID : same(op.getReturnType(), packet)),
            "Write the live array directly, with the original descriptor");
        channel((nbt ? "tag-" : "packet-") + (read ? "read" : "write"));
    }

    private void stream(List<? extends StatementTree> block, VariableElement arg, boolean read) {
        require(block.size() == (read ? 3 : 2), "Expected a prefix and an unmodified transfer");
        MethodInvocationTree length;
        if (read) {
            require(block.get(0) instanceof VariableTree, "Bind the original stream length exactly once");
            var size = (VariableTree) block.get(0);
            var bound = (VariableElement) u.element(size);
            require(bound.asType().getKind() == TypeKind.INT && size.getModifiers().getAnnotations().isEmpty(),
                "Stream size requires an int local");
            length = call(size.getInitializer(), 1);
            require(expression(block.get(1)) instanceof AssignmentTree assign && ref(assign.getVariable(), field) &&
                assign.getExpression() instanceof NewArrayTree array && array.getDimensions().size() == 1 &&
                array.getType() instanceof PrimitiveTypeTree element && element.getPrimitiveTypeKind() == TypeKind.BYTE &&
                array.getInitializers() == null && ref(array.getDimensions().get(0), bound),
                "Publish the allocated byte array before the full stream read");
        } else {
            length = call(expression(block.get(0)), 2);
            require(isLength(length.getArguments().get(1)), "Stream length must describe the original array");
        }
        var site = (MemberSelectTree) length.getMethodSelect();
        var op = (ExecutableElement) u.element(site);
        var helper = (TypeElement) op.getEnclosingElement();
        require(site.getExpression() instanceof IdentifierTree && helper.equals(u.element(site.getExpression())) &&
            units.containsKey(helper) && !closure.contains(paths.get(helper)) && units.get(helper).source().length() <= 65536 &&
            (prefix == null || prefix.equals(helper)) && !op.isVarArgs() && op.getTypeParameters().isEmpty() &&
            op.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
            op.getParameters().size() == length.getArguments().size() &&
            ref(length.getArguments().get(0), arg) && same(op.getParameters().get(0).asType(), u.binary(read ? INPUT : OUTPUT)) &&
            (read ? op.getReturnType().getKind() == TypeKind.INT :
                op.getReturnType().getKind() == TypeKind.VOID && op.getParameters().get(1).asType().getKind() == TypeKind.INT),
            "A stream length must bind to one unchanged direct source helper");
        prefix = helper;
        evidence.add("stream-prefix:" + helper + ":" + op + ":" + op.getReturnType());
        var data = call(expression(block.get(block.size() - 1)), 1);
        var member = (MemberSelectTree) data.getMethodSelect();
        var action = (ExecutableElement) u.element(member);
        require(member.getIdentifier().contentEquals(read ? "readFully" : "write") &&
            instance(action, u.binary(read ? INPUT : OUTPUT)) && action.getReturnType().getKind() == TypeKind.VOID &&
            action.getParameters().size() == 1 && bytes(action.getParameters().get(0).asType()) &&
            ref(member.getExpression(), arg) && ref(data.getArguments().get(0), field),
            "Stream body must transfer the original full array without slicing");
        channel(read ? "stream-read" : "stream-write");
    }

    // Primitive support code can address individual bits or replace the array,
    // but cannot expose it, dispatch a codec or accept an externally owned buffer.
    private void primitives(MethodTree method, ExecutableElement op) {
        require(op.getThrownTypes().isEmpty() &&
            (op.getModifiers().equals(Set.of(Modifier.PUBLIC)) ||
                op.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.STATIC))) &&
            switch (op.getReturnType().getKind()) {
                case VOID, BOOLEAN, INT -> true;
                default -> false;
            }, "Unsupported local byte-image operation");
        new TreeScanner<Void, Void>() {
            @Override public Void scan(Tree tree, Void unused) {
                if (tree == null) return null;
                switch (tree.getKind()) {
                    case BLOCK, EXPRESSION_STATEMENT, VARIABLE, MODIFIERS, PRIMITIVE_TYPE, IDENTIFIER, RETURN,
                         PARENTHESIZED, INT_LITERAL, BOOLEAN_LITERAL, PLUS, MINUS, MULTIPLY, DIVIDE, REMAINDER,
                         LEFT_SHIFT, RIGHT_SHIFT, UNSIGNED_RIGHT_SHIFT, AND, OR, XOR, BITWISE_COMPLEMENT,
                         LESS_THAN, GREATER_THAN, LESS_THAN_EQUAL, GREATER_THAN_EQUAL, EQUAL_TO, NOT_EQUAL_TO,
                         ASSIGNMENT, AND_ASSIGNMENT, OR_ASSIGNMENT, XOR_ASSIGNMENT, MEMBER_SELECT, NEW_ARRAY,
                         ARRAY_ACCESS, METHOD_INVOCATION -> { }
                    default -> throw new IllegalArgumentException("Non-primitive operation in a byte-image owner");
                }
                return super.scan(tree, unused);
            }
            @Override public Void visitVariable(VariableTree local, Void unused) {
                require(u.element(local).asType().getKind() == TypeKind.INT,
                    "Do not alias a byte array through a local");
                return super.visitVariable(local, unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                var target = (ExecutableElement) u.element(call.getMethodSelect());
                require(call.getMethodSelect() instanceof IdentifierTree && call.getTypeArguments().isEmpty() &&
                    (target.getEnclosingElement().equals(owner) &&
                        target.getParameters().stream().allMatch(p -> p.asType().getKind() == TypeKind.INT) ||
                     target.getEnclosingElement().equals(u.binary("java.lang.Object")) &&
                        target.getKind() == ElementKind.CONSTRUCTOR && call.getArguments().isEmpty()),
                    "Unexpected call in byte-image support code");
                return super.visitMethodInvocation(call, unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                require(isLength(node), "Only the owned array length may be selected");
                return super.visitMemberSelect(node, unused);
            }
            @Override public Void visitArrayAccess(ArrayAccessTree node, Void unused) {
                require(ref(node.getExpression(), field), "Only index the owned array");
                return super.visitArrayAccess(node, unused);
            }
            @Override public Void visitAssignment(AssignmentTree node, Void unused) {
                if (ref(node.getVariable(), field)) require(node.getExpression() instanceof NewArrayTree array &&
                    array.getType() instanceof PrimitiveTypeTree element && element.getPrimitiveTypeKind() == TypeKind.BYTE &&
                    array.getDimensions().size() == 1 && array.getInitializers() == null,
                    "Storage replacement requires a fresh primitive allocation");
                return super.visitAssignment(node, unused);
            }
        }.scan(method.getBody(), null);
    }

    private boolean isLength(Tree node) {
        return node instanceof MemberSelectTree selection && selection.getIdentifier().contentEquals("length") &&
            ref(selection.getExpression(), field);
    }

    private boolean ref(Tree node, Element symbol) {
        return node instanceof IdentifierTree && symbol.equals(u.element(node));
    }

    private boolean same(TypeMirror type, TypeElement expected) {
        return u.task().getTypes().isSameType(type, expected.asType());
    }

    private static boolean bytes(TypeMirror type) {
        return type instanceof ArrayType a && a.getComponentType().getKind() == TypeKind.BYTE;
    }

    private static boolean instance(ExecutableElement op, TypeElement receiver) {
        return op.getEnclosingElement().equals(receiver) && op.getModifiers().contains(Modifier.PUBLIC) &&
            !op.getModifiers().contains(Modifier.STATIC) && op.getTypeParameters().isEmpty() && !op.isVarArgs();
    }

    private static MethodInvocationTree call(ExpressionTree node, int arity) {
        require(node instanceof MethodInvocationTree named && named.getMethodSelect() instanceof MemberSelectTree &&
            named.getArguments().size() == arity && named.getTypeArguments().isEmpty(),
            "Expected a direct non-generic invocation");
        return (MethodInvocationTree) node;
    }

    private static ExpressionTree expression(StatementTree statement) {
        require(statement instanceof ExpressionStatementTree, "Expected an unconditional expression");
        return ((ExpressionStatementTree) statement).getExpression();
    }

    private void channel(String role) {
        require(channels.add(role), "Duplicate byte-image channel");
        evidence.add(role);
    }
}
