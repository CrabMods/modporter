package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** The same primitive field is the subject of two independent codecs. Never choose a wire
 * representation from a tag's storage size (in particular, an int need not be a VarInt). */
final class IntegralFrameAttribution {
    private static final String NBT = "net.minecraft.nbt.";
    private static final String TARGET = NBT + "CompoundNBT";
    private static final String BUFFER = "net.minecraft.network.PacketBuffer";
    private static final String NETTY = "io.netty.buffer.ByteBuf";
    private static final String TEXT = "java.lang.String";
    private static final Set<TypeKind> SCALARS = Set.of(TypeKind.BOOLEAN, TypeKind.BYTE, TypeKind.SHORT, TypeKind.INT);
    private static final Map<String, String> HELPERS = Map.of(
        "com.google.common.primitives.SignedBytes", "checkedCast",
        "com.google.common.primitives.UnsignedBytes", "saturatedCast",
        "com.google.common.base.Preconditions", "checkArgument");
    private static final Set<String> CHANNELS = Set.of("tag-in", "tag-out", "wire-in", "wire-out");

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                  Set<Path> selected, boolean legacy) throws IOException {
        var types = new LinkedHashMap<TypeElement, Path>();
        session.compile(binaries, sources, Set.of(), legacy,
            (u, ignored) -> { throw new IllegalArgumentException("Unexpected selected carrier"); }, (u, old) -> {
                var tag = u.binary(old ? NBT + "NBTTagCompound" : TARGET);
                var buf = u.binary(BUFFER);
                for (var tree : u.declarations().getTypeDecls()) if (tree instanceof ClassTree) {
                    var e = (TypeElement) u.element(tree);
                    var model = u.task().getTypes();
                    require(!model.isSubtype(e.asType(), tag.asType()) && !model.isSubtype(e.asType(), buf.asType()),
                        "Cannot establish a closed native codec with source-defined tag or packet subclasses");
                    types.put(e, Path.of(u.declarations().getSourceFile().toUri()));
                }
            });
        var closure = new LinkedHashSet<>(selected);
        boolean added;
        do {
            added = false;
            for (var entry : types.entrySet()) {
                var e = entry.getKey();
                if (closure.contains(entry.getValue())) continue;
                var parents = new ArrayList<TypeMirror>(e.getInterfaces());
                parents.add(e.getSuperclass());
                for (var parent : parents) if (parent instanceof DeclaredType declared &&
                    closure.contains(types.get(declared.asElement()))) added |= closure.add(entry.getValue());
            }
        } while (added);

        var decoded = new LinkedHashMap<ExecutableElement, String>();
        var contracts = new LinkedHashSet<ExecutableElement>();
        var verified = session.compile(binaries, sources, closure, legacy, (u, old) ->
            new IntegralFrameAttribution(u, old, types, closure, decoded, contracts).verify());
        require(!decoded.isEmpty() && contracts.equals(decoded.keySet()),
            "Every native callback must have one consistent, concrete role");
        var evidence = verified.values().stream().flatMap(p -> p.evidence().stream()).toList();
        var answer = new LinkedHashMap<Path, Plan>();
        for (var file : selected) answer.put(file, new Plan(verified.get(file).edits(), evidence));
        return Collections.unmodifiableMap(answer);
    }

    private final Unit unit;
    private final boolean old;
    private final Map<TypeElement, Path> types;
    private final Set<Path> closure;
    private final Map<ExecutableElement, String> decoded;
    private final Set<ExecutableElement> contracts;
    private final ClassTree tree;
    private final TypeElement owner, tag, buf, netty, string;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<String> channels = new HashSet<>();
    private VariableElement field;
    private String wire, stored;

    private IntegralFrameAttribution(Unit u, boolean legacy, Map<TypeElement, Path> types, Set<Path> closure,
        Map<ExecutableElement, String> decoded, Set<ExecutableElement> contracts) {
        unit = u;
        old = legacy;
        this.types = types;
        this.closure = closure;
        this.decoded = decoded;
        this.contracts = contracts;
        tree = (ClassTree) unit.declarations().getTypeDecls().get(0);
        owner = (TypeElement) unit.element(tree);
        tag = unit.binary(old ? NBT + "NBTTagCompound" : TARGET);
        buf = unit.binary(BUFFER);
        netty = unit.binary(NETTY);
        string = unit.binary(TEXT);
    }

    private boolean same(TypeMirror t, TypeElement e) {
        return unit.task().getTypes().isSameType(t, e.asType());
    }

    private boolean local(Element e) {
        return types.containsKey(e) && closure.contains(types.get(e));
    }

    private Plan verify() {
        boolean api = owner.getKind() == ElementKind.INTERFACE;
        boolean concrete = !api && !owner.getModifiers().contains(Modifier.ABSTRACT);
        require((api || tree.getKind() == Tree.Kind.CLASS) && owner.getModifiers().contains(Modifier.PUBLIC) &&
            tree.getModifiers().getAnnotations().isEmpty() && owner.getTypeParameters().size() <= (api ? 1 : 0) &&
            tree.getTypeParameters().stream().allMatch(t -> t.getBounds().isEmpty() && t.getAnnotations().isEmpty()) &&
            unit.task().getTypes().isSubtype(buf.asType(), netty.asType()),
            "Expected an unadorned source interface or a non-generic owner of a scalar value");
        evidence.add("owner:" + owner.getQualifiedName());
        var imported = new LinkedHashSet<Element>();
        for (var line : unit.declarations().getImports()) {
            var id = line.getQualifiedIdentifier();
            var importedType = (TypeElement) unit.element(id);
            require(!line.isStatic() && imported.add(importedType) &&
                (importedType.equals(tag) || importedType.equals(buf) || types.containsKey(importedType) ||
                 importedType.equals(unit.binary("java.io.IOException")) ||
                 HELPERS.containsKey(importedType.toString()) && importedType.equals(unit.binary(importedType.toString()))),
                "Only direct native, source, IO and pinned primitive helper imports are allowed");
            if (old && importedType.equals(tag)) edits.add(unit.span(id, tag.toString(), TARGET));
        }
        for (var parent : owner.getInterfaces()) {
            var declared = (DeclaredType) parent;
            var element = (TypeElement) declared.asElement();
            require(types.containsKey(element) && element.getKind() == ElementKind.INTERFACE &&
                element.getTypeParameters().size() == declared.getTypeArguments().size(),
                "Unverified or raw parent interface");
            evidence.add("parent:" + parent);
        }
        if (!api) {
            var parent = (DeclaredType) owner.getSuperclass();
            require(parent.asElement().equals(unit.binary("java.lang.Object")) || local(parent.asElement()),
                "Unverified superclass");
            for (var member : tree.getMembers()) if (member instanceof VariableTree v) {
                var e = (VariableElement) unit.element(v);
                require(field == null && SCALARS.contains(e.asType().getKind()) &&
                    (e.getModifiers().equals(Set.of(Modifier.PRIVATE)) ||
                        e.getModifiers().equals(Set.of(Modifier.PROTECTED))) &&
                    v.getModifiers().getAnnotations().isEmpty() &&
                    (v.getInitializer() == null || v.getInitializer() instanceof LiteralTree),
                    "Each contributor owns just one primitive field");
                field = e;
                evidence.add("field:" + e.getSimpleName() + ":" + e.asType());
            }
            require(field != null, "No tracked scalar value");
        }
        int count = 0;
        var signatures = new HashSet<String>();
        for (var member : tree.getMembers()) {
            if (!api && member instanceof VariableTree) continue;
            require(member instanceof MethodTree, "Nested type, shared state or initializer is outside the family");
            var method = (MethodTree) member;
            var op = (ExecutableElement) unit.element(method);
            var params = op.getParameters();
            boolean carries = params.stream().anyMatch(p -> same(p.asType(), tag) || same(p.asType(), buf));
            if (!carries) {
                support(method, op);
                continue;
            }
            require(signatures.add(op.getSimpleName().toString()) && (api || concrete),
                "A codec callback cannot be overloaded or hidden by a base implementation");
            verifyMethod(method, op, api);
            count++;
        }
        require(count == 0 ? !concrete && !imported.contains(tag) && !imported.contains(buf) :
            count == 4 && imported.contains(tag) && imported.contains(buf),
            "Expected one complete read and write pair for each native medium");
        if (concrete) {
            require(channels.equals(CHANNELS) && (stored.equals(wire) ||
                stored.equals("Int") && wire.equals("VarInt")), "A scalar carrier has inconsistent read/write pairs");
            evidence.add("codecs:" + stored + ":" + wire);
        }
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void support(MethodTree method, ExecutableElement op) {
        boolean ctor = op.getKind() == ElementKind.CONSTRUCTOR;
        require(op.getTypeParameters().isEmpty() && !op.isVarArgs() && method.getReceiverParameter() == null &&
            op.getThrownTypes().isEmpty() && op.getParameters().stream().allMatch(p -> SCALARS.contains(p.asType().getKind())) &&
            (ctor || op.getReturnType().getKind() == TypeKind.VOID || SCALARS.contains(op.getReturnType().getKind()) ||
                field != null && same(op.getReturnType(), unit.task().getTypes().boxedClass((PrimitiveType) field.asType()))) &&
            method.getModifiers().getAnnotations().stream().allMatch(a ->
                unit.element(a.getAnnotationType()).equals(unit.binary("java.lang.Override"))) &&
            (ctor || op.getModifiers().equals(method.getBody() == null ? Set.of(Modifier.PUBLIC, Modifier.ABSTRACT) :
                Set.of(Modifier.PUBLIC))), "Unverified lifecycle or accessor signature");
        evidence.add("support:" + op + ":" + op.getReturnType());
        if (method.getBody() == null) return;
        new TreeScanner<Void, Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                var operation = (ExecutableElement) unit.element(call.getMethodSelect());
                var type = (TypeElement) operation.getEnclosingElement();
                require(local(type) && call.getMethodSelect() instanceof IdentifierTree ||
                    type.equals(unit.binary("java.lang.Object")) && operation.getKind() == ElementKind.CONSTRUCTOR ||
                    operation.getSimpleName().toString().equals(HELPERS.get(type.toString())) &&
                        operation.getModifiers().contains(Modifier.STATIC) && type.equals(unit.binary(type.toString())),
                    "Unverified helper or dispatch outside the primitive owner");
                evidence.add("helper:" + type + ":" + operation);
                return super.visitMethodInvocation(call, unused);
            }
            @Override public Void visitNewClass(NewClassTree node, Void unused) {
                throw new IllegalArgumentException("Unverified allocation inside scalar accessors");
            }
            @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                var id = unit.element(node);
                require(!id.equals(tag) && !id.equals(buf), "Native storage referenced outside its callback");
                return super.visitIdentifier(node, unused);
            }
        }.scan(method.getBody(), null);
    }

    private void verifyMethod(MethodTree method, ExecutableElement op, boolean api) {
        var parameters = op.getParameters();
        boolean packet = same(parameters.get(0).asType(), buf);
        var annotations = method.getModifiers().getAnnotations();
        require(op.getKind() == ElementKind.METHOD && op.getReturnType().getKind() == TypeKind.VOID &&
            !op.isVarArgs() && op.getTypeParameters().isEmpty() && method.getReceiverParameter() == null &&
            method.getDefaultValue() == null && (api ? method.getBody() == null && annotations.isEmpty() &&
                op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) :
                method.getBody() != null && annotations.size() == 1 &&
                unit.element(annotations.get(0).getAnnotationType()).equals(unit.binary("java.lang.Override")) &&
                op.getModifiers().equals(Set.of(Modifier.PUBLIC))) &&
            (packet ? parameters.size() == 1 : parameters.size() == 2 &&
                same(parameters.get(0).asType(), tag) && same(parameters.get(1).asType(), string)) &&
            (op.getThrownTypes().isEmpty() || packet && api && op.getThrownTypes().size() == 1 &&
                same(op.getThrownTypes().get(0), unit.binary("java.io.IOException"))) &&
            method.getParameters().stream().allMatch(p -> p.getType() instanceof IdentifierTree &&
                p.getModifiers().getAnnotations().isEmpty()), "Unexpected native callback descriptor");
        if (!packet && old) edits.add(unit.span(method.getParameters().get(0).getType(), "NBTTagCompound", "CompoundNBT"));
        evidence.add("callback:" + op.getSimpleName() + (packet ? ":packet" : ":tag,key"));
        if (api) {
            contracts.add(op);
            return;
        }
        var statements = method.getBody().getStatements();
        require(statements.size() == 1, "Only one scalar transfer per callback is supported");
        var step = statements.get(0);
        boolean guarded = step instanceof IfTree;
        if (guarded) {
            var condition = (IfTree) step;
            require(!packet && condition.getElseStatement() == null, "A guard may only preserve an absent tag");
            var test = call(strip(condition.getCondition()), op, false);
            require(test.getArguments().size() == 1 && argument(test, 0, parameters.get(1)) &&
                result(test) == TypeKind.BOOLEAN, "Presence must use the declared key");
            selector(test, "hasKey", "contains");
            step = condition.getThenStatement();
            if (step instanceof BlockTree block) {
                require(block.getStatements().size() == 1, "Unexpected work under the presence guard");
                step = block.getStatements().get(0);
            }
        }
        require(step instanceof ExpressionStatementTree, "Expected a direct native transfer");
        var expression = ((ExpressionStatementTree) step).getExpression();
        boolean read = expression instanceof AssignmentTree;
        boolean unsigned = false;
        if (read) {
            var assignment = (AssignmentTree) expression;
            require(isField(assignment.getVariable()), "Read must update the original scalar field");
            expression = strip(assignment.getExpression());
            if (expression instanceof BinaryTree and) {
                require(!packet && mask(and), "Only an explicit unsigned byte mask is supported");
                expression = strip(and.getLeftOperand());
                unsigned = true;
            }
        } else require(!guarded, "A tag write cannot be conditional");
        var call = call(expression, op, packet);
        int valueIndex = packet ? 0 : 1;
        require(call.getArguments().size() == valueIndex + (read ? 0 : 1) &&
            (packet || argument(call, 0, parameters.get(1))), "The callback must forward its original key");
        if (!read) {
            var value = strip(call.getArguments().get(valueIndex));
            if (value instanceof TypeCastTree cast) {
                require(!packet && cast.getType().getKind() == Tree.Kind.PRIMITIVE_TYPE &&
                    ((PrimitiveTypeTree) cast.getType()).getPrimitiveTypeKind() == TypeKind.BYTE &&
                    strip(cast.getExpression()) instanceof BinaryTree && mask((BinaryTree) strip(cast.getExpression())),
                    "Only an exact narrowing of the masked unsigned byte is supported");
                value = strip(((BinaryTree) strip(cast.getExpression())).getLeftOperand());
                unsigned = true;
            }
            require(isField(value), "Write must use the same primitive field without conversion");
        }
        String kind = kind(call, packet, read, unsigned);
        if (packet) {
            require(wire == null || wire.equals(kind), "Mixed packet representations");
            wire = kind;
        } else {
            require(stored == null || stored.equals(kind), "Mixed tag representations");
            stored = kind;
        }
        String channel = (packet ? "wire-" : "tag-") + (read ? "in" : "out");
        require(channels.add(channel), "Duplicate native operation");
        var base = inherited(op);
        String previous = decoded.putIfAbsent(base, channel);
        require(previous == null || previous.equals(channel), "The same abstract operation has conflicting directions");
        evidence.add(channel + ":" + base.getEnclosingElement() + "." + base.getSimpleName() + ":" + kind +
            (guarded ? ":present" : ":direct"));
    }

    private ExecutableElement inherited(ExecutableElement op) {
        var matches = new ArrayList<ExecutableElement>();
        for (var type : types.keySet()) {
            if (type.getKind() != ElementKind.INTERFACE || !local(type)) continue;
            for (var member : type.getEnclosedElements()) if (member instanceof ExecutableElement method &&
                unit.task().getElements().overrides(op, method, owner)) matches.add(method);
        }
        require(matches.size() == 1, "A callback requires an unambiguous source-declared contract");
        return matches.get(0);
    }

    private MethodInvocationTree call(ExpressionTree expression, ExecutableElement callback, boolean packet) {
        require(expression instanceof MethodInvocationTree, "Expected a direct native invocation");
        var invocation = (MethodInvocationTree) expression;
        require(invocation.getMethodSelect() instanceof MemberSelectTree && invocation.getTypeArguments().isEmpty(),
            "No implicit or generic native invocation");
        var member = (MemberSelectTree) invocation.getMethodSelect();
        var op = (ExecutableElement) unit.element(member);
        var parent = op.getEnclosingElement();
        require(member.getExpression() instanceof IdentifierTree &&
            callback.getParameters().get(0).equals(unit.element(member.getExpression())) &&
            op.getModifiers().contains(Modifier.PUBLIC) && !op.getModifiers().contains(Modifier.STATIC) &&
            !op.isVarArgs() && (packet ? parent.equals(buf) || parent.equals(netty) :
                parent.equals(tag) && !op.getParameters().isEmpty() && same(op.getParameters().get(0).asType(), string)),
            "Native owner, key descriptor or parameter identity changed");
        return invocation;
    }

    private String kind(MethodInvocationTree call, boolean packet, boolean read, boolean unsigned) {
        var op = (ExecutableElement) unit.element(call.getMethodSelect());
        var name = op.getSimpleName().toString();
        var primitive = field.asType().getKind();
        var family = switch (primitive) {
            case BOOLEAN -> "Boolean";
            case BYTE -> "Byte";
            case SHORT -> "Short";
            case INT -> "Int";
            default -> throw new IllegalArgumentException("Unsupported scalar field");
        };
        if (packet && primitive == TypeKind.INT) {
            if (name.equals(read ? "readVarInt" : "writeVarInt")) family = "VarInt";
            if (name.equals(read ? "readUnsignedByte" : "writeByte")) family = "UnsignedByte";
        } else if (unsigned) {
            require(!packet && primitive == TypeKind.INT, "Unsigned storage needs an int field");
            family = "UnsignedByte";
        }
        if (packet) {
            String wireName = read ? "read" + family : "write" + (family.equals("UnsignedByte") ? "Byte" : family);
            selector(call, wireName, wireName);
            if (read) require(result(call) == (family.equals("UnsignedByte") ? TypeKind.SHORT : primitive),
                "Packet read width changed");
            else require(op.getParameters().get(0).asType().getKind() ==
                (primitive == TypeKind.BOOLEAN ? TypeKind.BOOLEAN : TypeKind.INT) &&
                (same(op.getReturnType(), buf) || same(op.getReturnType(), netty)), "Packet write descriptor changed");
        } else {
            String suffix = unsigned ? "Byte" : family;
            String before = (read ? "get" : "set") + (suffix.equals("Int") ? "Integer" : suffix);
            selector(call, before, (read ? "get" : "put") + suffix);
            var raw = unsigned ? TypeKind.BYTE : primitive;
            require(read ? result(call) == raw : result(call) == TypeKind.VOID &&
                op.getParameters().get(1).asType().getKind() == raw, "Tag value width changed");
        }
        return family;
    }

    private void selector(MethodInvocationTree call, String before, String after) {
        var select = (MemberSelectTree) call.getMethodSelect();
        require(select.getIdentifier().contentEquals(old ? before : after), "Unexpected operation on a native scalar");
        if (old && !before.equals(after)) {
            var scope = ((IdentifierTree) select.getExpression()).getName() + ".";
            edits.add(unit.span(select, scope + before, scope + after));
        }
    }

    private TypeKind result(MethodInvocationTree call) {
        return ((ExecutableElement) unit.element(call.getMethodSelect())).getReturnType().getKind();
    }

    private boolean isField(ExpressionTree expression) {
        return expression instanceof IdentifierTree && field.equals(unit.element(expression));
    }

    private boolean argument(MethodInvocationTree call, int index, Element expected) {
        var arg = call.getArguments().get(index);
        return arg instanceof IdentifierTree && expected.equals(unit.element(arg));
    }

    private static ExpressionTree strip(ExpressionTree expression) {
        while (expression instanceof ParenthesizedTree group) expression = group.getExpression();
        return expression;
    }

    private static boolean mask(BinaryTree expression) {
        return expression.getKind() == Tree.Kind.AND && strip(expression.getRightOperand()) instanceof LiteralTree value &&
            Integer.valueOf(255).equals(value.getValue());
    }
}
