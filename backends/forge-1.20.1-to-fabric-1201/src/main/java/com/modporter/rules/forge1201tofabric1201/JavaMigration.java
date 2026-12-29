package com.modporter.rules.forge1201tofabric1201;

import com.modporter.names1201.NamespacePass;
import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.*;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Attribute both snapshots against their own locked classpaths. No processors or class output. */
final class JavaMigration {
    static final String API = "forge2fabric.entrypoint";
    static final String SCOPE = "forge2fabric.scope";
    static final String REGISTRY = "forge2fabric.registry";
    static final String MOD = "net.minecraftforge.fml.common.Mod";
    static final String SUBSCRIBER = MOD + ".EventBusSubscriber";
    static final String SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent";
    static final Set<String> RULES = Set.of(API, SCOPE, REGISTRY, SubscriberPass.LIFECYCLE,
            SubscriberPass.TICK, SubscriberPass.INTERACTION, SubscriberPass.COMMAND,
            SubscriberPass.KEY, SubscriberPass.RENDER, SubscriberPass.TOOLTIP);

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

    record SourceEdit(String path, int line, int start, int end, String before, String after, String rule) {}
    record Result(Map<String, String> sources, List<String> main, List<String> client,
                  List<String> matches, List<SourceEdit> edits, Set<String> mixins) {}
    record Initializer(String rule, String code, NewClassTree factory, int factoryOffset) {
        Initializer(String rule, String code) { this(rule, code, null, -1); }
    }

    private final String id;
    private final List<String> main = new ArrayList<>(), client = new ArrayList<>();
    final List<String> matches = new ArrayList<>();
    private final List<SourceEdit> edits = new ArrayList<>();
    final Set<String> events = new HashSet<>();
    private String entry;
    private Map<String, NamespacePass.Unit> mapped;
    private final Set<Element> handles = new HashSet<>();
    private final Set<String> mixins = new HashSet<>();

    private JavaMigration(String id) {
        this.id = id;
    }

    static Result migrate(Map<String, String> sources, String id, List<Path> forge, List<Path> fabric)
            throws IOException {
        var migration = new JavaMigration(id);
        var output = migration.attribute(sources, forge, fabric, false);
        if (migration.entry == null) throw new Refusal(API, "src/main/java", 1, "Missing @Mod entrypoint");
        migration.main.add(0, migration.entry);
        migration.attribute(output, fabric, forge, true);
        return new Result(output, migration.main, migration.client, migration.matches, migration.edits, migration.mixins);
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

    private Map<String, String> attribute(Map<String, String> sources, List<Path> jars, List<Path> other, boolean target)
            throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new Refusal(SCOPE, "src/main/java", 1, "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var output = new LinkedHashMap<String, String>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            NamespacePass.closedClasspath(files, jars);
            var inputs = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "17", "-proc:none", "-implicit:none"), null, inputs);
            var units = task.parse();
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    throw new Refusal(SCOPE, d.getSource() == null ? "src/main/java" :
                            d.getSource().toUri().getPath().substring(1), (int) Math.max(1, d.getLineNumber()),
                            (target ? "Fabric target" : "Forge source") + " rejected: " + d.getMessage(Locale.ROOT));
                }
            }
            var attributed = new ArrayList<Unit>();
            for (var tree : units) {
                String path = tree.getSourceFile().toUri().getPath().substring(1);
                attributed.add(new Unit(tree, Trees.instance(task), path, sources.get(path)));
            }
            if (!target) checkBindings(task, attributed);
            if (target) NamespacePass.checkTargets(task, units, sources, mapped);
            else mapped = NamespacePass.plan(sources, jars, other, false);
            for (var unit : attributed) {
                if (!target) {
                    var plan = mapped.get(unit.path);
                    if (plan.mixin()) mixins.add(unit.path);
                    for (var edit : plan.edits()) unit.edit(edit.start(), edit.end(), edit.text(), SCOPE);
                }
                unit.checkOwners(target, client);
                if (!target) {
                    convert(unit);
                    output.put(unit.path, unit.render(0, unit.text.length()));
                    unit.collectEdits(edits);
                }
            }
            if (!target) for (var unit : attributed) {
                checkHandles(unit);
                mapped.put(unit.path, mapped.get(unit.path).adaptStaticFields(unit.retiredFields, unit.fieldTypes)
                        .withRelocations(unit.relocations));
            }
        }
        return output;
    }

    private void checkHandles(Unit unit) {
        new TreePathScanner<Void, Void>() {
            private void check(Tree node) {
                if (!handles.contains(unit.trees.getElement(getCurrentPath()))) return;
                var parent = getCurrentPath().getParentPath();
                unit.require(parent.getLeaf() instanceof MemberSelectTree select &&
                        select.getExpression() == node && select.getIdentifier().contentEquals("get") &&
                        parent.getParentPath().getLeaf() instanceof MethodInvocationTree call &&
                        call.getMethodSelect() == select && call.getArguments().isEmpty() && call.getTypeArguments().isEmpty() &&
                        unit.trees.getElement(parent) instanceof ExecutableElement getter &&
                        getter.getEnclosingElement().toString().equals("net.minecraftforge.registries.RegistryObject") &&
                        !getter.getModifiers().contains(Modifier.STATIC) && getter.getParameters().isEmpty(),
                        REGISTRY, node, "Registry handle escapes its direct get() operation");
                unit.fieldTypes.put(unit.end(node), "Ljava/util/function/Supplier;");
            }
            @Override public Void visitIdentifier(IdentifierTree n, Void p) {
                check(n);
                return null;
            }
            @Override public Void visitMemberSelect(MemberSelectTree n, Void p) {
                check(n);
                return super.visitMemberSelect(n, p);
            }
        }.scan(unit.tree, null);
    }

    // Inspect the complete attributed source graph before even planning import removals.
    private static void checkBindings(JavacTask task, List<Unit> units) {
        var generated = new LinkedHashMap<TypeElement, String>();
        var removed = new HashSet<Element>();
        for (var unit : units) {
            for (var annotation : unit.type.getModifiers().getAnnotations()) {
                var owner = unit.typeName(annotation);
                if (!MOD.equals(owner) && !SUBSCRIBER.equals(owner)) continue;
                boolean client = SUBSCRIBER.equals(owner) && unit.arguments(annotation).containsKey("value");
                generated.put((TypeElement) unit.symbol(unit.type), client ? "onInitializeClient" : "onInitialize");
                if (SUBSCRIBER.equals(owner)) {
                    for (var member : unit.type.getMembers()) {
                        if (member instanceof MethodTree m && m.getModifiers().getAnnotations().stream()
                                .anyMatch(a -> SUBSCRIBE.equals(unit.typeName(a)))) removed.add(unit.symbol(m));
                    }
                }
            }
        }
        var types = task.getTypes();
        for (var unit : units) {
            var type = (TypeElement) unit.symbol(unit.type);
            generated.forEach((base, name) -> {
                if (types.isSubtype(types.erasure(type.asType()), types.erasure(base.asType()))) {
                    unit.require(task.getElements().getAllMembers(type).stream().noneMatch(m ->
                            m.getKind() == ElementKind.METHOD && m.getSimpleName().contentEquals(name)),
                            API, unit.type, "Generated initializer conflicts with existing overload " + name);
                }
            });
            new TreePathScanner<Void, Void>() {
                private void check(Tree node) {
                    unit.require(!removed.contains(unit.trees.getElement(getCurrentPath())), SCOPE, node,
                            "Reference to a removed subscriber method");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    check(node);
                    return super.visitMethodInvocation(node, p);
                }
                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    check(node);
                    return super.visitMemberReference(node, p);
                }
            }.scan(unit.tree, null);
        }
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
        List<Initializer> body;
        if (isMain) {
            unit.require(entry == null && args.keySet().equals(Set.of("value")) &&
                    id.equals(unit.constant(args.get("value"))), API, annotation, "Expected a unique matching @Mod id");
            entry = qualified;
            body = new RegistryPass(unit, id, handles).convert();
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
            body = new SubscriberPass(unit, bus, isClient, this).convert();
            (isClient ? client : main).add(qualified);
        }
        var header = Pattern.compile("\\s*public\\s+(?:final\\s+)?class\\s+" +
                Pattern.quote(type.getSimpleName().toString()) + "\\s*\\{").matcher(unit.text);
        header.region(unit.end(annotation), unit.end(type));
        unit.require(header.lookingAt(), API, type, "Expected a public concrete entrypoint without inheritance");
        unit.retireField(args.get(isMain ? "value" : "modid"));
        unit.replace(annotation, "", API);
        String api = isClient ? "ClientModInitializer" : "ModInitializer";
        unit.edit(header.end() - 1, header.end() - 1, " implements net.fabricmc.api." + api + " ", API);
        int close = unit.end(type) - 1;
        String method = isClient ? "onInitializeClient" : "onInitialize";
        unit.edit(close, close, "\n    @Override public void " + method + "() {\n", API);
        matches.add(API);
        // The header is already inserted at close. Stable edit order fixes the start of each copy.
        int offset = unit.render(0, close).length();
        String indent = "        ";
        for (var part : body) {
            if (part.factory() != null) {
                unit.relocations.add(new NamespacePass.Relocation(unit.start(part.factory()), unit.end(part.factory()),
                        offset + indent.length() + part.factoryOffset()));
            }
            String line = indent + part.code() + "\n";
            unit.edit(close, close, line, part.rule());
            offset += line.length();
            matches.add(part.rule());
        }
        unit.edit(close, close, "    }\n", API);
    }

    static final class Unit {
        final CompilationUnitTree tree;
        final Trees trees;
        final String path, text;
        final ClassTree type;
        private final List<NamespacePass.Relocation> relocations = new ArrayList<>();
        private final Set<Integer> retiredFields = new HashSet<>();
        private final Map<Integer, String> fieldTypes = new HashMap<>();
        private record Edit(int start, int end, String value, String rule) {}
        private final List<Edit> edits = new ArrayList<>();

        Unit(CompilationUnitTree tree, Trees trees, String path, String text) {
            this.tree = tree;
            this.trees = trees;
            this.path = path;
            this.text = text;
            require(tree.getPackageName() != null && tree.getTypeDecls().size() == 1 &&
                    tree.getTypeDecls().get(0).getKind() == Tree.Kind.CLASS, SCOPE, tree, "Expected one named class per file");
            type = (ClassTree) tree.getTypeDecls().get(0);
            String pkg = tree.getPackageName().toString();
            require(!pkg.startsWith("net.minecraft") && !pkg.startsWith("net.fabricmc") &&
                    !pkg.startsWith("org.spongepowered") && !pkg.startsWith("cpw.mods") &&
                    path.equals("src/main/java/" + pkg.replace('.', '/') + "/" + type.getSimpleName() + ".java"),
                    SCOPE, type, "Source shadows an SDK namespace or has an ambiguous path");
        }

        void require(boolean valid, String rule, Tree node, String reason) {
            if (!valid) throw new Refusal(rule, path, (int) Math.max(1, tree.getLineMap().getLineNumber(start(node))), reason);
        }

        int start(Tree node) { return (int) trees.getSourcePositions().getStartPosition(tree, node); }
        int end(Tree node) { return (int) trees.getSourcePositions().getEndPosition(tree, node); }
        Element symbol(Tree node) { return trees.getElement(TreePath.getPath(tree, node)); }
        String typeName(Tree node) {
            if (node instanceof AnnotationTree a) node = a.getAnnotationType();
            return symbol(node) instanceof TypeElement t ? t.getQualifiedName().toString() : "";
        }

        void retireField(ExpressionTree node) {
            if (!(node instanceof LiteralTree)) retiredFields.add(end(node));
        }

        private boolean constantReference(ExpressionTree node) {
            return node instanceof IdentifierTree ||
                    node instanceof MemberSelectTree sel && symbol(sel.getExpression()) instanceof TypeElement;
        }

        Object constant(ExpressionTree value) {
            if (value instanceof LiteralTree literal) return literal.getValue();
            return constantReference(value) && symbol(value) instanceof VariableElement v ? v.getConstantValue() : null;
        }

        String enumValue(ExpressionTree node, String owner) {
            Element element = symbol(node);
            require(constantReference(node) && element != null && element.getKind() == ElementKind.ENUM_CONSTANT &&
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
            var out = new StringBuilder();
            int cursor = from;
            for (var edit : ordered()) {
                if (edit.start < from || edit.end > to) continue;
                out.append(text, cursor, edit.start).append(edit.value);
                cursor = edit.end;
            }
            return out.append(text, cursor, to).toString();
        }

        // Stable order at a shared insertion offset keeps the shell and each binding separate.
        private List<Edit> ordered() {
            return edits.stream().sorted(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end)).toList();
        }

        void collectEdits(List<SourceEdit> result) {
            for (var e : ordered()) {
                result.add(new SourceEdit(path, (int) tree.getLineMap().getLineNumber(e.start),
                        e.start, e.end, text.substring(e.start, e.end), e.value, e.rule));
            }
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
            edits.add(new Edit(from, to, value, rule));
        }

        void checkOwners(boolean target, List<String> clientEntries) {
            boolean common = target && !clientEntries.contains(typeName(type));
            for (var imp : tree.getImports()) {
                String name = imp.getQualifiedIdentifier().toString();
                require((!imp.isStatic() || name.startsWith("net.minecraft.")) && !name.endsWith(".*"),
                        SCOPE, imp, "Unsupported import: " + name);
                require(!name.startsWith("org.spongepowered.asm.") || name.startsWith("org.spongepowered.asm.mixin."), SCOPE, imp, "Unowned ASM import");
                require(!name.startsWith("net.neoforged.") &&
                        !name.startsWith("cpw.mods.") && (target || !name.startsWith("net.fabricmc.")),
                        SCOPE, imp, "Unexpected loader import " + name);
                if (!target && name.startsWith("net.minecraftforge.")) {
                    require(allowedForge(name), SCOPE, imp, "Unsupported Forge owner " + name);
                    replace(imp, "", SCOPE);
                }
            }
            new TreePathScanner<Void, Void>() {
                @Override public Void visitImport(ImportTree node, Void p) { return null; }
                @Override public Void visitClass(ClassTree node, Void p) {
                    require(node == type, SCOPE, node, "Nested, local or anonymous class");
                    return super.visitClass(node, p);
                }
                @Override public Void visitVariable(VariableTree node, Void p) {
                    String name = node.getName().toString();
                    require(target || (!name.startsWith("_mp") && !name.equals("net") && !name.equals("java")),
                            SCOPE, node, "Generated name capture: " + name);
                    return super.visitVariable(node, p);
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
                    if (!(element instanceof TypeElement t)) return false;
                    String owner = t.getQualifiedName().toString();
                    require(!common || (!owner.startsWith("net.minecraft.client.") &&
                            !owner.startsWith("net.fabricmc.fabric.api.client.") && !clientEntries.contains(owner)),
                            SCOPE, node, "Client dependency in common code: " + owner);
                    require(!owner.startsWith("org.spongepowered.asm.") || owner.startsWith("org.spongepowered.asm.mixin."), SCOPE, node, "Unowned ASM type");
                    require(!owner.startsWith("net.neoforged.") &&
                            !owner.startsWith("cpw.mods.") && (target || !owner.startsWith("net.fabricmc.")) &&
                            (!owner.startsWith("net.minecraftforge.") || (!target && allowedForge(owner))),
                            SCOPE, node, "Unsupported loader symbol " + owner);
                    return false;
                }
            }.scan(tree, null);
        }

        private boolean allowedForge(String name) {
            return Set.of(MOD, SUBSCRIBER, SUBSCRIBE, SUBSCRIBER + ".Bus",
                    "net.minecraftforge.api.distmarker.Dist", "net.minecraftforge.event.TickEvent",
                    "net.minecraftforge.event.TickEvent.Phase", "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                    "net.minecraftforge.client.event.RenderGuiEvent",
                    "net.minecraftforge.client.event.EntityRenderersEvent").contains(name)
                    || RegistryPass.OWNERS.contains(name) || SubscriberPass.EVENTS.contains(name);
        }
    }
}
