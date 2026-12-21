package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/** Attribute entire, immutable source snapshots. Never run processors or write class files. */
final class CommonTranslationCallers {
    private CommonTranslationCallers() {}

    static int inspect(Path old, Map<Path, String> producer, Set<Path> forwarded, Map<Path, String> caller)
            throws IOException {
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "A full JDK is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of(old));
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var inputs = new ArrayList<JavaFileObject>();
            for (var graph : List.of(producer, caller)) {
                graph.forEach((file, text) -> inputs.add(new SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                    @Override public CharSequence getCharContent(boolean ignoreErrors) { return text; }
                }));
            }
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                List.of("--release", "8", "-proc:none", "-implicit:none"), null, inputs);
            var units = task.parse();
            task.analyze();
            for (var diagnostic : diagnostics.getDiagnostics()) {
                require(diagnostic.getKind() != Diagnostic.Kind.ERROR,
                    "Legacy common language attribution failed: " + diagnostic.getMessage(Locale.ROOT));
            }
            var trees = Trees.instance(task);
            var owners = new HashSet<TypeElement>();
            for (var unit : units) {
                if (!forwarded.contains(path(unit))) continue;
                require(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                    "Expected a complete forwarding owner");
                var type = (TypeElement) trees.getElement(TreePath.getPath(unit, unit.getTypeDecls().get(0)));
                require(type.getModifiers().contains(Modifier.PUBLIC) && owners.add(type),
                    "Only distinct public external forwarders are supported");
            }
            require(!owners.isEmpty() && owners.size() == forwarded.size(), "Unresolved forwarding declarations");
            int[] sites = {0};
            for (var unit : units) {
                if (!caller.containsKey(path(unit))) continue;
                Set<TypeElement> imported = new HashSet<>();
                for (var imp : unit.getImports()) {
                    var qualified = imp.getQualifiedIdentifier().toString();
                    for (var owner : owners) {
                        String fullName = owner.getQualifiedName().toString();
                        if (!imp.isStatic() && qualified.equals(fullName)) {
                            require(imported.add(owner), "Duplicate forwarding import");
                        }
                        require(!qualified.startsWith(fullName + ".") &&
                            !qualified.equals(task.getElements().getPackageOf(owner).getQualifiedName() + ".*"),
                            "Static and wildcard forwarding imports require a different binding proof");
                    }
                }
                new TreePathScanner<Void, Void>() {
                    @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                        var symbol = trees.getElement(getCurrentPath());
                        if (symbol instanceof ExecutableElement method && owners.contains(method.getEnclosingElement())) {
                            var owner = (TypeElement) method.getEnclosingElement();
                            require(imported.contains(owner) && method.getModifiers().containsAll(
                                List.of(Modifier.PUBLIC, Modifier.STATIC)) &&
                                call.getMethodSelect() instanceof MemberSelectTree, "Expected a direct forwarding call");
                            var select = (MemberSelectTree) call.getMethodSelect();
                            var receiver = new TreePath(new TreePath(getCurrentPath(), select), select.getExpression());
                            require(select.getExpression() instanceof IdentifierTree &&
                                owner.equals(trees.getElement(receiver)), "An evaluated or inherited qualifier cannot bind a forwarder");
                            sites[0]++;
                        }
                        return super.visitMethodInvocation(call, unused);
                    }

                    @Override public Void visitIdentifier(IdentifierTree id, Void unused) {
                        var symbol = trees.getElement(getCurrentPath());
                        if (owners.contains(symbol)) {
                            var parent = getCurrentPath().getParentPath();
                            require(parent.getLeaf() instanceof MemberSelectTree select &&
                                select.getExpression() == id &&
                                parent.getParentPath().getLeaf() instanceof MethodInvocationTree call &&
                                call.getMethodSelect() == select, "Forwarder escapes a direct invocation");
                        }
                        return super.visitIdentifier(id, unused);
                    }

                    @Override public Void visitMemberSelect(MemberSelectTree member, Void unused) {
                        if (owners.contains(trees.getElement(getCurrentPath()))) {
                            require(getCurrentPath().getParentPath().getLeaf() instanceof ImportTree,
                                "Qualified forwarder escapes the explicit import");
                        }
                        return super.visitMemberSelect(member, unused);
                    }

                    @Override public Void visitMemberReference(MemberReferenceTree reference, Void unused) {
                        var symbol = trees.getElement(getCurrentPath());
                        require(symbol == null || !owners.contains(symbol.getEnclosingElement()),
                            "A forwarding method reference needs a separate linkage proof");
                        return super.visitMemberReference(reference, unused);
                    }
                }.scan(unit, null);
            }
            require(sites[0] > 0, "No caller attributed to the projected common language owner");
            return sites[0];
        }
    }

    private static Path path(CompilationUnitTree unit) {
        return Path.of(unit.getSourceFile().toUri());
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalArgumentException(reason);
    }
}
