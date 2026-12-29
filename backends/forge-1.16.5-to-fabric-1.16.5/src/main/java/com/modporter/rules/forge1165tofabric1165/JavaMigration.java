package com.modporter.rules.forge1165tofabric1165;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Attribute both snapshots against their own locked classpaths. No processors or class output. */
final class JavaMigration {
    static final String API = "forge1165.fabric1165.entrypoint";
    static final String SCOPE = "forge1165.fabric1165.scope";
    static final String REGISTRY = "forge1165.fabric1165.registry";
    // Yarn 1.16.5+build.10 v2, intermediary class_304 (singular "option").
    static final String YARN_KEY = "net.minecraft.client.option.KeyBinding";
    static final String MOD = "net.minecraftforge.fml.common.Mod";
    static final String SUBSCRIBER = MOD + ".EventBusSubscriber";
    static final String SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent";
    static final Set<String> RULES = Set.of(API, SCOPE, REGISTRY, SubscriberPass.LIFECYCLE,
            SubscriberPass.TICK, SubscriberPass.INTERACTION, SubscriberPass.COMMAND,
            SubscriberPass.KEY, SubscriberPass.TOOLTIP);

    static final class Refusal extends RuntimeException {
        final String rule, path;
        final int line;

        Refusal(String rule, String path, int line, String message) {
            super(message);
            this.rule = rule;
            this.path = path;
            this.line = line;
        }
    }

    record SourceEdit(String path, int line, String rule, String before, String after) {}
    record Result(Map<String, String> sources, List<String> main, List<String> client,
                  List<String> matches, List<SourceEdit> edits, boolean provenClientOnly) {}

    private final String id;
    final boolean officialMappings;
    private boolean inertEntry;
    private final List<String> main = new ArrayList<>(), client = new ArrayList<>();
    final List<String> matches = new ArrayList<>();
    private final List<SourceEdit> edits = new ArrayList<>();
    final Set<String> events = new HashSet<>();
    // Elements live for one attribution only. A client tick may precede the declaring file.
    final Set<Element> registeredKeys = new HashSet<>();
    private final Map<Element, Refusal> keyReads = new LinkedHashMap<>();
    private String entry;

    private JavaMigration(String id, boolean officialMappings) {
        this.id = id;
        this.officialMappings = officialMappings;
    }

    static Result migrate(Map<String, String> sources, String id, List<Path> forge, List<Path> fabric,
                          boolean officialMappings)
            throws IOException {
        var migration = new JavaMigration(id, officialMappings);
        var output = migration.attribute(sources, forge, false);
        if (migration.entry == null) throw new Refusal(API, "src/main/java", 1, "Missing @Mod entrypoint");
        for (var read : migration.keyReads.entrySet()) {
            if (!migration.registeredKeys.contains(read.getKey())) throw read.getValue();
        }
        migration.main.sort(String::compareTo);
        migration.client.sort(String::compareTo);
        migration.main.add(0, migration.entry);
        migration.attribute(output, fabric, true);
        return new Result(output, migration.main, migration.client, migration.matches, migration.edits,
                migration.inertEntry && migration.main.size() == 1 && !migration.client.isEmpty());
    }

    private static final class Source extends SimpleJavaFileObject {
        final String text;

        Source(String path, String text) {
            super(URI.create("mem:///" + path), Kind.SOURCE);
            this.text = text;
        }

        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return text;
        }
    }

    private Map<String, String> attribute(Map<String, String> sources, List<Path> jars, boolean target)
            throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new Refusal(SCOPE, "src/main/java", 1, "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var output = new LinkedHashMap<String, String>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var inputs = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "8", "-proc:none", "-implicit:none"), null, inputs);
            var units = task.parse();
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    throw new Refusal(SCOPE, !(d.getSource() instanceof Source) ? "src/main/java" :
                            d.getSource().toUri().getPath().substring(1), (int) Math.max(1, d.getLineNumber()),
                            (target ? "Fabric target" : "Forge source") + " rejected: " + d.getCode());
                }
            }
            for (var tree : units) {
                String path = tree.getSourceFile().toUri().getPath().substring(1);
                var unit = new Unit(tree, Trees.instance(task), path, sources.get(path));
                unit.checkOwners(target, this);
                if (!target) {
                    convert(unit);
                    unit.verifyConsumed();
                    output.put(path, unit.render(0, unit.text.length()));
                    unit.edits.stream().sorted(Comparator.comparingInt(Unit.Edit::start)).forEach(edit ->
                            edits.add(new SourceEdit(path, (int) tree.getLineMap().getLineNumber(edit.start),
                                    edit.rule, unit.text.substring(edit.start, edit.end), edit.value)));
                }
            }
        }
        return output;
    }

    // Only a marker @Mod is safe to suppress on a server. Check the attributed
    // source before lowering registries and common setup into generated methods.
    private static boolean inertModEntry(Unit unit) {
        for (var member : unit.type.getMembers()) {
            if (member instanceof VariableTree field && unit.symbol(field) instanceof VariableElement v
                    && v.getModifiers().contains(Modifier.STATIC) && v.getConstantValue() != null) continue;
            if (member instanceof MethodTree method && method.getReturnType() == null
                    && method.getBody() != null
                    && method.getBody().getStatements().stream().allMatch(stmt -> unit.end(stmt) < 0)) continue;
            return false;
        }
        return true;
    }

    private void convert(Unit unit) {
        var type = unit.type;
        var annotations = type.getModifiers().getAnnotations();
        var bindings = annotations.stream().filter(a -> Set.of(MOD, SUBSCRIBER).contains(unit.typeName(a))).toList();
        if (bindings.isEmpty()) return; // Helpers still undergo owner checks and target attribution.
        unit.require(bindings.size() == 1 && annotations.size() == 1, API, type, "Conflicting entrypoint annotations");
        var annotation = bindings.get(0);
        var args = unit.arguments(annotation);
        String qualified = unit.typeName(type);
        boolean isMain = MOD.equals(unit.typeName(annotation));
        boolean isClient = false;
        StringBuilder body = new StringBuilder();
        if (isMain) {
            unit.require(entry == null && args.keySet().equals(Set.of("value")) &&
                    id.equals(unit.constant(args.get("value"))), API, annotation, "Expected a unique matching @Mod id");
            entry = qualified;
            inertEntry = inertModEntry(unit);
            body.append(new RegistryPass(unit, id, matches).convert());
        } else {
            unit.require(args.keySet().equals(Set.of("modid", "bus")) ||
                    args.keySet().equals(Set.of("modid", "bus", "value")), API, annotation,
                    "Specify modid, bus and optionally Dist.CLIENT");
            unit.require(id.equals(unit.constant(args.get("modid"))), API, annotation, "Foreign subscriber modid");
            String bus = unit.enumValue(args.get("bus"), SUBSCRIBER + ".Bus");
            if (args.containsKey("value")) {
                var dist = args.get("value");
                if (dist instanceof NewArrayTree array && array.getInitializers().size() == 1)
                    dist = array.getInitializers().get(0);
                unit.require("CLIENT".equals(unit.enumValue(dist, "net.minecraftforge.api.distmarker.Dist")),
                        API, annotation, "Unsupported distribution");
                isClient = true;
            }
            body.append(new SubscriberPass(unit, bus, isClient, this).convert());
            (isClient ? client : main).add(qualified);
        }
        var header = Pattern.compile("\\s*public\\s+(?:final\\s+)?class\\s+" +
                Pattern.quote(type.getSimpleName().toString()) + "\\s*\\{").matcher(unit.text);
        header.region(unit.end(annotation), unit.end(type));
        unit.require(header.lookingAt(), API, type, "Expected a public concrete entrypoint without inheritance");
        unit.claim(annotation);
        String method = isClient ? "onInitializeClient" : "onInitialize";
        // The new exact overload would capture zero-argument calls to a varargs helper.
        for (var member : type.getMembers()) {
            unit.require(!(member instanceof MethodTree m && m.getName().contentEquals(method)),
                    API, member, "Generated initializer conflicts with existing method " + method);
        }
        unit.replace(annotation, "", API);
        String api = isClient ? "ClientModInitializer" : "ModInitializer";
        unit.edit(header.end() - 1, header.end() - 1, " implements net.fabricmc.api." + api + " ", API);
        int close = unit.end(type) - 1;
        unit.edit(close, close, "\n    @Override public void " + method + "() {\n" + body + "\n    }\n", API);
        matches.add(API);
    }

    /** Names are rewritten only for symbols resolved to these exact SDK types. */
    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("net.minecraft.item.Item", "net.minecraft.item.Item"),
            Map.entry("net.minecraft.item.Item.Properties", "net.minecraft.item.Item.Settings"),
            Map.entry("net.minecraft.block.Block", "net.minecraft.block.Block"),
            Map.entry("net.minecraft.block.AbstractBlock", "net.minecraft.block.AbstractBlock"),
            Map.entry("net.minecraft.block.AbstractBlock.Properties", "net.minecraft.block.AbstractBlock.Settings"),
            Map.entry("net.minecraft.block.material.Material", "net.minecraft.block.Material"),
            Map.entry("net.minecraft.util.text.StringTextComponent", "net.minecraft.text.LiteralText"),
            Map.entry("net.minecraft.command.Commands", "net.minecraft.server.command.CommandManager"),
            Map.entry(SubscriberPass.BINDING, YARN_KEY)
    );

    static final class Unit {
        final CompilationUnitTree tree;
        final Trees trees;
        final String path, text;
        final ClassTree type;
        private record Edit(int start, int end, String value, String rule) {}
        private final List<Edit> edits = new ArrayList<>();

        // A permitted import is never permission to erase an arbitrary use of that type.
        private final List<Tree> forgeUses = new ArrayList<>();

        void claim(Tree node) {
            forgeUses.removeIf(use -> start(use) >= start(node) && end(use) <= end(node));
        }

        void verifyConsumed() {
            if (!forgeUses.isEmpty()) {
                var first = forgeUses.get(0);
                require(false, SCOPE, first, "Unmapped Forge use: " + first);
            }
        }

        Unit(CompilationUnitTree tree, Trees trees, String path, String text) {
            this.tree = tree;
            this.trees = trees;
            this.path = path;
            this.text = text;
            require(tree.getPackageName() != null && tree.getTypeDecls().size() == 1 &&
                    tree.getTypeDecls().get(0).getKind() == Tree.Kind.CLASS, SCOPE, tree, "Expected one named class per file");
            type = (ClassTree) tree.getTypeDecls().get(0);
            String pkg = tree.getPackageName().toString();
            require(!text.contains("\\u"), SCOPE, type, "Unicode escape obscures lexical boundaries");
            require(!pkg.startsWith("net.minecraft") && !pkg.startsWith("net.neoforged") && !pkg.startsWith("net.fabricmc") &&
                    !pkg.startsWith("org.spongepowered") && !pkg.startsWith("cpw.mods") &&
                    path.equals("src/main/java/" + pkg.replace('.', '/') + "/" + type.getSimpleName() + ".java"),
                    SCOPE, type, "Source shadows an SDK namespace or has an ambiguous path");
        }

        void require(boolean valid, String rule, Tree node, String reason) {
            if (!valid) throw new Refusal(rule, path,
                    (int) Math.max(1, tree.getLineMap().getLineNumber(Math.max(0, start(node)))), reason);
        }

        int start(Tree node) { return (int) trees.getSourcePositions().getStartPosition(tree, node); }
        int end(Tree node) { return (int) trees.getSourcePositions().getEndPosition(tree, node); }
        Element symbol(Tree node) { return trees.getElement(TreePath.getPath(tree, node)); }
        String typeName(Tree node) {
            if (node instanceof AnnotationTree a) node = a.getAnnotationType();
            return symbol(node) instanceof TypeElement t ? t.getQualifiedName().toString() : "";
        }

        Object constant(ExpressionTree value) {
            if (value instanceof LiteralTree literal) return literal.getValue();
            // A static constant selected through an expression still evaluates that expression.
            if (!(value instanceof IdentifierTree || (value instanceof MemberSelectTree sel &&
                    !typeName(sel.getExpression()).isEmpty()))) return null;
            return symbol(value) instanceof VariableElement v && v.getModifiers().contains(Modifier.STATIC)
                    ? v.getConstantValue() : null;
        }

        String enumValue(ExpressionTree node, String owner) {
            Element element = symbol(node);
            require(node instanceof MemberSelectTree sel && owner.equals(typeName(sel.getExpression())) &&
                    element != null && element.getKind() == ElementKind.ENUM_CONSTANT &&
                    owner.equals(element.getEnclosingElement().toString()), SCOPE, node, "Expected " + owner + " constant");
            return element.getSimpleName().toString();
        }

        Map<String, ExpressionTree> arguments(AnnotationTree annotation) {
            Map<String, ExpressionTree> values = new LinkedHashMap<>();
            for (var arg : annotation.getArguments()) {
                if (arg instanceof AssignmentTree pair) values.put(pair.getVariable().toString(), pair.getExpression());
                else values.put("value", arg);
            }
            return values;
        }

        String render(Tree node) { return render(start(node), end(node)); }
        String render(int from, int to) {
            var out = new StringBuilder(text.substring(from, to));
            edits.stream().filter(e -> e.start >= from && e.end <= to)
                    .sorted(Comparator.comparingInt(Edit::start).reversed())
                    .forEach(e -> out.replace(e.start - from, e.end - from, e.value));
            return out.toString();
        }

        void replace(Tree node, String value, String rule) {
            int from = start(node), to = end(node);
            require(from >= 0 && to > from, SCOPE, node, "Missing lexical range");
            String original = text.substring(from, to);
            require(!original.contains("/*") && !original.contains("//"), SCOPE, node,
                    "A comment or ambiguous delimiter would move with this rewrite");
            // Inner symbol edits have already been consumed by render() for retained subtrees.
            edits.removeIf(e -> e.start >= from && e.end <= to);
            edit(from, to, value, rule);
        }

        void edit(int from, int to, String value, String rule) {
            require(edits.stream().noneMatch(e -> from < e.end && to > e.start), SCOPE, type, "Overlapping edits");
            if (!text.substring(from, to).equals(value)) edits.add(new Edit(from, to, value, rule));
        }

        void checkOwners(boolean target, JavaMigration migration) {
            List<String> clientEntries = migration.client;
            boolean common = target && !clientEntries.contains(typeName(type));
            for (var imp : tree.getImports()) {
                String name = imp.getQualifiedIdentifier().toString();
                require(!imp.isStatic() && !name.endsWith(".*"), SCOPE, imp, "Wildcard or static import: " + name);
                require(!name.startsWith("org.spongepowered.asm.") && !name.startsWith("net.neoforged.") &&
                        !name.startsWith("cpw.mods.") && (target || !name.startsWith("net.fabricmc.")),
                        SCOPE, imp, "Unexpected loader import " + name);
                require(target || !migration.officialMappings || !name.startsWith("net.minecraft."),
                        SCOPE, imp, "Official Mojang mappings require a Mojmap SDK; cannot remap " + name);
                require(!name.startsWith("net.minecraft.") || target || TYPES.containsKey(name),
                        SCOPE, imp, "Unreviewed MCP import " + name);
                require(!target || !name.startsWith("net.minecraftforge."), SCOPE, imp, "Residual Forge import");
                if (!target && (name.startsWith("net.minecraftforge.") || TYPES.containsKey(name))) {
                    require(TYPES.containsKey(name) || allowedForge(name), SCOPE, imp, "Unsupported Forge owner " + name);
                    replace(imp, "", SCOPE);
                }
            }
            new TreePathScanner<Void, Void>() {
                @Override public Void visitImport(ImportTree node, Void p) { return null; }
                @Override public Void visitClass(ClassTree node, Void p) {
                    require(node == type, SCOPE, node, "Nested, local or anonymous class");
                    require(!Set.of("net", "java").contains(node.getSimpleName().toString()) &&
                            node.getTypeParameters().isEmpty(), SCOPE, node, "Ambiguous class scope");
                    return super.visitClass(node, p);
                }
                @Override public Void visitMethod(MethodTree node, Void p) {
                    require(target || (!node.getName().toString().startsWith("_mp") &&
                            node.getTypeParameters().isEmpty()), SCOPE, node, "Generated name or generic method");
                    return super.visitMethod(node, p);
                }
                @Override public Void visitVariable(VariableTree node, Void p) {
                    String name = node.getName().toString();
                    require(target || (!name.startsWith("_mp") && !name.equals("net") && !name.equals("java")),
                            SCOPE, node, "Generated name capture: " + name);
                    // javac materializes the inferred Brigadier parameter type during attribution.
                    // It has no source range to rewrite. Only an unused, implicit parameter of
                    // Commands.literal(...).executes(...) may acquire the target dispatcher type.
                    var parent = getCurrentPath().getParentPath();
                    if (!target && parent.getLeaf() instanceof LambdaExpressionTree lambda &&
                            lambda.getParameters().size() == 1 && lambda.getParameters().get(0) == node &&
                            end(node.getType()) < 0 && symbol(node) instanceof VariableElement parameter &&
                            parameter.asType().toString().equals(
                                    "com.mojang.brigadier.context.CommandContext<net.minecraft.command.CommandSource>")) {
                        require(parent.getParentPath().getLeaf() instanceof MethodInvocationTree call &&
                                call.getArguments().size() == 1 && call.getArguments().get(0) == lambda &&
                                call.getMethodSelect() instanceof MemberSelectTree select &&
                                select.getIdentifier().contentEquals("executes") &&
                                symbol(select) instanceof ExecutableElement executes &&
                                executes.getEnclosingElement().toString().equals("com.mojang.brigadier.builder.ArgumentBuilder") &&
                                select.getExpression() instanceof MethodInvocationTree literal &&
                                symbol(literal) instanceof ExecutableElement factory &&
                                factory.getSimpleName().contentEquals("literal") &&
                                factory.getEnclosingElement().toString().equals("net.minecraft.command.Commands"),
                                SCOPE, node, "Unproven implicit command parameter");
                        new TreePathScanner<Void, Void>() {
                            @Override public Void visitIdentifier(IdentifierTree use, Void unused) {
                                require(!parameter.equals(trees.getElement(getCurrentPath())), SCOPE, use,
                                        "Command context use requires an explicit mapping");
                                return null;
                            }
                        }.scan(new TreePath(parent, lambda.getBody()), null);
                        return null;
                    }
                    return super.visitVariable(node, p);
                }
                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    check(node);
                    return super.visitMemberReference(node, p);
                }
                @Override public Void visitIdentifier(IdentifierTree node, Void p) {
                    check(node);
                    return null;
                }
                @Override public Void visitMemberSelect(MemberSelectTree node, Void p) {
                    if (check(node)) return null;
                    return super.visitMemberSelect(node, p);
                }
                private boolean check(Tree node) {
                    Element element = trees.getElement(getCurrentPath());
                    // A removed listener cannot rebind to another overload in the target.
                    if (!target && element instanceof ExecutableElement method) {
                        require(method.getAnnotationMirrors().stream().noneMatch(a ->
                                a.getAnnotationType().toString().equals(SUBSCRIBE)), SCOPE, node,
                                "External call or reference to an event listener");
                        if (method.getEnclosingElement().toString().equals(SubscriberPass.BINDING)) {
                            var parent = getCurrentPath().getParentPath().getLeaf();
                            require(node instanceof MemberSelectTree && parent instanceof MethodInvocationTree call &&
                                    call.getMethodSelect() == node && call.getArguments().isEmpty() &&
                                    call.getTypeArguments().isEmpty() && method.getParameters().isEmpty() &&
                                    Set.of("isPressed", "isKeyDown").contains(method.getSimpleName().toString()),
                                    SubscriberPass.KEY, node, "Unsupported key binding operation");
                            var receiver = ((MemberSelectTree) node).getExpression();
                            Element key = symbol(receiver);
                            require((receiver instanceof IdentifierTree || receiver instanceof MemberSelectTree sel &&
                                    !typeName(sel.getExpression()).isEmpty()) && key != null &&
                                    key.getKind() == ElementKind.FIELD, SubscriberPass.KEY, node,
                                    "Expected a direct registered key field");
                            migration.keyReads.putIfAbsent(key, new Refusal(SubscriberPass.KEY, path,
                                    (int) tree.getLineMap().getLineNumber(start(node)), "Unregistered key binding read"));
                            // Preserve the receiver and evaluation site. Forge consumes isPressed(),
                            // whereas Yarn uses wasPressed() for the queue and isPressed() for held state.
                            String name = method.getSimpleName().contentEquals("isPressed") ? "wasPressed" : "isPressed";
                            replace(node, render(receiver) + "." + name, SubscriberPass.KEY);
                        }
                    }
                    if (element instanceof VariableElement v &&
                            v.asType() instanceof DeclaredType declared &&
                            declared.asElement() instanceof TypeElement ownerType &&
                            ownerType.getQualifiedName().contentEquals(RegistryPass.OBJECT)) {
                        // Preserve only direct zero-argument reads. Passing a handle to Object, an
                        // overload or another scope could silently change dispatch after lowering.
                        var parent = getCurrentPath().getParentPath();
                        require(parent.getLeaf() instanceof MemberSelectTree get && get.getExpression() == node &&
                                get.getIdentifier().contentEquals("get") &&
                                parent.getParentPath().getLeaf() instanceof MethodInvocationTree call &&
                                call.getMethodSelect() == get && call.getArguments().isEmpty(),
                                REGISTRY, node, "RegistryObject escapes its direct get()");
                    }
                    if (!(element instanceof TypeElement t)) return false;
                    String owner = t.getQualifiedName().toString();
                    require(!common || (!owner.startsWith("net.minecraft.client.") &&
                            !owner.startsWith("net.fabricmc.fabric.api.client.") && !clientEntries.contains(owner)),
                            SCOPE, node, "Client dependency in common code: " + owner);
                    require(!owner.startsWith("org.spongepowered.asm.") && !owner.startsWith("net.neoforged.") &&
                            !owner.startsWith("cpw.mods.") && (target || !owner.startsWith("net.fabricmc.")) &&
                            (!owner.startsWith("net.minecraftforge.") || (!target && allowedForge(owner))),
                            SCOPE, node, "Unsupported loader symbol " + owner);
                    if (!target && owner.startsWith("net.minecraftforge.")) forgeUses.add(node);
                    require(target || !migration.officialMappings || !owner.startsWith("net.minecraft."),
                            SCOPE, node, "Official Mojang mappings require a Mojmap SDK; cannot remap " + owner);
                    require(target || !owner.startsWith("net.minecraft.") || TYPES.containsKey(owner),
                            SCOPE, node, "Unreviewed MCP type " + owner);
                    if (!target && TYPES.containsKey(owner)) {
                        replace(node, TYPES.get(owner), SCOPE);
                        return true;
                    }
                    return false;
                }
            }.scan(tree, null);
        }

        private boolean allowedForge(String name) {
            return Set.of(MOD, SUBSCRIBER, SUBSCRIBE, SUBSCRIBER + ".Bus",
                    "net.minecraftforge.api.distmarker.Dist", "net.minecraftforge.event.TickEvent",
                    "net.minecraftforge.event.TickEvent.Phase", "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                    SubscriberPass.CLIENT_REGISTRY).contains(name)
                    || RegistryPass.OWNERS.contains(name) || SubscriberPass.EVENTS.contains(name);
        }
    }
}
