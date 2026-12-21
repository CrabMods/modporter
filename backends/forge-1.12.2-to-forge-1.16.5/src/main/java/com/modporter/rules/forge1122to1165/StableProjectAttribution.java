package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.tools.*;

/** Complete preimage/postimage attribution for stable-39 producer contracts. */
final class StableProjectAttribution {
    private StableProjectAttribution() {}

    record Edit(int start, int end, int line, String before, String after) {}
    record Plan(List<Edit> edits, List<String> evidence) {}
    interface Inspector {
        Plan check(Unit unit, boolean legacy);
    }

    record Unit(JavacTask task, Trees trees, CompilationUnitTree declarations, String source) {
        Element element(Tree node) {
            return Objects.requireNonNull(trees.getElement(
                Objects.requireNonNull(TreePath.getPath(declarations, node))));
        }

        TypeElement binary(String name) {
            var type = task.getElements().getTypeElement(name);
            require(type != null && trees.getPath(type) == null &&
                type.getModifiers().contains(Modifier.PUBLIC), "Missing native binary owner: " + name);
            return type;
        }

        Edit span(Tree node, String expected, String replacement) {
            var positions = trees.getSourcePositions();
            int start = Math.toIntExact(positions.getStartPosition(declarations, node));
            int end = Math.toIntExact(positions.getEndPosition(declarations, node));
            require(start >= 0 && end > start && source.substring(start, end).equals(expected),
                "Noncanonical source span or embedded comment: " + expected);
            return new Edit(start, end, Math.toIntExact(declarations.getLineMap().getLineNumber(start)),
                expected, replacement);
        }
    }

    /**
     * The transaction owns these graphs. Each rule still checks its own declarations
     * and all out-of-scope consumers. We share javac attribution, never authorization.
     * Callers check the bytes behind every binary pin before and after projection.
     */
    static final class Session implements AutoCloseable {
        private record Inputs(List<Path> binaries, List<Path> paths, Map<Path, String> texts, boolean legacy) {}
        private final Map<Inputs, Graph> graphs = new LinkedHashMap<>();
        private boolean closed;

        Map<Path, Plan> compile(List<Path> binaries, Map<Path, String> sources, Set<Path> selected,
                                boolean legacy, Inspector inspector) throws IOException {
            return compile(binaries, sources, selected, legacy, inspector, null);
        }

        Map<Path, Plan> compile(List<Path> binaries, Map<Path, String> sources, Set<Path> selected,
                                boolean legacy, Inspector inspector,
                                java.util.function.BiConsumer<Unit, Boolean> verifyAll) throws IOException {
            require(!closed, "The compiler transaction has ended");
            var texts = Collections.unmodifiableMap(new LinkedHashMap<>(sources));
            var key = new Inputs(List.copyOf(binaries), List.copyOf(texts.keySet()), texts, legacy);
            var graph = graphs.get(key);
            if (graph == null) {
                // One source graph, one client projection and one dedicated projection.
                // An unexpected fourth graph must not quietly enable a second migration.
                require(graphs.size() < 3, "Unexpected compiler cohort");
                graph = analyze(key.binaries(), texts, legacy);
                graphs.put(key, graph);
            }
            return graph.inspect(texts, selected, legacy, inspector, verifyAll);
        }

        @Override public void close() throws IOException {
            closed = true;
            IOException failure = null;
            for (var graph : graphs.values()) {
                try { graph.manager().close(); }
                catch (IOException e) {
                    if (failure == null) failure = e;
                    else failure.addSuppressed(e);
                }
            }
            graphs.clear();
            if (failure != null) throw failure;
        }
    }

    private static Graph analyze(List<Path> binaries, Map<Path, String> sources, boolean legacy) throws IOException {
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null);
        try {
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, binaries);
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            manager.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var input = new ArrayList<JavaFileObject>();
            sources.forEach((path, text) -> input.add(new SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored) { return text; }
            }));
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                List.of("--release", "8", "-proc:none", "-implicit:none"), null, input);
            var parsed = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(parsed::add);
            task.analyze();
            for (var result : diagnostics.getDiagnostics()) require(result.getKind() != Diagnostic.Kind.ERROR,
                (legacy ? "Stable-39 source" : "MCP target") + " attribution: " + result.getMessage(Locale.ROOT));
            return new Graph(manager, task, Trees.instance(task), parsed);
        } catch (IOException | RuntimeException | Error failure) {
            try { manager.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private record Graph(StandardJavaFileManager manager, JavacTask task, Trees trees, List<CompilationUnitTree> parsed) {
        Map<Path, Plan> inspect(Map<Path, String> sources, Set<Path> selected, boolean legacy, Inspector inspector,
                                java.util.function.BiConsumer<Unit, Boolean> verifyAll) {
            var outputs = new LinkedHashMap<Path, Plan>();
            var producers = new LinkedHashSet<Element>();
            for (var unit : parsed) {
                Path path = Path.of(unit.getSourceFile().toUri());
                if (verifyAll != null) verifyAll.accept(new Unit(task, trees, unit, sources.get(path)), legacy);
                if (!selected.contains(path)) continue;
                require(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                    "One complete top-level declaration is required");
                var context = new Unit(task, trees, unit, sources.get(path));
                var owner = context.element(unit.getTypeDecls().get(0));
                require(producers.add(owner), "Duplicate producer");
                outputs.put(path, inspector.check(context, legacy));
            }
            require(outputs.keySet().equals(selected), "Incomplete producer inventory");
            for (var unit : parsed) {
                if (selected.contains(Path.of(unit.getSourceFile().toUri()))) continue;
                // A reference need not spell the native type. A changed interface inherited by a
                // local class, or a changed constructor reached by a method reference, also escapes.
                new TreePathScanner<Void, Void>() {
                    private void check() {
                        var symbol = trees.getElement(getCurrentPath());
                        if (symbol != null) require(!producers.contains(symbol) &&
                            !producers.contains(symbol.getEnclosingElement()), "Unverified producer consumer");
                    }
                    @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                        check();
                        return super.visitIdentifier(node, unused);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                        check();
                        return super.visitMemberSelect(node, unused);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                        check();
                        return super.visitMemberReference(node, unused);
                    }
                }.scan(unit, null);
            }
            return Collections.unmodifiableMap(outputs);
        }
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
