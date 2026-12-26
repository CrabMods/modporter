package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.type.TypeParameter;
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit;
import java.nio.file.Path;
import java.util.*;

/**
 * Inverse of the sendToServer owner move, NOT a generic rename of network calls.
 * .230 checks Dist.CLIENT before looking up the listener; .126 checks payload
 * nullability after that lookup. Both then send one ServerboundCustomPayloadPacket
 * through the listener. .230 checkPacket may read type().id() more than once.
 * Bind only stock client callbacks, one freshly constructed non-null object and
 * a side-effect-free constant type. Preserve evaluation, guards and cancellation.
 */
final class NeoBackportClientPayload {
    static final String SOURCE = "net.neoforged.neoforge.client.network.ClientPacketDistributor";
    static final String TARGET = "net.neoforged.neoforge.network.PacketDistributor";
    static final String SECTION = "backport-client-payload";
    static final String POLICY = "Use native 1.21.1 PacketDistributor for one new payload in a physical-client " +
        "callback. Keep listener lookup, normal channel checks and rejection; do not register or drop packets. " +
        "Requires stock FML/Minecraft callbacks and source bindings; external dispatch, channel registration, " +
        "handshake and wire compatibility are not established by this owner move.";
    private static final String CUSTOM = "net.minecraft.network.protocol.common.custom.CustomPacketPayload";
    private static final String SCREEN = "net.minecraft.client.gui.screens.Screen";
    private static final String BUTTON = "net.minecraft.client.gui.components.Button";
    private static final String BUS = "net.neoforged.bus.api.";
    private static final String FML = "net.neoforged.fml.";
    private static final String NEO = "net.neoforged.neoforge.";
    private static final String SEND = "sendToServer";

    private static boolean on(MethodCallExpr call, String scope, String name) {
        return call.getNameAsString().equals(name) && call.getScope().map(Object::toString).orElse("").equals(scope);
    }

    static boolean candidate(CompilationUnit unit) {
        boolean imported = unit.getImports().stream().anyMatch(i ->
            !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(SOURCE));
        return unit.findAll(MethodCallExpr.class).stream().anyMatch(c ->
            on(c, SOURCE, SEND) || (imported && on(c, "ClientPacketDistributor", SEND)));
    }

    private final Graph graph;
    private final Map<Path, CompilationUnit> sources;

    NeoBackportClientPayload(Path root, Map<Path, CompilationUnit> units) {
        // Reuse the bounded Java ownership census; never grant scope for unknown source sets.
        NeoBackportModelLight.requireModelSources(root, units);
        sources = units;
        graph = new Graph(units.values());
    }

    List<Edit> edits(Path file, String text, List<Integer> starts) {
        return edits(file, text, starts, false);
    }

    List<Edit> edits(Path file, String text, List<Integer> starts, boolean resolved) {
        CompilationUnit unit = sources.get(file);
        require(unit != null && unit.getTokenRange().orElseThrow().toString().equals(text), "primary source changed");
        var directImport = unit.getImports().stream()
            .filter(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(SOURCE))
            .findFirst().orElse(null);
        boolean hasTargetImport = unit.getImports().stream()
            .anyMatch(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(TARGET));
        var calls = unit.findAll(MethodCallExpr.class).stream()
            .filter(c -> on(c, SOURCE, SEND) || (directImport != null && on(c, "ClientPacketDistributor", SEND)))
            .toList();
        if (resolved) {
            boolean collision = unit.getImports().stream().anyMatch(i ->
                !i.isStatic() && !i.isAsterisk() && i.getName().getIdentifier().equals("PacketDistributor") &&
                !i.getNameAsString().equals(TARGET));
            boolean shadowed = unit.findAll(TypeDeclaration.class).stream()
                    .anyMatch(t -> Set.of("ClientPacketDistributor", "PacketDistributor").contains(t.getNameAsString())) ||
                unit.findAll(VariableDeclarator.class).stream()
                    .anyMatch(v -> Set.of("ClientPacketDistributor", "PacketDistributor").contains(v.getNameAsString())) ||
                unit.findAll(Parameter.class).stream()
                    .anyMatch(p -> Set.of("ClientPacketDistributor", "PacketDistributor").contains(p.getNameAsString()));
            long simpleCount = unit.findAll(SimpleName.class).stream()
                .filter(n -> n.asString().equals("ClientPacketDistributor")).count();
            long expectedSimpleCount = calls.size();
            var resolvedEdits = new ArrayList<Edit>();
            boolean ok = !collision && !shadowed && !calls.isEmpty() && simpleCount == expectedSimpleCount;
            if (ok && directImport != null) {
                if (hasTargetImport) {
                    var begin = directImport.getBegin().orElseThrow();
                    var end = directImport.getEnd().orElseThrow();
                    int start = starts.get(begin.line - 1) + begin.column - 1;
                    int finish = starts.get(end.line - 1) + end.column;
                    if (finish < text.length() && text.charAt(finish) == '\r') finish++;
                    if (finish < text.length() && text.charAt(finish) == '\n') finish++;
                    resolvedEdits.add(new Edit(start, text.substring(start, finish), ""));
                } else {
                    var nameNode = directImport.getName();
                    var begin = nameNode.getBegin().orElseThrow();
                    var end = nameNode.getEnd().orElseThrow();
                    int start = starts.get(begin.line - 1) + begin.column - 1;
                    if (starts.get(end.line - 1) + end.column == start + SOURCE.length() && text.startsWith(SOURCE, start)) {
                        resolvedEdits.add(new Edit(start, SOURCE, TARGET));
                    } else {
                        ok = false;
                    }
                }
            }
            for (var call : calls) {
                if (!ok) break;
                try {
                    var sym = call.resolve();
                    if (!SOURCE.equals(sym.declaringType().getQualifiedName()) || !SEND.equals(sym.getName()) ||
                        sym.getNumberOfParams() < 1 || call.getArguments().isEmpty()) {
                        ok = false;
                        break;
                    }
                    for (int i = 0; i < call.getArguments().size(); i++) {
                        var argType = call.getArgument(i).calculateResolvedType();
                        if (!isCustomPayload(argType, sources)) {
                            ok = false;
                            break;
                        }
                    }
                    if (!ok) break;
                    var scope = call.getScope().orElseThrow();
                    var scopeStr = scope.toString();
                    var replacement = SOURCE.equals(scopeStr) ? TARGET : "PacketDistributor";
                    var begin = scope.getBegin().orElseThrow();
                    var end = scope.getEnd().orElseThrow();
                    int start = starts.get(begin.line-1) + begin.column-1;
                    require(starts.get(end.line-1) + end.column == start + scopeStr.length() && text.startsWith(scopeStr, start),
                        "owner trivia or token drift");
                    resolvedEdits.add(new Edit(start, scopeStr, replacement));
                } catch (RuntimeException ex) {
                    ok = false;
                    break;
                }
            }
            if (ok) return resolvedEdits;
        }
        var owner = top(unit);
        graph.unique(owner);
        clean(unit, Set.of("net", "Screen", "Button", "InputEvent", "PlayerInteractEvent", "SubscribeEvent", "Override"));
        require(owner.getImplementedTypes().isEmpty() && owner.getAnnotations().isEmpty(),
            "unbound interfaces or extra callback registrations");
        require(unit.getImports().stream().noneMatch(i -> i.getNameAsString().equals(SOURCE)) &&
            unit.findAll(SimpleName.class).stream().filter(n -> n.asString().equals("ClientPacketDistributor")).count()
            == calls.size(), "partial distributor ownership");
        var edits = new ArrayList<Edit>();
        for (var call : calls) {
            require(call.getParentNode().orElseThrow() instanceof ExpressionStmt &&
                call.getArguments().size() == 1 && call.getTypeArguments().isEmpty(), "expected one direct payload");
            MethodDeclaration method = direct(call, owner);
            if (owner.getExtendedTypes().isEmpty()) graph.event(owner, unit, method);
            else graph.button(owner, unit, method);
            graph.payload(unit, fresh(call));
            var scope = call.getScope().orElseThrow();
            var begin = scope.getBegin().orElseThrow();
            var end = scope.getEnd().orElseThrow();
            int start = starts.get(begin.line-1) + begin.column-1;
            require(starts.get(end.line-1) + end.column == start + SOURCE.length() && text.startsWith(SOURCE, start),
                "owner trivia or token drift");
            edits.add(new Edit(start, SOURCE, TARGET));
        }
        return edits;
    }

    private static boolean isCustomPayload(
            com.github.javaparser.resolution.types.ResolvedType type,
            Map<Path, CompilationUnit> units) {
        if (!type.isReferenceType()) return false;
        var ref = type.asReferenceType();
        String qn = ref.getQualifiedName();
        if (CUSTOM.equals(qn)) return true;
        try {
            if (ref.getAllAncestors().stream().anyMatch(a -> CUSTOM.equals(a.getQualifiedName()))) return true;
        } catch (RuntimeException ignored) {
            // JavaParser can throw on Java record/generic ancestors; check source AST below.
        }
        for (var u : units.values()) {
            String pkg = u.getPackageDeclaration().map(p -> p.getNameAsString() + ".").orElse("");
            for (var t : u.findAll(TypeDeclaration.class)) {
                String tName = pkg + t.getNameAsString();
                if (!tName.equals(qn)) continue;
                boolean hasImport = u.getImports().stream().anyMatch(i ->
                    !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(CUSTOM));
                List<com.github.javaparser.ast.type.ClassOrInterfaceType> impls = List.of();
                if (t instanceof RecordDeclaration rd) impls = rd.getImplementedTypes();
                else if (t instanceof ClassOrInterfaceDeclaration cd) impls = cd.getImplementedTypes();
                for (var impl : impls) {
                    String s = impl.getNameWithScope();
                    if (s.equals(CUSTOM) || (hasImport && s.equals("CustomPacketPayload"))) return true;
                }
            }
        }
        return false;
    }

    private static ObjectCreationExpr fresh(MethodCallExpr call) {
        Expression arg = call.getArgument(0);
        if (arg.isNameExpr()) {
            var statement = call.getParentNode().orElseThrow();
            require(statement.getParentNode().orElseThrow() instanceof BlockStmt, "payload scope");
            var siblings = ((BlockStmt)statement.getParentNode().orElseThrow()).getStatements();
            int i = 0;
            while (i < siblings.size() && siblings.get(i) != statement) i++;
            require(i > 0 && i < siblings.size() && siblings.get(i-1).isExpressionStmt() &&
                siblings.get(i-1).asExpressionStmt().getExpression().isVariableDeclarationExpr(), "payload not adjacent");
            var declaration = siblings.get(i-1).asExpressionStmt().getExpression().asVariableDeclarationExpr();
            var local = one(declaration.getVariables(), "payload local");
            require(local.getNameAsString().equals(arg.asNameExpr().getNameAsString()) &&
                local.getInitializer().filter(Expression::isObjectCreationExpr).isPresent() &&
                local.getType().asString().equals(local.getInitializer().get().asObjectCreationExpr().getType().asString()),
                "payload local has no exact constructor");
            arg = local.getInitializer().get();
        }
        require(arg.isObjectCreationExpr(), "nullable, shared or indirect payload");
        var ctor = arg.asObjectCreationExpr();
        require(ctor.getScope().isEmpty() && ctor.getAnonymousClassBody().isEmpty() &&
            ctor.getTypeArguments().isEmpty() && ctor.getType().getTypeArguments().isEmpty() &&
            ctor.getType().getScope().isEmpty(), "derived or qualified payload");
        return ctor;
    }

    private static MethodDeclaration direct(Node site, ClassOrInterfaceDeclaration owner) {
        Node n = site;
        while (!(n instanceof MethodDeclaration)) {
            require(!(n instanceof LambdaExpr || n instanceof TypeDeclaration<?> || n instanceof ObjectCreationExpr),
                "deferred or nested invocation");
            n = n.getParentNode().orElseThrow();
        }
        var method = (MethodDeclaration)n;
        require(method.getParentNode().orElseThrow() == owner && !method.isStatic() && method.getType().isVoidType() &&
            owner.getMethodsByName(method.getNameAsString()).size() == 1, "ambiguous client callback");
        return method;
    }

    private static ClassOrInterfaceDeclaration top(CompilationUnit unit) {
        var d = one(unit.getTypes(), "ambiguous top level");
        require(d.isClassOrInterfaceDeclaration() && !d.asClassOrInterfaceDeclaration().isInterface() &&
            d.isPublic() && !d.asClassOrInterfaceDeclaration().isAbstract() &&
            d.asClassOrInterfaceDeclaration().getTypeParameters().isEmpty(), "unbound top-level owner");
        return d.asClassOrInterfaceDeclaration();
    }

    private static void clean(CompilationUnit unit, Set<String> reserved) {
        require(unit.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() ||
            Set.of("net", "Override").contains(i.getName().getIdentifier())) &&
            unit.findAll(TypeDeclaration.class).stream().noneMatch(t -> reserved.contains(t.getNameAsString())) &&
            unit.findAll(TypeParameter.class).stream().noneMatch(t -> reserved.contains(t.getNameAsString())) &&
            unit.findAll(VariableDeclarator.class).stream().noneMatch(v -> reserved.contains(v.getNameAsString())) &&
            unit.findAll(Parameter.class).stream().noneMatch(v -> reserved.contains(v.getNameAsString())) &&
            unit.findAll(TypePatternExpr.class).stream().noneMatch(v -> reserved.contains(v.getNameAsString())),
            "shadowed names or indirect imports");
    }

    private static String imported(CompilationUnit u, String simple) {
        return one(u.getImports().stream().filter(i -> !i.isAsterisk() && !i.isStatic() &&
            i.getName().getIdentifier().equals(simple)).toList(), "unbound import: "+simple).getNameAsString();
    }

    private static void nativeType(CompilationUnit u, String name) {
        require(imported(u, name.substring(name.lastIndexOf('.')+1)).equals(name), "unbound native type: "+name);
    }

    private static <T> T one(Collection<T> items, String why) {
        require(items.size() == 1, why);
        return items.iterator().next();
    }

    private static void require(boolean ok, String why) {
        if (!ok) throw new IllegalArgumentException("Client payload: "+why);
    }

    private static final class Graph {
        final List<MethodCallExpr> calls = new ArrayList<>();
        final List<MethodReferenceExpr> references = new ArrayList<>();
        final List<ObjectCreationExpr> creates = new ArrayList<>();
        final List<ClassOrInterfaceDeclaration> classes = new ArrayList<>();
        final Map<String, List<Node>> declarations = new HashMap<>();

        Graph(Collection<CompilationUnit> units) {
            for (var u : units) {
                var pkg = u.getPackageDeclaration().orElseThrow().getNameAsString();
                require(!pkg.equals("net") && !pkg.startsWith("net.neoforged.") && !pkg.startsWith("net.minecraft.") &&
                    !u.getTokenRange().orElseThrow().toString().contains("\\u"), "SDK namespace or escaped source");
                require(!pkg.equals("net.neoforged") && !pkg.equals("net.minecraft") && !pkg.startsWith("java."),
                    "platform package shadow");
                calls.addAll(u.findAll(MethodCallExpr.class));
                references.addAll(u.findAll(MethodReferenceExpr.class));
                creates.addAll(u.findAll(ObjectCreationExpr.class));
                classes.addAll(u.findAll(ClassOrInterfaceDeclaration.class));
                for (var d : u.findAll(TypeDeclaration.class)) {
                    require(!Set.of("net", "Override").contains(d.getNameAsString()), "package or annotation shadow");
                    declarations.computeIfAbsent(d.getNameAsString(), k -> new ArrayList<>()).add(d);
                }
            }
        }

        void unique(ClassOrInterfaceDeclaration owner) {
            String name = owner.getNameAsString();
            require(declarations.getOrDefault(name, List.of()).size() == 1 &&
                references.stream().noneMatch(r -> r.getIdentifier().equals("new") &&
                    (r.getScope().toString().equals(name) || r.getScope().toString().endsWith("."+name))) &&
                creates.stream().noneMatch(c -> c.getType().getNameAsString().equals(name) && c.getAnonymousClassBody().isPresent()) &&
                classes.stream().noneMatch(c -> c.getExtendedTypes().stream().anyMatch(t -> t.getNameAsString().equals(name))),
                "shadowed or extended callback owner");
        }

        void notReflective(String name) {
            for (var c : calls) {
                switch (c.getNameAsString()) {
                    case "getDeclaredMethod", "getMethod" -> require(!c.getArguments().isEmpty() &&
                        c.getArgument(0).isStringLiteralExpr() &&
                        !c.getArgument(0).asStringLiteralExpr().asString().equals(name), "reflective callback lookup");
                    case "getDeclaredMethods", "getMethods", "findVirtual", "findSpecial", "findStatic", "unreflect" ->
                        throw new IllegalArgumentException("Client payload: unchecked callback lookup");
                }
            }
        }

        // Screen.init() is protected: even a peer that never constructs the screen
        // can take it as a parameter. Public init/resize can also reach it through a
        // base-typed alias. Inspect ALL callers and references, not only the two
        // files that define/open the screen. Unknown dispatch never counts as stock.
        void lifecycle(ClassOrInterfaceDeclaration screen) {
            var routes = Set.of("init", "resize", "rebuildWidgets", "repositionElements",
                "onPress", "onClick", "mouseClicked", "keyPressed");
            for (var entry : routes) notReflective(entry);
            require(references.stream().noneMatch(r -> routes.contains(r.getIdentifier())),
                "external screen or button reference");
            for (var c : calls) {
                if (!routes.contains(c.getNameAsString())) continue;
                if (c.getNameAsString().equals("keyPressed") && c.getScope().filter(Expression::isSuperExpr).isPresent()) {
                    Node ancestor = c.getParentNode().orElseThrow();
                    while (!(ancestor instanceof MethodDeclaration)) {
                        require(!(ancestor instanceof LambdaExpr || ancestor instanceof TypeDeclaration<?> ||
                            ancestor instanceof ObjectCreationExpr), "deferred key dispatch");
                        ancestor = ancestor.getParentNode().orElseThrow();
                    }
                    var m = (MethodDeclaration)ancestor;
                    require(m.getParentNode().orElseThrow()==screen && m.getNameAsString().equals("keyPressed") &&
                        m.getAnnotations().stream().anyMatch(a -> a.getNameAsString().equals("Override")) &&
                        m.getParameters().size()==1 && c.getArguments().size()==1 &&
                        c.getArgument(0).isNameExpr() &&
                        c.getArgument(0).asNameExpr().getNameAsString().equals(m.getParameter(0).getNameAsString()) &&
                        m.getParameter(0).getType().asString().equals("net.minecraft.client.input.KeyEvent"),
                        "external key dispatch");
                    continue;
                }
                if (c.getNameAsString().equals("init") && unrelatedStaticInit(c)) continue;
                throw new IllegalArgumentException("Client payload: project invokes screen or button lifecycle: "+
                    c.getNameAsString());
            }
        }

        // A separate class's static no-arg init() is not a virtual Screen call.
        // Resolve it by declaration and binding, never a receiver spelling alone.
        private boolean unrelatedStaticInit(MethodCallExpr c) {
            if (!c.getArguments().isEmpty() || !c.getScope().filter(Expression::isNameExpr).isPresent() ||
                c.getTypeArguments().isPresent()) return false;
            String name = c.getScope().get().asNameExpr().getNameAsString();
            var targets = declarations.getOrDefault(name, List.of());
            if (targets.size()!=1 || !(targets.get(0) instanceof ClassOrInterfaceDeclaration type) ||
                !type.isTopLevelType() || type.isInterface() || !type.getExtendedTypes().isEmpty() ||
                !type.getImplementedTypes().isEmpty() || !type.getTypeParameters().isEmpty()) return false;
            var methods = type.getMethodsByName("init");
            if (methods.size()!=1 || !methods.get(0).isStatic() || !methods.get(0).getParameters().isEmpty()) return false;
            var u = c.findCompilationUnit().orElseThrow();
            var holder = top(u);
            if (holder==type || !holder.getExtendedTypes().isEmpty() || !holder.getImplementedTypes().isEmpty() ||
                u.findAll(TypeDeclaration.class).size()!=1 || u.findAll(ObjectCreationExpr.class).stream()
                    .anyMatch(n -> n.getAnonymousClassBody().isPresent())) return false;
            clean(u, Set.of(name));
            return type.findCompilationUnit().orElseThrow().getPackageDeclaration().orElseThrow().getNameAsString()
                .equals(u.getPackageDeclaration().orElseThrow().getNameAsString()) &&
                u.getImports().stream().noneMatch(i -> i.getName().getIdentifier().equals(name));
        }

        private void installed(MethodCallExpr builder, ClassOrInterfaceDeclaration owner) {
            MethodCallExpr cursor = builder;
            while (cursor.getParentNode().orElseThrow() instanceof MethodCallExpr step) {
                require(step.getScope().orElseThrow()==cursor && step.getTypeArguments().isEmpty() &&
                    Set.of("pos", "size", "tooltip", "build").contains(step.getNameAsString()),
                    "unknown button builder consumer");
                cursor = step;
                if (step.getNameAsString().equals("build")) break;
            }
            require(cursor.getNameAsString().equals("build") && cursor.getArguments().isEmpty() &&
                cursor.getParentNode().orElseThrow() instanceof VariableDeclarator, "button not locally built");
            var local = (VariableDeclarator)cursor.getParentNode().orElseThrow();
            require(local.getType().asString().equals("Button") && local.getParentNode().orElseThrow()
                instanceof VariableDeclarationExpr, "button not locally owned");
            var expr = (VariableDeclarationExpr)local.getParentNode().get();
            require(expr.getVariables().size()==1 && expr.getParentNode().orElseThrow() instanceof ExpressionStmt &&
                expr.getParentNode().get().getParentNode().orElseThrow() instanceof BlockStmt, "ambiguous widget local");
            var block = (BlockStmt)expr.getParentNode().get().getParentNode().get();
            require(block.getParentNode().orElseThrow()==direct(builder,owner) && block.getStatements().size()>=2 &&
                block.getStatement(0)==expr.getParentNode().get() && owner.getMethodsByName("addRenderableWidget").isEmpty(),
                "unsupported widget setup");
            var last = block.getStatement(block.getStatements().size()-1);
            require(last.isExpressionStmt() && last.asExpressionStmt().getExpression().isMethodCallExpr(), "missing native attachment");
            var attach = last.asExpressionStmt().getExpression().asMethodCallExpr();
            require(attach.getScope().isEmpty() && attach.getNameAsString().equals("addRenderableWidget") &&
                attach.getArguments().size()==1 && attach.getArgument(0).isNameExpr() &&
                attach.getArgument(0).asNameExpr().getNameAsString().equals(local.getNameAsString()),
                "unknown widget consumer");
            for (var n : block.findAll(NameExpr.class)) {
                if (!n.getNameAsString().equals(local.getNameAsString()) || n==attach.getArgument(0)) continue;
                require(n.getParentNode().orElseThrow() instanceof FieldAccessExpr f && f.getNameAsString().equals("active")
                    && f.getParentNode().orElseThrow() instanceof AssignExpr a && a.getTarget()==f &&
                    a.getOperator()==AssignExpr.Operator.ASSIGN && a.getParentNode().orElseThrow() instanceof ExpressionStmt &&
                    a.getParentNode().get().getParentNode().orElseThrow()==block, "button escapes before attachment");
            }
        }

        void isolated(String name) {
            require(references.stream().noneMatch(r -> r.getIdentifier().equals(name)) &&
                calls.stream().noneMatch(c -> c.getNameAsString().equals(name)), "callback referenced by project code");
            notReflective(name);
        }

        private void subscription(CompilationUnit u, MethodDeclaration m, String event, boolean opensScreen) {
            nativeType(u, BUS+"SubscribeEvent");
            require(m.isPublic() && m.getAnnotations().size()==1 && m.getAnnotation(0).getNameAsString().equals("SubscribeEvent")
                && m.getParameters().size()==1 && !m.getParameter(0).isVarArgs() &&
                m.getParameter(0).getType().asString().equals(event), "unsupported subscription");
            nativeType(u, switch (event) {
                case "InputEvent.Key", "InputEvent.MouseScrollingEvent" -> NEO+"client.event.InputEvent";
                case "PlayerInteractEvent.LeftClickEmpty" -> NEO+"event.entity.player.PlayerInteractEvent";
                case "PlayerInteractEvent.RightClickItem" -> {
                    require(opensScreen, "two-sided event cannot send directly");
                    var guard = m.getBody().orElseThrow().getStatement(0);
                    String side = m.getParameter(0).getNameAsString()+".getSide()";
                    require(guard.isIfStmt() && guard.asIfStmt().getElseStmt().isEmpty() &&
                        guard.asIfStmt().getThenStmt().isReturnStmt() &&
                        guard.asIfStmt().getThenStmt().asReturnStmt().getExpression().isEmpty() &&
                        guard.asIfStmt().getCondition().isMethodCallExpr() &&
                        on(guard.asIfStmt().getCondition().asMethodCallExpr(), side, "isServer") &&
                        guard.asIfStmt().getCondition().asMethodCallExpr().getArguments().isEmpty(),
                        "missing immediate logical-server return");
                    yield NEO+"event.entity.player.PlayerInteractEvent";
                }
                default -> throw new IllegalArgumentException("Client payload: not a client-only event");
            });
            isolated(m.getNameAsString());
        }

        void event(ClassOrInterfaceDeclaration owner, CompilationUnit u, MethodDeclaration m) {
            event(owner, u, m, false);
        }

        private void event(ClassOrInterfaceDeclaration owner, CompilationUnit u, MethodDeclaration m, boolean opensScreen) {
            require(owner.getAnnotations().isEmpty() && owner.getImplementedTypes().isEmpty() && owner.getExtendedTypes().isEmpty(),
                "unbound callback class");
            subscription(u, m, one(m.getParameters(), "event signature").getType().asString(), opensScreen);

            // The instance comes from the mod's FML client setup, not a common-bus side guess.
            String name = owner.getNameAsString();
            var instance = one(creates.stream().filter(c -> c.getType().getNameAsString().equals(name)).toList(),
                "ambiguous listener constructor");
            require(instance.getScope().isEmpty() && instance.getAnonymousClassBody().isEmpty() &&
                instance.getType().asString().equals(name) && instance.getParentNode().orElseThrow() instanceof MethodCallExpr,
                "unknown registration");
            var reg = (MethodCallExpr) instance.getParentNode().orElseThrow();
            var host = reg.findCompilationUnit().orElseThrow();
            var mod = top(host);
            unique(mod);
            require(creates.stream().noneMatch(c -> c.getType().getNameAsString().equals(mod.getNameAsString())),
                "mod entrypoint also constructed outside FML");
            clean(host, Set.of("net", "Mod", "FMLClientSetupEvent", "IEventBus", "NeoForge", name));
            nativeType(host, owner.getFullyQualifiedName().orElseThrow());
            nativeType(host, FML+"common.Mod");
            nativeType(host, FML+"event.lifecycle.FMLClientSetupEvent");
            nativeType(host, NEO+"common.NeoForge");
            nativeType(host, BUS+"IEventBus");
            require(mod.getAnnotations().size()==1 && mod.getAnnotation(0).getNameAsString().equals("Mod") && mod.getExtendedTypes().isEmpty() &&
                mod.getImplementedTypes().isEmpty() && on(reg, "NeoForge.EVENT_BUS", "register") &&
                reg.getArguments().size()==1 && reg.getParentNode().orElseThrow() instanceof ExpressionStmt,
                "unknown event bus");
            var setup = direct(reg, mod);
            notReflective(setup.getNameAsString());
            require(setup.isPrivate() && setup.getParameters().size()==1 && !setup.getParameter(0).isVarArgs() &&
                setup.getParameter(0).getType().asString().equals("FMLClientSetupEvent") &&
                setup.getAnnotations().isEmpty() && calls.stream().noneMatch(c -> c.getNameAsString().equals(setup.getNameAsString())),
                "non-client listener registration");
            var hook = one(references.stream().filter(r -> r.getIdentifier().equals(setup.getNameAsString())).toList(),
                "ambiguous client setup");
            require(hook.getScope().toString().equals("this") && hook.getParentNode().orElseThrow() instanceof MethodCallExpr,
                "unknown client method reference");
            var add = (MethodCallExpr) hook.getParentNode().orElseThrow();
            var ctor = one(mod.getConstructors(), "ambiguous mod construction");
            var bus = one(ctor.getParameters().stream().filter(p -> p.getType().asString().equals("IEventBus")).toList(),
                "unknown FML bus");
            require(ctor.isPublic() && !bus.isVarArgs() && on(add, bus.getNameAsString(), "addListener") &&
                add.getArguments().size()==1 && add.getParentNode().orElseThrow() instanceof ExpressionStmt &&
                add.getParentNode().get().getParentNode().orElseThrow()==ctor.getBody() &&
                ctor.findAll(AssignExpr.class).stream().noneMatch(a -> a.getTarget().toString().equals(bus.getNameAsString())),
                "unsupported FML setup dispatch");
        }

        private void openedByClient(ClassOrInterfaceDeclaration screen, CompilationUnit unit) {
            String name = screen.getNameAsString();
            var made = one(creates.stream().filter(c -> c.getType().getNameAsString().equals(name)).toList(),
                "ambiguous screen construction");
            require(made.getScope().isEmpty() && made.getAnonymousClassBody().isEmpty() &&
                made.getType().asString().equals(name) && made.getParentNode().orElseThrow() instanceof MethodCallExpr,
                "unknown screen owner");
            var open = (MethodCallExpr)made.getParentNode().orElseThrow();
            require(on(open, "Minecraft.getInstance()", "setScreen") && open.getArguments().size()==1 &&
                open.getParentNode().orElseThrow() instanceof ExpressionStmt, "not native Minecraft.setScreen");
            var u = open.findCompilationUnit().orElseThrow();
            var host = top(u);
            unique(host);
            clean(u, Set.of("net", "Minecraft", "InputEvent", "PlayerInteractEvent", "SubscribeEvent", "Override", name));
            nativeType(u, "net.minecraft.client.Minecraft");
            String fq = screen.getFullyQualifiedName().orElseThrow();
            if (!u.getPackageDeclaration().equals(unit.getPackageDeclaration()))
                nativeType(u, fq);
            else require(u.getImports().stream().noneMatch(i -> i.getName().getIdentifier().equals(name) &&
                !i.getNameAsString().equals(fq)), "foreign screen shadow");
            var m = direct(open, host);
            require(open.getParentNode().get().getParentNode().orElseThrow()==m.getBody().orElseThrow(),
                "not a direct client event");
            event(host, u, m, true);
            lifecycle(screen);
        }

        void button(ClassOrInterfaceDeclaration owner, CompilationUnit unit, MethodDeclaration m) {
            openedByClient(owner, unit);
            nativeType(unit, SCREEN);
            nativeType(unit, BUTTON);
            require(one(owner.getExtendedTypes(), "ambiguous screen").asString().equals("Screen") &&
                m.isPrivate() && m.getAnnotations().isEmpty() && !m.getParameters().isEmpty() &&
                m.getParameter(0).getType().asString().equals("Button") && !m.getParameter(0).isVarArgs(),
                "not a private native Screen button handler");
            String name = m.getNameAsString();
            notReflective(name);
            require(references.stream().noneMatch(r -> r.getIdentifier().equals(name)), "button handler reference");
            var call = one(calls.stream().filter(c -> c.getNameAsString().equals(name)).toList(), "button caller");
            var parent = call.getParentNode().orElseThrow();
            require(call.getScope().isEmpty() && call.getArguments().size()==m.getParameters().size() &&
                parent instanceof ExpressionStmt && parent.getParentNode().orElseThrow() instanceof LambdaExpr,
                "button handler escape");
            var lambda = (LambdaExpr)parent.getParentNode().orElseThrow();
            var param = one(lambda.getParameters(), "button lambda signature");
            require(call.getArgument(0).isNameExpr() && param.getNameAsString().equals(call.getArgument(0).toString()) &&
                lambda.getParentNode().orElseThrow() instanceof MethodCallExpr, "unknown click argument");
            var builder = (MethodCallExpr)lambda.getParentNode().orElseThrow();
            require(on(builder, "Button", "builder") && builder.getArguments().size()==2 &&
                builder.getArgument(1)==lambda, "not a native button callback");
            installed(builder, owner);
            var init = direct(builder, owner);
            if (init.isPrivate()) {
                String setup = init.getNameAsString();
                notReflective(setup);
                require(references.stream().noneMatch(r -> r.getIdentifier().equals(setup)), "screen builder reference");
                var callers = calls.stream().filter(c -> c.getNameAsString().equals(setup)).toList();
                require(!callers.isEmpty(), "unbound screen setup");
                init = direct(callers.get(0), owner);
                for (var c : callers)
                    require(c.getScope().isEmpty() && direct(c, owner)==init, "screen builder called outside init");
            }
            require(init.getNameAsString().equals("init") && init.getParameters().isEmpty() && init.isProtected() &&
                init.getAnnotations().size()==1 && init.getAnnotation(0).getNameAsString().equals("Override"), "not native Screen.init");
        }

        void payload(CompilationUnit unit, ObjectCreationExpr ctor) {
            String name = ctor.getType().getNameAsString();
            String fq = imported(unit, name);
            clean(unit, Set.of(name));
            Node decl = one(declarations.getOrDefault(name, List.of()), "payload ownership");
            var u = decl.findCompilationUnit().orElseThrow();
            var type = top(u);
            require(type==decl && type.getFullyQualifiedName().orElseThrow().equals(fq) &&
                type.getExtendedTypes().isEmpty() && one(type.getImplementedTypes(), "payload interfaces")
                .asString().equals("CustomPacketPayload"), "non-native payload");
            nativeType(u, CUSTOM);
            clean(u, Set.of("net", "CustomPacketPayload", "Identifier", "ResourceLocation", "Override"));
            var getter = one(type.getMethodsByName("type"), "payload type overloads");
            require(getter.isPublic() && !getter.isStatic() && !getter.isSynchronized() && getter.getParameters().isEmpty() &&
                getter.getTypeParameters().isEmpty() && getter.getAnnotations().size()==1 &&
                getter.getAnnotation(0).getNameAsString().equals("Override") &&
                getter.getType().asString().equals("CustomPacketPayload.Type<? extends CustomPacketPayload>"),
                "unproven native payload getter");
            var ret = one(getter.getBody().orElseThrow().getStatements(), "nontrivial payload getter");
            require(ret.isReturnStmt() && ret.asReturnStmt().getExpression().filter(Expression::isNameExpr).isPresent(),
                "nonconstant payload getter");
            String field = ret.asReturnStmt().getExpression().get().asNameExpr().getNameAsString();
            var data = type.getFieldByName(field).orElseThrow();
            var v = one(data.getVariables(), "ambiguous payload type field");
            require(data.isStatic() && data.isFinal() && v.getType().asString().equals("CustomPacketPayload.Type<"+name+">") &&
                v.getInitializer().filter(Expression::isObjectCreationExpr).isPresent(), "mutable payload type");
            var create = v.getInitializer().get().asObjectCreationExpr();
            require(create.getType().getNameWithScope().equals("CustomPacketPayload.Type") &&
                create.getAnonymousClassBody().isEmpty() && create.getScope().isEmpty() &&
                create.getArguments().size()==1 && create.getArgument(0).isMethodCallExpr(), "indirect payload id");
            var id = create.getArgument(0).asMethodCallExpr();
            String idOwner = id.getScope().orElseThrow().toString();
            require(Set.of("Identifier","ResourceLocation").contains(idOwner) && id.getNameAsString().equals("fromNamespaceAndPath")
                && id.getArguments().size()==2 && id.getArguments().stream().allMatch(Expression::isStringLiteralExpr),
                "unbound payload id");
            nativeType(u, "net.minecraft.resources."+idOwner);
            String ns = id.getArgument(0).asStringLiteralExpr().asString();
            require(ns.matches("[a-z0-9_.-]+") && !Set.of("minecraft", "neoforge", "c").contains(ns) &&
                id.getArgument(1).asStringLiteralExpr().asString().matches("[a-z0-9_./-]+"),
                "not a custom channel literal");
        }
    }
}
