package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * A declaration-only owner can hand one live set of changed codecs to its observers.
 * It isn't a fifth codec. Validate that relay, the listener and any supplier together,
 * without inferring facts about implementations outside this source graph.
 */
record CallbackCohort(Map<TypeElement, Plan> plans, Set<TypeElement> codecs) {
    private static final Set<Modifier> ABSTRACT = Set.of(Modifier.PUBLIC, Modifier.ABSTRACT);
    private static final Set<Modifier> RELAY = Set.of(Modifier.PROTECTED, Modifier.STATIC);

    static CallbackCohort inspect(Map<TypeElement, Unit> units, Map<TypeElement, Path> files,
                                  Set<Path> selected, boolean old) {
        var plans = new LinkedHashMap<TypeElement, Plan>();
        var codecs = new LinkedHashSet<TypeElement>();
        var consumers = new LinkedHashMap<TypeElement, ExecutableElement>();
        for (var owner : units.keySet()) {
            if (!selected.contains(files.get(owner)) || owner.getKind() != ElementKind.CLASS ||
                !owner.getModifiers().equals(ABSTRACT)) continue;
            var u = units.get(owner);
            var tag = u.binary(old ? "net.minecraft.nbt.NBTTagCompound" : "net.minecraft.nbt.CompoundNBT");
            if (owner.getEnclosedElements().stream().noneMatch(e -> e instanceof ExecutableElement m &&
                m.getModifiers().equals(ABSTRACT) && m.getReturnType().getKind() == TypeKind.BOOLEAN &&
                m.getParameters().size() == 1 && same(u, m.getParameters().get(0).asType(), tag))) continue;
            var relay = dispatch(u, owner, tag, old);
            require(selected.contains(files.get(relay.codec())) && units.containsKey(relay.listener()),
                "The observer and its changed codecs must be direct source declarations");
            var observer = observer(units.get(relay.listener()), relay.listener(), relay.codec());
            require(observer.equals(relay.called()), "The relay must call the declared observer method");
            codecs.add(relay.codec());
            consumers.put(relay.listener(), observer);
            plans.put(owner, relay.plan());
            plans.put(relay.listener(), new Plan(List.of(), List.of("listener:" + relay.listener() +
                "." + observer.getSimpleName() + ":set:" + relay.codec())));
            for (var supplier : units.keySet()) {
                if (supplier.getKind() != ElementKind.INTERFACE ||
                    supplier.getEnclosedElements().stream().noneMatch(e -> e instanceof ExecutableElement m &&
                        same(u, m.getReturnType(), owner))) continue;
                var source = units.get(supplier);
                var method = single(source, supplier, Set.of(owner));
                require(method.getParameters().isEmpty() && same(source, method.getReturnType(), owner) &&
                    !plans.containsKey(supplier), "Require one unambiguous direct owner supplier");
                plans.put(supplier, new Plan(List.of(), List.of("supplier:" + supplier + "." +
                    method.getSimpleName() + ":" + owner)));
            }
        }
        var forwarders = ObserverForwarder.inspect(units, files, selected, consumers, plans);
        // Do not absorb an implementation via the usual inherited-codec closure.
        for (var entry : units.entrySet()) {
            var model = entry.getValue().task().getTypes();
            for (var role : plans.keySet()) require(role.equals(entry.getKey()) ||
                role.equals(forwarders.get(entry.getKey())) || !model.isSubtype(entry.getKey().asType(), role.asType()),
                "Concrete or derived dispatch and observer implementations require a separate proof");
        }
        return new CallbackCohort(Collections.unmodifiableMap(plans), Set.copyOf(codecs));
    }

    void verifyBindings(Map<ExecutableElement, String> decoded) {
        for (var codec : codecs) {
            var channels = new LinkedHashSet<String>();
            decoded.forEach((method, role) -> {
                if (codec.equals(method.getEnclosingElement()))
                    require(channels.add(role), "Ambiguous observed codec");
            });
            require(channels.equals(Set.of("tag-in", "tag-out", "wire-in", "wire-out")),
                "The changed-set element must own the four proven codec contracts");
        }
    }

    private static boolean same(Unit u, TypeMirror type, TypeElement owner) {
        return u.task().getTypes().isSameType(type, owner.asType());
    }

    private static TypeElement memberType(Unit u, TypeMirror type, String base) {
        require(type instanceof DeclaredType, "Require a directly parameterized collection");
        var declaration = (DeclaredType) type;
        require(declaration.asElement().equals(u.binary(base)) && declaration.getTypeArguments().size() == 1 &&
            declaration.getTypeArguments().get(0) instanceof DeclaredType arg && arg.getTypeArguments().isEmpty() &&
            arg.asElement().getKind() == ElementKind.INTERFACE, "Wrong collection or callback element type");
        return (TypeElement) ((DeclaredType) declaration.getTypeArguments().get(0)).asElement();
    }

    private static void imports(Unit u, Set<TypeElement> allowed) {
        var seen = new HashSet<Element>();
        for (var line : u.declarations().getImports()) {
            var target = u.element(line.getQualifiedIdentifier());
            require(!line.isStatic() && allowed.contains(target) && seen.add(target),
                "Only direct observer, contract and native imports are supported");
        }
    }

    private static ClassTree declaration(Unit u, TypeElement owner) {
        var types = u.declarations().getTypeDecls();
        require(types.size() == 1 && types.get(0) instanceof ClassTree && u.element(types.get(0)).equals(owner) &&
            owner.getTypeParameters().isEmpty() && owner.getInterfaces().isEmpty() &&
            owner.getModifiers().equals(ABSTRACT) && owner.getAnnotationMirrors().isEmpty() &&
            owner.getNestingKind() == NestingKind.TOP_LEVEL, "Unverified inherited, nested or generic relay");
        return (ClassTree) types.get(0);
    }

    private static ExecutableElement plain(Unit u, MethodTree method) {
        var op = (ExecutableElement) u.element(method);
        require(!op.isVarArgs() && op.getTypeParameters().isEmpty() && method.getReceiverParameter() == null &&
            method.getDefaultValue() == null && method.getModifiers().getAnnotations().isEmpty() &&
            method.getParameters().stream().allMatch(p -> p.getModifiers().getAnnotations().isEmpty()),
            "Unverified callback modifiers or arguments");
        return op;
    }

    private static ExecutableElement single(Unit u, TypeElement api, Set<TypeElement> allowed) {
        var tree = declaration(u, api);
        imports(u, allowed);
        require(api.getKind() == ElementKind.INTERFACE && tree.getMembers().size() == 1 &&
            tree.getMembers().get(0) instanceof MethodTree, "Expected one direct callback");
        var m = (MethodTree) tree.getMembers().get(0);
        var op = plain(u, m);
        require(op.getModifiers().equals(ABSTRACT) && op.getThrownTypes().isEmpty() && m.getBody() == null,
            "An observer contract cannot supply behavior");
        return op;
    }

    private static ExecutableElement observer(Unit u, TypeElement api, TypeElement codec) {
        var op = single(u, api, Set.of(codec, u.binary("java.util.Set")));
        require(op.getReturnType().getKind() == TypeKind.VOID && op.getParameters().size() == 1 &&
            memberType(u, op.getParameters().get(0).asType(), "java.util.Set").equals(codec),
            "Expected a direct observer of the same codec set");
        return op;
    }

    private record Relay(TypeElement listener, TypeElement codec, ExecutableElement called, Plan plan) {}

    private static boolean ref(Unit u, ExpressionTree node, Element expected) {
        return node instanceof IdentifierTree && u.element(node).equals(expected);
    }

    private static ExecutableElement notifyAllInOrder(Unit u, MethodTree method, ExecutableElement op,
                                                      TypeElement listener, TypeElement codec) {
        var args = op.getParameters();
        require(op.getModifiers().equals(RELAY) && op.getReturnType().getKind() == TypeKind.VOID &&
            op.getThrownTypes().isEmpty() && args.size() == 2 &&
            memberType(u, args.get(0).asType(), "java.util.Collection").equals(listener) &&
            memberType(u, args.get(1).asType(), "java.util.Set").equals(codec) && method.getBody() != null &&
            method.getBody().getStatements().size() == 1 &&
            method.getBody().getStatements().get(0) instanceof EnhancedForLoopTree,
            "Require one ordered listener traversal");
        var loop = (EnhancedForLoopTree) method.getBody().getStatements().get(0);
        var it = u.element(loop.getVariable());
        StatementTree statement = loop.getStatement();
        if (statement instanceof BlockTree body && body.getStatements().size() == 1)
            statement = body.getStatements().get(0);
        require(ref(u, loop.getExpression(), args.get(0)) && same(u, it.asType(), listener) &&
            loop.getVariable().getModifiers().getAnnotations().isEmpty() &&
            statement instanceof ExpressionStatementTree action && action.getExpression() instanceof MethodInvocationTree,
            "The listener receiver must be the current element, in encounter order");
        var call = (MethodInvocationTree) ((ExpressionStatementTree) statement).getExpression();
        require(call.getTypeArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree select &&
            ref(u, select.getExpression(), it) && call.getArguments().size() == 1 &&
            ref(u, call.getArguments().get(0), args.get(1)),
            "Every listener must receive the same, unmodified set exactly once per occurrence");
        return (ExecutableElement) u.element(call);
    }

    private static Relay dispatch(Unit u, TypeElement owner, TypeElement tag, boolean old) {
        var tree = declaration(u, owner);
        require(same(u, owner.getSuperclass(), u.binary("java.lang.Object")), "Inherited dispatcher");
        var buf = u.binary("net.minecraft.network.PacketBuffer");
        var io = u.binary("java.io.IOException");
        var collection = u.binary("java.util.Collection");
        var set = u.binary("java.util.Set");
        var candidates = tree.getMembers().stream().filter(MethodTree.class::isInstance)
            .map(MethodTree.class::cast).filter(m -> m.getModifiers().getFlags().equals(RELAY)).toList();
        require(candidates.size() == 1, "Require one protected static change-set relay");
        var body = candidates.get(0);
        var relay = plain(u, body);
        var args = relay.getParameters();
        require(args.size() == 2, "A listener collection and one change set are required");
        var listener = memberType(u, args.get(0).asType(), "java.util.Collection");
        var codec = memberType(u, args.get(1).asType(), "java.util.Set");
        require(!listener.equals(codec), "The observer must not be the codec");
        var callback = notifyAllInOrder(u, body, relay, listener, codec);
        imports(u, Set.of(tag, buf, io, collection, set, listener, codec));
        var evidence = new ArrayList<String>();
        var edits = new ArrayList<Edit>();
        boolean imported = false;
        for (var line : u.declarations().getImports()) {
            var id = line.getQualifiedIdentifier();
            if (u.element(id).equals(tag)) {
                imported = true;
                if (old) edits.add(u.span(id, "net.minecraft.nbt.NBTTagCompound", "net.minecraft.nbt.CompoundNBT"));
            }
        }
        require(imported, "The dispatcher must use the direct compound import");
        evidence.add("ordered-relay:" + owner + "." + relay.getSimpleName() + ":" + listener + "." +
            callback.getSimpleName() + ":live-set:" + codec);
        var names = new HashSet<String>();
        int direct = 0, attempted = 0, transfers = 0, subscriptions = 0;
        var lookup = new HashSet<String>();
        boolean failure = false;
        for (var member : tree.getMembers()) {
            if (member instanceof ClassTree exception) {
                require(!failure, "More than one nested failure type");
                verifyFailure(u, exception, evidence);
                failure = true;
                continue;
            }
            require(member instanceof MethodTree, "No shared dispatcher state or initializers");
            var method = (MethodTree) member;
            var op = plain(u, method);
            if (op.getKind() == ElementKind.CONSTRUCTOR) {
                require(u.trees().getSourcePositions().getEndPosition(u.declarations(), method) < 0,
                    "Only the implicit constructor is supported");
                continue;
            }
            require(names.add(op.getSimpleName().toString()), "Ambiguous dispatcher operation");
            if (op.equals(relay)) continue;
            require(op.getModifiers().equals(ABSTRACT) && method.getBody() == null &&
                method.getParameters().stream().allMatch(p -> p.getType() instanceof IdentifierTree ||
                    p.getType() instanceof PrimitiveTypeTree t && t.getPrimitiveTypeKind() == TypeKind.INT),
                "Only direct abstract dispatch contracts are supported");
            var parameters = op.getParameters();
            var returns = op.getReturnType();
            boolean nothing = returns.getKind() == TypeKind.VOID;
            boolean checked = returns.getKind() == TypeKind.BOOLEAN;
            String role;
            if (parameters.size() == 1 && same(u, parameters.get(0).asType(), buf)) {
                require(nothing && op.getThrownTypes().size() == 1 && same(u, op.getThrownTypes().get(0), io),
                    "Packet callbacks must retain checked IO failure");
                transfers++;
                role = "packet:io";
            } else {
                require(op.getThrownTypes().isEmpty(), "Unexpected checked exception");
                if (parameters.size() == 1 && same(u, parameters.get(0).asType(), tag)) {
                    require(nothing || checked, "A tag contract cannot return an escaping payload");
                    if (old) edits.add(u.span(method.getParameters().get(0).getType(), "NBTTagCompound", "CompoundNBT"));
                    if (nothing) direct++;
                    else attempted++;
                    role = nothing ? "tag:void" : "tag:boolean";
                } else if (parameters.size() == 1 && same(u, parameters.get(0).asType(), listener) && nothing) {
                    subscriptions++;
                    role = "listener";
                } else if (parameters.isEmpty() && (nothing || checked)) {
                    role = nothing ? "signal:void" : "signal:boolean";
                } else {
                    if (parameters.size() == 2 && nothing &&
                        same(u, parameters.get(0).asType(), u.binary("java.lang.String")) &&
                        same(u, parameters.get(1).asType(), codec)) role = "key-and-codec";
                    else if (parameters.size() == 1 && same(u, returns, codec) &&
                        parameters.get(0).asType().getKind() == TypeKind.INT) role = "id-to-codec";
                    else if (parameters.size() == 1 && returns.getKind() == TypeKind.INT &&
                        same(u, parameters.get(0).asType(), codec)) role = "codec-to-id";
                    else throw new IllegalArgumentException("Unsupported dispatcher operation");
                    require(lookup.add(role), "Ambiguous codec lookup");
                }
            }
            evidence.add("dispatch:" + op.getSimpleName() + ":" + role);
        }
        require(direct == 2 && attempted == 2 && transfers >= 2 && subscriptions > 0 &&
            (lookup.isEmpty() || lookup.size() == 3),
            "An observer needs the whole declared tag pair, try pair, packet pair and any keyed lookup family");
        return new Relay(listener, codec, callback, new Plan(List.copyOf(edits), List.copyOf(evidence)));
    }

    // Otherwise an arbitrary nested consumer would be exempted from the graph escape check.
    private static void verifyFailure(Unit u, ClassTree tree, List<String> evidence) {
        var failure = (TypeElement) u.element(tree);
        var runtime = u.binary("java.lang.RuntimeException");
        var text = u.binary("java.lang.String");
        require(failure.getKind() == ElementKind.CLASS && failure.getTypeParameters().isEmpty() &&
            failure.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
            failure.getAnnotationMirrors().isEmpty() && failure.getInterfaces().isEmpty() &&
            same(u, failure.getSuperclass(), runtime), "Unverified nested dispatcher type");
        var kinds = new HashSet<String>();
        for (var member : tree.getMembers()) {
            if (member instanceof VariableTree field) {
                var serial = (VariableElement) u.element(field);
                require(serial.getSimpleName().contentEquals("serialVersionUID") &&
                    serial.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)) &&
                    serial.getAnnotationMirrors().isEmpty() && serial.getConstantValue() instanceof Long &&
                    field.getInitializer() instanceof LiteralTree, "Non-constant dispatcher failure state");
                evidence.add("serial:" + failure + ":" + serial.getConstantValue());
                continue;
            }
            require(member instanceof MethodTree, "Unexpected failure handler");
            var method = (MethodTree) member;
            var op = plain(u, method);
            var params = op.getParameters();
            require(op.getKind() == ElementKind.CONSTRUCTOR && op.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                params.size() == 2 && same(u, params.get(0).asType(), u.binary("java.lang.Throwable")) &&
                op.getThrownTypes().isEmpty() && method.getBody().getStatements().size() == 1 &&
                method.getBody().getStatements().get(0) instanceof ExpressionStatementTree,
                "Require a cause and one direct label or index");
            var label = params.get(1);
            boolean named = same(u, label.asType(), text);
            require((named || label.asType().getKind() == TypeKind.INT) && kinds.add(named ? "name" : "index"),
                "Ambiguous failure label");
            var expression = ((ExpressionStatementTree) method.getBody().getStatements().get(0)).getExpression();
            require(expression instanceof MethodInvocationTree, "Missing direct constructor chaining");
            var call = (MethodInvocationTree) expression;
            var ctor = (ExecutableElement) u.element(call);
            var arguments = call.getArguments();
            require(ctor.getKind() == ElementKind.CONSTRUCTOR && ctor.getEnclosingElement().equals(runtime) &&
                call.getMethodSelect() instanceof IdentifierTree id && id.getName().contentEquals("super") &&
                call.getTypeArguments().isEmpty() && arguments.size() == 2 &&
                arguments.get(0) instanceof MethodInvocationTree && ref(u, arguments.get(1), params.get(0)),
                "The original failure must be the cause");
            var message = (MethodInvocationTree) arguments.get(0);
            var fmt = (ExecutableElement) u.element(message);
            require(fmt.getEnclosingElement().equals(text) && fmt.getSimpleName().contentEquals("format") &&
                fmt.getModifiers().contains(Modifier.STATIC) && fmt.getParameters().size() == 2 &&
                message.getMethodSelect() instanceof MemberSelectTree select && ref(u, select.getExpression(), text) &&
                message.getTypeArguments().isEmpty() && message.getArguments().size() == 2 &&
                message.getArguments().get(0) instanceof LiteralTree literal && literal.getValue() instanceof String &&
                ref(u, message.getArguments().get(1), label), "Only literal failure formatting can be preserved");
            evidence.add("cause:" + failure + ":" + label.asType() + ":" + message.getArguments().get(0));
        }
        require(!kinds.isEmpty(), "A nested failure has no original cause contract");
    }
}
