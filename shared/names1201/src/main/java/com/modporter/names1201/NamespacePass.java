package com.modporter.names1201;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static com.modporter.names1201.PairedNames.*;

/** Java 17 attribution on locked classpaths only. No source lookup, processors or class emission. */
public final class NamespacePass {
    public record Edit(int start, int end, String text) {}
    /** Source subtree in original offsets, copied verbatim after namespace edits to targetStart. */
    public record Relocation(int sourceStart, int sourceEnd, int targetStart) {}
    private sealed interface Reference permits Binding, TypeBinding {}
    private record Binding(Key key, ElementKind kind, boolean isStatic) implements Reference {}
    private record TypeBinding(String owner, String spelling, int selectorEnd) implements Reference {}
    private record Use(int sourceEnd, int end, Reference binding) {}
    private record OverrideEdge(Key declaration, Key base) {}
    public static final class Unit {
        private final String text, mixinClass;
        private final List<Edit> edits;
        private final List<Use> uses;
        private final Set<OverrideEdge> dispatch;
        private final List<Relocation> relocations;

        private Unit(String text, List<Edit> edits, String mixinClass, List<Use> uses, Set<OverrideEdge> dispatch,
                     List<Relocation> relocations) {
            this.relocations = List.copyOf(relocations);
            this.text = text;
            this.edits = List.copyOf(edits);
            this.mixinClass = mixinClass;
            this.uses = List.copyOf(uses);
            this.dispatch = Set.copyOf(dispatch);
        }
        public String text() { return text; }
        public List<Edit> edits() { return edits; }
        public String mixinClass() { return mixinClass; }
        public boolean mixin() { return mixinClass != null; }

        public Unit withRelocations(List<Relocation> moves) {
            require(relocations.isEmpty(), "Duplicate relocation plan");
            return new Unit(text, edits, mixinClass, uses, dispatch, moves);
        }

        private int mappedOffset(int offset) {
            int result = offset;
            for (var edit : edits) {
                if (edit.start >= offset) break;
                require(edit.end <= offset, "Relocation splits a namespace edit");
                result += edit.text.length() - (edit.end - edit.start);
            }
            return result;
        }

        // Prove each copy independently, even when several factories have identical text.
        private Map<Integer, Integer> destinations(String output) {
            var result = new HashMap<Integer, Integer>();
            int previousSource = 0, previousTarget = 0;
            for (var move : relocations) {
                require(move.sourceStart >= previousSource && move.sourceEnd > move.sourceStart &&
                        move.targetStart >= previousTarget, "Overlapping or unordered relocation");
                int from = mappedOffset(move.sourceStart), to = mappedOffset(move.sourceEnd);
                require(to > from && to <= text.length() && output.regionMatches(move.targetStart, text, from, to - from),
                        "Relocated subtree differs from mapped source");
                int before = result.size();
                for (var use : uses) {
                    if (use.sourceEnd > move.sourceStart && use.sourceEnd <= move.sourceEnd)
                        result.put(use.sourceEnd, move.targetStart + (use.end - from));
                }
                require(result.size() > before, "Missing relocated bindings");
                previousSource = move.sourceEnd;
                previousTarget = move.targetStart + (to - from);
            }
            return result;
        }

        // A backend may retire an entire proven API operation. Require an exact
        // one-to-one count, so a surviving use cannot share its exemption.
        public Unit consumeStatic(String owner, String name, int count) {
            var retired = new HashSet<Integer>();
            for (var use : uses) {
                if (use.binding instanceof Binding member && member.isStatic &&
                        member.key.owner().equals(owner) && member.key.name().equals(name))
                    retired.add(use.sourceEnd);
            }
            require(count > 0 && retired.size() == count, "Ambiguous retired API use " + name);
            // The qualified receiver disappears with its proven static operation.
            var kept = uses.stream().filter(u -> !retired.contains(u.sourceEnd) &&
                    !(u.binding instanceof TypeBinding t && retired.contains(t.selectorEnd))).toList();
            return new Unit(text, edits, mixinClass, kept, dispatch, relocations);
        }

        // The backend has proved these exact field reads are retired or change
        // representation. Never exempt other uses of the same field or spelling.
        public Unit adaptStaticFields(Set<Integer> retired, Map<Integer, String> descriptors) {
            var pending = new HashSet<>(retired);
            for (int end : descriptors.keySet()) require(pending.add(end), "Conflicting field edits");
            var kept = new ArrayList<Use>();
            for (var use : uses) {
                // A retired qualified field read also removes its exact project type receiver.
                if (use.binding instanceof TypeBinding type && type.selectorEnd >= 0 &&
                        retired.contains(type.selectorEnd)) continue;
                if (!pending.remove(use.sourceEnd)) {
                    kept.add(use);
                    continue;
                }
                require(use.binding instanceof Binding, "Expected a field read");
                var member = (Binding) use.binding;
                var key = member.key;
                require(member.kind == ElementKind.FIELD && member.isStatic && !key.owner().startsWith(MC),
                        "Expected a static project field");
                if (!retired.contains(use.sourceEnd)) {
                    var mapped = new Key(key.owner(), key.name(), Objects.requireNonNull(descriptors.get(use.sourceEnd)));
                    kept.add(new Use(use.sourceEnd, use.end, new Binding(mapped, member.kind, true)));
                }
            }
            require(pending.isEmpty(), "Unmatched field edits");
            return new Unit(text, edits, mixinClass, kept, dispatch, relocations);
        }
    }

    public static final class Problem extends IllegalArgumentException {
        public final String path;
        public final int line;
        Problem(String path, long line, String message) {
            super(message);
            this.path = path;
            this.line = Math.toIntExact(Math.max(1, line));
        }
    }

    public static void closedClasspath(StandardJavaFileManager files, List<Path> jars) throws IOException {
        for (var path : jars) {
            try (var jar = new java.util.jar.JarFile(path.toFile())) {
                var manifest = jar.getManifest();
                require(manifest == null || manifest.getMainAttributes().getValue("Class-Path") == null,
                        "Manifest Class-Path is outside the SDK lock");
            }
        }
        files.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
        var actual = new ArrayList<Path>();
        files.getLocationAsPaths(StandardLocation.CLASS_PATH).forEach(actual::add);
        require(actual.equals(jars), "Compiler classpath differs from the ordered SDK lock");
        files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
    }
    private final PairedNames names;
    private final JavacTask source, target;
    private final Trees trees;
    private final boolean fromYarn;
    private final Map<Element, String> declarations = new HashMap<>();

    private NamespacePass(PairedNames names, JavacTask source, JavacTask target, boolean fromYarn) {
        this.names = names;
        this.source = source;
        this.target = target;
        this.trees = Trees.instance(source);
        this.fromYarn = fromYarn;
    }

    private static final class Input extends SimpleJavaFileObject {
        private final String text;
        Input(String path, String text) {
            super(URI.create("mem:///" + path), Kind.SOURCE);
            require(uri.getPath().equals("/" + path) && !text.contains("\\u"), "Ambiguous Java input");
            this.text = text;
        }
        @Override public CharSequence getCharContent(boolean ignore) { return text; }
    }

    private static JavacTask task(JavaCompiler compiler, StandardJavaFileManager files, List<Path> jars,
                                  Map<String, String> inputs, DiagnosticCollector<JavaFileObject> errors) throws IOException {
        closedClasspath(files, jars);
        return (JavacTask) compiler.getTask(null, files, errors,
                List.of("--release", "17", "-proc:none", "-implicit:none"), null,
                inputs.entrySet().stream().map(e -> new Input(e.getKey(), e.getValue())).toList());
    }

    private static void verifyErrors(DiagnosticCollector<JavaFileObject> errors) {
        for (var d : errors.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR)
            throw new Problem(d.getSource() != null && "mem".equals(d.getSource().toUri().getScheme())
                    ? d.getSource().toUri().getPath().substring(1) : "src/main/java",
                    d.getLineNumber(), "SDK attribution failed (" + d.getCode() + ")");
    }

    public static void verify(Map<String, String> text, List<Path> jars, Map<String, Unit> plans) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        require(compiler != null, "A full JDK is required");
        var errors = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(errors, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = task(compiler, files, jars, text, errors);
            var units = task.parse();
            task.analyze();
            verifyErrors(errors);
            checkTargets(task, units, text, plans);
            verifyErrors(errors);
        }
    }

    public static Map<String, Unit> plan(Map<String, String> text, List<Path> sourceJars,
                                          List<Path> targetJars, boolean fromYarn) throws IOException {
        return plan(text, sourceJars, targetJars, fromYarn, Trees::getSourcePositions);
    }

    static Map<String, Unit> plan(Map<String, String> text, List<Path> sourceJars, List<Path> targetJars,
                                  boolean fromYarn, java.util.function.Function<Trees, SourcePositions> positions)
            throws IOException {
        var pair = new PairedNames(sourceJars, targetJars, fromYarn);
        var compiler = ToolProvider.getSystemJavaCompiler();
        require(compiler != null, "A full JDK is required");
        var errors = new DiagnosticCollector<JavaFileObject>();
        try (var old = compiler.getStandardFileManager(errors, Locale.ROOT, StandardCharsets.UTF_8);
             var next = compiler.getStandardFileManager(errors, Locale.ROOT, StandardCharsets.UTF_8)) {
            var source = task(compiler, old, sourceJars, text, errors);
            var target = task(compiler, next, targetJars, Map.of("Probe.java", "final class Probe {}"), errors);
            var units = source.parse();
            source.analyze();
            target.analyze();
            verifyErrors(errors);
            var pass = new NamespacePass(pair, source, target, fromYarn);
            var result = new LinkedHashMap<String, Unit>();
            for (var unit : units) {
                String path = unit.getSourceFile().toUri().getPath().substring(1);
                var scanner = pass.new Scanner(unit, text.get(path), positions.apply(pass.trees));
                try {
                    result.put(path, scanner.run());
                } catch (IllegalArgumentException problem) {
                    throw new Problem(path, scanner.line, problem.getMessage());
                }
            }
            verifyErrors(errors);
            require(result.keySet().equals(text.keySet()), "Incomplete source graph");
            return result;
        }
    }

    private static String binary(JavacTask task, TypeElement type) {
        return task.getElements().getBinaryName(type).toString().replace('.', '/');
    }

    private static String descriptor(JavacTask task, TypeMirror t) {
        var type = task.getTypes().erasure(t);
        return switch (type.getKind()) {
            case BOOLEAN -> "Z"; case BYTE -> "B"; case CHAR -> "C"; case SHORT -> "S";
            case INT -> "I"; case LONG -> "J"; case FLOAT -> "F"; case DOUBLE -> "D"; case VOID -> "V";
            case ARRAY -> "[" + descriptor(task, ((ArrayType) type).getComponentType());
            case DECLARED -> "L" + binary(task, (TypeElement) ((DeclaredType) type).asElement()) + ";";
            case EXECUTABLE -> {
                var method = (ExecutableType) type;
                var d = new StringBuilder("(");
                for (var arg : method.getParameterTypes()) d.append(descriptor(task, arg));
                yield d.append(')').append(descriptor(task, method.getReturnType())).toString();
            }
            default -> throw new IllegalArgumentException("Unresolved JVM type " + type.getKind());
        };
    }

    private static String javaName(String owner) { return owner.replace('/', '.').replace('$', '.'); }

    private static TypeElement lookup(JavacTask task, String owner) {
        var found = task.getElements().getTypeElement(javaName(owner));
        require(found != null && binary(task, found).equals(owner), "Unresolved SDK owner " + owner);
        return found;
    }

    private static Element exact(JavacTask task, Key key) {
        var hits = lookup(task, key.owner()).getEnclosedElements().stream()
                .filter(e -> e.getKind().isField() || e.getKind() == ElementKind.METHOD)
                .filter(e -> e.getSimpleName().contentEquals(key.name()) && descriptor(task, e.asType()).equals(key.descriptor()))
                .toList();
        require(hits.size() == 1, "Expected a unique SDK member " + key);
        return hits.get(0);
    }

    private Key member(Element e) {
        var k = new Key(binary(source, (TypeElement) e.getEnclosingElement()),
                e.getSimpleName().toString(), descriptor(source, e.asType()));
        var mapped = names.member(k);
        var dest = exact(target, mapped);
        require(e.getKind() == dest.getKind() && e.getModifiers().contains(Modifier.STATIC) ==
                dest.getModifiers().contains(Modifier.STATIC), "Incompatible mapped declaration " + k);
        return mapped;
    }

    private String renamed(Element e) {
        if (e == null || !(e.getEnclosingElement() instanceof TypeElement owner)) return null;
        if (!e.getKind().isField() && e.getKind() != ElementKind.METHOD) return null;
        if (binary(source, owner).startsWith(MC)) return member(e).name();
        if (!(e instanceof ExecutableElement method) || trees.getPath(e) == null ||
                method.getModifiers().contains(Modifier.STATIC)) return null;
        if (declarations.containsKey(e)) return declarations.get(e);
        Set<String> overrides = new HashSet<>();
        var queue = new ArrayDeque<TypeMirror>(source.getTypes().directSupertypes(owner.asType()));
        Set<Element> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            var parent = queue.remove();
            var type = (TypeElement) source.getTypes().asElement(parent);
            if (!seen.add(type)) continue;
            queue.addAll(source.getTypes().directSupertypes(parent));
            for (var base : type.getEnclosedElements()) {
                if (base.getKind() == ElementKind.METHOD && base.getSimpleName().equals(e.getSimpleName()) &&
                        source.getElements().overrides(method, (ExecutableElement) base, owner)) {
                    if (binary(source, type).startsWith(MC)) overrides.add(member(base).name());
                    else if (trees.getPath(base) == null) overrides.add(base.getSimpleName().toString());
                }
            }
        }
        require(overrides.size() <= 1, "Conflicting inherited method names " + method);
        String name = overrides.isEmpty() ? null : overrides.iterator().next();
        declarations.put(e, name);
        return name;
    }

    private static Binding binding(JavacTask task, Element e) {
        if (e == null || !(e.getEnclosingElement() instanceof TypeElement owner) ||
                !(e.getKind().isField() || e.getKind() == ElementKind.METHOD)) return null;
        return new Binding(new Key(binary(task, owner), e.getSimpleName().toString(), descriptor(task, e.asType())),
                e.getKind(), e.getModifiers().contains(Modifier.STATIC));
    }

    // Compare Minecraft and project override relationships, including declarations
    // which did not override anything before the namespace change.
    private static Set<OverrideEdge> dispatch(JavacTask task, ExecutableElement method, NamespacePass mapping) {
        Set<OverrideEdge> result = new HashSet<>();
        if (method.getKind() != ElementKind.METHOD || method.getModifiers().contains(Modifier.STATIC)) return result;
        var owner = (TypeElement) method.getEnclosingElement();
        var queue = new ArrayDeque<TypeMirror>(task.getTypes().directSupertypes(owner.asType()));
        Set<Element> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            var parent = queue.remove();
            var type = (TypeElement) task.getTypes().asElement(parent);
            if (!seen.add(type)) continue;
            queue.addAll(task.getTypes().directSupertypes(parent));
            boolean minecraft = binary(task, type).startsWith(MC);
            if (!minecraft && Trees.instance(task).getPath(type) == null) continue;
            for (var base : type.getEnclosedElements()) {
                if (base.getKind() != ElementKind.METHOD || !base.getSimpleName().equals(method.getSimpleName()) ||
                        !task.getElements().overrides(method, (ExecutableElement) base, owner)) continue;
                Key key = binding(task, method).key;
                Key inherited = binding(task, base).key;
                if (mapping != null) {
                    inherited = minecraft ? mapping.member(base) : mapping.projectKey(base, inherited);
                    key = mapping.projectKey(method, key);
                }
                result.add(new OverrideEdge(key, inherited));
            }
        }
        return result;
    }

    private Key projectKey(Element method, Key key) {
        String name = renamed(method);
        return new Key(key.owner(), name == null ? key.name() : name, names.descriptor(key.descriptor()));
    }

    public static void checkTargets(JavacTask task, Iterable<? extends CompilationUnitTree> units,
                                    Map<String, String> text, Map<String, Unit> plans) {
        var trees = Trees.instance(task);
        var pending = new HashSet<>(plans.keySet());
        for (var unit : units) {
            String path = unit.getSourceFile().toUri().getPath().substring(1);
            if (!pending.remove(path)) continue;
            var plan = plans.get(path);
            var destinations = plan.destinations(text.get(path));
            boolean unchanged = plan.text.equals(text.get(path));
            require(!unchanged || destinations.isEmpty(), "Unexpected relocation in unchanged unit");
            Map<Integer, Binding> relocated = new TreeMap<>();
            Map<Integer, Binding> expected = new TreeMap<>();
            Set<String> names = new HashSet<>();
            Map<Integer, String> expectedTypes = new HashMap<>();
            Map<String, String> spellings = new HashMap<>();
            Map<String, Integer> required = new HashMap<>();
            Set<String> typeNames = new HashSet<>();
            for (var use : plan.uses) {
                var destination = destinations.get(use.sourceEnd);
                if (use.binding instanceof Binding member) {
                    if (destination == null) expected.put(use.end, member);
                    else relocated.put(destination, member);
                    names.add(member.key.name());
                } else {
                    var type = (TypeBinding) use.binding;
                    if (unchanged || destination != null) {
                        expectedTypes.put(unchanged ? use.end : destination, type.owner);
                    }
                    if (!unchanged) {
                        // API rewrites can qualify a simple type, move it to a callback
                        // or introduce more qualified uses of the same SDK declaration.
                        String qualified = javaName(type.owner);
                        typeNames.add(qualified.substring(qualified.lastIndexOf('.') + 1));
                        for (String spelling : List.of(type.spelling, qualified)) {
                            String previous = spellings.put(spelling, type.owner);
                            if (previous != null && !previous.equals(type.owner))
                                throw new Problem(path, 1, "Ambiguous target type binding: " + spelling);
                        }
                        required.merge(type.owner, 1, Integer::sum);
                    }
                }
            }
            Map<Integer, Binding> actual = new TreeMap<>();
            Set<Integer> checkedTypes = new HashSet<>();
            Set<OverrideEdge> edges = new HashSet<>();
            new TreePathScanner<Void, Void>() {
                @Override public Void visitImport(ImportTree n, Void p) { return null; }
                @Override public Void visitMethod(MethodTree n, Void p) {
                    edges.addAll(dispatch(task, (ExecutableElement) trees.getElement(getCurrentPath()), null));
                    return super.visitMethod(n, p);
                }
                private void check(Tree n, String name) {
                    int end = Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, n));
                    if (end < 0) return;
                    String owner = expectedTypes.get(end);
                    if (owner == null && !unchanged && typeNames.contains(name) && !(n instanceof MemberReferenceTree))
                        owner = spellings.get(n.toString());
                    if (owner == null && !names.contains(name)) return;
                    var element = trees.getElement(getCurrentPath());
                    if (owner != null) {
                        if (!(element instanceof TypeElement t) || !binary(task, t).equals(owner))
                            throw new Problem(path, unit.getLineMap().getLineNumber(end - 1),
                                    "Target type binding changed: " + owner);
                        if (checkedTypes.add(end) && !unchanged) required.merge(owner, -1, Integer::sum);
                    }
                    if (!names.contains(name) || unchanged && !expected.containsKey(end)) return;
                    var resolved = binding(task, element);
                    if (resolved != null) actual.put(end, resolved);
                }
                @Override public Void visitIdentifier(IdentifierTree n, Void p) {
                    check(n, n.getName().toString());
                    return null;
                }
                @Override public Void visitMemberSelect(MemberSelectTree n, Void p) {
                    check(n, n.getIdentifier().toString());
                    return super.visitMemberSelect(n, p);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n, Void p) {
                    check(n, n.getName().toString());
                    return super.visitMemberReference(n, p);
                }
            }.scan(unit, null);
            if (!checkedTypes.containsAll(expectedTypes.keySet()) || required.values().stream().anyMatch(count -> count > 0))
                throw new Problem(path, 1, "Missing target type binding");
            // Only a proven copy at its exact destination may leave the lexical sequence.
            for (var entry : relocated.entrySet()) {
                if (!entry.getValue().equals(actual.remove(entry.getKey())))
                    throw new Problem(path, unit.getLineMap().getLineNumber(entry.getKey() - 1),
                            "Relocated member binding changed: " + entry.getValue().key);
            }
            // Pretty printing and callback extraction change offsets. Require the
            // same ordered, unambiguous sequence of surviving symbol uses.
            var found = actual.entrySet().iterator();
            for (var entry : expected.entrySet()) {
                var hit = found.hasNext() ? found.next() : null;
                if (hit == null || !entry.getValue().equals(hit.getValue()) ||
                        unchanged && !entry.getKey().equals(hit.getKey()))
                    throw new Problem(path, hit == null ? 1 : unit.getLineMap().getLineNumber(hit.getKey() - 1),
                            "Target member binding changed: " + entry.getValue().key);
            }
            if (found.hasNext() || !plan.dispatch.equals(edges))
                throw new Problem(path, 1, "Ambiguous target references or changed override relationship");
        }
        require(pending.isEmpty(), "Incomplete target attribution graph");
    }

    static List<Edit> ordered(List<Edit> edits) {
        var sorted = edits.stream().distinct().sorted(Comparator.comparingInt(Edit::start)
                .thenComparingInt(Edit::end)).toList();
        int cursor = 0;
        for (var edit : sorted) {
            require(edit.start >= cursor && edit.end > edit.start, "Overlapping namespace edits");
            cursor = edit.end;
        }
        return sorted;
    }

    private final class Scanner extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final String text;
        private final SourcePositions positions;
        private final List<Edit> edits = new ArrayList<>();
        private String mixin, mixinClass;
        private long line = 1;
        private final Map<Integer, Reference> expected = new TreeMap<>();
        private final Set<OverrideEdge> edges = new HashSet<>();

        @Override public Void scan(Tree n, Void p) {
            if (n != null && start(n) >= 0) line = unit.getLineMap().getLineNumber(start(n));
            return super.scan(n, p);
        }

        private String track(Tree node, Element e) {
            String name = renamed(e);
            // The mapping intersection can omit an incoming SDK overload.
            // Compare every surviving project use against target attribution.
            boolean projectUse = e != null && (e.getKind().isField() || e.getKind() == ElementKind.METHOD) &&
                    e.getEnclosingElement() instanceof TypeElement owner && trees.getPath(owner) != null;
            if (name != null || projectUse) {
                var sourceBinding = binding(source, e);
                var key = sourceBinding.key;
                var mapped = key.owner().startsWith(MC) ? names.member(key) :
                        projectKey(e, key);
                var value = new Binding(mapped, sourceBinding.kind, sourceBinding.isStatic);
                var previous = expected.put(end(node), value);
                require(previous == null || previous.equals(value), "Ambiguous reference span");
            }
            return name;
        }
        Scanner(CompilationUnitTree unit, String text, SourcePositions positions) {
            this.unit = unit;
            this.text = text;
            this.positions = positions;
        }

        Unit run() {
            String pkg = String.valueOf(unit.getPackageName());
            require(!pkg.startsWith("net.minecraft.") && !pkg.startsWith("org.spongepowered.") &&
                    !pkg.startsWith("net.fabricmc.") && !pkg.startsWith("net.minecraftforge."), "SDK namespace shadow");
            scan(unit, null);
            var sorted = ordered(edits);
            StringBuilder out = new StringBuilder();
            int cursor = 0;
            for (var e : sorted) {
                require(e.start() >= cursor, "Overlapping namespace edits");
                out.append(text, cursor, e.start()).append(e.text());
                cursor = e.end();
            }
            var uses = new ArrayList<Use>();
            int delta = 0, index = 0;
            for (var entry : expected.entrySet()) {
                while (index < sorted.size() && sorted.get(index).end <= entry.getKey()) {
                    var edit = sorted.get(index++);
                    delta += edit.text.length() - (edit.end - edit.start);
                }
                uses.add(new Use(entry.getKey(), entry.getKey() + delta, entry.getValue()));
            }
            return new Unit(out.append(text, cursor, text.length()).toString(), sorted, mixinClass, uses, edges, List.of());
        }

        private int start(Tree n) { return Math.toIntExact(positions.getStartPosition(unit, n)); }
        private int end(Tree n) { return Math.toIntExact(positions.getEndPosition(unit, n)); }
        private Element symbol(Tree n) { return trees.getElement(TreePath.getPath(unit, n)); }
        private void edit(int a, int b, String value) {
            require(a >= 0 && b > a && b <= text.length(), "Missing AST span");
            var original = text.substring(a, b);
            require(!original.contains("/*") && !original.contains("//"), "Comment inside namespace edit");
            if (!value.equals(original)) edits.add(new Edit(a, b, value));
        }
        private void suffix(Tree node, String old, String name) {
            if (name == null || name.equals(old)) return;
            int b = end(node);
            require(b >= old.length() && text.startsWith(old, b - old.length()), "Missing exact identifier span");
            edit(b - old.length(), b, name);
        }

        @Override public Void visitImport(ImportTree n, Void p) {
            String name = n.getQualifiedIdentifier().toString();
            require(!name.endsWith(".*"), "Unproven wildcard import");
            if (name.startsWith("net.minecraft.")) {
                if (n.isStatic()) {
                    int dot = name.lastIndexOf('.');
                    TypeElement owner = source.getElements().getTypeElement(name.substring(0, dot));
                    require(owner != null, "Missing static import owner");
                    String simple = name.substring(dot + 1);
                    var candidates = source.getElements().getAllMembers(owner).stream()
                            .filter(e -> e.getModifiers().contains(Modifier.STATIC) && e.getSimpleName().contentEquals(simple))
                            .toList();
                    require(candidates.size() == 1 && candidates.get(0).getEnclosingElement().equals(owner),
                            "Overloaded or inherited static import " + name);
                    var e = candidates.get(0);
                    require(e.getKind().isField() || e.getKind() == ElementKind.METHOD, "Unsupported static import kind");
                    var mapped = member(e);
                    edit(start(n.getQualifiedIdentifier()), end(n.getQualifiedIdentifier()),
                            javaName(mapped.owner()) + "." + mapped.name());
                    return null;
                }
                TypeElement t = source.getElements().getTypeElement(name);
                require(t != null, "Unresolved import " + name);
                String mapped = javaName(names.type(binary(source, t)));
                if (fromYarn) edit(start(n.getQualifiedIdentifier()), end(n.getQualifiedIdentifier()), mapped);
                else edit(start(n), end(n), "");
            }
            return null;
        }

        private boolean reference(Tree node, String spelling) {
            Element e = trees.getElement(getCurrentPath());
            if (e instanceof TypeElement t && (binary(source, t).startsWith(MC) || trees.getPath(t) != null)) {
                String originalOwner = binary(source, t);
                boolean minecraft = originalOwner.startsWith(MC);
                String owner = minecraft ? names.type(originalOwner) : originalOwner;
                var parent = getCurrentPath().getParentPath().getLeaf();
                int selector = parent instanceof MemberSelectTree select && select.getExpression() == node
                        ? end(select) : -1;
                String mapped = minecraft ? javaName(owner) : node.toString();
                if (minecraft && fromYarn && node instanceof IdentifierTree)
                    mapped = mapped.substring(mapped.lastIndexOf('.') + 1);
                var type = new TypeBinding(owner, mapped, selector);
                var previous = expected.put(end(node), type);
                require(previous == null || previous.equals(type), "Ambiguous type span");
                if (!minecraft) return false;
                String original = text.substring(start(node), end(node));
                require(!original.contains("<") && !original.contains("@"), "Parameterized or annotated owner");
                edit(start(node), end(node), mapped);
                return true;
            }
            if (!Set.of("this", "super", "class").contains(spelling)) {
                String name = track(node, e);
                if (node instanceof IdentifierTree && name != null && !name.equals(spelling)) {
                    for (var scope = trees.getScope(getCurrentPath()); scope != null; scope = scope.getEnclosingScope()) {
                        for (var local : scope.getLocalElements())
                            require(!local.getSimpleName().contentEquals(name), "Mapped identifier captured by " + name);
                    }
                }
                suffix(node, spelling, name);
            }
            return false;
        }

        @Override public Void visitIdentifier(IdentifierTree n, Void p) {
            if (end(n) >= 0 && start(n) >= 0) reference(n, n.getName().toString());
            return null;
        }
        @Override public Void visitMemberSelect(MemberSelectTree n, Void p) {
            if (start(n) < 0 || end(n) < 0) return super.visitMemberSelect(n, p);
            return reference(n, n.getIdentifier().toString()) ? null : super.visitMemberSelect(n, p);
        }
        @Override public Void visitMemberReference(MemberReferenceTree n, Void p) {
            if (start(n) < 0 || end(n) < 0) return super.visitMemberReference(n, p);
            suffix(n, n.getName().toString(), track(n, trees.getElement(getCurrentPath())));
            return super.visitMemberReference(n, p);
        }
        @Override public Void visitMethod(MethodTree n, Void p) {
            var method = (ExecutableElement) trees.getElement(getCurrentPath());
            edges.addAll(dispatch(source, method, NamespacePass.this));
            var name = renamed(method);
            if (name != null && !n.getName().contentEquals(name)) {
                int a = end(n.getReturnType());
                require(a >= 0, "Missing method return span");
                while (a < text.length() && Character.isWhitespace(text.charAt(a))) a++;
                String old = n.getName().toString();
                require(text.startsWith(old, a) && text.substring(a + old.length()).stripLeading().startsWith("("),
                        "Ambiguous override declaration");
                edit(a, a + old.length(), name);
            }
            return super.visitMethod(n, p);
        }

        private ExpressionTree argument(AnnotationTree n, String name) {
            for (var a : n.getArguments()) {
                if (a instanceof AssignmentTree pair) {
                    if (pair.getVariable().toString().equals(name)) return pair.getExpression();
                } else if (name.equals("value")) return a;
            }
            return null;
        }

        private List<? extends ExpressionTree> values(ExpressionTree e) {
            require(e != null, "Missing Mixin argument");
            if (e instanceof NewArrayTree array) {
                require(array.getInitializers() != null && !array.getInitializers().isEmpty(), "Empty Mixin selectors");
                return array.getInitializers();
            }
            return List.of(e);
        }

        private String literal(ExpressionTree e) {
            require(e instanceof LiteralTree l && l.getValue() instanceof String, "Nonliteral Mixin selector");
            String s = (String) ((LiteralTree) e).getValue();
            require(text.substring(start(e), end(e)).equals("\"" + s + "\""), "Escaped Mixin selector");
            return s;
        }

        private void selector(ExpressionTree e, boolean at) {
            String name = literal(e);
            String owner = mixin;
            if (at) {
                int stop = name.indexOf(';');
                require(name.startsWith("L") && stop > 1, "Expected owner-qualified @At");
                owner = name.substring(1, stop);
                name = name.substring(stop + 1);
            }
            int colon = name.indexOf(':');
            int split = colon >= 0 ? colon : name.indexOf('(');
            require(split > 0 && (at || colon < 0), "Mixin selector needs an exact descriptor");
            var key = new Key(owner, name.substring(0, split), name.substring(split + (colon >= 0 ? 1 : 0)));
            var mapped = member(exact(source, key));
            edit(start(e), end(e), "\"" + (at ? "L" + mapped.owner() + ";" : "") + mapped.name() +
                    (colon >= 0 ? ":" : "") + mapped.descriptor() + "\"");
        }

        @Override public Void visitAnnotation(AnnotationTree n, Void p) {
            String fqn = ((TypeElement) symbol(n.getAnnotationType())).getQualifiedName().toString();
            if (!fqn.startsWith("org.spongepowered.asm.mixin.") && !fqn.startsWith("com.llamalad7.mixinextras."))
                return super.visitAnnotation(n, p);
            require(argument(n, "remap") == null, "Explicit Mixin remap policy");
            switch (fqn) {
                case "org.spongepowered.asm.mixin.Mixin" -> {
                    require(mixin == null && unit.getTypeDecls().size() == 1 &&
                            ((ClassTree) unit.getTypeDecls().get(0)).getModifiers().getAnnotations().contains(n),
                            "Mixin must own a single top-level class");
                    mixinClass = binary(source, (TypeElement) symbol(unit.getTypeDecls().get(0))).replace('/', '.');
                    var value = argument(n, "value");
                    var targets = argument(n, "targets");
                    require((value == null) != (targets == null), "Conflicting Mixin targets");
                    var args = values(value == null ? targets : value);
                    require(args.size() == 1, "Multiple Mixin targets");
                    var arg = args.get(0);
                    if (targets != null) {
                        var raw = literal(arg);
                        require(!raw.contains("/"), "Expected binary Mixin target");
                        mixin = raw.replace('.', '/');
                        edit(start(arg), end(arg), "\"" + names.type(mixin).replace('/', '.') + "\"");
                    } else {
                        require(arg instanceof MemberSelectTree sel && sel.getIdentifier().contentEquals("class"),
                                "Missing Mixin class literal");
                        mixin = binary(source, (TypeElement) symbol(((MemberSelectTree) arg).getExpression()));
                    }
                    lookup(source, mixin);
                    lookup(target, names.type(mixin));
                }
                case "org.spongepowered.asm.mixin.injection.Inject", "org.spongepowered.asm.mixin.injection.Redirect" -> {
                    require(mixin != null && argument(n, "target") == null && argument(n, "slice") == null,
                            "Unowned Mixin injection");
                    for (var a : values(argument(n, "method"))) selector(a, false);
                }
                case "org.spongepowered.asm.mixin.injection.At" -> {
                    require(mixin != null && argument(n, "args") == null, "Unowned injection point");
                    String kind = literal(argument(n, "value"));
                    var ref = argument(n, "target");
                    if (Set.of("HEAD", "RETURN", "TAIL").contains(kind)) require(ref == null, "Unexpected @At target");
                    else {
                        require(Set.of("INVOKE", "FIELD").contains(kind) && ref != null &&
                                literal(ref).contains(":") == kind.equals("FIELD"), "Unverified @At kind or descriptor");
                        selector(ref, true);
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported Mixin annotation " + fqn);
            }
            return super.visitAnnotation(n, p);
        }
    }
}
