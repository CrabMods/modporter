package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** The same integral or optional identity field is the subject of two independent codecs. Never choose a wire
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
        return inspect(session, binaries, sources, selected, legacy, false);
    }

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                  Set<Path> selected, boolean legacy, boolean directions) throws IOException {
        return inspect(session, binaries, sources, selected, legacy, directions, false);
    }

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                  Set<Path> selected, boolean legacy, boolean directions, boolean strings) throws IOException {
        var types = new LinkedHashMap<TypeElement, Path>();
        var declarations = new LinkedHashMap<TypeElement, Unit>();
        var sourceTypes = new LinkedHashSet<TypeElement>();
        session.compile(binaries, sources, Set.of(), legacy,
            (u, ignored) -> { throw new IllegalArgumentException("Unexpected selected carrier"); }, (u, old) -> {
                var tag = u.binary(old ? NBT + "NBTTagCompound" : TARGET);
                var buf = u.binary(BUFFER);
                // Dispatch uses the runtime receiver. A member, local or anonymous subclass can
                // override native reads without spelling the tag type or naming a selected owner.
                // Inspect every attributed class, but authorize only the original top-level graph.
                var model = u.task().getTypes();
                new TreePathScanner<Void, Void>() {
                    @Override public Void visitClass(ClassTree tree, Void unused) {
                        var symbol = u.trees().getElement(getCurrentPath());
                        require(symbol instanceof TypeElement, "Unattributed source class in native codec graph");
                        var type = (TypeElement) symbol;
                        sourceTypes.add(type);
                        require(!model.isSubtype(type.asType(), tag.asType()) && !model.isSubtype(type.asType(), buf.asType()),
                            "Cannot establish a closed native codec with source-defined tag or packet subclasses");
                        if (type.getNestingKind() == NestingKind.TOP_LEVEL) {
                            types.put(type, Path.of(u.declarations().getSourceFile().toUri()));
                            declarations.put(type, u);
                        }
                        return super.visitClass(tree, unused);
                    }
                }.scan(u.declarations(), null);
            });
        var closure = new LinkedHashSet<>(selected);
        var relays = CallbackCohort.inspect(declarations, types, selected, legacy);
        for (var owner : relays.plans().keySet()) closure.add(types.get(owner));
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
        var standalone = new LinkedHashSet<TypeElement>();
        var inventory = directions ? new DirectionSetFrame.Inventory() : null;
        var verified = session.compile(binaries, sources, closure, legacy, (u, old) -> {
            var participant = relays.plans().get(u.element(u.declarations().getTypeDecls().get(0)));
            if (participant != null) return participant;
            var owner = (TypeElement) u.element(u.declarations().getTypeDecls().get(0));
            if (selected.contains(types.get(owner)) && SavedArrayFrame.applies(owner)) {
                standalone.add(owner);
                return new SavedArrayFrame(u, old, owner).verify(sourceTypes);
            }
            if (selected.contains(types.get(owner)) && PackedByteImage.applies(u, owner)) {
                for (var other : sourceTypes) require(other.equals(owner) ||
                    !u.task().getTypes().isSubtype(other.asType(), owner.asType()),
                    "Cannot prove a byte image with inherited transfers");
                standalone.add(owner);
                return new PackedByteImage(u, old, owner, declarations, types, closure).verify();
            }
            var reader = new IntegralFrameAttribution(u, old, types, closure, decoded, contracts,
                (ClassTree) u.declarations().getTypeDecls().get(0));
            reader.stringProfile = strings;
            return inventory != null && DirectionSetFrame.applies(u, old) ?
                reader.directionPlan(inventory) : reader.verify();
        });
        if (inventory != null) inventory.finish();
        relays.verifyBindings(decoded);
        boolean independent = !standalone.isEmpty() && standalone.size() == verified.size();
        require((!decoded.isEmpty() || independent) && contracts.equals(decoded.keySet()),
            "Every native callback must have one consistent, concrete role");
        var evidence = verified.values().stream().flatMap(p -> p.evidence().stream()).toList();
        require(!strings || evidence.contains("codecs:String:String"),
            "A string access transformer requires at least one fully attributed live string frame");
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
    private EmbeddedUuidFrame identity;
    private boolean inheritedStorage;
    private boolean stringProfile;
    private DirectionSetFrame directions;

    private IntegralFrameAttribution(Unit u, boolean legacy, Map<TypeElement, Path> types, Set<Path> closure,
        Map<ExecutableElement, String> decoded, Set<ExecutableElement> contracts, ClassTree declaration) {
        unit = u;
        old = legacy;
        this.types = types;
        this.closure = closure;
        this.decoded = decoded;
        this.contracts = contracts;
        tree = declaration;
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

    private Plan directionPlan(DirectionSetFrame.Inventory inventory) {
        directions = new DirectionSetFrame(unit, tree, owner, old, inventory, edits, evidence);
        if (directions.supportDeclaration()) return directions.result();
        require(local(((DeclaredType) owner.getSuperclass()).asElement()),
            "A direction set must belong to the closed callback graph");
        directions.inspectCarrier(tag, buf);
        var names = new HashSet<String>();
        for (var member : tree.getMembers()) if (member instanceof MethodTree method) {
            var op = (ExecutableElement) unit.element(method);
            require(names.add(op.getSimpleName().toString()), "Ambiguous direction-set method");
            if (op.getParameters().stream().anyMatch(p -> same(p.asType(), tag) || same(p.asType(), buf)))
                verifyMethod(method, op, false);
            else directions.inspectOperation(method, op);
        }
        require(channels.equals(CHANNELS) && "Byte".equals(stored) && "Byte".equals(wire),
            "Require all four direction-set transfers at signed byte width");
        directions.finish();
        return directions.result();
    }

    private Plan verify() {
        boolean api = owner.getKind() == ElementKind.INTERFACE;
        boolean concrete = !api && !owner.getModifiers().contains(Modifier.ABSTRACT);
        require((api || tree.getKind() == Tree.Kind.CLASS) && owner.getModifiers().contains(Modifier.PUBLIC) &&
            tree.getModifiers().getAnnotations().isEmpty() && owner.getTypeParameters().size() <= (api ? 1 : 0) &&
            tree.getTypeParameters().stream().allMatch(t -> t.getBounds().isEmpty() && t.getAnnotations().isEmpty()) &&
            unit.task().getTypes().isSubtype(buf.asType(), netty.asType()),
            "Expected an unadorned source interface or a non-generic owner of an integral value or optional identity");
        evidence.add("owner:" + owner.getQualifiedName());
        var imported = new LinkedHashSet<Element>();
        for (var line : unit.declarations().getImports()) {
            var id = line.getQualifiedIdentifier();
            var importedType = (TypeElement) unit.element(id);
            if (old && importedType.getQualifiedName().contentEquals(EmbeddedUuidFrame.CONSTANTS)) {
                require(!line.isStatic() && imported.add(importedType) &&
                    importedType.equals(unit.binary(EmbeddedUuidFrame.CONSTANTS)),
                    "The type discriminator must come from the publisher");
                edits.add(unit.span(line, "import " + EmbeddedUuidFrame.CONSTANTS + ";", ""));
                continue;
            }
            require(!line.isStatic() && imported.add(importedType) &&
                (importedType.equals(tag) || importedType.equals(buf) || types.containsKey(importedType) ||
                 importedType.equals(unit.binary("java.io.IOException")) || importedType.equals(unit.binary("java.util.Arrays")) ||
                 importedType.equals(unit.binary("java.util.UUID")) ||
                 importedType.getQualifiedName().contentEquals("com.google.common.base.Objects") &&
                     importedType.equals(unit.binary("com.google.common.base.Objects")) ||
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
            if (!concrete && tree.getMembers().stream().anyMatch(ClassTree.class::isInstance)) {
                require(imported.contains(tag) && imported.contains(buf) &&
                    imported.stream().noneMatch(type -> type.toString().equals(EmbeddedUuidFrame.CONSTANTS)),
                    "Expected direct packet and compound imports on the shared owner");
                inheritedVariants(new InheritedIntegralFamily(unit, owner, evidence).inspect(tree));
                edits.sort(Comparator.comparingInt(Edit::start));
                return new Plan(List.copyOf(edits), List.copyOf(evidence));
            }
            for (var member : tree.getMembers()) if (member instanceof VariableTree v) {
                var e = (VariableElement) unit.element(v);
                require(field == null && permittedField(e, v) &&
                    (e.getModifiers().equals(Set.of(Modifier.PRIVATE)) ||
                        e.getModifiers().equals(Set.of(Modifier.PROTECTED))) &&
                    v.getModifiers().getAnnotations().isEmpty(),
                    "Each contributor owns one primitive field or a byte or int array");
                field = e;
                evidence.add("field:" + e.getSimpleName() + ":" + e.asType());
            }
            require(field != null && (!array() || concrete), "No tracked integral value");
        }
        if (stringField()) require(concrete, "String storage requires its complete concrete transfer set");
        boolean hasKind = imported.stream().anyMatch(t -> t instanceof TypeElement type &&
            type.getQualifiedName().contentEquals(EmbeddedUuidFrame.CONSTANTS));
        if (field != null && same(field.asType(), unit.binary("java.util.UUID"))) {
            require(concrete && imported.contains(unit.binary("java.util.UUID")) && hasKind == old,
                "A paired UUID requires the source kind proof and the target compound test");
            identity = new EmbeddedUuidFrame(unit, field, old, edits, evidence);
        } else require(!hasKind, "Unused type discriminator outside an identity frame");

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
            op.getThrownTypes().isEmpty() && op.getParameters().stream().allMatch(p ->
                SCALARS.contains(p.asType().getKind()) || ownedReference(p.asType())) &&
            (ctor || op.getReturnType().getKind() == TypeKind.VOID || SCALARS.contains(op.getReturnType().getKind()) ||
                ownedReference(op.getReturnType()) || field != null && field.asType().getKind().isPrimitive() &&
                    same(op.getReturnType(), unit.task().getTypes().boxedClass((PrimitiveType) field.asType()))) &&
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
                    arrayEquality(operation) || (identity != null || stringField()) && operation.getSimpleName().contentEquals("equal") &&
                        operation.getModifiers().contains(Modifier.STATIC) &&
                        type.equals(unit.binary("com.google.common.base.Objects")) ||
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
        if (directions != null) {
            var transfer = directions.transfer(method);
            var nativeCall = call(transfer.invocation(), op, packet);
            int key = packet ? 0 : 1;
            require(nativeCall.getArguments().size() == key + (transfer.read() ? 0 : 1) &&
                (packet || argument(nativeCall, 0, parameters.get(1))), "Expected the original direction-set key");
            if (!transfer.read()) directions.verifyWrite(nativeCall.getArguments().get(key), packet);
            recordTransfer(op, packet, transfer.read(), false,
                kind(nativeCall, packet, transfer.read(), false, TypeKind.BYTE));
            return;
        }
        if (stringField()) {
            stringTransfer(method, op, packet);
            return;
        }
        if (inheritedStorage) {
            signedTransfer(method, op, packet);
            return;
        }
        if (identity != null) {
            recordTransfer(op, packet, identity.inspect(method, op, packet), false, "UUID");
            return;
        }
        if (array()) {
            new ArrayTransfer(op, method).verify(packet);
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
        recordTransfer(op, packet, read, guarded, kind(call, packet, read, unsigned, field.asType().getKind()));
    }

    private void inheritedVariants(VariableElement live) {
        for (var entry : tree.getMembers()) if (entry instanceof ClassTree child) {
            var nested = new IntegralFrameAttribution(unit, old, types, closure, decoded, contracts, child);
            nested.field = live;
            nested.inheritedStorage = true;
            nested.evidence.add("variant:" + nested.owner.getQualifiedName());
            var names = new HashSet<String>();
            for (var declaration : child.getMembers()) {
                require(declaration instanceof MethodTree, "A codec implementation cannot redeclare storage");
                var method = (MethodTree) declaration;
                var op = (ExecutableElement) unit.element(method);
                if (op.getKind() == ElementKind.CONSTRUCTOR) {
                    require(op.getParameters().isEmpty() && op.getThrownTypes().isEmpty() &&
                        op.getTypeParameters().isEmpty() && op.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                        method.getReceiverParameter() == null && method.getModifiers().getAnnotations().isEmpty() &&
                        method.getBody().getStatements().size() == 1 &&
                        method.getBody().getStatements().get(0) instanceof ExpressionStatementTree statement &&
                        statement.getExpression() instanceof MethodInvocationTree call &&
                        call.getArguments().isEmpty() && call.getTypeArguments().isEmpty() &&
                        unit.element(call.getMethodSelect()) instanceof ExecutableElement init &&
                        init.getKind() == ElementKind.CONSTRUCTOR && init.getEnclosingElement().equals(owner),
                        "A shared codec must only call the parent constructor");
                    continue;
                }
                require(!op.getParameters().isEmpty() && names.add(op.getSimpleName().toString()),
                    "Unexpected overload or helper in inherited storage implementation");
                nested.verifyMethod(method, op, false);
            }
            require(nested.channels.equals(CHANNELS) && nested.stored.equals(nested.wire),
                "A nested implementation must preserve both directions of its own fixed width");
            edits.addAll(nested.edits);
            evidence.addAll(nested.evidence);
        }
    }

    private void signedTransfer(MethodTree method, ExecutableElement op, boolean packet) {
        var steps = method.getBody().getStatements();
        require(steps.size() == 1 && steps.get(0) instanceof ExpressionStatementTree,
            "Inherited storage expects one direct transfer");
        var value = ((ExpressionStatementTree) steps.get(0)).getExpression();
        boolean read = value instanceof AssignmentTree;
        if (read) {
            var assign = (AssignmentTree) value;
            require(isField(assign.getVariable()), "A signed read must update the inherited field");
            value = strip(assign.getExpression());
        }
        var access = call(value, op, packet);
        var arguments = access.getArguments();
        var nativeMethod = (ExecutableElement) unit.element(access.getMethodSelect());
        int index = packet ? 0 : 1;
        require(arguments.size() == index + (read ? 0 : 1) &&
            (packet || argument(access, 0, op.getParameters().get(1))), "Unexpected signed transfer key or arity");
        TypeKind width;
        if (read) width = result(access);
        else {
            var payload = strip(arguments.get(index));
            if (packet) {
                // All three ByteBuf write operations accept int. Resolve the width from the actual selector.
                width = switch (nativeMethod.getSimpleName().toString()) {
                    case "writeByte" -> TypeKind.BYTE;
                    case "writeShort" -> TypeKind.SHORT;
                    case "writeInt" -> TypeKind.INT;
                    default -> throw new IllegalArgumentException("Expected a fixed-width signed packet write");
                };
            } else {
                width = nativeMethod.getParameters().get(index).asType().getKind();
                if (width != TypeKind.INT) {
                    require(payload instanceof TypeCastTree cast && cast.getType() instanceof PrimitiveTypeTree t &&
                        t.getPrimitiveTypeKind() == width, "A narrow tag requires the original explicit signed cast");
                    payload = strip(((TypeCastTree) payload).getExpression());
                }
            }
            require(isField(payload), "Only the live inherited field may be written");
        }
        require(width == TypeKind.BYTE || width == TypeKind.SHORT || width == TypeKind.INT,
            "A shared int may only be widened from a signed native byte, short or int");
        String format = kind(access, packet, read, false, width);
        require(!format.equals("VarInt") && !format.equals("UnsignedByte"), "A shared field needs fixed signed widths");
        recordTransfer(op, packet, read, false, format);
    }

    /**
     * PacketBuffer keeps its signed VarInt UTF-8 length and its explicit character cap.
     * For live NBT writes the factory is not equivalent: it pools empty values and
     * dereferences null before the original constructor's diagnostic. A bare argument
     * read is safe to move past the receiver check; no expressions or calls are.
     */
    private void stringTransfer(MethodTree method, ExecutableElement op, boolean packet) {
        var statements = method.getBody().getStatements();
        require(statements.size() == 1 && statements.get(0) instanceof ExpressionStatementTree,
            "A string callback must transfer only its own field");
        var value = ((ExpressionStatementTree) statements.get(0)).getExpression();
        boolean read = value instanceof AssignmentTree;
        if (read) {
            var assignment = (AssignmentTree) value;
            require(isField(assignment.getVariable()), "String read must update the declared field");
            value = assignment.getExpression();
        }
        if (!packet && !read) {
            stringTagWrite(op, value);
        } else {
            var access = call(value, op, packet);
            var nativeMethod = (ExecutableElement) unit.element(access.getMethodSelect());
            var params = nativeMethod.getParameters();
            require(params.size() == 1 && access.getArguments().size() == 1,
                "The string codec must use its exact overload");
            var argument = access.getArguments().get(0);
            if (!packet) {
                require(nativeMethod.getSimpleName().contentEquals("getString") &&
                    same(nativeMethod.getReturnType(), string) && argument(access, 0, op.getParameters().get(1)),
                    "Expected a direct native string read with the original key");
            } else {
                require(nativeMethod.getEnclosingElement().equals(buf), "Unverified packet string owner");
                if (read) {
                    var width = unit.binary("java.lang.Short");
                    require(nativeMethod.getSimpleName().contentEquals("readString") &&
                        same(nativeMethod.getReturnType(), string) && params.get(0).asType().getKind() == TypeKind.INT &&
                        argument instanceof MemberSelectTree bound && bound.getIdentifier().contentEquals("MAX_VALUE") &&
                        bound.getExpression() instanceof IdentifierTree && unit.element(bound.getExpression()).equals(width) &&
                        unit.element(bound) instanceof VariableElement constant && constant.getEnclosingElement().equals(width) &&
                        Short.valueOf(Short.MAX_VALUE).equals(constant.getConstantValue()),
                        "Expected the declared signed-short text limit");
                } else {
                    require(nativeMethod.getSimpleName().contentEquals("writeString") &&
                        same(nativeMethod.getReturnType(), buf) && same(params.get(0).asType(), string) && isField(argument),
                        "Packet write must retain the live native string reference");
                }
            }
        }
        recordTransfer(op, packet, read, false, "String");
    }

    private void stringTagWrite(ExecutableElement op, ExpressionTree value) {
        var receiver = op.getParameters().get(0);
        var key = op.getParameters().get(1);
        String ownerName = receiver.getSimpleName().toString();
        String original = ownerName + ".setString(" + key.getSimpleName() + ", " + field.getSimpleName() + ")";
        String target = "java.util.Objects.requireNonNull(" + ownerName + ").put(" + key.getSimpleName() +
            ", new net.minecraft.nbt.StringNBT(" + field.getSimpleName() + "))";
        if (old) {
            var access = call(value, op, false);
            var method = (ExecutableElement) unit.element(access.getMethodSelect());
            require(method.getSimpleName().contentEquals("setString") && method.getReturnType().getKind() == TypeKind.VOID &&
                method.getParameters().size() == 2 && same(method.getParameters().get(1).asType(), string) &&
                argument(access, 0, key) && argument(access, 1, field), "Expected the original string key and value");
            edits.add(unit.span(value, original, target));
            return;
        }
        unit.span(value, target, target);
        var targetTag = unit.binary(NBT + "INBT");
        var targetValue = unit.binary(NBT + "StringNBT");
        var objects = unit.binary("java.util.Objects");
        require(value instanceof MethodInvocationTree invocation &&
            invocation.getMethodSelect() instanceof MemberSelectTree store &&
            unit.element(store) instanceof ExecutableElement put && put.getEnclosingElement().equals(tag) &&
            put.getSimpleName().contentEquals("put") && put.getModifiers().contains(Modifier.PUBLIC) &&
            !put.getModifiers().contains(Modifier.STATIC) && same(put.getReturnType(), targetTag) &&
            put.getParameters().size() == 2 && same(put.getParameters().get(0).asType(), string) &&
            same(put.getParameters().get(1).asType(), targetTag) && argument(invocation, 0, key) &&
            store.getExpression() instanceof MethodInvocationTree check && check.getArguments().size() == 1 &&
            argument(check, 0, receiver) && check.getMethodSelect() instanceof MemberSelectTree guard &&
            unit.element(guard.getExpression()).equals(objects) && unit.element(guard) instanceof ExecutableElement verified &&
            verified.getEnclosingElement().equals(objects) && verified.getSimpleName().contentEquals("requireNonNull") &&
            verified.getModifiers().contains(Modifier.STATIC) && invocation.getArguments().get(1) instanceof NewClassTree alloc &&
            alloc.getClassBody() == null && alloc.getEnclosingExpression() == null && alloc.getArguments().size() == 1 &&
            isField(alloc.getArguments().get(0)) && unit.element(alloc) instanceof ExecutableElement ctor &&
            ctor.getKind() == ElementKind.CONSTRUCTOR && ctor.getEnclosingElement().equals(targetValue) &&
            ctor.getModifiers().contains(Modifier.PUBLIC) && ctor.getParameters().size() == 1 &&
            same(ctor.getParameters().get(0).asType(), string),
            "Require a native string constructor, original receiver check and direct native tag write");
    }

    private void recordTransfer(ExecutableElement op, boolean packet, boolean read, boolean guarded, String kind) {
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

    private boolean array() {
        return field != null && field.asType().getKind() == TypeKind.ARRAY;
    }

    private boolean stringField() {
        return stringProfile && field != null && same(field.asType(), string);
    }

    private boolean ownedReference(TypeMirror type) {
        return ownArray(type) || (identity != null || stringField()) && unit.task().getTypes().isSameType(field.asType(), type);
    }

    private boolean ownArray(TypeMirror type) {
        return array() && unit.task().getTypes().isSameType(field.asType(), type);
    }

    private boolean permittedField(VariableElement element, VariableTree variable) {
        var initializer = variable.getInitializer();
        if (SCALARS.contains(element.asType().getKind()))
            return initializer == null || initializer instanceof LiteralTree;
        if (stringProfile && same(element.asType(), string) || same(element.asType(), unit.binary("java.util.UUID")))
            return initializer == null && element.getModifiers().equals(Set.of(Modifier.PRIVATE));
        if (!(element.asType() instanceof ArrayType array) ||
            !element.getModifiers().equals(Set.of(Modifier.PRIVATE)) ||
            !Set.of(TypeKind.BYTE, TypeKind.INT).contains(array.getComponentType().getKind())) return false;
        return initializer == null || initializer instanceof NewArrayTree allocation &&
            allocation.getInitializers() == null && allocation.getDimensions().size() == 1 &&
            zero(allocation.getDimensions().get(0));
    }

    private boolean arrayEquality(ExecutableElement helper) {
        return array() && helper.getEnclosingElement().equals(unit.binary("java.util.Arrays")) &&
            helper.getModifiers().contains(Modifier.STATIC) && helper.getSimpleName().contentEquals("equals") &&
            helper.getParameters().size() == 2 && helper.getParameters().stream().allMatch(p -> ownArray(p.asType())) &&
            helper.getReturnType().getKind() == TypeKind.BOOLEAN;
    }

    private static boolean zero(Tree node) {
        return node instanceof LiteralTree value && Integer.valueOf(0).equals(value.getValue());
    }

    // Array lengths and elements are independent protocol decisions. In particular a VarInt
    // length is not evidence for a VarInt element, or for changing null into an empty payload.
    private final class ArrayTransfer {
        private final ExecutableElement operation;
        private final List<? extends StatementTree> steps;
        private final boolean bytes;
        private final String family;

        ArrayTransfer(ExecutableElement operation, MethodTree method) {
            this.operation = operation;
            steps = method.getBody().getStatements();
            bytes = ((ArrayType) field.asType()).getComponentType().getKind() == TypeKind.BYTE;
            family = bytes ? "ByteArray" : "IntArray";
        }

        private ExpressionTree expression(StatementTree statement) {
            if (statement instanceof BlockTree block) {
                require(block.getStatements().size() == 1, "A transfer branch may only have one operation");
                statement = block.getStatements().get(0);
            }
            require(statement instanceof ExpressionStatementTree, "Expected one array transfer");
            return ((ExpressionStatementTree) statement).getExpression();
        }

        private void verify(boolean packet) {
            if (!packet) {
                tagTransfer();
            } else if (bytes) {
                byteTransfer();
            } else {
                intTransfer();
            }
        }

        private void tagTransfer() {
            require(steps.size() == 1, "Array tag transfers cannot have other effects");
            var value = expression(steps.get(0));
            boolean assigned = value instanceof AssignmentTree;
            if (assigned) {
                var assignment = (AssignmentTree) value;
                require(isField(assignment.getVariable()), "An array read may only replace the owned reference");
                value = assignment.getExpression();
            }
            var transfer = call(value, operation, false);
            var nativeMethod = (ExecutableElement) unit.element(transfer.getMethodSelect());
            boolean read = transfer.getArguments().size() == 1;
            require(argument(transfer, 0, operation.getParameters().get(1)), "Unexpected array tag key");
            if (read) {
                selector(transfer, "get" + family, "get" + family);
                require(ownArray(nativeMethod.getReturnType()), "Array tag read descriptor");
                // A standalone get is observably different from assigning its result. Do not
                // invent an assignment even if the original discards the returned reference.
                evidence.add("array-read:" + (assigned ? "replace" : "discard"));
            } else {
                require(!assigned && transfer.getArguments().size() == 2 &&
                    isField(transfer.getArguments().get(1)) && ownArray(nativeMethod.getParameters().get(1).asType()) &&
                    result(transfer) == TypeKind.VOID, "Array writes must retain the original reference");
                selector(transfer, "set" + family, "put" + family);
            }
            recordTransfer(operation, false, read, false, family);
        }

        private MethodInvocationTree packet(ExpressionTree expression, String selector, int arity) {
            var transfer = call(expression, operation, true);
            var target = (ExecutableElement) unit.element(transfer.getMethodSelect());
            require(target.getSimpleName().contentEquals(selector) && transfer.getArguments().size() == arity,
                "Array frame method or arity changed");
            if (arity == 0) {
                require(selector.equals("readByteArray") ? ownArray(target.getReturnType()) :
                    target.getReturnType().getKind() == TypeKind.INT, "Array frame read descriptor");
            } else {
                var parameter = target.getParameters().get(0).asType();
                require((selector.equals("writeByteArray") ? ownArray(parameter) : parameter.getKind() == TypeKind.INT) &&
                    (same(target.getReturnType(), netty) || same(target.getReturnType(), buf)),
                    "Array frame write descriptor");
            }
            return transfer;
        }

        private void byteTransfer() {
            require(steps.size() == 1, "Byte packet must be a single transfer");
            if (steps.get(0) instanceof IfTree guard) {
                require(strip(guard.getCondition()) instanceof BinaryTree condition &&
                    condition.getKind() == Tree.Kind.EQUAL_TO && isField(condition.getLeftOperand()) &&
                    condition.getRightOperand().getKind() == Tree.Kind.NULL_LITERAL && guard.getElseStatement() != null,
                    "Expected an explicit null branch on the original byte payload");
                var absent = packet(expression(guard.getThenStatement()), "writeInt", 1);
                var present = packet(expression(guard.getElseStatement()), "writeByteArray", 1);
                require(zero(absent.getArguments().get(0)) && isField(present.getArguments().get(0)),
                    "Keep the fixed-width null marker and original byte reference");
                recordTransfer(operation, true, false, false, family);
            } else {
                var node = expression(steps.get(0));
                require(node instanceof AssignmentTree assignment && isField(assignment.getVariable()),
                    "Expected an assignment of the original byte frame");
                packet(((AssignmentTree) node).getExpression(), "readByteArray", 0);
                recordTransfer(operation, true, true, false, family);
            }
        }

        private boolean ref(ExpressionTree value, Element expected) {
            return value instanceof IdentifierTree && expected.equals(unit.element(value));
        }

        // Resolve, rather than guess the spelling of, the repeatable null-safe length helper.
        private ExecutableElement size(ExpressionTree expression) {
            require(expression instanceof MethodInvocationTree call && call.getMethodSelect() instanceof IdentifierTree &&
                call.getArguments().isEmpty() && call.getTypeArguments().isEmpty(), "Expected a local size accessor");
            var member = (ExecutableElement) unit.element(((MethodInvocationTree) expression).getMethodSelect());
            require(member.getEnclosingElement().equals(owner) && member.getReturnType().getKind() == TypeKind.INT &&
                member.getModifiers().equals(Set.of(Modifier.PUBLIC)), "Unverified size accessor");
            var declaration = unit.trees().getTree(member);
            require(declaration != null && declaration.getBody() != null, "Expected a source-defined size accessor");
            var body = declaration.getBody().getStatements();
            require(body.size() == 2 && body.get(0) instanceof IfTree guard &&
                strip(guard.getCondition()) instanceof BinaryTree condition && condition.getKind() == Tree.Kind.EQUAL_TO &&
                isField(condition.getLeftOperand()) && condition.getRightOperand().getKind() == Tree.Kind.NULL_LITERAL &&
                guard.getElseStatement() == null && guard.getThenStatement() instanceof BlockTree branch &&
                branch.getStatements().size() == 1 && branch.getStatements().get(0) instanceof ReturnTree empty &&
                zero(empty.getExpression()) && body.get(1) instanceof ReturnTree normal &&
                normal.getExpression() instanceof MemberSelectTree length && length.getIdentifier().contentEquals("length") &&
                isField(length.getExpression()), "Length must be zero only on the null branch, otherwise field.length");
            return member;
        }

        private void intTransfer() {
            boolean read = steps.size() == 3;
            require((read || steps.size() == 2) && steps.get(steps.size() - 1) instanceof ForLoopTree,
                "Expected a counted sequence of fixed-width integers");
            var loop = (ForLoopTree) steps.get(steps.size() - 1);
            require(loop.getInitializer().size() == 1 && loop.getInitializer().get(0) instanceof VariableTree index &&
                zero(index.getInitializer()) && unit.element(index).asType().getKind() == TypeKind.INT &&
                loop.getCondition() instanceof BinaryTree check && check.getKind() == Tree.Kind.LESS_THAN &&
                loop.getUpdate().size() == 1 && loop.getUpdate().get(0).getExpression().getKind() == Tree.Kind.POSTFIX_INCREMENT,
                "Expected an increasing, zero-based int counter");
            var counter = unit.element(loop.getInitializer().get(0));
            var check = (BinaryTree) loop.getCondition();
            require(ref(check.getLeftOperand(), counter) &&
                ref(((UnaryTree) loop.getUpdate().get(0).getExpression()).getExpression(), counter),
                "Counter mismatch");
            ExpressionTree access;
            var body = expression(loop.getStatement());
            if (read) {
                require(steps.get(0) instanceof VariableTree, "Expected a local frame length");
                var count = (VariableTree) steps.get(0);
                packet(count.getInitializer(), "readVarInt", 0);
                var bound = unit.element(count);
                require(bound.asType().getKind() == TypeKind.INT && bound.getModifiers().equals(Set.of(Modifier.FINAL)) &&
                    ref(check.getRightOperand(), bound) && expression(steps.get(1)) instanceof AssignmentTree allocation &&
                    isField(allocation.getVariable()) && allocation.getExpression() instanceof NewArrayTree array &&
                    array.getType() instanceof PrimitiveTypeTree element && element.getPrimitiveTypeKind() == TypeKind.INT &&
                    array.getDimensions().size() == 1 && ref(array.getDimensions().get(0), bound) &&
                    array.getInitializers() == null && body instanceof AssignmentTree,
                    "Read must allocate exactly the decoded length before mutating in order");
                var assignment = (AssignmentTree) body;
                packet(assignment.getExpression(), "readInt", 0);
                access = assignment.getVariable();
            } else {
                var count = packet(expression(steps.get(0)), "writeVarInt", 1);
                require(size(count.getArguments().get(0)).equals(size(check.getRightOperand())),
                    "Length prefix and loop bound must use the same helper");
                access = packet(body, "writeInt", 1).getArguments().get(0);
            }
            require(access instanceof ArrayAccessTree selected && isField(selected.getExpression()) &&
                ref(selected.getIndex(), counter), "Frame element must use the same field and counter");
            recordTransfer(operation, true, read, false, family);
        }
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

    private String kind(MethodInvocationTree call, boolean packet, boolean read, boolean unsigned, TypeKind primitive) {
        var op = (ExecutableElement) unit.element(call.getMethodSelect());
        var name = op.getSimpleName().toString();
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
