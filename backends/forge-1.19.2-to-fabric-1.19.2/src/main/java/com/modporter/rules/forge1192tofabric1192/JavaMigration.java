package com.modporter.rules.forge1192tofabric1192;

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

    record Result(Map<String, String> sources, List<String> main, List<String> client, Set<String> matches) {}

    private final String id;
    private final List<String> main = new ArrayList<>(), client = new ArrayList<>();
    final Set<String> matches = new LinkedHashSet<>();
    final Set<String> events = new HashSet<>();
    // javac symbols are local to this attribution. Resolve all declarations before checking cross-file reads.
    final Set<Element> handles = new HashSet<>(), retired = new HashSet<>();
    private String entry;

    private JavaMigration(String id) {
        this.id = id;
    }

    static Result migrate(Map<String, String> sources, String id, List<Path> forge, List<Path> fabric)
            throws IOException {
        var migration = new JavaMigration(id);
        var output = migration.attribute(sources, forge, false);
        if (migration.entry == null) throw new Refusal(API, "src/main/java", 1, "Missing @Mod entrypoint");
        migration.main.add(0, migration.entry);
        migration.attribute(output, fabric, true);
        return new Result(output, migration.main, migration.client, migration.matches);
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
            var originals = new ArrayList<Unit>();
            for (var tree : units) {
                String path = tree.getSourceFile().toUri().getPath().substring(1);
                var unit = new Unit(tree, Trees.instance(task), path, sources.get(path));
                unit.checkOwners(target, client);
                if (!target) {
                    convert(unit);
                    originals.add(unit);
                }
            }
            for (Unit unit : originals) {
                unit.verifyUses(handles, retired);
                output.put(unit.path, unit.render(0, unit.text.length()));
            }
        }
        return output;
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
            body.append(new RegistryPass(unit, id, this).convert());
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
        unit.consumed.add(annotation);
        unit.replace(annotation, "");
        String api = isClient ? "ClientModInitializer" : "ModInitializer";
        unit.edit(header.end() - 1, header.end() - 1, " implements net.fabricmc.api." + api + " ");
        int close = unit.end(type) - 1;
        String method = isClient ? "onInitializeClient" : "onInitialize";
        unit.edit(close, close, "\n    @Override public void " + method + "() {\n" + body + "\n    }\n");
        matches.add(API);
    }

    /** Names are rewritten only for symbols resolved to these exact SDK types. */
    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("net.minecraft.world.item.Item", "net.minecraft.item.Item"),
            Map.entry("net.minecraft.world.item.Item.Properties", "net.minecraft.item.Item.Settings"),
            Map.entry("net.minecraft.world.level.block.Block", "net.minecraft.block.Block"),
            Map.entry("net.minecraft.world.level.block.state.BlockBehaviour", "net.minecraft.block.AbstractBlock"),
            Map.entry("net.minecraft.world.level.block.state.BlockBehaviour.Properties", "net.minecraft.block.AbstractBlock.Settings"),
            Map.entry("net.minecraft.network.chat.Component", "net.minecraft.text.Text"),
            Map.entry("net.minecraft.commands.Commands", "net.minecraft.server.command.CommandManager"),
            Map.entry("net.minecraft.client.KeyMapping", "net.minecraft.client.option.KeyBinding"),
            Map.entry("com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.util.math.MatrixStack"),
            Map.entry("net.minecraft.world.level.material.Material", "net.minecraft.block.Material"),
            Map.entry("net.minecraft.world.entity.EntityType", "net.minecraft.entity.EntityType"),
            Map.entry("net.minecraft.client.renderer.entity.ThrownItemRenderer",
                    "net.minecraft.client.render.entity.FlyingItemEntityRenderer")
    );

    static final class Unit {
        final CompilationUnitTree tree;
        final Trees trees;
        final String path, text;
        final ClassTree type;
        final Set<Tree> consumed = Collections.newSetFromMap(new IdentityHashMap<>());
        private record Edit(int start, int end, String value) {}
        private final List<Edit> edits = new ArrayList<>();
        private final Map<Tree, Tree> captureRisks = new IdentityHashMap<>();

        Unit(CompilationUnitTree tree, Trees trees, String path, String text) {
            this.tree = tree;
            this.trees = trees;
            this.path = path;
            this.text = text;
            require(!text.contains("\\u"), SCOPE, tree, "Unicode escapes can obscure lexical boundaries");
            require(tree.getPackageName() != null && tree.getTypeDecls().size() == 1 &&
                    tree.getTypeDecls().get(0).getKind() == Tree.Kind.CLASS, SCOPE, tree, "Expected one named class per file");
            type = (ClassTree) tree.getTypeDecls().get(0);
            int lastEnd = -1;
            for (Tree member : type.getMembers()) {
                if (end(member) < 0) continue; // implicit constructor
                require(start(member) >= lastEnd, SCOPE, member, "Shared or overlapping member declarations");
                lastEnd = end(member);
            }
            String pkg = tree.getPackageName().toString();
            require(!pkg.startsWith("net.minecraft") && !pkg.startsWith("net.fabricmc") &&
                    !pkg.startsWith("org.spongepowered") && !pkg.startsWith("cpw.mods") &&
                    !pkg.startsWith("net.neoforged") && !pkg.startsWith("com.mojang") &&
                    !pkg.startsWith("java.") && !Set.of("net", "java").contains(type.getSimpleName().toString()) &&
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

        Object constant(ExpressionTree value) {
            if (value instanceof LiteralTree literal) return literal.getValue();
            // A static final read through an expression still evaluates that expression in Java.
            if (!staticReference(value)) return null;
            return symbol(value) instanceof VariableElement v && v.getModifiers().contains(Modifier.STATIC)
                    ? v.getConstantValue() : null;
        }

        private boolean staticReference(ExpressionTree node) {
            return node instanceof IdentifierTree ||
                    (node instanceof MemberSelectTree sel && !typeName(sel.getExpression()).isEmpty());
        }

        String enumValue(ExpressionTree node, String owner) {
            Element element = symbol(node);
            require(staticReference(node) && element != null && element.getKind() == ElementKind.ENUM_CONSTANT &&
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

        void replace(Tree node, String value) {
            int from = start(node), to = end(node);
            require(from >= 0 && to > from, SCOPE, node, "Missing lexical range");
            String original = text.substring(from, to);
            require(!original.contains("/*") && !original.contains("//"), SCOPE, node,
                    "A comment or ambiguous delimiter would move with this rewrite");
            // Inner symbol edits have already been consumed by render() for retained subtrees.
            edits.removeIf(e -> e.start >= from && e.end <= to);
            edit(from, to, value);
        }

        void edit(int from, int to, String value) {
            require(edits.stream().noneMatch(e -> from < e.end && to > e.start), SCOPE, type, "Overlapping edits");
            edits.add(new Edit(from, to, value));
        }

        void checkOwners(boolean target, List<String> clientEntries) {
            boolean common = target && !clientEntries.contains(typeName(type));
            for (var imp : tree.getImports()) {
                String name = imp.getQualifiedIdentifier().toString();
                require(!imp.isStatic() && !name.endsWith(".*"), SCOPE, imp, "Wildcard or static import: " + name);
                require(!name.startsWith("org.spongepowered.asm.") && !name.startsWith("net.neoforged.") &&
                        !name.startsWith("cpw.mods.") && (target || !name.startsWith("net.fabricmc.")),
                        SCOPE, imp, "Unexpected loader import " + name);
                if (!target && (name.startsWith("net.minecraftforge.") || TYPES.containsKey(name))) {
                    require(TYPES.containsKey(name) || allowedForge(name), SCOPE, imp, "Unsupported Forge owner " + name);
                    replace(imp, "");
                }
            }
            new TreePathScanner<Void, Void>() {
                @Override public Void visitImport(ImportTree node, Void p) { return null; }
                @Override public Void visitClass(ClassTree node, Void p) {
                    require(node == type, SCOPE, node, "Nested, local or anonymous class");
                    return super.visitClass(node, p);
                }
                private void checkName(Tree node, String name) {
                    if (target || !(name.startsWith("_mp") || name.equals("net") || name.equals("java"))) return;
                    // A field can shadow generated code throughout the class. Method locals cannot
                    // shadow a callback moved from a different method, even when spellings agree.
                    TreePath scope = getCurrentPath().getParentPath();
                    while (!(scope.getLeaf() instanceof MethodTree || scope.getLeaf() instanceof ClassTree))
                        scope = scope.getParentPath();
                    captureRisks.put(node, scope.getLeaf());
                }
                @Override public Void visitTypeParameter(TypeParameterTree node, Void p) {
                    checkName(node, node.getName().toString());
                    return super.visitTypeParameter(node, p);
                }
                @Override public Void visitVariable(VariableTree node, Void p) {
                    checkName(node, node.getName().toString());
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
                            !owner.startsWith("com.mojang.blaze3d.") &&
                            !owner.startsWith("net.fabricmc.fabric.api.client.") && !clientEntries.contains(owner)),
                            SCOPE, node, "Client dependency in common code: " + owner);
                    require(!owner.startsWith("org.spongepowered.asm.") && !owner.startsWith("net.neoforged.") &&
                            !owner.startsWith("cpw.mods.") && (target || !owner.startsWith("net.fabricmc.")) &&
                            (!owner.startsWith("net.minecraftforge.") || (!target && allowedForge(owner))),
                            SCOPE, node, "Unsupported loader symbol " + owner);
                    if (!target && TYPES.containsKey(owner)) {
                        replace(node, TYPES.get(owner));
                        return true;
                    }
                    return false;
                }
            }.scan(tree, null);
        }

        /** No reference may silently rebind after an import, bus field or handler is retired. */
        void verifyUses(Set<Element> handles, Set<Element> retired) {
            captureRisks.forEach((node, scope) -> require(edits.stream().noneMatch(edit ->
                    edit.start >= start(scope) && edit.end <= end(scope)), SCOPE, node,
                    "Declaration could capture a generated name in this scope"));
            new TreePathScanner<Void, Void>() {
                @Override public Void scan(Tree node, Void p) {
                    return consumed.contains(node) ? null : super.scan(node, p);
                }
                @Override public Void visitImport(ImportTree node, Void p) { return null; }
                @Override public Void visitIdentifier(IdentifierTree node, Void p) {
                    check(node);
                    return null;
                }
                @Override public Void visitMemberSelect(MemberSelectTree node, Void p) {
                    check(node);
                    return super.visitMemberSelect(node, p);
                }
                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    check(node);
                    return super.visitMemberReference(node, p);
                }
                private void check(Tree node) {
                    Element element = trees.getElement(getCurrentPath());
                    if (element == null) return;
                    require(!retired.contains(element), SCOPE, node, "Reference to a removed declaration");
                    if (handles.contains(element)) {
                        TreePath parent = getCurrentPath().getParentPath();
                        require(parent.getLeaf() instanceof MemberSelectTree sel && sel.getExpression() == node &&
                                sel.getIdentifier().contentEquals("get") &&
                                parent.getParentPath().getLeaf() instanceof MethodInvocationTree call &&
                                call.getMethodSelect() == sel && call.getArguments().isEmpty() &&
                                call.getTypeArguments().isEmpty(), REGISTRY, node, "Registry handle escapes .get()");
                    }
                    // A proven handle keeps its read at the same expression site.
                    if (node instanceof MemberSelectTree sel && sel.getIdentifier().contentEquals("get") &&
                            handles.contains(symbol(sel.getExpression()))) return;
                    Element owner = element instanceof TypeElement ? element : element.getEnclosingElement();
                    require(!(owner instanceof TypeElement t) || !t.getQualifiedName().toString().startsWith("net.minecraftforge."),
                            SCOPE, node, "Unconsumed Forge symbol " + element);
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
