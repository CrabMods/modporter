package com.modporter.rules.fabric1165to1171;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Attribute the complete source set twice. No generation, processors or ambient application classpath. */
final class Fabric1165Java {
    private static final String STACK = "net.minecraft.item.ItemStack";
    private static final String LOADER = "net.fabricmc.loader.api.FabricLoader";
    private static final String COMPOUND = "net.minecraft.nbt.NbtCompound";
    private static final Map<String, String> STACK_CALLS = Map.of(
        "getTag", "()" + COMPOUND, "getOrCreateTag", "()" + COMPOUND, "hasTag", "()boolean",
        "setTag", "(" + COMPOUND + ")void", "getSubTag", "(java.lang.String)" + COMPOUND,
        "getOrCreateSubTag", "(java.lang.String)" + COMPOUND, "removeSubTag", "(java.lang.String)void"
    );

    private record Edit(int start, int end, String text) {}
    private record Analysis(Map<String, String> text, Map<String, List<String>> bindings) {}

    private static final class Source extends SimpleJavaFileObject {
        final String text;
        Source(String path, String text) {
            super(URI.create("mem:///" + path.replace(" ", "%20")), Kind.SOURCE);
            this.text = text;
        }
        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return text; }
    }

    static Map<String, String> plan(Map<String, String> sources, List<Path> source, List<Path> target,
                                    Map<String, String> types, Map<String, String> methods) throws IOException {
        var before = analyze(sources, source, 8, types, methods);
        var after = analyze(before.text(), target, 16, types, methods);
        for (String file : sources.keySet()) {
            if (!before.bindings().get(file).equals(after.bindings().get(file))) {
                throw new IllegalArgumentException(file + ": lexical owner, overload or type changed under Java 16");
            }
        }
        return before.text();
    }

    private static Analysis analyze(Map<String, String> sources, List<Path> classpath, int release,
                                    Map<String, String> types, Map<String, String> methods) throws IOException {
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var output = new LinkedHashMap<String, String>();
        var bindings = new LinkedHashMap<String, List<String>>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var input = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
            var options = List.of("--release", Integer.toString(release), "-proc:none", "-implicit:none", "-Xlint:-options");
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, options, null, input);
            var trees = Trees.instance(task);
            var units = task.parse();
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    throw new IllegalArgumentException("Java " + release + " attribution failed: " + d);
                }
            }
            for (var unit : units) {
                var file = unit.getSourceFile().toUri().getPath().substring(1);
                var text = Objects.requireNonNull(sources.get(file), "Unbound source unit");
                String pkg = unit.getPackageName() == null ? "" : unit.getPackageName().toString() + ".";
                if (List.of("java.", "javax.", "net.minecraft.", "net.fabricmc.", "org.spongepowered.", "jdk.", "sun.")
                        .stream().anyMatch(pkg::startsWith)) {
                    throw new IllegalArgumentException("Project shadows an SDK package: " + pkg);
                }
                var visitor = new Visitor(unit, trees, task.getTypes(), release == 8, types, methods, text);
                visitor.scan(unit, null);
                output.put(file, visitor.apply());
                bindings.put(file, visitor.trace);
            }
        }
        if (!output.keySet().equals(sources.keySet())) throw new IllegalArgumentException("Incomplete Java analysis");
        return new Analysis(output, bindings);
    }

    private static final class Visitor extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final Trees trees;
        private final Types types;
        private final boolean source;
        private final Map<String, String> names;
        private final Map<String, String> methods;
        private final String text;
        private final List<Edit> edits = new ArrayList<>();
        private final List<String> trace = new ArrayList<>();

        Visitor(CompilationUnitTree unit, Trees trees, Types types, boolean source,
                Map<String, String> names, Map<String, String> methods, String text) {
            this.unit = unit;
            this.trees = trees;
            this.types = types;
            this.source = source;
            this.names = names;
            this.methods = methods;
            this.text = text;
        }

        private IllegalArgumentException refuse(String why) {
            long offset = trees.getSourcePositions().getStartPosition(unit, getCurrentPath().getLeaf());
            return new IllegalArgumentException(unit.getSourceFile().getName() + ":" +
                (offset < 0 ? 1 : unit.getLineMap().getLineNumber(offset)) + ": " + why);
        }

        private void edit(Tree tree, String old, String replacement) {
            int end = Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, tree));
            int start = end - old.length();
            if (start < 0 || !text.regionMatches(start, old, 0, old.length()) ||
                    (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1)))) {
                throw refuse("Unproven identifier range for " + old);
            }
            edits.add(new Edit(start, end, replacement));
        }

        String apply() {
            var result = new StringBuilder(text);
            int limit = text.length();
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            for (var e : edits) {
                if (e.end() > limit) throw new IllegalArgumentException("Overlapping Java edits");
                result.replace(e.start(), e.end(), e.text());
                limit = e.start();
            }
            return result.toString();
        }

        private String mapped(String name) {
            if (!source && names.containsKey(name)) throw refuse("Residual legacy NBT type " + name);
            return source ? names.getOrDefault(name, name) : name;
        }

        private String type(TypeMirror mirror) {
            String erased = types.erasure(mirror).toString();
            int array = erased.indexOf('[');
            return array < 0 ? mapped(erased) : mapped(erased.substring(0, array)) + erased.substring(array);
        }

        private String signature(ExecutableElement method) {
            return method.getParameters().stream().map(p -> type(p.asType())).collect(Collectors.joining(",", "(", ")"))
                + type(method.getReturnType());
        }

        private void guard(String owner, String member) {
            for (var prefix : List.of("net.minecraft.block.", "net.minecraft.entity.", "net.minecraft.client.render.",
                    "net.minecraft.client.model.", "com.mojang.blaze3d.", "net.fabricmc.fabric.api.client.render",
                    "net.fabricmc.fabric.api.block", "net.fabricmc.fabric.api.object.builder.v1.block",
                    "net.fabricmc.fabric.api.object.builder.v1.entity", "org.spongepowered.asm.",
                    "java.lang.reflect.", "java.lang.invoke.", "sun.", "com.sun.", "jdk.internal.")) {
                if (owner.startsWith(prefix)) throw refuse("Unreviewed API " + owner);
            }
            if ((owner.equals("java.lang.Class") && (member.startsWith("getDeclared") ||
                    Set.of("forName", "getMethod", "getField", "getConstructor", "newInstance").contains(member))) ||
                    (owner.equals("java.lang.ClassLoader") && member.equals("loadClass"))) {
                throw refuse("Unverified reflective access " + owner + "." + member);
            }
        }

        private void reference(Tree tree, String spelling) {
            Element symbol = trees.getElement(getCurrentPath());
            if (symbol == null) {
                // A package prefix, array.length and the class literal suffix have no callable owner.
                if (names.keySet().stream().anyMatch(n -> n.endsWith("." + spelling)) ||
                        STACK_CALLS.containsKey(spelling) || methods.containsKey(spelling)) {
                    throw refuse("Unresolved owner of " + spelling);
                }
                return;
            }
            if (symbol instanceof TypeElement t) {
                String owner = t.getQualifiedName().toString();
                guard(owner, "");
                String target = mapped(owner);
                trace.add("type " + target);
                if (!target.equals(owner)) {
                    if (!t.getSimpleName().contentEquals(spelling)) throw refuse("Indirect type name " + spelling);
                    edit(tree, spelling, target.substring(target.lastIndexOf('.') + 1));
                }
            } else if (symbol instanceof ExecutableElement method) {
                callable(tree, method, spelling);
            } else if (symbol.getKind().isField() && symbol.getEnclosingElement() instanceof TypeElement t) {
                String owner = t.getQualifiedName().toString();
                guard(owner, spelling);
                trace.add("field " + mapped(owner) + "#" + spelling + ":" + type(symbol.asType())
                    + symbol.getModifiers().contains(Modifier.STATIC));
            }
        }

        private void callable(Tree tree, ExecutableElement method, String spelling) {
            if (!(method.getEnclosingElement() instanceof TypeElement declaration)) throw refuse("Missing method owner");
            String owner = declaration.getQualifiedName().toString();
            String name = method.getSimpleName().toString();
            String descriptor = signature(method);
            boolean isStatic = method.getModifiers().contains(Modifier.STATIC);
            guard(owner, name);
            boolean stack = owner.equals(STACK) && STACK_CALLS.containsKey(name);
            boolean loader = owner.equals(LOADER) && Set.of("getConfigDirectory", "getGameDirectory").contains(name);
            if (stack || loader) {
                TreePath parent = getCurrentPath().getParentPath();
                if (!source || !methods.containsKey(name) || isStatic || !spelling.equals(name) ||
                        !(tree instanceof MemberSelectTree select) ||
                        !(parent.getLeaf() instanceof MethodInvocationTree call) || call.getMethodSelect() != tree ||
                        !call.getTypeArguments().isEmpty() || method.isVarArgs() ||
                        !descriptor.equals(stack ? STACK_CALLS.get(name) : "()java.io.File")) {
                    throw refuse("Unproven method, reference or overload " + owner + "." + name);
                }
                var receiver = new TreePath(getCurrentPath(), select.getExpression());
                if (!type(trees.getTypeMirror(receiver)).equals(owner)) throw refuse("Indirect receiver of " + name);
                String renamed = methods.get(name);
                if (loader) {
                    if (!(select.getExpression() instanceof MethodInvocationTree factory) ||
                            !(factory.getMethodSelect() instanceof MemberSelectTree getter) ||
                            !(trees.getElement(receiver) instanceof ExecutableElement factoryMethod) ||
                            !factoryMethod.getEnclosingElement().equals(declaration) ||
                            !factoryMethod.getSimpleName().contentEquals("getInstance") ||
                            !factoryMethod.getModifiers().contains(Modifier.STATIC) || !factory.getArguments().isEmpty() ||
                            !(trees.getElement(new TreePath(new TreePath(receiver, getter), getter.getExpression()))
                                instanceof TypeElement qualifier) || !qualifier.equals(declaration)) {
                        throw refuse("Expected a direct FabricLoader.getInstance() receiver");
                    }
                    edits.add(new Edit(end(call), end(call), ".toFile()"));
                    trace.add("java.nio.file.Path#toFile()java.io.File:false");
                    descriptor = "()java.nio.file.Path";
                }
                // Capture the invocation once by keeping its original receiver and argument spans.
                // Only the bound selector changes. No expression is copied, reordered or re-evaluated.
                edit(tree, name, renamed);
                name = renamed;
            }
            trace.add(mapped(owner) + "#" + name + descriptor + ":" + isStatic);
        }

        private int end(Tree tree) {
            int end = Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, tree));
            if (end <= 0 || text.charAt(end - 1) != ')') throw refuse("Unproven end of call");
            return end;
        }

        @Override public Void visitImport(ImportTree tree, Void p) {
            String name = tree.getQualifiedIdentifier().toString();
            if (name.endsWith(".*") && (tree.isStatic() || name.startsWith("net.minecraft.") ||
                    name.startsWith("net.fabricmc.") || name.startsWith("org.spongepowered."))) {
                throw refuse("Ambiguous wildcard import " + name);
            }
            return super.visitImport(tree, p);
        }

        @Override public Void visitIdentifier(IdentifierTree tree, Void p) {
            reference(tree, tree.getName().toString());
            return super.visitIdentifier(tree, p);
        }

        @Override public Void visitMemberSelect(MemberSelectTree tree, Void p) {
            reference(tree, tree.getIdentifier().toString());
            return super.visitMemberSelect(tree, p);
        }

        @Override public Void visitMemberReference(MemberReferenceTree tree, Void p) {
            reference(tree, tree.getName().toString());
            return super.visitMemberReference(tree, p);
        }

        @Override public Void visitNewClass(NewClassTree tree, Void p) {
            if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement ctor)) throw refuse("Missing constructor");
            callable(tree, ctor, "<init>");
            return super.visitNewClass(tree, p);
        }
    }
}
