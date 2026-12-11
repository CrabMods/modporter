package com.modporter.core.provenance;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

/**
 * Rule-independent Java 17 binary-owner proof at proposed original-source spans.
 * The caller must provide the complete effective Java roots and compile classpath
 * from its reviewed build. No inference is made from the conventional folder name.
 * No Gradle project code or annotation processor is executed here.
 */
public final class VerifiedJavaNativeSpans {
    // Separate proof kind without changing the legacy Probe record constructor or ordinary field behavior.
    private static final List<String> NATIVE_TYPE_USE = List.of("<native-type-use>");
    private static final List<String> NATIVE_ENUM_CONSTANT = List.of("<native-enum-constant>");

    public record Artifact(Path path, String sha256) { }

    public record Owner(String binaryName, String authenticJarSha256) { }

    /** A whole explicit source token such as Registry.ENTITY_TYPE, not current rewritten text. */
    public record Probe(String relativeSource, String inputSourceSha256, int begin, int end, String exactText,
                        String ownerBinaryName, String memberName, boolean method, boolean requireStatic,
                        List<String> erasedParameters, boolean requireTypeQualifier) {
        public Probe {
            erasedParameters = List.copyOf(erasedParameters);
        }

        public Probe(String file, String sha, int begin, int end, String expression, String owner, String member,
                     boolean method, boolean requireStatic, List<String> erasedParameters) {
            this(file, sha, begin, end, expression, owner, member, method, requireStatic, erasedParameters, false);
        }

        public static Probe qualifiedStatic(String file, String sourceHash, int begin, String expression,
                                           String binaryOwner, String method, List<String> erasedParameters) {
            return new Probe(file, sourceHash, begin, begin+expression.length(), expression,
                binaryOwner, method, true, true, erasedParameters, true);
        }

        public static Probe qualifiedStaticField(String file, String hash, int begin, String expression,
                                                 String binaryOwner, String field) {
            return new Probe(file, hash, begin, begin+expression.length(), expression,
                binaryOwner, field, false, true, List.of(), true);
        }

        /** Certifies an explicit native binary type token, never its same-named source shadow. */
        public static Probe qualifiedNativeType(String file,String hash,int begin,String expression,String binaryOwner) {
            return new Probe(file,hash,begin,begin+expression.length(),expression,binaryOwner,"<type>",false,false,
                NATIVE_TYPE_USE,false);
        }

        /** Certifies a real enum declaration member, never an ordinary same-typed field or value selector. */
        public static Probe qualifiedNativeEnumConstant(String file, String hash, int begin, String expression,
                                                        String binaryOwner, String member) {
            return new Probe(file, hash, begin, begin+expression.length(), expression,
                binaryOwner, member, false, true, NATIVE_ENUM_CONSTANT, true);
        }

        /** Certifies a compiled this::method reference, not absence of runtime overrides. */
        public static Probe boundThisMethodReference(String file, String hash, int begin,
                                                      String owner, String method, List<String> erasedParameters) {
            String text = "this::" + method;
            return new Probe(file, hash, begin, begin + text.length(), text,
                owner, method, true, false, erasedParameters, false);
        }

        /** Certify the whole explicit new-expression, never an anonymous subclass. */
        public static Probe constructor(String file, String sourceHash, int begin, String expression,
                                        String binaryOwner, List<String> erasedParameters) {
            return new Probe(file, sourceHash, begin, begin+expression.length(), expression,
                binaryOwner, "<init>", false, false, erasedParameters);
        }
    }

    public record SpanProof(Probe site, String erasedReturnOrFieldType, String authenticatedOwnerJarSha256, java.util.Optional<String> fullyPinnedNominalType) { }

    /** Only the compiler proof path can mint a certificate; no digest-only public constructor. */
    public static final class Result {
        private final List<String> effectiveJavaRoots;
        private final String compilerClasspathSha256;
        private final List<String> orderedClasspathArtifactSha256;
        private final Map<String, String> exactJavaSourceHashes;
        private final List<SpanProof> proven;

        private Result(List<String> roots, String classpath, List<String> artifacts, Map<String, String> sources, List<SpanProof> proofs) {
            effectiveJavaRoots = List.copyOf(roots);
            compilerClasspathSha256 = classpath;
            orderedClasspathArtifactSha256 = List.copyOf(artifacts);
            exactJavaSourceHashes = Map.copyOf(sources);
            proven = List.copyOf(proofs);
        }

        public List<String> effectiveJavaRoots() { return effectiveJavaRoots; }
        public String compilerClasspathSha256() { return compilerClasspathSha256; }
        public List<String> orderedClasspathArtifactSha256() { return orderedClasspathArtifactSha256; }
        public Map<String, String> exactJavaSourceHashes() { return exactJavaSourceHashes; }
        public List<SpanProof> proven() { return proven; }
    }

    private static final class Snapshot extends SimpleJavaFileObject {
        final String content;
        Snapshot(Path path, String content) {
            super(path.toUri(), Kind.SOURCE);
            this.content = content;
        }
        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return content; }
    }

    private VerifiedJavaNativeSpans() { }

    private static void demand(boolean ok, String explanation) {
        if (!ok) throw new IllegalArgumentException(explanation);
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String hash(byte[] bytes) { return HexFormat.of().formatHex(sha256().digest(bytes)); }

    private static String hash(Path path) throws IOException {
        var digest = sha256();
        try (var f = new java.security.DigestInputStream(Files.newInputStream(path), digest)) {
            f.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Path physical(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        demand(absolute.equals(path) && absolute.equals(path.toRealPath()), "nonphysical compiler input: " + path);
        return absolute;
    }

    private static boolean pinnedType(TypeMirror type, Trees trees, Elements elements, Map<String,String> owners) {
        if (type instanceof DeclaredType d) {
            if (!(d.asElement() instanceof TypeElement owner) || trees.getPath(owner) != null ||
                !owners.containsKey(elements.getBinaryName(owner).toString())) return false;
            TypeMirror enclosing = d.getEnclosingType();
            if (enclosing.getKind() != javax.lang.model.type.TypeKind.NONE && !pinnedType(enclosing, trees, elements, owners)) return false;
            return d.getTypeArguments().stream().allMatch(t -> pinnedType(t, trees, elements, owners));
        }
        if (type instanceof ArrayType a) return pinnedType(a.getComponentType(), trees, elements, owners);
        if (type instanceof WildcardType w)
            return (w.getExtendsBound() == null || pinnedType(w.getExtendsBound(), trees, elements, owners)) &&
                (w.getSuperBound() == null || pinnedType(w.getSuperBound(), trees, elements, owners));
        return type.getKind().isPrimitive();
    }

    public static Result prove(Path project, List<Path> effectiveRoots, List<Artifact> completeClasspath,
                               List<Owner> nativeOwners, List<Probe> proposedSpans) throws IOException {
        project = physical(project);
        effectiveRoots = List.copyOf(effectiveRoots);
        completeClasspath = List.copyOf(completeClasspath);
        nativeOwners = List.copyOf(nativeOwners);
        proposedSpans = List.copyOf(proposedSpans);
        demand(!effectiveRoots.isEmpty() && effectiveRoots.size() <= 16, "unknown effective Java roots");
        demand(!completeClasspath.isEmpty() && completeClasspath.size() <= 160, "unknown compiler classpath");
        demand(!nativeOwners.isEmpty() && nativeOwners.size() <= 32, "no reviewed native owner");
        demand(!proposedSpans.isEmpty() && proposedSpans.size() <= 4096, "no bounded requested compiler spans");
        var snapshots = new TreeMap<String, Snapshot>();
        var sourceDigests = new TreeMap<String, String>();
        long sourceSize = 0;
        for (Path root : effectiveRoots) {
            root = physical(root);
            demand(root.startsWith(project) && Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS), "out-of-project Java root");
            try (var paths = Files.walk(root)) {
                for (Path file : paths.sorted().toList()) {
                    demand(!Files.isSymbolicLink(file), "linked authored file");
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !file.toString().endsWith(".java")) continue;
                    String name = project.relativize(file).toString().replace('\\', '/');
                    long size = Files.size(file);
                    sourceSize += size;
                    demand(size <= 4_000_000 && sourceSize <= 32_000_000 && snapshots.size() < 2500, "oversized compiler source");
                    byte[] original = Files.readAllBytes(file);
                    demand(original.length == size, "changed compiler source length");
                    String text = new String(original, StandardCharsets.UTF_8);
                    demand(java.util.Arrays.equals(original, text.getBytes(StandardCharsets.UTF_8)), "non-UTF-8 compiler source");
                    demand(snapshots.putIfAbsent(name, new Snapshot(file, text)) == null, "overlapping Java roots: " + name);
                    sourceDigests.put(name, hash(original));
                }
            }
        }
        demand(!snapshots.isEmpty(), "no effective Java sources");
        var expectedOwners = new HashMap<String, String>();
        var ownerEntries = new HashMap<String, String>();
        for (var owner : nativeOwners) {
            demand(owner.binaryName().matches("[A-Za-z0-9_$.]+") && owner.authenticJarSha256().matches("[0-9a-f]{64}"), "bad native owner pin");
            demand(expectedOwners.putIfAbsent(owner.binaryName(), owner.authenticJarSha256()) == null, "duplicate native owner pin");
            ownerEntries.put(owner.binaryName().replace('.', '/') + ".class", owner.binaryName());
        }
        var actualOwnerCounts = new HashMap<String, Integer>();
        var paths = new ArrayList<Path>();
        var pinnedStamps = new LinkedHashMap<Path,String>();
        long totalSize = 0;
        for (var artifact : completeClasspath) {
            Path p = physical(artifact.path());
            demand(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && p.getFileName().toString().endsWith(".jar") &&
                !paths.contains(p), "unreviewed or duplicate classpath artifact");
            totalSize += Files.size(p);
            demand(totalSize <= 450_000_000 && artifact.sha256().matches("[0-9a-f]{64}") &&
                   hash(p).equals(artifact.sha256()), "classpath artifact pin mismatch " + p);
            try (var j = new JarFile(p.toFile(), false)) {
                demand(j.size() < 100_000, "unbounded classpath archive");
                var m = j.getManifest();
                demand(m == null || m.getMainAttributes().getValue(Attributes.Name.CLASS_PATH) == null,
                    "unattested manifest Class-Path");
                for (var entries = j.entries(); entries.hasMoreElements();) {
                    String name = entries.nextElement().getName();
                    String normalized = name.replaceFirst("^META-INF/versions/[0-9]+/", "");
                    String expected = ownerEntries.get(normalized);
                    if (expected == null) continue;
                    demand(name.equals(normalized) && artifact.sha256().equals(expectedOwners.get(expected)),
                        "source or binary shadow of native owner " + expected);
                    actualOwnerCounts.merge(expected, 1, Integer::sum);
                }
            }
            paths.add(p);
            pinnedStamps.put(p, artifact.sha256());
        }
        for (String owner : expectedOwners.keySet())
            demand(actualOwnerCounts.getOrDefault(owner, 0) == 1, "missing or duplicate scoped native owner " + owner);
        var byRange = new HashMap<String, Probe>();
        for (Probe p : proposedSpans) {
            Snapshot source = snapshots.get(p.relativeSource());
            demand(source != null && p.inputSourceSha256().equals(sourceDigests.get(p.relativeSource())) &&
                p.begin() >= 0 && p.end() > p.begin() && p.end() <= source.content.length() &&
                p.exactText().equals(source.content.substring(p.begin(), p.end())) &&
                expectedOwners.containsKey(p.ownerBinaryName()), "proposal does not match compiler snapshots: " + p);
            demand(byRange.putIfAbsent(p.relativeSource() + ":" + p.begin() + ":" + p.end(), p) == null,
                "duplicate proposed compiler span");
        }

        var tools = ToolProvider.getSystemJavaCompiler();
        demand(tools != null, "JDK Java compiler required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var proven = new LinkedHashMap<Probe, SpanProof>();
        Path frozenProject = project;
        try (var manager = tools.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, paths);
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var task = (JavacTask) tools.getTask(null, manager, diagnostics,
                List.of("--release", "17", "-proc:none", "-implicit:none"), null, snapshots.values());
            var parsed = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(parsed::add);
            task.analyze();
            demand(diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR),
                "incomplete or unresolved reviewed original Java compile path");
            Trees trees = Trees.instance(task);
            var types = task.getTypes();
            for (var unit : parsed) {
                String name = frozenProject.relativize(Path.of(unit.getSourceFile().toUri())).toString().replace('\\', '/');
                demand(snapshots.containsKey(name), "unexpected compiler source " + name);
                new TreePathScanner<Void, Void>() {
                    private void proveNode(Tree node) {
                        long start = trees.getSourcePositions().getStartPosition(unit, node);
                        long end = trees.getSourcePositions().getEndPosition(unit, node);
                        Probe expected = byRange.get(name + ":" + start + ":" + end);
                        if (expected == null) return;
                        if (node instanceof MemberReferenceTree reference) {
                            demand(expected.method() && !expected.requireStatic() && !expected.requireTypeQualifier() &&
                                reference.getMode() == MemberReferenceTree.ReferenceMode.INVOKE &&
                                reference.getQualifierExpression() instanceof IdentifierTree qualifier &&
                                qualifier.getName().contentEquals("this") &&
                                expected.exactText().equals("this::" + expected.memberName()),
                                "unsupported or non-this native bound method reference");
                        }
                        Element e = trees.getElement(getCurrentPath());
                        if(expected.memberName().equals("<type>")) {
                            demand(!expected.method() && !expected.requireStatic() && !expected.requireTypeQualifier() &&
                                expected.erasedParameters().equals(NATIVE_TYPE_USE) && node instanceof MemberSelectTree &&
                                e instanceof TypeElement && trees.getPath(e) == null,
                                "not an approved native type token " + expected);
                            var declared=(TypeElement)e;
                            demand(task.getElements().getBinaryName(declared).contentEquals(expected.ownerBinaryName()) &&
                                declared.getQualifiedName().contentEquals(expected.exactText()),
                                "different scoped native type " + expected);
                            proven.put(expected, new SpanProof(expected, types.erasure(declared.asType()).toString(),
                                expectedOwners.get(expected.ownerBinaryName()), java.util.Optional.of(declared.asType().toString())));
                            return;
                        }
                        demand(e != null && e.getSimpleName().contentEquals(expected.memberName()) &&
                            e.getEnclosingElement() instanceof TypeElement &&
                            trees.getPath(e) == null && trees.getPath(e.getEnclosingElement()) == null, "unproved binary source member " + expected);
                        TypeElement owner = (TypeElement)e.getEnclosingElement();
                        demand(task.getElements().getBinaryName(owner).contentEquals(expected.ownerBinaryName()) &&
                            e.getModifiers().contains(Modifier.STATIC) == expected.requireStatic(), "different scoped native owner " + expected);
                        if (expected.requireTypeQualifier()) {
                            demand(node instanceof MemberSelectTree && expected.requireStatic(),
                                "qualified static proof needs an explicit type qualifier");
                            var select = (MemberSelectTree) node;
                            Element qualifier = trees.getElement(new com.sun.source.util.TreePath(getCurrentPath(), select.getExpression()));
                            demand(qualifier instanceof TypeElement t && t.equals(owner),
                                expected.method() ? "static method selected through a value instead of its native type" : "static field selected through a value instead of its native type");
                        }
                        var type = e.asType();
                        if (expected.memberName().equals("<init>")) {
                            demand(node instanceof NewClassTree c && c.getClassBody() == null &&
                                !expected.method() && !expected.requireStatic() && e instanceof ExecutableElement &&
                                e.getKind() == ElementKind.CONSTRUCTOR, "not an approved ordinary native constructor");
                            var ctor = (ExecutableElement)e;
                            demand(ctor.getParameters().stream().map(v -> types.erasure(v.asType()).toString()).toList()
                                .equals(expected.erasedParameters()), "unproved native constructor descriptor");
                            type = owner.asType();
                        } else if (expected.method()) {
                            demand(e instanceof ExecutableElement && e.getKind() == ElementKind.METHOD, "not an approved method");
                            var method = (ExecutableElement)e;
                            demand(method.getParameters().stream().map(v -> types.erasure(v.asType()).toString()).toList()
                                .equals(expected.erasedParameters()), "unproved native method descriptor");
                            type = method.getReturnType();
                        } else {
                            if (expected.erasedParameters().equals(NATIVE_ENUM_CONSTANT)) {
                                demand(e.getKind() == ElementKind.ENUM_CONSTANT && owner.getKind() == ElementKind.ENUM &&
                                    expected.requireTypeQualifier() && expected.requireStatic(), "not an approved native enum constant");
                            } else {
                                demand(e.getKind() == ElementKind.FIELD && expected.erasedParameters().isEmpty(),
                                    "not an approved native field");
                            }
                        }
                        var pinned = !expected.method() && pinnedType(type, trees, task.getElements(), expectedOwners)
                            ? java.util.Optional.of(type.toString()) : java.util.Optional.<String>empty();
                        var proof = new SpanProof(expected, types.erasure(type).toString(), expectedOwners.get(expected.ownerBinaryName()), pinned);
                        demand(proven.putIfAbsent(expected, proof) == null, "ambiguous compiler span");
                    }
                    @Override public Void visitNewClass(NewClassTree tree, Void ignored) {
                        proveNode(tree);
                        return super.visitNewClass(tree, ignored);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree tree, Void ignored) {
                        proveNode(tree);
                        return super.visitMemberReference(tree, ignored);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree tree, Void ignored) {
                        proveNode(tree);
                        return super.visitMemberSelect(tree, ignored);
                    }
                    @Override public Void visitIdentifier(IdentifierTree tree, Void ignored) {
                        proveNode(tree);
                        return super.visitIdentifier(tree, ignored);
                    }
                }.scan(unit, null);
            }
        }
        demand(proven.size() == proposedSpans.size(), "at least one original native source span was not proved");
        for (var artifact : pinnedStamps.entrySet())
            demand(physical(artifact.getKey()).equals(artifact.getKey()) &&
                Files.isRegularFile(artifact.getKey(), LinkOption.NOFOLLOW_LINKS) &&
                hash(artifact.getKey()).equals(artifact.getValue()), "classpath changed during original attribution");
        var closure = new StringBuilder();
        pinnedStamps.forEach((path, digest) -> closure.append(digest).append((char)0).append(path).append('\n'));
        List<String> scopedRoots = effectiveRoots.stream()
            .map(p -> frozenProject.relativize(p).toString().replace('\\', '/')).toList();
        return new Result(scopedRoots, hash(closure.toString().getBytes(StandardCharsets.UTF_8)),
            List.copyOf(pinnedStamps.values()), sourceDigests, proposedSpans.stream().map(proven::get).toList());
    }
}
