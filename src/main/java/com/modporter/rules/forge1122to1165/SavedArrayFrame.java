package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreeScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * A saved-data object with a scalar header and an array of independently
 * encoded records. Preserve all four cursors: compound read, compound write,
 * packet read and packet write. A list supplies the saved count, a VarInt the
 * packet count. Record byte arrays are borrowed by tags and filled in-place
 * by packets, never length-prefixed as individual payloads.
 */
final class SavedArrayFrame {
    private static final String SAVED = "net.minecraft.world.storage.WorldSavedData";
    private static final String NBT = "net.minecraft.nbt.";
    private static final String BUFFER = "net.minecraft.network.PacketBuffer";
    private static final Set<Modifier> PUBLIC = Set.of(Modifier.PUBLIC);
    private record Channel(boolean tag, boolean read) {}
    private record Transfer(ExecutableElement method, VariableElement argument, List<? extends StatementTree> body) {}

    private final Unit u;
    private final boolean old;
    private final TypeElement owner, base, row, tag, list, packet, value, netty;
    private final ClassTree outer, nested;
    private final Set<TypeElement> sentinels = new HashSet<>();
    private final Set<VariableElement> header = new LinkedHashSet<>(), columns = new LinkedHashSet<>();
    private final Map<Channel, Transfer> records = new LinkedHashMap<>(), tables = new LinkedHashMap<>();
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private VariableElement array;
    private String listKey;

    static boolean applies(TypeElement type) {
        return type.getKind() == ElementKind.CLASS && type.getSuperclass().toString().equals(SAVED);
    }

    SavedArrayFrame(Unit u, boolean old, TypeElement owner) {
        this.u = u;
        this.old = old;
        this.owner = owner;
        base = u.binary(SAVED);
        tag = u.binary(NBT + (old ? "NBTTagCompound" : "CompoundNBT"));
        list = u.binary(NBT + (old ? "NBTTagList" : "ListNBT"));
        packet = u.binary(BUFFER);
        value = u.binary(NBT + (old ? "NBTBase" : "INBT"));
        netty = u.binary("io.netty.buffer.ByteBuf");
        outer = (ClassTree) u.declarations().getTypeDecls().get(0);
        var inner = outer.getMembers().stream().filter(ClassTree.class::isInstance).map(ClassTree.class::cast).toList();
        require(inner.size() == 1, "Expected a single directly nested record type");
        nested = inner.get(0);
        row = (TypeElement) u.element(nested);
    }

    Plan verify(Set<TypeElement> sources) {
        require(owner.getModifiers().equals(PUBLIC) && same(owner.getSuperclass(), base) &&
            row.getKind() == ElementKind.CLASS && same(row.getSuperclass(), u.binary("java.lang.Object")) &&
            row.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)),
            "Require direct saved-data inheritance and a static source record");
        var imports = new HashSet<Element>();
        for (var line : u.declarations().getImports()) {
            var name = line.getQualifiedIdentifier();
            var symbol = u.element(name);
            require(!line.isStatic() && imports.add(symbol), "Unexpected saved-data import");
            if (old && (symbol.equals(tag) || symbol.equals(list))) {
                edits.add(u.span(name, symbol.toString(), NBT + (symbol.equals(tag) ? "CompoundNBT" : "ListNBT")));
            }
        }
        require(imports.equals(Set.of(base, tag, list, packet)), "Require direct saved-data and transport imports");
        inventory(nested, row, records);
        inventory(outer, owner, tables);
        require(array != null && !header.isEmpty() && columns.stream().anyMatch(f -> bytes(f.asType())),
            "Expected scalar metadata, a record array and at least one raw byte column");
        for (var other : sources) if (!other.equals(owner) && !other.equals(row)) {
            var model = u.task().getTypes();
            require(!model.isSubtype(other.asType(), list.asType()) && !model.isSubtype(other.asType(), row.asType()) &&
                (!model.isSubtype(other.asType(), owner.asType()) || sentinels.contains(other)),
                "A saved-data subclass can replace the verified transfers");
        }
        verifyLayout(records, columns, false);
        verifyLayout(tables, header, true);
        if (old) new TreeScanner<Void, Void>() {
            @Override public Void visitIdentifier(IdentifierTree id, Void ignored) {
                if (id.getName().contentEquals("NBTTagCompound") || id.getName().contentEquals("NBTTagList")) {
                    var symbol = u.element(id);
                    require(symbol.equals(tag) || symbol.equals(list), "Ambiguous source tag name");
                    edits.add(u.span(id, id.getName().toString(), symbol.equals(tag) ? "CompoundNBT" : "ListNBT"));
                }
                return null;
            }
        }.scan(outer, null);
        edits.sort(Comparator.comparingInt(Edit::start));
        var projected = new StringBuilder(u.source());
        for (int i = edits.size() - 1; i >= 0; i--) {
            var edit = edits.get(i);
            projected.replace(edit.start(), edit.end(), edit.after());
        }
        evidence.add("saved-array:" + owner + ":" + array + ":" + row + ":" + listKey);
        evidence.add(projected.toString());
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void inventory(ClassTree source, TypeElement type, Map<Channel, Transfer> operations) {
        require(type.getTypeParameters().isEmpty() && type.getInterfaces().isEmpty() &&
            source.getModifiers().getAnnotations().isEmpty(), "Expected a plain saved-data declaration");
        var names = new HashSet<String>();
        for (var member : source.getMembers()) {
            if (member == nested) continue;
            if (member instanceof VariableTree field) {
                storage(field, type);
                continue;
            }
            require(member instanceof MethodTree, "Unsupported saved-data initializer or nested declaration");
            var method = (MethodTree) member;
            var op = (ExecutableElement) u.element(method);
            boolean constructor = op.getKind() == ElementKind.CONSTRUCTOR;
            require((constructor || names.add(op.getSimpleName().toString())) &&
                op.getTypeParameters().isEmpty() && !op.isVarArgs() && op.getThrownTypes().isEmpty() &&
                method.getReceiverParameter() == null && method.getBody() != null &&
                method.getParameters().stream().allMatch(p -> p.getModifiers().getAnnotations().isEmpty()),
                "Unverified overload, receiver or exception on a saved-data owner");
            if (type.equals(row) && constructor) {
                require(u.trees().getSourcePositions().getEndPosition(u.declarations(), method) < 0,
                    "Record construction must be implicit");
                continue;
            }
            var args = op.getParameters();
            boolean nbt = args.size() == 1 && same(args.get(0).asType(), tag);
            boolean wire = args.size() == 1 && same(args.get(0).asType(), packet);
            if (!constructor && type.equals(owner) && !nbt)
                require(u.task().getElements().getAllMembers(base).stream().noneMatch(inherited ->
                    inherited.getSimpleName().contentEquals(op.getSimpleName())), "Saved-data inherited operation collision");
            if (!nbt && !wire) {
                require(type.equals(owner), "Unexpected operation on a saved record");
                support(method, op);
                continue;
            }
            var body = method.getBody().getStatements();
            require(!constructor && op.getModifiers().equals(PUBLIC) && !body.isEmpty(),
                "Missing public data transfer");
            boolean read = reads(expression(body.get(0)));
            var role = new Channel(nbt, read);
            require(operations.putIfAbsent(role, new Transfer(op, args.get(0), body)) == null,
                "Duplicate transfer direction");
            if (type.equals(owner) && nbt) override(method, op, read);
            else require(op.getReturnType().getKind() == TypeKind.VOID &&
                method.getModifiers().getAnnotations().isEmpty(), "Expected an independent void transfer");
        }
        require(operations.size() == 4, "Missing a saved-data or packet read/write pair");
    }

    private void storage(VariableTree variable, TypeElement type) {
        var f = (VariableElement) u.element(variable);
        var init = variable.getInitializer();
        boolean main = type.equals(owner);
        var modifiers = f.getModifiers();
        require(variable.getModifiers().getAnnotations().isEmpty(), "Unverified storage annotation");
        if (main && same(f.asType(), owner)) {
            require(modifiers.equals(Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)) &&
                init instanceof NewClassTree, "Expected an immutable sentinel binding");
            sentinel((NewClassTree) init);
        } else if (main && f.asType().getKind() == TypeKind.BOOLEAN) {
            require(modifiers.equals(Set.of(Modifier.PRIVATE, Modifier.FINAL)) && init == null,
                "Only constructor state may control a sentinel flag");
        } else if (main && f.asType() instanceof ArrayType a && same(a.getComponentType(), row)) {
            require(array == null && modifiers.equals(PUBLIC) && init instanceof NewArrayTree fresh &&
                fresh.getInitializers() == null && fresh.getDimensions().size() == 1 &&
                literal(fresh.getDimensions().get(0), 0), "Expected one empty record array");
            array = f;
        } else {
            require(modifiers.equals(PUBLIC) &&
                (init == null && (f.asType().getKind() == TypeKind.INT || f.asType().getKind() == TypeKind.BYTE) ||
                 !main && bytes(f.asType()) && init instanceof NewArrayTree fresh &&
                    fresh.getDimensions().size() == 1 && fresh.getInitializers() == null &&
                    constantExtent(fresh.getDimensions().get(0)) > 0),
                "Expected an int, byte or directly allocated byte-array column");
            (main ? header : columns).add(f);
        }
    }

    private static int constantExtent(ExpressionTree expression) {
        if (expression instanceof ParenthesizedTree p) return constantExtent(p.getExpression());
        if (expression instanceof BinaryTree b && b.getKind() == Tree.Kind.MULTIPLY)
            return Math.multiplyExact(constantExtent(b.getLeftOperand()), constantExtent(b.getRightOperand()));
        return expression instanceof LiteralTree n && n.getValue() instanceof Integer i && i > 0 ? i : 0;
    }

    private void sentinel(NewClassTree create) {
        require(create.getEnclosingExpression() == null && create.getTypeArguments().isEmpty() &&
            create.getClassBody() != null && id(create.getIdentifier(), owner) &&
            create.getArguments().stream().allMatch(x -> x instanceof LiteralTree l &&
                (l.getValue() instanceof Integer || l.getValue() instanceof String || l.getValue() instanceof Boolean)),
            "A sentinel must construct the same saved owner from constants");
        var subtype = (TypeElement) u.element(create.getClassBody());
        require(sentinels.add(subtype) && same(subtype.getSuperclass(), owner), "Foreign sentinel");
        int count = 0;
        for (var member : create.getClassBody().getMembers()) {
            require(member instanceof MethodTree, "Stateful sentinel");
            var method = (MethodTree) member;
            var op = (ExecutableElement) u.element(method);
            if (op.getKind() == ElementKind.CONSTRUCTOR) {
                require(u.trees().getSourcePositions().getEndPosition(u.declarations(), member) < 0,
                    "Only the implicit constructor may initialize a sentinel");
                continue;
            }
            checkOverride(method, op, owner, subtype);
            require(op.getModifiers().equals(PUBLIC) && op.getReturnType().getKind() == TypeKind.BOOLEAN &&
                op.getParameters().isEmpty() && op.getTypeParameters().isEmpty() && op.getThrownTypes().isEmpty() &&
                method.getReceiverParameter() == null && method.getBody() != null &&
                method.getBody().getStatements().size() == 1 &&
                method.getBody().getStatements().get(0) instanceof ReturnTree ret &&
                ret.getExpression() instanceof LiteralTree l && l.getValue() instanceof Boolean,
                "A sentinel may only return a constant flag");
            count++;
        }
        require(count > 0, "Empty sentinel");
    }

    private void support(MethodTree method, ExecutableElement op) {
        var args = op.getParameters();
        var statements = method.getBody().getStatements();
        var text = u.binary("java.lang.String");
        require(method.getModifiers().getAnnotations().isEmpty(), "Unknown saved-data support annotation");
        if (op.getKind() == ElementKind.CONSTRUCTOR) {
            require(op.getModifiers().equals(PUBLIC) && !statements.isEmpty() && statements.size() <= 2 &&
                args.stream().allMatch(v -> same(v.asType(), text) || v.asType().getKind() == TypeKind.INT ||
                    v.asType().getKind() == TypeKind.BOOLEAN), "Unknown saved-data constructor");
            var call = invocation(expression(statements.get(0)));
            require(call.getMethodSelect() instanceof IdentifierTree selector &&
                (selector.getName().contentEquals("this") && u.element(selector).getEnclosingElement().equals(owner) ||
                 selector.getName().contentEquals("super") && u.element(selector).getEnclosingElement().equals(base)),
                "Saved-data constructor must delegate directly");
            for (var arg : call.getArguments()) {
                if (arg instanceof MethodInvocationTree x) {
                    var selector = x.getMethodSelect();
                    var target = (ExecutableElement) u.element(selector);
                    require(selector instanceof IdentifierTree && target.getEnclosingElement().equals(owner) &&
                        target.getModifiers().contains(Modifier.STATIC) && same(target.getReturnType(), text) &&
                        x.getArguments().size() == 1 && x.getArguments().get(0) instanceof IdentifierTree use &&
                        args.contains(u.element(use)), "Unknown saved name computation");
                } else require(arg instanceof IdentifierTree && args.contains(u.element(arg)) ||
                    arg instanceof LiteralTree l && (l.getValue() instanceof Boolean || l.getValue() instanceof String ||
                        l.getValue() instanceof Integer), "Unexpected constructor argument");
            }
            if (statements.size() == 2) {
                require(expression(statements.get(1)) instanceof AssignmentTree assign &&
                    assign.getVariable() instanceof MemberSelectTree lhs && lhs.getExpression() instanceof IdentifierTree self &&
                    self.getName().contentEquals("this") && flag(lhs) && assign.getExpression() instanceof IdentifierTree use &&
                    args.contains(u.element(use)), "Constructor must only initialize its own flag");
            }
            return;
        }
        require(statements.size() == 1 && statements.get(0) instanceof ReturnTree, "Expected a metadata accessor");
        var result = ((ReturnTree) statements.get(0)).getExpression();
        if (op.getModifiers().equals(PUBLIC)) {
            require(op.getReturnType().getKind() == TypeKind.BOOLEAN && args.isEmpty() &&
                (result instanceof LiteralTree literal && literal.getValue() instanceof Boolean ||
                 result instanceof UnaryTree unary && unary.getKind() == Tree.Kind.LOGICAL_COMPLEMENT &&
                    unary.getExpression() instanceof IdentifierTree && flag(unary.getExpression())),
                "Only constant flags or constructor metadata may be read");
        } else require(op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
            same(op.getReturnType(), text) && args.size() == 1 && args.get(0).asType().getKind() == TypeKind.INT &&
            result instanceof BinaryTree b && b.getKind() == Tree.Kind.PLUS &&
            b.getLeftOperand() instanceof LiteralTree prefix && prefix.getValue() instanceof String &&
            id(b.getRightOperand(), args.get(0)), "Saved names require a fixed prefix and the given numeric id");
    }

    private boolean flag(Tree value) {
        var symbol = u.element(value);
        return symbol.getKind() == ElementKind.FIELD && symbol.getEnclosingElement().equals(owner) &&
            symbol.asType().getKind() == TypeKind.BOOLEAN;
    }

    private void checkOverride(MethodTree method, ExecutableElement op, TypeElement parent, TypeElement type) {
        var annotations = method.getModifiers().getAnnotations();
        require(annotations.size() == 1 &&
            u.element(annotations.get(0).getAnnotationType()).equals(u.binary("java.lang.Override")) &&
            parent.getEnclosedElements().stream().anyMatch(member ->
                member.getKind() == ElementKind.METHOD &&
                u.task().getElements().overrides(op, (ExecutableElement) member, type) &&
                u.task().getTypes().isSameType(op.asType(), member.asType())), "Unbound saved-data override");
    }

    private void override(MethodTree method, ExecutableElement op, boolean read) {
        checkOverride(method, op, base, owner);
        var before = read ? "readFromNBT" : "writeToNBT";
        var after = read ? "read" : "write";
        require(op.getSimpleName().contentEquals(old ? before : after) &&
            (read ? op.getReturnType().getKind() == TypeKind.VOID : same(op.getReturnType(), tag)),
            "Unexpected native saved-data signature");
        if (!old) return;
        int anchor = Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.declarations(), method.getReturnType()));
        int start = anchor + 1, end = start + before.length();
        require(anchor >= 0 && end < u.source().length() && u.source().substring(anchor, end + 1).equals(" " + before + "("),
            "Noncanonical saved-data declaration span");
        edits.add(new Edit(start, end, Math.toIntExact(u.declarations().getLineMap().getLineNumber(start)), before, after));
    }

    private void verifyLayout(Map<Channel, Transfer> transfers, Set<VariableElement> fields, boolean main) {
        var keys = new LinkedHashMap<VariableElement, String>();
        for (var entry : transfers.entrySet()) {
            var channel = entry.getKey();
            var turn = entry.getValue();
            var body = turn.body();
            require(body.size() >= fields.size(), "Not every saved field is transferred");
            int index = 0;
            var unique = new HashSet<String>();
            for (var field : fields) {
                var name = column(channel, turn.argument(), field, expression(body.get(index++)));
                if (channel.tag()) {
                    var other = keys.putIfAbsent(field, name);
                    require(unique.add(name) && (other == null || other.equals(name)), "Duplicate or asymmetric tag key");
                }
            }
            if (main) {
                var tail = body.subList(index, body.size());
                if (channel.read()) readRows(channel, turn.argument(), tail);
                else writeRows(channel, turn.argument(), tail);
            } else require(index == body.size(), "Unexpected operation in record transport");
        }
        require(keys.size() == fields.size() && (!main || listKey != null && !keys.containsValue(listKey)),
            "Every saved column and its list require disjoint keys");
        for (var entry : keys.entrySet()) evidence.add((main ? "head:" : "record:") +
            entry.getKey() + ":" + entry.getKey().asType() + ":" + entry.getValue());
    }

    private String column(Channel channel, VariableElement parameter, VariableElement field, ExpressionTree node) {
        boolean read = channel.read(), arrayColumn = bytes(field.asType());
        String kind = arrayColumn ? "ByteArray" : field.asType().getKind() == TypeKind.INT ? "Int" : "Byte";
        if (read && (channel.tag() || !arrayColumn)) {
            require(node instanceof AssignmentTree assign && id(assign.getVariable(), field),
                "Read into the declared field, in order");
            node = ((AssignmentTree) node).getExpression();
        }
        if (channel.tag()) {
            String from = (read ? "get" : "set") + (kind.equals("Int") ? "Integer" : kind);
            String to = (read ? "get" : "put") + kind;
            var call = invoke(node, parameter, tag, from, to, read ? 1 : 2);
            var target = operation(call);
            require(same(target.getParameters().get(0).asType(), u.binary("java.lang.String")) &&
                (read ? typeEquals(target.getReturnType(), field.asType()) :
                    id(call.getArguments().get(1), field) && target.getReturnType().getKind() == TypeKind.VOID &&
                    typeEquals(target.getParameters().get(1).asType(), field.asType())), "Incorrect tag descriptor or field");
            return key(call.getArguments().get(0));
        }
        String wire = (read ? "read" : "write") + (arrayColumn ? "Bytes" : kind);
        var call = invoke(node, parameter, packet, wire, wire, read && !arrayColumn ? 0 : 1);
        var op = operation(call);
        if (read && !arrayColumn) require(typeEquals(op.getReturnType(), field.asType()), "Packet scalar width changed");
        else {
            var formal = op.getParameters().get(0).asType();
            require(id(call.getArguments().get(0), field) &&
                (arrayColumn ? bytes(formal) : formal.getKind() == TypeKind.INT) &&
                (same(op.getReturnType(), netty) || same(op.getReturnType(), packet)), "Packet field or raw-buffer ABI changed");
        }
        return null;
    }

    private void readRows(Channel channel, VariableElement parameter, List<? extends StatementTree> body) {
        boolean saved = channel.tag();
        require(body.size() == (saved ? 4 : 3), "Unknown saved-array read tail");
        int n = 0;
        VariableElement items = null;
        if (saved) {
            var declaration = local(body.get(n++), list.asType());
            var call = invoke(declaration.getInitializer(), parameter, tag, "getTagList", "getList", 2);
            require(literal(call.getArguments().get(1), 10) && same(operation(call).getReturnType(), list) &&
                operation(call).getParameters().get(1).asType().getKind() == TypeKind.INT,
                "Read a list of compounds only");
            listKey(call.getArguments().get(0));
            items = variable(declaration);
        }
        var count = local(body.get(n++), u.task().getTypes().getPrimitiveType(TypeKind.INT));
        var size = saved ? invoke(count.getInitializer(), items, list, "tagCount", "size", 0) :
            invoke(count.getInitializer(), parameter, packet, "readVarInt", "readVarInt", 0);
        require(operation(size).getReturnType().getKind() == TypeKind.INT, "Unverified record count");
        require(expression(body.get(n++)) instanceof AssignmentTree assign && id(assign.getVariable(), array) &&
            assign.getExpression() instanceof NewArrayTree fresh && id(fresh.getType(), row) &&
            fresh.getDimensions().size() == 1 && fresh.getInitializers() == null &&
            id(fresh.getDimensions().get(0), variable(count)), "Count must allocate the destination before decoding");
        require(body.get(n) instanceof ForLoopTree, "Expected indexed read loop");
        var loop = (ForLoopTree) body.get(n);
        require(loop.getInitializer().size() == 1 && loop.getUpdate().size() == 1 && loop.getStatement() instanceof BlockTree,
            "Expected one record cursor and a direct read body");
        var cursor = local(loop.getInitializer().get(0), u.task().getTypes().getPrimitiveType(TypeKind.INT));
        var index = variable(cursor);
        require(literal(cursor.getInitializer(), 0) && loop.getCondition() instanceof BinaryTree bound &&
            bound.getKind() == Tree.Kind.LESS_THAN && id(bound.getLeftOperand(), index) &&
            id(bound.getRightOperand(), variable(count)) && expression(loop.getUpdate().get(0)) instanceof UnaryTree step &&
            (step.getKind() == Tree.Kind.POSTFIX_INCREMENT || step.getKind() == Tree.Kind.PREFIX_INCREMENT) &&
            id(step.getExpression(), index), "Changed record order, start or extent");
        var statements = ((BlockTree) loop.getStatement()).getStatements();
        require(statements.size() == (saved ? 4 : 3), "Unexpected record read operation");
        n = 0;
        VariableElement input = parameter;
        if (saved) {
            var source = local(statements.get(n++), tag.asType());
            var call = invoke(source.getInitializer(), items, list, "getCompoundTagAt", "getCompound", 1);
            require(id(call.getArguments().get(0), index) && same(operation(call).getReturnType(), tag) &&
                operation(call).getParameters().get(0).asType().getKind() == TypeKind.INT, "Read a different list entry");
            input = variable(source);
        }
        var record = fresh(statements.get(n++), row);
        delegate(statements.get(n++), channel, record, input);
        require(expression(statements.get(n)) instanceof AssignmentTree assign &&
            assign.getVariable() instanceof ArrayAccessTree slot && id(slot.getExpression(), array) &&
            id(slot.getIndex(), index) && id(assign.getExpression(), record), "Publish exactly the fully decoded row");
    }

    private void writeRows(Channel channel, VariableElement parameter, List<? extends StatementTree> body) {
        boolean saved = channel.tag();
        require(body.size() == (saved ? 4 : 2) && body.get(1) instanceof EnhancedForLoopTree, "Unknown saved-array write tail");
        VariableElement items = null;
        if (saved) items = fresh(body.get(0), list);
        else {
            var call = invoke(expression(body.get(0)), parameter, packet, "writeVarInt", "writeVarInt", 1);
            var target = operation(call);
            require(call.getArguments().get(0) instanceof MemberSelectTree length && id(length.getExpression(), array) &&
                length.getIdentifier().contentEquals("length") && target.getParameters().get(0).asType().getKind() == TypeKind.INT &&
                same(target.getReturnType(), packet), "The packet starts with the actual array length as a VarInt");
        }
        var loop = (EnhancedForLoopTree) body.get(1);
        var record = variable(loop.getVariable());
        require(id(loop.getExpression(), array) && same(record.asType(), row) &&
            loop.getVariable().getModifiers().getAnnotations().isEmpty(), "Iterate only the saved array in order");
        var statements = loop.getStatement() instanceof BlockTree block ?
            block.getStatements() : List.of(loop.getStatement());
        require(statements.size() == (saved ? 3 : 1), "Unexpected record write operation");
        if (!saved) {
            delegate(statements.get(0), channel, record, parameter);
            return;
        }
        var output = fresh(statements.get(0), tag);
        delegate(statements.get(1), channel, record, output);
        var add = invoke(expression(statements.get(2)), items, list, "appendTag", "add", 1);
        var resolved = (ExecutableType) u.task().getTypes().asMemberOf((DeclaredType) list.asType(), operation(add));
        require(id(add.getArguments().get(0), output) && same(resolved.getParameterTypes().get(0), value) &&
            resolved.getReturnType().getKind() == (old ? TypeKind.VOID : TypeKind.BOOLEAN), "List must append the encoded entry");
        var set = invoke(expression(body.get(2)), parameter, tag, "setTag", "put", 2);
        var method = operation(set);
        require(id(set.getArguments().get(1), items) && same(method.getParameters().get(1).asType(), value) &&
            (old ? method.getReturnType().getKind() == TypeKind.VOID : same(method.getReturnType(), value)) &&
            body.get(3) instanceof ReturnTree ret && id(ret.getExpression(), parameter),
            "Write the complete list and return the original compound");
        listKey(set.getArguments().get(0));
    }

    private void delegate(StatementTree statement, Channel channel, VariableElement receiver, VariableElement argument) {
        var call = invocation(expression(statement));
        require(call.getMethodSelect() instanceof MemberSelectTree select && id(select.getExpression(), receiver) &&
            operation(call).equals(records.get(channel).method()) && call.getArguments().size() == 1 &&
            id(call.getArguments().get(0), argument), "Record dispatch must use the paired declaration and transport");
    }

    private VariableElement fresh(StatementTree statement, TypeElement type) {
        var local = local(statement, type.asType());
        require(local.getInitializer() instanceof NewClassTree init && init.getClassBody() == null &&
            init.getArguments().isEmpty() && init.getTypeArguments().isEmpty() && init.getEnclosingExpression() == null &&
            id(init.getIdentifier(), type) && u.element(init).getEnclosingElement().equals(type),
            "Expected a fresh zero-argument record, list or compound");
        return variable(local);
    }

    private VariableTree local(StatementTree statement, TypeMirror type) {
        require(statement instanceof VariableTree local && variable(local).getKind() == ElementKind.LOCAL_VARIABLE &&
            typeEquals(variable(local).asType(), type) && local.getInitializer() != null &&
            local.getModifiers().getAnnotations().isEmpty(), "Expected directly initialized local");
        return (VariableTree) statement;
    }

    private MethodInvocationTree invoke(ExpressionTree expression, VariableElement receiver, TypeElement type,
                                        String before, String after, int arity) {
        var call = invocation(expression);
        var method = operation(call);
        var parent = method.getEnclosingElement();
        var name = old ? before : after;
        require(call.getMethodSelect() instanceof MemberSelectTree select && id(select.getExpression(), receiver) &&
            same(receiver.asType(), type) && method.getSimpleName().contentEquals(name) &&
            method.getModifiers().contains(Modifier.PUBLIC) && !method.getModifiers().contains(Modifier.STATIC) &&
            !method.isVarArgs() && method.getParameters().size() == arity && call.getArguments().size() == arity &&
            (parent.equals(type) || type.equals(packet) && parent.equals(netty) ||
                !old && type.equals(list) && name.equals("add") && parent.equals(u.binary("java.util.AbstractList"))),
            "Unverified transport operation: " + name);
        if (old && !before.equals(after))
            edits.add(u.span(call.getMethodSelect(), receiver + "." + before, receiver + "." + after));
        return call;
    }

    private ExecutableElement operation(MethodInvocationTree call) {
        return (ExecutableElement) u.element(call.getMethodSelect());
    }

    private VariableElement variable(VariableTree tree) {
        return (VariableElement) u.element(tree);
    }

    private boolean id(Tree expression, Element symbol) {
        return expression instanceof IdentifierTree && u.element(expression).equals(symbol);
    }

    private boolean same(TypeMirror type, TypeElement symbol) {
        return typeEquals(type, symbol.asType());
    }

    private boolean typeEquals(TypeMirror a, TypeMirror b) {
        return u.task().getTypes().isSameType(a, b);
    }

    private static boolean bytes(TypeMirror type) {
        return type instanceof ArrayType array && array.getComponentType().getKind() == TypeKind.BYTE;
    }

    private static ExpressionTree expression(StatementTree statement) {
        require(statement instanceof ExpressionStatementTree, "Unexpected statement in a saved frame");
        return ((ExpressionStatementTree) statement).getExpression();
    }

    private static MethodInvocationTree invocation(ExpressionTree expression) {
        require(expression instanceof MethodInvocationTree call && call.getTypeArguments().isEmpty(), "Expected direct call");
        return (MethodInvocationTree) expression;
    }

    private static boolean reads(ExpressionTree value) {
        return value instanceof AssignmentTree || value instanceof MethodInvocationTree call &&
            call.getMethodSelect() instanceof MemberSelectTree select && select.getIdentifier().contentEquals("readBytes");
    }

    private static boolean literal(ExpressionTree item, int expected) {
        return item instanceof LiteralTree literal && Objects.equals(literal.getValue(), expected);
    }

    private static String key(ExpressionTree expression) {
        require(expression instanceof LiteralTree literal && literal.getValue() instanceof String name && !name.isEmpty(),
            "Saved data requires literal nonempty keys");
        return (String) ((LiteralTree) expression).getValue();
    }

    private void listKey(ExpressionTree expression) {
        var key = key(expression);
        require(listKey == null || listKey.equals(key), "List read and write use different keys");
        listKey = key;
    }
}
