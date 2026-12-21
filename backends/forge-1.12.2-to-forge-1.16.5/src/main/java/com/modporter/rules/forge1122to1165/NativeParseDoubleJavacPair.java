package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Preserve the legacy parser's Throwable boundary and exact minimum-first Math.max contract. */
final class NativeParseDoubleJavacPair {
    private static final String OWNER = "net.minecraft.util.math.MathHelper";
    private static final String NATIVE = "getDouble";
    private static final String HELPER = "modporter$legacyParseDouble";
    private static final String TWO = "private static double " + HELPER + "(java.lang.String text, double fallback) {\n"
            + "        try { return java.lang.Double.parseDouble(text); }\n"
            + "        catch (java.lang.Throwable ignored) { return fallback; }\n"
            + "    }";
    private static final String THREE = "private static double " + HELPER + "(java.lang.String text, double fallback, double minimum) {\n"
            + "        return java.lang.Math.max(minimum, " + HELPER + "(text, fallback));\n"
            + "    }";

    record Edit(int start, int end, String expected, String replacement) {}
    record Proof(List<Edit> edits, List<String> sites, List<String> surrounding) {}

    static Proof inspect(List<Path> libraries, String fileName, String raw, boolean legacy) throws Exception {
        if (legacy) check(!raw.contains(HELPER), "Compatibility helper name already present");
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, libraries);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var input = new SimpleJavaFileObject(new URI("string", null, "/" + fileName, null), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored) { return raw; }
            };
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "8", "-proc:none", "-implicit:none"), null, List.of(input));
            var units = task.parse();
            task.analyze();
            for (var d : diagnostics.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR) {
                throw new IllegalArgumentException("Legacy parse double attribution: " + d.getMessage(Locale.ROOT));
            }
            var trees = Trees.instance(task);
            var owner = Objects.requireNonNull(task.getElements().getTypeElement(OWNER));
            check(trees.getPath(owner) == null, "Source-derived MathHelper is not authoritative");
            var edits = new ArrayList<Edit>();
            var sites = new ArrayList<String>();
            var surrounding = new ArrayList<String>();
            for (var unit : units) {
                check(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                        "Expected one top-level class");
                var klass = (ClassTree) unit.getTypeDecls().get(0);
                check(klass.getKind() == Tree.Kind.CLASS, "Expected one top-level concrete class declaration");
                var declared = trees.getElement(TreePath.getPath(unit, klass));
                check(declared instanceof TypeElement, "Missing attributed containing class");
                var targetHelpers = new HashSet<Integer>();
                boolean[] needsThree = {false};
                new TreePathScanner<Void, Void>() {
                    Element symbol(TreePath p) { return trees.getElement(p); }
                    ExecutableElement fn(TreePath p) {
                        var e = symbol(p);
                        check(e instanceof ExecutableElement, "Unresolved callable");
                        return (ExecutableElement) e;
                    }
                    int start(Tree t) { return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit, t)); }
                    int end(Tree t) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, t)); }
                    String span(Tree t) {
                        int a = start(t), b = end(t);
                        check(a >= 0 && b > a && b <= raw.length(), "Unstable source span");
                        return raw.substring(a, b);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t, Void ignored) {
                        var p = getCurrentPath();
                        var e = fn(p);
                        boolean before = legacy && owner.equals(e.getEnclosingElement()) && NATIVE.contentEquals(e.getSimpleName());
                        boolean after = !legacy && declared.equals(e.getEnclosingElement()) && HELPER.contentEquals(e.getSimpleName());
                        if (before || after) {
                            check(t.getTypeArguments().isEmpty() && descriptor(e) && t.getArguments().size() == e.getParameters().size(),
                                    "Non-native parser descriptor");
                            TreePath enclosing = p;
                            while (enclosing != null && !(enclosing.getLeaf() instanceof ClassTree)) enclosing = enclosing.getParentPath();
                            check(enclosing != null && enclosing.getLeaf() == klass, "Nested or anonymous author scope is held");
                            if (before) {
                                check(t.getMethodSelect() instanceof MemberSelectTree, "Static imports are held");
                                var sel = (MemberSelectTree) t.getMethodSelect();
                                check(owner.equals(symbol(new TreePath(new TreePath(p, sel), sel.getExpression()))),
                                        "Value-qualified static parser is held");
                                var spelling = span(sel);
                                check(spelling.equals("MathHelper." + NATIVE) || spelling.equals(OWNER + "." + NATIVE),
                                        "Unstable parser qualifier");
                                edits.add(new Edit(start(sel), end(sel), spelling, HELPER));
                            } else {
                                check(span(t.getMethodSelect()).equals(HELPER), "Unexpected generated parser binding");
                            }
                            needsThree[0] |= t.getArguments().size() == 3;
                            sites.add(t.getArguments().stream().map(this::span).reduce((a,b) -> a + "\u0000" + b).orElseThrow());
                        } else {
                            surrounding.add("call:" + e.getEnclosingElement() + ":" + e + ":" + e.getReturnType());
                        }
                        return super.visitMethodInvocation(t, ignored);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t, Void ignored) {
                        var e = fn(getCurrentPath());
                        check(!owner.equals(e.getEnclosingElement()) || !NATIVE.contentEquals(e.getSimpleName()), "Method references are held");
                        surrounding.add("reference:" + e.getEnclosingElement() + ":" + e);
                        return super.visitMemberReference(t, ignored);
                    }
                    @Override public Void visitNewClass(NewClassTree t, Void ignored) {
                        var e = fn(getCurrentPath());
                        surrounding.add("new:" + e.getEnclosingElement() + ":" + e);
                        return super.visitNewClass(t, ignored);
                    }
                    @Override public Void visitMethod(MethodTree t, Void ignored) {
                        var e = fn(getCurrentPath());
                        if (!legacy && declared.equals(e.getEnclosingElement()) && HELPER.contentEquals(e.getSimpleName())) {
                            check(descriptor(e), "Unexpected generated parser declaration");
                            int arity = e.getParameters().size();
                            check(span(t).equals(arity == 2 ? TWO : THREE) && targetHelpers.add(arity), "Unexpected parser implementation");
                            var tPath = getCurrentPath();
                            var statement = t.getBody().getStatements().get(0);
                            if (arity == 2) {
                                var tryTree = (TryTree) statement;
                                var tryPath = new TreePath(new TreePath(tPath, t.getBody()), statement);
                                var catcher = tryTree.getCatches().get(0);
                                var catcherParam = new TreePath(new TreePath(tryPath, catcher), catcher.getParameter());
                                check(trees.getTypeMirror(new TreePath(catcherParam, catcher.getParameter().getType()))
                                        .toString().equals("java.lang.Throwable"), "Wrong Throwable catch type");
                                var block = tryTree.getBlock();
                                var ret = (ReturnTree) block.getStatements().get(0);
                                var callee = fn(new TreePath(new TreePath(new TreePath(tryPath, block), ret), ret.getExpression()));
                                check(callee.getEnclosingElement().toString().equals("java.lang.Double")
                                        && callee.toString().equals("parseDouble(java.lang.String)"), "Wrong Java parser binding");
                            } else {
                                var ret = (ReturnTree) statement;
                                var retPath = new TreePath(new TreePath(tPath, t.getBody()), ret);
                                var call = (MethodInvocationTree) ret.getExpression();
                                var callPath = new TreePath(retPath, call);
                                var callee = fn(callPath);
                                var inner = fn(new TreePath(callPath, call.getArguments().get(1)));
                                check(callee.getEnclosingElement().toString().equals("java.lang.Math")
                                        && callee.toString().equals("max(double,double)")
                                        && declared.equals(inner.getEnclosingElement()) && descriptor(inner)
                                        && inner.getParameters().size() == 2, "Wrong Java minimum-first binding");
                            }
                            return null;
                        }
                        surrounding.add("decl:" + e.getEnclosingElement() + ":" + e + ":" + e.getReturnType());
                        return super.visitMethod(t, ignored);
                    }
                }.scan(unit, null);
                if (legacy) {
                    int at = Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, klass)) - 1;
                    check(at > 0 && at < raw.length() && raw.charAt(at) == '}', "Missing containing class close");
                    edits.add(new Edit(at, at, "", "\n    " + TWO + (needsThree[0] ? "\n\n    " + THREE : "") + "\n"));
                } else check(targetHelpers.equals(needsThree[0] ? Set.of(2, 3) : Set.of(2)), "Unexpected generated helper inventory");
            }
            check(!sites.isEmpty(), "No directly qualified native parser calls");
            return new Proof(List.copyOf(edits), List.copyOf(sites), List.copyOf(surrounding));
        }
    }

    private static boolean descriptor(ExecutableElement e) {
        var p = e.getParameters();
        return e.getModifiers().contains(Modifier.STATIC)
                && e.getReturnType().getKind() == TypeKind.DOUBLE
                && (p.size() == 2 || p.size() == 3)
                && p.get(0).asType().toString().equals("java.lang.String")
                && p.stream().skip(1).allMatch(a -> a.asType().getKind() == TypeKind.DOUBLE);
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
