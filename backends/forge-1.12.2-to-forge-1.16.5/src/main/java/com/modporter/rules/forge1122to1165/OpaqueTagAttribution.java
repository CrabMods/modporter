package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Rebind tag descriptors only. Never infer how a caller reads or mutates the supplied value. */
final class OpaqueTagAttribution {
    private static final String NBT = "net.minecraft.nbt.";
    private static final String COMPOUND = NBT + "CompoundNBT";
    private static final String BASE = NBT + "INBT";
    private static final String TEXT = "java.lang.String";

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                   Set<Path> selected, boolean legacy) throws IOException {
        // A marker interface can inherit both sides of a codec without spelling either
        // native name. Include every such source alias before closing the consumer graph.
        var declarations = new LinkedHashMap<TypeElement, Path>();
        session.compile(binaries, sources, Set.of(), legacy, (u, old) -> {
            throw new IllegalArgumentException("Unexpected selected alias");
        }, (u, old) -> {
            var type = u.binary(old ? NBT + "NBTBase" : BASE);
            for (var tree : u.declarations().getTypeDecls()) if (tree instanceof ClassTree) {
                var e = (TypeElement) u.element(tree);
                require(!u.task().getTypes().isSubtype(e.asType(), type.asType()),
                    "A source-defined tag has no opaque transport proof");
                declarations.put(e, Path.of(u.declarations().getSourceFile().toUri()));
            }
        });
        var closure = new LinkedHashSet<>(selected);
        boolean changed;
        do {
            changed = false;
            for (var entry : declarations.entrySet()) {
                var type = entry.getKey();
                if (type.getKind() != ElementKind.INTERFACE || closure.contains(entry.getValue())) continue;
                for (var parent : type.getInterfaces()) {
                    var file = declarations.get(((DeclaredType) parent).asElement());
                    if (file != null && closure.contains(file)) changed |= closure.add(entry.getValue());
                }
            }
        } while (changed);

        var results = session.compile(binaries, sources, closure, legacy, (u, old) ->
            new OpaqueTagAttribution(u, old, declarations, closure).verify());
        var linked = results.entrySet().stream().filter(e -> !selected.contains(e.getKey()))
            .flatMap(e -> e.getValue().evidence().stream()).toList();
        var plans = new LinkedHashMap<Path, Plan>();
        for (var path : selected) {
            var original = results.get(path);
            var evidence = new ArrayList<>(original.evidence());
            evidence.addAll(linked);
            plans.put(path, new Plan(original.edits(), List.copyOf(evidence)));
        }
        return Collections.unmodifiableMap(plans);
    }

    private final Unit unit;
    private final boolean legacy;
    private final Map<TypeElement, Path> declarations;
    private final Set<Path> closure;
    private final ClassTree declaration;
    private final TypeElement owner, base, tag, string;
    private final Map<TypeElement, String> names;
    private final Set<Element> imports = new HashSet<>();
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<String> methods = new HashSet<>();
    private final Set<TypeElement> nativeUsed = new HashSet<>();
    private final Map<VariableElement, String> fields = new LinkedHashMap<>();
    private final Set<String> channels = new HashSet<>();
    private int constructors;

    private OpaqueTagAttribution(Unit u, boolean old, Map<TypeElement, Path> all, Set<Path> graph) {
        unit = u;
        legacy = old;
        declarations = all;
        closure = graph;
        declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
        owner = (TypeElement) unit.element(declaration);
        tag = unit.binary(old ? NBT + "NBTTagCompound" : COMPOUND);
        base = unit.binary(old ? NBT + "NBTBase" : BASE);
        string = unit.binary(TEXT);
        names = Map.of(tag, COMPOUND, base, BASE);
    }

    private boolean local(Element type) {
        return declarations.containsKey(type) && closure.contains(declarations.get(type));
    }

    private Plan verify() {
        var api = declaration.getKind() == Tree.Kind.INTERFACE;
        require((api || declaration.getKind() == Tree.Kind.CLASS) && owner.getModifiers().contains(Modifier.PUBLIC) &&
            declaration.getModifiers().getAnnotations().isEmpty() && declaration.getExtendsClause() == null &&
            tag.getKind() == ElementKind.CLASS && base.getKind() == (legacy ? ElementKind.CLASS : ElementKind.INTERFACE) &&
            unit.task().getTypes().isSubtype(tag.asType(), base.asType()),
            "Expected a public opaque callback and the native tag hierarchy");
        require(owner.getTypeParameters().size() <= 1 && declaration.getTypeParameters().stream().allMatch(v ->
            v.getAnnotations().isEmpty() && v.getBounds().isEmpty()), "Only an unbounded value parameter is supported");
        evidence.add((api ? "interface:" : "delegate:") + owner.getQualifiedName());
        for (var entry : unit.declarations().getImports()) {
            var id = entry.getQualifiedIdentifier();
            var e = (TypeElement) unit.element(id);
            require(!entry.isStatic() && imports.add(e) && (names.containsKey(e) || local(e)),
                "Unexpected callback import or imported owner");
            if (legacy && names.containsKey(e)) edits.add(unit.span(id, e.toString(), names.get(e)));
        }
        for (var parent : owner.getInterfaces()) {
            var element = (TypeElement) ((DeclaredType) parent).asElement();
            require(declarations.containsKey(element) && element.getKind() == ElementKind.INTERFACE,
                "Inherited external callbacks are outside the project proof");
            evidence.add("extends:" + project(parent));
        }
        if (!api) {
            require(owner.getTypeParameters().size() == 1 && owner.getInterfaces().size() == 1 &&
                local(((DeclaredType) owner.getInterfaces().get(0)).asElement()),
                "A delegate needs one local callback contract");
            for (var member : declaration.getMembers()) if (member instanceof VariableTree field) field(field);
        }
        for (var member : declaration.getMembers()) {
            if (!api && member instanceof VariableTree) continue;
            require(member instanceof MethodTree, "Unexpected state, nested declaration or initializer");
            var method = (MethodTree) member;
            var op = (ExecutableElement) unit.element(method);
            if (op.getKind() == ElementKind.CONSTRUCTOR) constructor(method, op);
            else callback(method, op, api);
        }
        if (api && nativeUsed.isEmpty()) {
            require(declaration.getMembers().isEmpty() && !owner.getInterfaces().isEmpty() &&
                owner.getInterfaces().stream().anyMatch(t -> local(((DeclaredType)t).asElement())),
                "Only a pure inherited callback alias may omit native parameters");
        } else require(!nativeUsed.isEmpty() && imports.containsAll(nativeUsed), "Missing imported native role");
        require(names.keySet().stream().filter(imports::contains).allMatch(nativeUsed::contains),
            "Unaccounted native tag import");
        if (!api) require(constructors > 0 && channels.equals(Set.of("read", "write")),
            "Expected a paired read and write delegation");
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private String project(TypeMirror t) {
        if (t.getKind() == TypeKind.VOID || t.getKind() == TypeKind.BOOLEAN) return t.toString();
        if (t.getKind() == TypeKind.TYPEVAR) {
            require(owner.getTypeParameters().size() == 1 &&
                unit.task().getTypes().isSameType(t, owner.getTypeParameters().get(0).asType()),
                "Unverified type parameter");
            return "$value";
        }
        require(t instanceof DeclaredType && t.getAnnotationMirrors().isEmpty(),
            "Only direct, unannotated callback roles are tracked");
        var declared = (DeclaredType) t;
        var type = (TypeElement) declared.asElement();
        if (names.containsKey(type)) return names.get(type);
        if (type.equals(string)) return TEXT;
        var args = declared.getTypeArguments();
        require(declarations.containsKey(type) && type.getKind() == ElementKind.INTERFACE &&
            args.size() == type.getTypeParameters().size() && (args.isEmpty() ||
                args.size() == 1 && args.get(0).getKind() == TypeKind.TYPEVAR &&
                    project(args.get(0)).equals("$value")), "Unverified or raw callback type");
        return type.getQualifiedName() + (args.isEmpty() ? "" : "<$value>");
    }

    private void field(VariableTree tree) {
        var e = (VariableElement) unit.element(tree);
        var role = project(e.asType());
        boolean value = role.equals("$value");
        require(tree.getInitializer() == null && tree.getModifiers().getAnnotations().isEmpty() &&
            e.getModifiers().equals(value ? Set.of(Modifier.PUBLIC) : Set.of(Modifier.PRIVATE, Modifier.FINAL)) &&
            (value || role.equals(TEXT) || role.endsWith("<$value>") &&
                local(((DeclaredType) e.asType()).asElement())) &&
            !fields.containsValue(role), "Unexpected persistent state or escaped tag");
        fields.put(e, role);
        evidence.add("field:" + e.getSimpleName() + ":" + role);
    }

    private void constructor(MethodTree tree, ExecutableElement op) {
        require(owner.getKind() == ElementKind.CLASS && fields.size() == 4 &&
            op.getModifiers().equals(Set.of(Modifier.PUBLIC)) && op.getTypeParameters().isEmpty() && !op.isVarArgs() &&
            tree.getReceiverParameter() == null && tree.getThrows().isEmpty() &&
            tree.getModifiers().getAnnotations().isEmpty(), "Unsupported delegate constructor");
        var used = new HashSet<Element>();
        var assigned = new HashSet<Element>();
        var descriptor = new ArrayList<String>();
        for (var p : op.getParameters()) {
            require(p.getAnnotationMirrors().isEmpty(), "Parameter adaptation is not supported");
            descriptor.add(project(p.asType()));
        }
        evidence.add("constructor:" + descriptor);
        var statements = tree.getBody().getStatements();
        require(statements.size() == fields.size() + 1 &&
            unit.trees().getSourcePositions().getEndPosition(unit.declarations(), statements.get(0)) < 0,
            "Expected only an implicit Object constructor and direct field assignments");
        for (var statement : statements.subList(1, statements.size())) {
            require(statement instanceof ExpressionStatementTree &&
                ((ExpressionStatementTree) statement).getExpression() instanceof AssignmentTree,
                "Unexpected operation in callback construction");
            var assignment = (AssignmentTree) ((ExpressionStatementTree) statement).getExpression();
            var lhs = assignment.getVariable();
            var rhs = assignment.getExpression();
            require(lhs instanceof MemberSelectTree &&
                ((MemberSelectTree) lhs).getExpression() instanceof IdentifierTree id && id.getName().contentEquals("this") &&
                rhs instanceof IdentifierTree, "Expected this.field = parameter");
            var field = unit.element(lhs);
            var argument = unit.element(rhs);
            require(fields.containsKey(field) && assigned.add(field) && op.getParameters().contains(argument) &&
                unit.task().getTypes().isSubtype(argument.asType(), field.asType()),
                "Unexpected parameter or raw delegate conversion");
            used.add(argument);
            evidence.add("assign:" + field.getSimpleName() + "<-" + op.getParameters().indexOf(argument));
        }
        require(used.size() == op.getParameters().size(), "Unused delegate argument");
        constructors++;
    }

    private void callback(MethodTree method, ExecutableElement op, boolean api) {
        var name = op.getSimpleName().toString();
        var annotations = method.getModifiers().getAnnotations();
        require(methods.add(name) && method.getDefaultValue() == null && method.getReceiverParameter() == null &&
            method.getThrows().isEmpty() && !op.isVarArgs() && op.getTypeParameters().isEmpty() &&
            (api ? op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) &&
                method.getBody() == null && annotations.isEmpty() :
                op.getModifiers().equals(Set.of(Modifier.PUBLIC)) && method.getBody() != null && annotations.size() == 1 &&
                unit.element(annotations.get(0).getAnnotationType()).equals(unit.binary("java.lang.Override"))),
            "Only unique abstract callbacks or direct overridden delegates may carry an opaque tag");
        var params = new ArrayList<String>();
        for (var p : method.getParameters()) {
            var node = p.getType();
            require(node instanceof IdentifierTree && p.getModifiers().getAnnotations().isEmpty(),
                "Expected an unqualified callback parameter");
            var role = unit.element(node);
            params.add(project(unit.element(p).asType()));
            if (names.containsKey(role)) {
                var type = (TypeElement) role;
                nativeUsed.add(type);
                var next = names.get(type);
                if (legacy) edits.add(unit.span(node, type.getSimpleName().toString(),
                    next.substring(next.lastIndexOf('.') + 1)));
            }
        }
        String result = project(op.getReturnType());
        boolean relay = result.equals("void") && params.equals(List.of(COMPOUND));
        require(relay || api && (
            result.equals("boolean") && params.equals(List.of(BASE)) ||
            result.equals("$value") && params.equals(List.of(COMPOUND, TEXT)) ||
            result.equals("void") && params.equals(List.of("$value", COMPOUND, TEXT))),
            "Unsupported callback role ordering or tag escape");
        evidence.add("callback:" + name + params + "->" + result);
        if (!api) delegate(method, op);
    }

    private void delegate(MethodTree method, ExecutableElement op) {
        var body = method.getBody().getStatements();
        require(body.size() == 1 && body.get(0) instanceof ExpressionStatementTree,
            "A callback must consist of one delegation");
        var expr = ((ExpressionStatementTree) body.get(0)).getExpression();
        boolean read = expr instanceof AssignmentTree;
        if (read) {
            var assign = (AssignmentTree) expr;
            require(assign.getVariable() instanceof IdentifierTree &&
                "$value".equals(fields.get(unit.element(assign.getVariable()))),
                "Only the caller-owned value may be overwritten");
            expr = assign.getExpression();
        }
        var channel = read ? "read" : "write";
        require(channels.add(channel) && expr instanceof MethodInvocationTree, "Expected a single direct invocation");
        var call = (MethodInvocationTree) expr;
        require(call.getMethodSelect() instanceof MemberSelectTree && call.getTypeArguments().isEmpty(),
            "A bound callback is required");
        var select = (MemberSelectTree) call.getMethodSelect();
        var receiver = select.getExpression();
        var field = unit.element(receiver);
        var methodOwner = (ExecutableElement) unit.element(select);
        require(receiver instanceof IdentifierTree && fields.containsKey(field) &&
            methodOwner.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) &&
            local(methodOwner.getEnclosingElement()) &&
            ((DeclaredType) field.asType()).asElement().equals(methodOwner.getEnclosingElement()),
            "Delegate call must bind the exact project-declared codec interface");
        var arguments = call.getArguments();
        var parameter = op.getParameters().get(0);
        require(arguments.size() == (read ? 2 : 3) && arguments.stream().allMatch(a -> a instanceof IdentifierTree) &&
            parameter.equals(unit.element(arguments.get(read ? 0 : 1))) &&
            TEXT.equals(fields.get(unit.element(arguments.get(arguments.size() - 1)))) &&
            (read || "$value".equals(fields.get(unit.element(arguments.get(0))))),
            "Delegate argument order, name or tag identity changed");
        var selected = (ExecutableType) unit.task().getTypes().asMemberOf((DeclaredType) field.asType(), methodOwner);
        var descriptor = selected.getParameterTypes().stream().map(this::project).toList();
        require(descriptor.equals(read ? List.of(COMPOUND, TEXT) : List.of("$value", COMPOUND, TEXT)) &&
            project(selected.getReturnType()).equals(read ? "$value" : "void"), "Unexpected delegate descriptor");
        evidence.add(channel + ":" + field.getSimpleName() + "." + methodOwner.getSimpleName() + descriptor);
    }
}
