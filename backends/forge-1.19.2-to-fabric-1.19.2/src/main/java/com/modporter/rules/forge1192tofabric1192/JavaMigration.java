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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.*;
import java.util.regex.Pattern;

/** Attribute both snapshots against their own locked classpaths. No processors or class output. */
final class JavaMigration {
    static final String API = "forge1192-fabric1192.entrypoint";
    static final String SCOPE = "forge1192-fabric1192.scope";
    static final String REGISTRY = "forge1192-fabric1192.registry";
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
    // javac symbols are local to this attribution. Resolve all declarations before checking cross-file reads.
    final Set<Element> handles = new HashSet<>(), retired = new HashSet<>();
    private final Map<TypeElement, String> initializers = new LinkedHashMap<>();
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
                    // A file-manager diagnostic may point at a host SDK or include its absolute path.
                    var source = d.getSource();
                    String path = "src/main/java";
                    if (source != null && "mem".equals(source.toUri().getScheme())) {
                        String candidate = source.toUri().getPath().substring(1);
                        if (sources.containsKey(candidate)) path = candidate;
                    }
                    throw new Refusal(SCOPE, path, (int) Math.max(1, d.getLineNumber()),
                            (target ? "Fabric target" : "Forge source") + " rejected: " + d.getCode() +
                                    diagnosticSymbol(sources.get(path), d.getPosition()));
                }
            }
            var originals = new ArrayList<Unit>();
            for (var tree : units) {
                String path = tree.getSourceFile().toUri().getPath().substring(1);
                var unit = new Unit(tree, Trees.instance(task), path, sources.get(path));
                unit.checkOwners(task, target, client);
                compareMembers(unit, target);
                if (!target) {
                    convert(unit);
                    originals.add(unit);
                }
            }
            for (Unit unit : originals) {
                verifyInitializerOverloads(unit, task);
                unit.verifyUses(handles, retired);
                output.put(unit.path, unit.render(0, unit.text.length()));
                unit.report(edits, matches);
            }
        }
        return output;
    }

    private static String diagnosticSymbol(String source, long position) {
        if (source == null || position < 0 || position > source.length()) return "";
        int from = (int) position, to = from;
        while (from > 0 && (Character.isJavaIdentifierPart(source.charAt(from - 1)) ||
                source.charAt(from - 1) == '.')) from--;
        while (to < source.length() && (Character.isJavaIdentifierPart(source.charAt(to)) ||
                source.charAt(to) == '.')) to++;
        return from == to ? "" : " at " + source.substring(from, to);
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
        if (isMain) {
            unit.require(entry == null && args.keySet().equals(Set.of("value")) &&
                    id.equals(unit.constant(args.get("value"))), API, annotation, "Expected a unique matching @Mod id");
            entry = qualified;
            new RegistryPass(unit, id, this).convert();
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
        unit.consumed.add(annotation);
        String method = isClient ? "onInitializeClient" : "onInitialize";
        initializers.put((TypeElement) unit.symbol(type), method);
        unit.replace(annotation, "", API);
        String api = isClient ? "ClientModInitializer" : "ModInitializer";
        unit.addEntrypoint(header.end() - 1, api, method);
        matches.add(API);
    }

    // A new exact overload can capture a zero-argument call even when both snapshots type-check.
    // Check after collecting every entrypoint: an earlier helper can inherit the new overload too.
    private void verifyInitializerOverloads(Unit unit, JavacTask task) {
        TypeElement owner = (TypeElement) unit.symbol(unit.type);
        for (var initializer : initializers.entrySet()) {
            if (!task.getTypes().isSubtype(owner.asType(), initializer.getKey().asType())) continue;
            for (Element member : task.getElements().getAllMembers(owner)) {
                if (member instanceof ExecutableElement method && method.getSimpleName().contentEquals(initializer.getValue()) &&
                        (method.getParameters().isEmpty() || (method.getParameters().size() == 1 && method.isVarArgs()))) {
                    Tree location = owner.equals(method.getEnclosingElement()) ? unit.trees.getTree(method) : unit.type;
                    unit.require(false, API, location, "Existing overload accepts zero arguments: " + initializer.getValue());
                }
            }
        }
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
        final List<MemberSite> memberUses = new ArrayList<>();
        final CompilationUnitTree tree;
        final Trees trees;
        final String path, text;
        final ClassTree type;
        final Set<Tree> consumed = Collections.newSetFromMap(new IdentityHashMap<>());
        // Report moved bodies once at their source declarations, separately from the generated shell.
        private record Edit(int start, int end, String value, String rule, String after) {}
        private final StringBuilder initializer = new StringBuilder();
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
                    !pkg.startsWith("com.llamalad7.mixinextras") && !pkg.startsWith("org.spongepowered") && !pkg.startsWith("cpw.mods") &&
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

        void replace(Tree node, String value, String rule) {
            replace(node, value, rule, value);
        }

        void moveToInitializer(Tree declaration, String code, String rule) {
            replace(declaration, "", rule, code);
            initializer.append(code);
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

        void addEntrypoint(int offset, String api, String method) {
            String clause = " implements net.fabricmc.api." + api + " ";
            edit(new Edit(offset, offset, clause, API, clause));
            int close = end(type) - 1;
            String prefix = "\n    @Override public void " + method + "() {\n", suffix = "\n    }\n";
            edit(new Edit(close, close, prefix + initializer + suffix, API, prefix + suffix));
        }

        private void edit(Edit next) {
            require(edits.stream().noneMatch(e -> next.start < e.end && next.end > e.start),
                    SCOPE, type, "Overlapping edits");
            edits.add(next);
        }

        void report(List<SourceEdit> output, List<String> matches) {
            edits.stream().sorted(Comparator.comparingInt(Edit::start)).forEach(e -> {
                output.add(new SourceEdit(path, (int) tree.getLineMap().getLineNumber(e.start),
                        e.rule, text.substring(e.start, e.end), e.after));
                if (SCOPE.equals(e.rule)) matches.add(SCOPE);
            });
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
                     "net.minecraft.block.Material#WOOD", "net.minecraft.block.Material#GLASS",
                     "net.minecraft.block.Material#METAL", "net.minecraft.text.Text#literal(java.lang.String)",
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

        void checkOwners(JavacTask task, boolean target, List<String> clientEntries) {
            boolean common = target && !clientEntries.contains(typeName(type));
            for (var imp : tree.getImports()) {
                String name = imp.getQualifiedIdentifier().toString();
                require(!imp.isStatic() && !name.endsWith(".*"), SCOPE, imp, "Wildcard or static import: " + name);
                require(!(target && name.startsWith("net.minecraftforge.")) && !name.startsWith("org.spongepowered.") && !name.startsWith("com.llamalad7.mixinextras.") && !name.startsWith("net.neoforged.") &&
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
                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    mappedMember(node, trees.getElement(getCurrentPath()), target, task);
                    return super.visitMemberReference(node, p);
                }
                @Override public Void visitNewClass(NewClassTree node, Void p) {
                    mappedMember(node, trees.getElement(getCurrentPath()), target, task);
                    return super.visitNewClass(node, p);
                }
                private boolean check(Tree node) {
                    Element element = trees.getElement(getCurrentPath());
                    mappedMember(node, element, target, task);
                    if (!(element instanceof TypeElement t)) return false;
                    String owner = t.getQualifiedName().toString();
                    require(!common || (!owner.startsWith("net.minecraft.client.") &&
                            !owner.startsWith("com.mojang.blaze3d.") &&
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
