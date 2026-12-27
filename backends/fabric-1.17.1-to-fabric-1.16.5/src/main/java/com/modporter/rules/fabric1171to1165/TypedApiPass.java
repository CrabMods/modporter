package com.modporter.rules.fabric1171to1165;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.*;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/** Attribute both complete projects in memory. Never run processors, emit classes or use the host classpath. */
final class TypedApiPass {
    private static final String STACK = "net.minecraft.item.ItemStack";
    private static final String MIXIN_PACKAGE = "org.spongepowered.asm.mixin";
    private static final String CAPTURE = "modporter$requireNonNullElse";
    private static final String NULL_CHECK = "java.util.Objects.requireNonNull";
    private static final String NULL_CHECK_SYMBOL =
            "java.util.Objects#requireNonNull(java.lang.Object,java.lang.String)java.lang.Object";
    private static final String HELPER = """

                private static <T> T modporter$requireNonNullElse(T value, T defaultValue) {
                    return value != null ? value : java.util.Objects.requireNonNull(defaultValue, "defaultObj");
                }
            """;

    private record Edit(int start, int end, String replacement) {}
    private record Expected(int end, String symbol) {}

    static final class UnprovenNullCheck extends IllegalArgumentException {
        final String file;

        UnprovenNullCheck(String file) {
            super("Generated null check must bind to java.util.Objects.requireNonNull(Object, String)");
            this.file = file;
        }
    }

    private static final class Source extends SimpleJavaFileObject {
        final String path;
        final String text;

        Source(String path, String text) {
            super(Path.of(path).toAbsolutePath().toUri(), Kind.SOURCE);
            this.path = path;
            this.text = text;
        }

        @Override public CharSequence getCharContent(boolean ignored) { return text; }
    }

    static Map<String, String> rewrite(Map<String, String> sources, List<Path> sourceCp, List<Path> targetCp,
                                       Map<String, String> types, Map<String, String> methods) throws IOException {
        Map<String, String> planned = new LinkedHashMap<>();
        Map<String, List<Expected>> bindings = new HashMap<>();
        inspect(sources, sourceCp, 16, (unit, trees, model, source) -> {
            var scan = new References(unit, trees, model, source, types, methods, true);
            scan.scan(unit, null);
            planned.put(source.path, scan.render());
            bindings.put(source.path, scan.expected());
        });
        inspect(planned, targetCp, 8, (unit, trees, model, source) -> {
            var scan = new References(unit, trees, model, source, Map.of(), Map.of(), false);
            scan.scan(unit, null);
            for (var expected : bindings.get(source.path)) {
                if (!expected.symbol.equals(scan.symbols.get(expected.end))) {
                    if (expected.symbol.equals(NULL_CHECK_SYMBOL)) throw new UnprovenNullCheck(source.path);
                    throw new IllegalArgumentException(source.path + ": target changes lexical owner or signature of "
                            + expected.symbol + " at offset " + expected.end);
                }
            }
        });
        return planned;
    }

    private interface Inspect {
        void accept(CompilationUnitTree unit, Trees trees, Types types, Source source);
    }

    private static void inspect(Map<String, String> inputs, List<Path> cp, int release, Inspect inspect) throws IOException {
        JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var files = new LinkedHashMap<URI, Source>();
        inputs.forEach((path, text) -> {
            Source file = new Source(path, text);
            if (files.put(file.toUri(), file) != null) throw new IllegalArgumentException("Duplicate source " + path);
        });
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, cp);
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var options = List.of("--release", Integer.toString(release), "-proc:none", "-implicit:none", "-Xlint:-options");
            var task = (JavacTask) compiler.getTask(new StringWriter(), manager, diagnostics, options, null, files.values());
            var units = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    var input = d.getSource() == null ? null : files.get(d.getSource().toUri());
                    throw new IllegalArgumentException("Java " + release + " " + (input == null ? "project" : input.path)
                            + ":" + d.getLineNumber() + ": " + d.getMessage(Locale.ROOT));
                }
            }
            if (units.size() != inputs.size()) throw new IllegalArgumentException("Incomplete attribution");
            Trees trees = Trees.instance(task);
            for (var unit : units) {
                inspect.accept(unit, trees, task.getTypes(), Objects.requireNonNull(files.get(unit.getSourceFile().toUri())));
            }
        }
    }

    private static final class References extends TreePathScanner<Void, Void> {
        final CompilationUnitTree unit;
        final Trees trees;
        final Types model;
        final Source source;
        final Map<String, String> types;
        final Map<String, String> methods;
        final boolean planning;
        final Map<Integer, String> symbols = new TreeMap<>();
        final List<Expected> inserted = new ArrayList<>();
        final List<Edit> edits = new ArrayList<>();
        final Set<ClassTree> helpers = Collections.newSetFromMap(new IdentityHashMap<>());

        References(CompilationUnitTree unit, Trees trees, Types model, Source source,
                   Map<String, String> types, Map<String, String> methods, boolean planning) {
            this.unit = unit;
            this.trees = trees;
            this.model = model;
            this.source = source;
            this.types = types;
            this.methods = methods;
            this.planning = planning;
        }

        int start(Tree node) { return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit, node)); }
        int end(Tree node) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, node)); }

        void require(boolean ok, Tree node, String reason) {
            if (!ok) throw new IllegalArgumentException(source.path + ":" + unit.getLineMap().getLineNumber(start(node))
                    + ": " + reason);
        }

        @Override public Void visitCompilationUnit(CompilationUnitTree node, Void unused) {
            String pkg = node.getPackageName() == null ? "" : node.getPackageName().toString();
            require(!platform(pkg + ".") && !mixin(pkg), node,
                    "Project source cannot supply SDK owners");
            return super.visitCompilationUnit(node, unused);
        }

        @Override public Void visitClass(ClassTree node, Void unused) {
            require(node.getKind() != Tree.Kind.RECORD, node, "Java records require an explicit Java 8 design");
            return super.visitClass(node, unused);
        }

        @Override public Void visitBindingPattern(BindingPatternTree node, Void unused) {
            throw new IllegalArgumentException(source.path + ": pattern matching is not supported on Java 8");
        }

        @Override public Void visitAnnotation(AnnotationTree node, Void unused) {
            Element owner = trees.getElement(new TreePath(getCurrentPath(), node.getAnnotationType()));
            require(owner instanceof TypeElement t && !mixin(t.getQualifiedName().toString()),
                    node, "Unmapped Mixin target or annotation");
            return super.visitAnnotation(node, unused);
        }

        @Override public Void visitImport(ImportTree node, Void unused) {
            String name = node.getQualifiedIdentifier().toString();
            require(!mixin(name) &&
                    !(platform(name) && (node.isStatic() || name.endsWith(".*"))), node,
                    "Unmapped Mixin, wildcard or static SDK import");
            return super.visitImport(node, unused);
        }

        @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
            Element e = trees.getElement(getCurrentPath());
            require(e != null && !platform(e.getEnclosingElement().toString()), node,
                    "Unreviewed SDK method reference");
            return super.visitMemberReference(node, unused);
        }

        @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
            reference(node, node.getName().toString());
            return super.visitIdentifier(node, unused);
        }

        @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
            reference(node, node.getIdentifier().toString());
            return super.visitMemberSelect(node, unused);
        }

        private static boolean mixin(String name) {
            return name.equals(MIXIN_PACKAGE) || name.startsWith(MIXIN_PACKAGE + ".");
        }

        private static boolean platform(String name) {
            return name.startsWith("net.minecraft.") || name.startsWith("net.fabricmc.");
        }

        private String type(TypeMirror type) {
            String name = model.erasure(type).toString();
            return types.getOrDefault(name, name);
        }

        private String signature(ExecutableElement method) {
            return method.getParameters().stream().map(p -> type(p.asType())).collect(Collectors.joining(",", "(", ")"))
                    + type(method.getReturnType());
        }

        // A name is editable only at a javac-attributed token. The Java 8 scan
        // checks the resulting owner and erased descriptor at the translated offset.
        private void reference(Tree node, String token) {
            int end = end(node);
            if (end < 0) return; // compiler-inserted super() has no source token
            Element e = trees.getElement(getCurrentPath());
            if (e instanceof TypeElement t) {
                String name = t.getQualifiedName().toString();
                if (!platform(name)) return;
                String target = types.getOrDefault(name, name);
                symbols.put(end, target);
                if (!name.equals(target)) rename(node, token, target.substring(target.lastIndexOf('.') + 1));
                return;
            }
            if (e == null || !(e.getEnclosingElement() instanceof TypeElement owner)) return;
            String name = owner.getQualifiedName().toString();
            if (e instanceof ExecutableElement method) {
                if (planning && name.equals("java.util.Objects") && token.equals("requireNonNullElse")) {
                    capture(node);
                    return;
                }
                // A field chain can compile with the same spelling and erased signature.
                // Only record the JDK static method selected through its declaring type.
                if (!planning && token.equals("requireNonNull") && name.equals("java.util.Objects")
                        && owner.getEnclosingElement() instanceof PackageElement
                        && method.getModifiers().contains(Modifier.STATIC)
                        && node instanceof MemberSelectTree select
                        && owner.equals(trees.getElement(new TreePath(getCurrentPath(), select.getExpression())))) {
                    symbols.put(end, name + "#" + token + signature(method));
                    return;
                }
                if (!platform(name) && !token.equals(CAPTURE)) return;
                String target = name.equals(STACK) ? methods.getOrDefault(token, token) : token;
                if (!target.equals(token)) {
                    require(!method.getModifiers().contains(Modifier.STATIC) && validStackMethod(method, token), node,
                            "Unsupported ItemStack overload");
                    rename(node, token, target);
                }
                symbols.put(end, types.getOrDefault(name, name) + "#" + target + signature(method));
            } else if (e instanceof VariableElement field && platform(name)) {
                symbols.put(end, types.getOrDefault(name, name) + "#" + token + ":" + type(field.asType()));
            }
        }

        private boolean validStackMethod(ExecutableElement method, String token) {
            String tag = types.getOrDefault("net.minecraft.nbt.NbtCompound", "net.minecraft.nbt.NbtCompound");
            return signature(method).equals(switch (token) {
                case "getNbt", "getOrCreateNbt" -> "()" + tag;
                case "getSubNbt", "getOrCreateSubNbt" -> "(java.lang.String)" + tag;
                case "setNbt" -> "(" + tag + ")void";
                default -> throw new IllegalArgumentException("Unreviewed method " + token);
            });
        }

        private void rename(Tree node, String token, String target) {
            int end = end(node);
            int start = end - token.length();
            require(start >= start(node) && source.text.startsWith(token, start), node, "Unproven token span");
            edits.add(new Edit(start, end, target));
        }

        // Passing both argument expressions unchanged captures them once, left to
        // right, even when the first is non-null. Do not discard a receiver evaluation.
        private void capture(Tree node) {
            TreePath parent = getCurrentPath().getParentPath();
            require(node instanceof MemberSelectTree && parent.getLeaf() instanceof MethodInvocationTree call
                    && call.getMethodSelect() == node && call.getTypeArguments().isEmpty() && call.getArguments().size() == 2,
                    node, "Only an ordinary Objects.requireNonNullElse call is proven");
            var qualifier = ((MemberSelectTree) node).getExpression();
            var binding = trees.getElement(new TreePath(getCurrentPath(), qualifier));
            String spelling = source.text.substring(start(node), end(node));
            require(binding instanceof TypeElement && (spelling.equals("Objects.requireNonNullElse") ||
                    spelling.equals("java.util.Objects.requireNonNullElse")), node, "Receiver, comments or qualification would be lost");
            TreePath enclosing = parent;
            while (enclosing != null && !(enclosing.getLeaf() instanceof ClassTree)) enclosing = enclosing.getParentPath();
            require(enclosing != null && enclosing.getLeaf().getKind() == Tree.Kind.CLASS &&
                    enclosing.getParentPath().getLeaf() == unit && !source.text.contains(CAPTURE),
                    node, "Helper needs an unambiguous top-level class");
            var clazz = (ClassTree) enclosing.getLeaf();
            String owner = ((TypeElement) trees.getElement(enclosing)).getQualifiedName().toString();
            if (helpers.add(clazz)) {
                int pos = end(clazz) - 1;
                require(pos >= 0 && source.text.charAt(pos) == '}', node, "Unknown class boundary");
                edits.add(new Edit(pos, pos, HELPER));
            }
            edits.add(new Edit(start(node), end(node), CAPTURE));
            symbols.put(end(node), owner + "#" + CAPTURE + "(java.lang.Object,java.lang.Object)java.lang.Object");
        }

        String render() {
            edits.sort(Comparator.comparingInt(Edit::start));
            StringBuilder out = new StringBuilder();
            int cursor = 0;
            for (var edit : edits) {
                if (edit.start < cursor) throw new IllegalArgumentException("Overlapping edits in " + source.path);
                out.append(source.text, cursor, edit.start);
                if (edit.replacement.equals(HELPER)) {
                    int check = HELPER.indexOf(NULL_CHECK);
                    if (check < 0) throw new IllegalStateException("Missing helper null check");
                    inserted.add(new Expected(out.length() + check + NULL_CHECK.length(), NULL_CHECK_SYMBOL));
                }
                out.append(edit.replacement);
                cursor = edit.end;
            }
            return out.append(source.text, cursor, source.text.length()).toString();
        }

        List<Expected> expected() {
            var result = new ArrayList<>(inserted);
            int next = 0, delta = 0;
            for (var entry : symbols.entrySet()) {
                while (next < edits.size() && edits.get(next).end <= entry.getKey()) {
                    var edit = edits.get(next++);
                    delta += edit.replacement.length() - (edit.end - edit.start);
                }
                result.add(new Expected(entry.getKey() + delta, entry.getValue()));
            }
            return result;
        }
    }
}
