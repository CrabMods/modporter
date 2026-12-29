package com.modporter.rules.forge1182tofabric1182;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.ElementFilter;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.*;
import java.util.regex.Pattern;

/** Attribute both snapshots against their own locked classpaths. No processors or class output. */
final class JavaMigration {
    static final String API = "forge1182.fabric1182.entrypoint";
    static final String SCOPE = "forge1182.fabric1182.scope";
    static final String REGISTRY = "forge1182.fabric1182.registry";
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

    record SourceEdit(String path, int line, String rule, String before, String after) {}
    record Result(Map<String, String> sources, List<String> main, List<String> client,
                  List<String> matches, List<SourceEdit> edits) {}

    private final Map<String, List<MemberSite>> reviewedMembers = new HashMap<>();
    private final String id;
    private final List<String> main = new ArrayList<>(), client = new ArrayList<>();
    final List<String> matches = new ArrayList<>();
    private final List<SourceEdit> edits = new ArrayList<>();
    final Set<String> events = new HashSet<>();
    private String entry;

    private JavaMigration(String id) {
        this.id = id;
    }

    static Result migrate(Map<String, String> sources, String id, LockedSdk sdk)
            throws IOException {
        var migration = new JavaMigration(id);
        var output = migration.attribute(sources, sdk, false);
        if (migration.entry == null) throw new Refusal(API, "src/main/java", 1, "Missing @Mod entrypoint");
        migration.main.add(0, migration.entry);
        migration.attribute(output, sdk, true);
        return new Result(output, migration.main, migration.client, migration.matches, migration.edits);
    }

    // Correspondence is by mapped-access traversal ordinal within each source unit.
    // A permutation of two signatures is a mismatch even when their histograms agree.
    record MemberSite(Tree.Kind kind, String signature) {}

    static void verifySites(String path, List<MemberSite> expected, List<MemberSite> actual) {
        if (expected == null || expected.size() != actual.size())
            throw new Refusal(SCOPE, path, 1, "Mapped member site count changed");
        for (int i = 0; i < actual.size(); i++) {
            if (!expected.get(i).equals(actual.get(i)))
                throw new Refusal(SCOPE, path, 1, "Mapped member signature changed at site " + (i + 1));
        }
    }

    private void compareMembers(Unit unit, boolean target) {
        if (!target) reviewedMembers.put(unit.path, List.copyOf(unit.memberUses));
        else verifySites(unit.path, reviewedMembers.get(unit.path), unit.memberUses);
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

    private Map<String, String> attribute(Map<String, String> sources, LockedSdk sdk, boolean target)
            throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new Refusal(SCOPE, "src/main/java", 1, "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var output = new LinkedHashMap<String, String>();
        try (var snapshot = sdk.new Snapshot(!target);
             var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            var jars = snapshot.classpath(target);
            // javac can follow manifest Class-Path entries outside the verified lock.
            for (Path jar : jars) {
                if (!Files.isRegularFile(jar) || !jar.toRealPath().equals(jar)) {
                    throw new IOException("Missing or indirect SDK artifact");
                }
                try (var archive = new JarFile(jar.toFile())) {
                    var manifest = archive.getManifest();
                    if (manifest != null && manifest.getMainAttributes().containsKey(Attributes.Name.CLASS_PATH)) {
                        throw new IOException("SDK manifest supplies an unbound classpath");
                    }
                }
            }
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var inputs = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "17", "-proc:none", "-implicit:none"), null, inputs);
            var units = task.parse();
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    String path = d.getSource() instanceof Source source ? source.toUri().getPath().substring(1) : null;
                    throw new Refusal(SCOPE, path != null && sources.containsKey(path) ? path : "src/main/java",
                            (int) Math.max(1, d.getLineNumber()),
                            (target ? "Fabric target" : "Forge source") + " rejected: " + d.getCode());
                }
            }
            var project = new ArrayList<Unit>();
            var listeners = new HashSet<ExecutableElement>();
            for (var tree : units) {
                String path = tree.getSourceFile().toUri().getPath().substring(1);
                var unit = new Unit(tree, Trees.instance(task), path, sources.get(path));
                project.add(unit);
                if (!target && unit.type.getModifiers().getAnnotations().stream()
                        .anyMatch(a -> SUBSCRIBER.equals(unit.typeName(a)))) {
                    for (var member : unit.type.getMembers()) {
                        if (member instanceof MethodTree method && method.getModifiers().getAnnotations().stream()
                                .anyMatch(a -> SUBSCRIBE.equals(unit.typeName(a)))) {
                            var listener = unit.symbol(method);
                            unit.require(listener instanceof ExecutableElement, API, method, "Unresolved subscriber");
                            listeners.add((ExecutableElement) listener);
                        }
                    }
                }
            }
            for (var unit : project) {
                unit.checkOwners(task, target, client, listeners);
                compareMembers(unit, target);
            }
            if (!target) {
                for (var unit : project) {
                    convert(unit, project, task);
                    unit.verifyConsumption();
                    unit.recordEdits(edits);
                    output.put(unit.path, unit.render(0, unit.text.length()));
                }
            }
        }
        return output;
    }

    private void convert(Unit unit, List<Unit> project, JavacTask task) {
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
        if (isMain) {
            unit.require(entry == null && args.keySet().equals(Set.of("value")) &&
                    id.equals(unit.constant(args.get("value"))), API, annotation, "Expected a unique matching @Mod id");
            entry = qualified;
            new RegistryPass(unit, id, matches).convert();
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
            new SubscriberPass(unit, bus, isClient, this).convert();
            (isClient ? client : main).add(qualified);
        }
        var header = Pattern.compile("\\s*public\\s+(?:final\\s+)?class\\s+" +
                Pattern.quote(type.getSimpleName().toString()) + "\\s*\\{").matcher(unit.text);
        header.region(unit.end(annotation), unit.end(type));
        unit.require(header.lookingAt(), API, type, "Expected a public concrete entrypoint without inheritance");
        String method = isClient ? "onInitializeClient" : "onInitialize";
        // A subclass can inherit the new zero-argument overload and silently stop calling its own
        // varargs helper. Include inherited interface members, but leave unrelated classes alone.
        var owner = unit.symbol(type).asType();
        for (Unit candidate : project) {
            var other = (TypeElement) candidate.symbol(candidate.type);
            if (!task.getTypes().isSubtype(other.asType(), owner)) continue;
            for (var member : ElementFilter.methodsIn(task.getElements().getAllMembers(other))) {
                candidate.require(!member.getSimpleName().contentEquals(method), API, candidate.type,
                        "Generated initializer would change the overload set for " + method);
            }
        }
        unit.consume(annotation);
        unit.replace(annotation, "", API);
        String api = isClient ? "ClientModInitializer" : "ModInitializer";
        unit.addEntrypoint(header.end() - 1, api, method, isMain);
        matches.add(API);
    }

    /** Names are rewritten only for symbols resolved to these exact SDK types. */
    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("net.minecraft.world.item.Item", "net.minecraft.item.Item"),
            Map.entry("net.minecraft.world.item.Item.Properties", "net.minecraft.item.Item.Settings"),
            Map.entry("net.minecraft.world.level.block.Block", "net.minecraft.block.Block"),
            Map.entry("net.minecraft.world.level.block.state.BlockBehaviour", "net.minecraft.block.AbstractBlock"),
            Map.entry("net.minecraft.world.level.block.state.BlockBehaviour.Properties", "net.minecraft.block.AbstractBlock.Settings"),
            Map.entry("net.minecraft.world.level.material.Material", "net.minecraft.block.Material"),
            Map.entry("net.minecraft.network.chat.TextComponent", "net.minecraft.text.LiteralText"),
            Map.entry("net.minecraft.network.chat.Component", "net.minecraft.text.Text"),
            Map.entry("net.minecraft.commands.Commands", "net.minecraft.server.command.CommandManager"),
            Map.entry("net.minecraft.client.KeyMapping", "net.minecraft.client.option.KeyBinding"),
            Map.entry("com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.util.math.MatrixStack"),
            Map.entry("net.minecraft.world.entity.EntityType", "net.minecraft.entity.EntityType"),
            Map.entry("net.minecraft.client.renderer.entity.ThrownItemRenderer",
                    "net.minecraft.client.render.entity.FlyingItemEntityRenderer")
    );

    static final class Unit {
        final List<MemberSite> memberUses = new ArrayList<>();
        final CompilationUnitTree tree;
        final Trees trees;
        final String path, text;
        final ClassTree type;
        // value is the physical replacement. after reports the code owned by this source span.
        private record Edit(int start, int end, String value, String rule, String after) {}
        private final List<Edit> edits = new ArrayList<>();
        private final StringBuilder initializer = new StringBuilder();
        private final List<Tree> remainingForge = new ArrayList<>();

        Unit(CompilationUnitTree tree, Trees trees, String path, String text) {
            this.tree = tree;
            this.trees = trees;
            this.path = path;
            this.text = text;
            require(tree.getPackageName() != null && tree.getTypeDecls().size() == 1 &&
                    tree.getTypeDecls().get(0).getKind() == Tree.Kind.CLASS, SCOPE, tree, "Expected one named class per file");
            type = (ClassTree) tree.getTypeDecls().get(0);
            String pkg = tree.getPackageName().toString();
            require(!text.contains("\\u"), SCOPE, type, "Unicode escapes can change lexical boundaries");
            require(!pkg.startsWith("net.minecraft") && !pkg.startsWith("net.fabricmc") &&
                    !pkg.startsWith("net.neoforged.") && !pkg.startsWith("com.mojang.") && !pkg.startsWith("java.") &&
                    !pkg.startsWith("com.llamalad7.mixinextras") && !pkg.startsWith("org.spongepowered") && !pkg.startsWith("cpw.mods") &&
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
            // A static field reached through a primary still evaluates the primary.
            if (!(value instanceof IdentifierTree) && !(value instanceof MemberSelectTree sel &&
                    !typeName(sel.getExpression()).isEmpty())) return null;
            return symbol(value) instanceof VariableElement v ? v.getConstantValue() : null;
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
            replace(node, value, rule, value);
        }

        void moveToInitializer(Tree declaration, String retained, String code, String rule) {
            String statement = "        " + code + "\n";
            replace(declaration, retained, rule, retained.isEmpty() ? statement : retained + "\n" + statement);
            initializer.append(statement);
        }

        private void replace(Tree node, String value, String rule, String after) {
            int from = start(node), to = end(node);
            require(from >= 0 && to > from, SCOPE, node, "Missing lexical range");
            String original = text.substring(from, to);
            require(!original.contains("/*") && !original.contains("//"), SCOPE, node,
                    "A comment or ambiguous delimiter would move with this rewrite");
            // Inner symbol edits have already been consumed by render() for retained subtrees.
            edits.removeIf(e -> e.start >= from && e.end <= to);
            edit(new Edit(from, to, value, rule, after));
        }

        void addEntrypoint(int offset, String api, String method, boolean isMain) {
            String clause = " implements net.fabricmc.api." + api + " ";
            edit(new Edit(offset, offset, clause, API, clause));
            int close = end(type) - 1;
            String prefix = "\n    @Override public void " + method + "() {\n";
            // Keep subscriber lambdas in a static context without adding an instance receiver.
            if (!isMain) prefix += "        _mpBind();\n    }\n\n    private static void _mpBind() {\n";
            String suffix = "    }\n";
            edit(new Edit(close, close, prefix + initializer + suffix, API, prefix + suffix));
        }

        private void edit(Edit next) {
            require(edits.stream().noneMatch(e -> next.start < e.end && next.end > e.start),
                    SCOPE, type, "Overlapping edits");
            edits.add(next);
        }

        // Report the final lexical edits only. An enclosing rewrite consumes its nested substitutions.
        void recordEdits(List<SourceEdit> output) {
            edits.stream().sorted(Comparator.comparingInt(Edit::start)).forEach(e -> output.add(
                    new SourceEdit(path, (int) tree.getLineMap().getLineNumber(e.start), e.rule,
                            text.substring(e.start, e.end), e.after)));
        }

        // Target attribution alone cannot distinguish an imported Forge name from a same-package
        // class that would become visible after the import is removed. Account for each source use.
        void consume(Tree node) {
            int from = start(node), to = end(node);
            remainingForge.removeIf(use -> start(use) >= from && end(use) <= to && end(use) > start(use));
        }

        void verifyConsumption() {
            for (Tree use : remainingForge) require(false, SCOPE, use, "Unconverted Forge symbol");
        }

        private boolean jdk(Element symbol, JavacTask task) {
            if (!(symbol instanceof TypeElement type)) return false;
            var module = task.getElements().getModuleOf(type);
            return module != null && module.getQualifiedName().toString().startsWith("java.");
        }

        // Check the executable selected by javac on each side, including overloads,
        // constructor references and fields reached through an expression.
        private void mappedMember(Tree node, Element member, boolean target, JavacTask task) {
            if (!(member instanceof ExecutableElement || member instanceof VariableElement) ||
                    !(member.getEnclosingElement() instanceof TypeElement declaring)) return;
            String owner = declaring.getQualifiedName().toString();
            if (!(target ? TYPES.containsValue(owner) : TYPES.containsKey(owner))) {
                ExpressionTree receiver = node instanceof MemberSelectTree select ? select.getExpression()
                        : node instanceof MemberReferenceTree ref ? ref.getQualifierExpression() : null;
                if (receiver != null) {
                    var mirror = trees.getTypeMirror(TreePath.getPath(tree, receiver));
                    require(mirror != null, SCOPE, node, "Unresolved member receiver");
                    String selected = task.getTypes().erasure(mirror).toString();
                    require(!(target ? TYPES.containsValue(selected) : TYPES.containsKey(selected)),
                            SCOPE, node, "Unreviewed inherited member on " + selected + " from " + owner);
                }
                return;
            }
            java.util.function.Function<String, String> canonical = type -> target ? type : switch (type) {
                case "net.minecraft.client.renderer.entity.EntityRendererProvider.Context" ->
                        "net.minecraft.client.render.entity.EntityRendererFactory.Context";
                case "net.minecraft.network.chat.MutableComponent" -> "net.minecraft.text.MutableText";
                default -> TYPES.getOrDefault(type, type);
            };
            String key = canonical.apply(owner) + "#" + member.getSimpleName();
            if (member instanceof ExecutableElement method) {
                var args = method.getParameters().stream()
                        .map(v -> canonical.apply(task.getTypes().erasure(v.asType()).toString())).toList();
                key += "(" + String.join(",", args) + ")";
            }
            boolean constructor = member.getKind() == ElementKind.CONSTRUCTOR;
            require(constructor != member.getModifiers().contains(Modifier.STATIC) && switch (key) {
                case "net.minecraft.item.Item#<init>(net.minecraft.item.Item.Settings)",
                     "net.minecraft.item.Item.Settings#<init>()",
                     "net.minecraft.block.Block#<init>(net.minecraft.block.AbstractBlock.Settings)",
                     "net.minecraft.block.AbstractBlock.Settings#of(net.minecraft.block.Material)",
                     "net.minecraft.block.Material#STONE",
                     "net.minecraft.text.LiteralText#<init>(java.lang.String)",
                     "net.minecraft.client.option.KeyBinding#<init>(java.lang.String,int,java.lang.String)",
                     "net.minecraft.server.command.CommandManager#literal(java.lang.String)",
                     "net.minecraft.entity.EntityType#SNOWBALL",
                     "net.minecraft.client.render.entity.FlyingItemEntityRenderer#<init>(net.minecraft.client.render.entity.EntityRendererFactory.Context)" -> true;
                default -> false;
            }, SCOPE, node, "No reviewed member mapping for " + key);
            var value = member instanceof ExecutableElement method ? method.getReturnType() : member.asType();
            String valueType = canonical.apply(task.getTypes().erasure(value).toString());
            memberUses.add(new MemberSite(node.getKind(), key + ":" + valueType));
        }

        void checkOwners(JavacTask task, boolean target, List<String> clientEntries, Set<ExecutableElement> listeners) {
            boolean common = target && !clientEntries.contains(typeName(type));
            var listenerNames = new HashSet<Name>();
            for (var listener : listeners) listenerNames.add(listener.getSimpleName());
            for (var imp : tree.getImports()) {
                String name = imp.getQualifiedIdentifier().toString();
                require(!imp.isStatic() && !name.endsWith(".*"), SCOPE, imp, "Wildcard or static import: " + name);
                require(!(target && name.startsWith("net.minecraftforge.")) &&
                        !name.startsWith("org.spongepowered.") && !name.startsWith("com.llamalad7.mixinextras.") && !name.startsWith("net.neoforged.") &&
                        !name.startsWith("cpw.mods.") && (target || !name.startsWith("net.fabricmc.")),
                        SCOPE, imp, "Unexpected loader import " + name);
                require(jdk(symbol(imp.getQualifiedIdentifier()), task) || name.startsWith("net.minecraft.") ||
                        name.startsWith("net.minecraftforge.") || TYPES.containsKey(name) ||
                        (target && name.startsWith("net.fabricmc.")) ||
                        (symbol(imp.getQualifiedIdentifier()) instanceof TypeElement imported && trees.getPath(imported) != null),
                        SCOPE, imp, "Unbound import " + name);
                if (!target && (name.startsWith("net.minecraft.") || name.startsWith("com.mojang.blaze3d."))) {
                    require(TYPES.containsKey(name), SCOPE, imp, "No reviewed Yarn type for " + name);
                }
                if (!target && (name.startsWith("net.minecraftforge.") || TYPES.containsKey(name))) {
                    require(TYPES.containsKey(name) || allowedForge(name), SCOPE, imp, "Unsupported Forge owner " + name);
                    replace(imp, "", SCOPE);
                }
            }
            new TreePathScanner<Void, Void>() {
                @Override public Void visitImport(ImportTree node, Void p) { return null; }
                @Override public Void visitClass(ClassTree node, Void p) {
                    require(node == type, SCOPE, node, "Nested, local or anonymous class");
                    checkName(node.getSimpleName().toString(), node);
                    return super.visitClass(node, p);
                }
                private void checkName(String name, Tree node) {
                    require(target || (!name.startsWith("_mp") && !name.equals("net") && !name.equals("java")),
                            SCOPE, node, "Generated name capture: " + name);
                }
                @Override public Void visitMethod(MethodTree node, Void p) {
                    checkName(node.getName().toString(), node);
                    return super.visitMethod(node, p);
                }
                // javac has attributed every unit. Check the selected executable, even for references
                // in another file that precedes the subscriber in traversal order.
                private void checkListener(Tree node, Name name, TreePath selected) {
                    if (!listenerNames.contains(name)) return;
                    Element symbol = trees.getElement(selected);
                    require(symbol instanceof ExecutableElement, SCOPE, node, "Unresolved executable");
                    require(!listeners.contains(symbol), API, node, "Reference to a removed @SubscribeEvent listener");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    var select = node.getMethodSelect();
                    Name name = select instanceof IdentifierTree id ? id.getName() : ((MemberSelectTree) select).getIdentifier();
                    checkListener(node, name, new TreePath(getCurrentPath(), select));
                    return super.visitMethodInvocation(node, p);
                }
                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    mappedMember(node, trees.getElement(getCurrentPath()), target, task);
                    checkListener(node, node.getName(), getCurrentPath());
                    return super.visitMemberReference(node, p);
                }
                @Override public Void visitTypeParameter(TypeParameterTree node, Void p) {
                    checkName(node.getName().toString(), node);
                    return super.visitTypeParameter(node, p);
                }
                @Override public Void visitVariable(VariableTree node, Void p) {
                    checkName(node.getName().toString(), node);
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
                @Override public Void visitNewClass(NewClassTree node, Void p) {
                    mappedMember(node, trees.getElement(getCurrentPath()), target, task);
                    return super.visitNewClass(node, p);
                }
                private boolean check(Tree node) {
                    Element element = trees.getElement(getCurrentPath());
                    mappedMember(node, element, target, task);
                    if (!target && element instanceof VariableElement field && field.getKind() == ElementKind.FIELD &&
                            field.asType() instanceof DeclaredType declared) {
                        String owner = declared.asElement().toString();
                        if (owner.equals("net.minecraftforge.registries.RegistryObject")) {
                            var parent = getCurrentPath().getParentPath();
                            require(parent.getLeaf() instanceof MemberSelectTree select &&
                                    select.getExpression() == node && select.getIdentifier().contentEquals("get") &&
                                    parent.getParentPath().getLeaf() instanceof MethodInvocationTree call &&
                                    call.getMethodSelect() == select && call.getArguments().isEmpty(),
                                    REGISTRY, node, "RegistryObject may only be read through get()");
                        } else if (owner.equals("net.minecraftforge.registries.DeferredRegister")) {
                            remainingForge.add(node);
                        }
                    }
                    if (!(element instanceof TypeElement t)) return false;
                    String owner = t.getQualifiedName().toString();
                    if (!target && owner.startsWith("net.minecraftforge.")) remainingForge.add(node);
                    require(!common || (!owner.startsWith("net.minecraft.client.") &&
                            !owner.startsWith("net.fabricmc.fabric.api.client.") && !clientEntries.contains(owner)),
                            SCOPE, node, "Client dependency in common code: " + owner);
                    require(!owner.startsWith("org.spongepowered.") && !owner.startsWith("com.llamalad7.mixinextras.") && !owner.startsWith("net.neoforged.") &&
                            !owner.startsWith("cpw.mods.") && (target || !owner.startsWith("net.fabricmc.")) &&
                            (!owner.startsWith("net.minecraftforge.") || (!target && allowedForge(owner))),
                            SCOPE, node, "Unsupported loader symbol " + owner);
                    require(jdk(t, task) || owner.startsWith("net.minecraft.") ||
                            owner.startsWith("net.minecraftforge.") || TYPES.containsKey(owner) ||
                            (target && owner.startsWith("net.fabricmc.")) || trees.getPath(t) != null,
                            SCOPE, node, "Unbound external type " + owner);
                    if (!target && (owner.startsWith("net.minecraft.") || owner.startsWith("com.mojang.blaze3d."))) {
                        require(TYPES.containsKey(owner), SCOPE, node, "No reviewed Yarn type for " + owner);
                    }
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
                    "net.minecraftforge.client.ClientRegistry",
                    "net.minecraftforge.client.event.RenderGameOverlayEvent",
                    "net.minecraftforge.client.event.RenderGameOverlayEvent.ElementType",
                    "net.minecraftforge.client.event.EntityRenderersEvent").contains(name)
                    || RegistryPass.OWNERS.contains(name) || SubscriberPass.EVENTS.contains(name);
        }
    }
}
