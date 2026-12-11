package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.tools.*;

/** Lower only a local, immediately consumed native PackOutput JSON path. No provider ABI is rewritten. */
public final class Forge1192DetachedPackJsonPath {
    private static final String PACK = "net.minecraft.data.PackOutput";
    private static final String TARGET = PACK + "$Target";
    private static final String PROVIDER = PACK + "$PathProvider";
    private static final String RESOURCE = "net.minecraft.resources.ResourceLocation";
    private static final String PATH = "java.nio.file.Path";
    private static final Map<String, String> FOLDERS = Map.of("DATA_PACK", "data", "RESOURCE_PACK", "assets", "REPORTS", "reports");

    private Forge1192DetachedPackJsonPath() {}
    public record Draft(String output, List<Probe> original, List<Probe> target, int line) {}
    private record Span(int start, int end, String text) {}
    private record Site(Span statement, Span create, Span field, Span json, Span nativePack, Span id, Span path, Span folder, String target) {}

    public static List<Owner> owners(List<Artifact> cp, boolean output) {
        var names = output ? List.of(RESOURCE) : List.of(RESOURCE, PACK, TARGET, PROVIDER);
        return names.stream().map(x -> new Owner(x, cp.get(0).sha256())).toList();
    }

    public static Draft draft(String file, String source) throws Exception {
        var s = find(file, source);
        var seen = new HashSet<>(List.of(source.split("[^\\p{javaJavaIdentifierPart}]+")));
        var dir = fresh(seen, "$mpTargetRoot"); var id = fresh(seen, "$mpResourceId");
        String a = "final " + PATH + " " + dir + " = " + s.path.text + ".resolve(\"" + FOLDERS.get(s.target) + "\");\n";
        String b = "final " + RESOURCE + " " + id + " = ";
        String c = ";\nreturn " + dir + ".resolve(";
        String ns = id + ".getNamespace", path = id + ".getPath";
        String quotes = "()).resolve(" + s.folder.text + ").resolve(";
        int start = s.statement.start;
        String out = source.substring(0, start) + a + b + s.id.text + c + ns + quotes + path +
            "() + \".json\");" + source.substring(s.statement.end);
        String before = sha(source), after = sha(out);
        int rootId = start + a.length() + b.length();
        int rootNs = rootId + s.id.text.length() + c.length();
        int rootPath = rootNs + ns.length() + quotes.length();
        var original = List.of(
            Probe.constructor(file, before, s.nativePack.start, s.nativePack.text, PACK, List.of(PATH)),
            instance(file, before, s.create, PACK, "createPathProvider", List.of(PACK + ".Target", "java.lang.String")),
            instance(file, before, s.json, PROVIDER, "json", List.of(RESOURCE)),
            Probe.constructor(file, before, s.id.start, s.id.text, RESOURCE, List.of("java.lang.String", "java.lang.String"))
        );
        var target = List.of(
            Probe.constructor(file, after, rootId, s.id.text, RESOURCE, List.of("java.lang.String", "java.lang.String")),
            instance(file, after, new Span(rootNs, rootNs + ns.length(), ns), RESOURCE, "getNamespace", List.of()),
            instance(file, after, new Span(rootPath, rootPath + path.length(), path), RESOURCE, "getPath", List.of())
        );
        return new Draft(out, original, target, 1 + (int) source.substring(0, start).chars().filter(x -> x == '\n').count());
    }

    private static String fresh(Set<String> seen, String seed) {
        for (int i = 0; i < 100; i++) {
            String key = seed + i;
            if (seen.add(key)) return key;
        }
        throw new IllegalArgumentException("No local binding unique to the reviewed pack path");
    }
    private static Probe instance(String file, String hash, Span s, String owner, String member, List<String> params) {
        return new Probe(file, hash, s.start, s.end, s.text, owner, member, true, false, params);
    }

    private static Site find(String file, String source) throws Exception {
        need(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java") && source.length() < 1_000_000 && !source.contains("\\"),
            "Expected plain local pack path Java source without escaped spelling");
        var tool = ToolProvider.getSystemJavaCompiler();
        need(tool != null, "Full Java compiler required");
        var diag = new DiagnosticCollector<JavaFileObject>();
        try (var fm = tool.getStandardFileManager(diag, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = (JavacTask) tool.getTask(null, fm, diag, List.of("--release", "17", "-proc:none"), null,
                List.of(new Unit(file, source)));
            var unit = task.parse().iterator().next();
            need(diag.getDiagnostics().stream().noneMatch(x -> x.getKind() == Diagnostic.Kind.ERROR), "Unparseable Java scope");
            var pos = Trees.instance(task).getSourcePositions();
            var sites = new ArrayList<Site>();
            new TreePathScanner<Void, Void>() {
                Span span(Tree t) {
                    int a = (int) pos.getStartPosition(unit, t), b = (int) pos.getEndPosition(unit, t);
                    need(a >= 0 && b > a, "Pack path parser lost a source range");
                    return new Span(a, b, source.substring(a, b));
                }

                @Override public Void visitReturn(ReturnTree r, Void v) {
                    if (!(r.getExpression() instanceof MethodInvocationTree j) ||
                        !(j.getMethodSelect() instanceof MemberSelectTree m) || !m.getIdentifier().contentEquals("json") ||
                        !(m.getExpression() instanceof MethodInvocationTree p) ||
                        !(p.getMethodSelect() instanceof MemberSelectTree f) || !f.getIdentifier().contentEquals("createPathProvider"))
                        return super.visitReturn(r, v);
                    need(getCurrentPath().getParentPath().getLeaf() instanceof BlockTree && j.getArguments().size() == 1 &&
                        p.getArguments().size() == 2 && j.getTypeArguments().isEmpty() && p.getTypeArguments().isEmpty(),
                        "Pack JSON result must be returned directly from a block");
                    need(f.getExpression() instanceof NewClassTree c && c.getClassBody() == null &&
                        c.getEnclosingExpression() == null && c.getArguments().size() == 1,
                        "A stored or foreign PackOutput receiver is outside the detached role");
                    var pack = (NewClassTree) f.getExpression();
                    var base = pack.getArguments().get(0);
                    need(base instanceof MethodInvocationTree i && i.getMethodSelect() instanceof MemberSelectTree sel &&
                        sel.getIdentifier().contentEquals("of") && sel.getExpression().toString().equals(PATH) &&
                        i.getTypeArguments().isEmpty() && i.getArguments().size() == 1 &&
                        i.getArguments().get(0) instanceof LiteralTree lit && lit.getValue() instanceof String,
                        "Only standard Java Path.of with one literal root is recognized");
                    var k = p.getArguments().get(0);
                    need(k instanceof MemberSelectTree e && FOLDERS.containsKey(e.getIdentifier().toString()), "Dynamic pack target is unreviewed");
                    var folder = p.getArguments().get(1);
                    need(folder instanceof LiteralTree l && l.getValue() instanceof String name &&
                        name.matches("[a-z0-9_.-]+(?:/[a-z0-9_.-]+){0,8}") &&
                        Arrays.stream(name.split("/")).noneMatch(x -> x.equals(".") || x.equals("..")),
                        "Expected a literal relative pack subdirectory");
                    var id = j.getArguments().get(0);
                    need(id instanceof NewClassTree n && n.getClassBody() == null && n.getEnclosingExpression() == null &&
                        n.getArguments().size() == 2, "Requires a direct native non-null ResourceLocation construction");
                    var statement = span(r);
                    need(!statement.text.contains("//") && !statement.text.contains("/*"),
                         "A commented pack path needs explicit review to keep source annotations");
                    sites.add(new Site(statement, span(f), span(k), span(m), span(pack), span(id), span(base), span(folder),
                        ((MemberSelectTree) k).getIdentifier().toString()));
                    return super.visitReturn(r, v);
                }
            }.scan(unit, null);
            need(sites.size() == 1, "Require exactly one immediate native PackOutput JSON path");
            return sites.get(0);
        }
    }

    /** Bind the Path factory to java.base, not to a value or same-spelled project member. */
    public static void verifyPlatformPath(PathFixture scope, List<Artifact> cp, boolean original) throws Exception {
        Site selected = original ? find(scope.file, scope.text) : null;
        verifyArtifactBytes(cp);
        // The checked original/staged source hashes are verified by the calling reviewed route.
        var tc = ToolProvider.getSystemJavaCompiler();
        var d = new DiagnosticCollector<JavaFileObject>();
        try (var fm = tc.getStandardFileManager(d, Locale.ROOT, StandardCharsets.UTF_8)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp.stream().map(Artifact::path).toList());
            var inputs = scope.files.entrySet().stream().filter(e -> e.getKey().startsWith("src/main/java/") &&
                e.getKey().endsWith(".java")).map(e -> new Unit(e.getKey(), new String(e.getValue(), StandardCharsets.UTF_8))).toList();
            var task = (JavacTask) tc.getTask(null, fm, d, List.of("--release", "17", "-proc:none"), null, inputs);
            var units = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add); task.analyze();
            need(d.getDiagnostics().stream().noneMatch(x -> x.getKind() == Diagnostic.Kind.ERROR), "Unproved platform pack-path source graph");
            var trees = Trees.instance(task); var elements = task.getElements(); var pos = trees.getSourcePositions();
            int[] matched = {0, 0};
            for (var u : units) if (u.getSourceFile().toUri().equals(URI.create("mem:///" + scope.file))) {
                new TreePathScanner<Void, Void>() {
                    @Override public Void visitMemberSelect(MemberSelectTree node, Void v) {
                        if (selected != null && pos.getStartPosition(u, node) == selected.field.start &&
                            pos.getEndPosition(u, node) == selected.field.end) {
                            Element e = trees.getElement(getCurrentPath());
                            Element q = trees.getElement(new TreePath(getCurrentPath(), node.getExpression()));
                            need(e instanceof VariableElement && e.getKind() == ElementKind.ENUM_CONSTANT &&
                                e.getSimpleName().contentEquals(selected.target) && q instanceof TypeElement t &&
                                e.getEnclosingElement().equals(t) && elements.getBinaryName(t).contentEquals(TARGET) &&
                                trees.getPath(t) == null && trees.getPath(e) == null,
                                "Expected the exact binary native PackOutput.Target enum constant");
                            matched[1]++;
                        }
                        return super.visitMemberSelect(node, v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree node, Void v) {
                        long a = pos.getStartPosition(u, node), b = pos.getEndPosition(u, node);
                        if (a >= 0 && b > a && scope.text.startsWith(scope.expectedPath, (int) a) &&
                            b - a == scope.expectedPath.length()) {
                            Element e = trees.getElement(getCurrentPath());
                            need(e instanceof ExecutableElement && e.getSimpleName().contentEquals("of") &&
                                e.getModifiers().contains(Modifier.STATIC) && e.getEnclosingElement() instanceof TypeElement owner &&
                                owner.getQualifiedName().contentEquals(PATH) && elements.getModuleOf(owner).getQualifiedName().contentEquals("java.base"),
                                "Path.of must be supplied by the Java platform, not a source or classpath shadow");
                            matched[0]++;
                        }
                        return super.visitMethodInvocation(node, v);
                    }
                }.scan(u, null);
            }
            need(matched[0] == 1 && matched[1] == (original ? 1 : 0), "Unproved or ambiguous platform Path factory or native pack target");
        }
        verifyArtifactBytes(cp);
    }

    private static void verifyArtifactBytes(List<Artifact> cp) throws Exception {
        for (var a : cp) {
            need(Files.isRegularFile(a.path(), LinkOption.NOFOLLOW_LINKS) && a.path().toRealPath().equals(a.path()),
                "Pack path compiler classpath identity changed");
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(a.path()), digest)) {
                input.transferTo(OutputStream.nullOutputStream());
            }
            need(HexFormat.of().formatHex(digest.digest()).equals(a.sha256()), "Pack path compiler artifact changed");
        }
    }

    public record PathFixture(Map<String, byte[]> files, String file, String text, String expectedPath) {}
    public static String rootExpression(String file, String source) throws Exception { return find(file, source).path.text; }
    private static final class Unit extends SimpleJavaFileObject {
        private final String body;
        Unit(String file, String body) { super(URI.create("mem:///" + file), Kind.SOURCE); this.body = body; }
        @Override public CharSequence getCharContent(boolean ignored) { return body; }
    }
    private static void need(boolean ok, String why) { if (!ok) throw new IllegalArgumentException(why); }
    private static String sha(String src) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(src.getBytes(StandardCharsets.UTF_8)));
    }
}
