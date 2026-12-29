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
    public record Unit(String text, List<Edit> edits, boolean mixin) {}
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
        files.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
        files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
        return (JavacTask) compiler.getTask(null, files, errors,
                List.of("--release", "17", "-proc:none", "-implicit:none"), null,
                inputs.entrySet().stream().map(e -> new Input(e.getKey(), e.getValue())).toList());
    }

    private static void verifyErrors(DiagnosticCollector<JavaFileObject> errors) {
        for (var d : errors.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR)
            throw new IllegalArgumentException("SDK attribution failed at line " + d.getLineNumber() + " (" + d.getCode() + ")");
    }

    public static void verify(Map<String, String> text, List<Path> jars) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        require(compiler != null, "A full JDK is required");
        var errors = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(errors, Locale.ROOT, StandardCharsets.UTF_8)) {
            task(compiler, files, jars, text, errors).analyze();
            verifyErrors(errors);
        }
    }

    public static Map<String, Unit> plan(Map<String, String> text, List<Path> sourceJars,
                                          List<Path> targetJars, boolean fromYarn) throws IOException {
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
                try {
                    result.put(path, pass.new Scanner(unit, text.get(path)).run());
                } catch (IllegalArgumentException problem) {
                    throw new IllegalArgumentException(path + " - " + problem.getMessage(), problem);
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

    private final class Scanner extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final String text;
        private final List<Edit> edits = new ArrayList<>();
        private String mixin;
        Scanner(CompilationUnitTree unit, String text) { this.unit = unit; this.text = text; }

        Unit run() {
            String pkg = String.valueOf(unit.getPackageName());
            require(!pkg.startsWith("net.minecraft.") && !pkg.startsWith("org.spongepowered.") &&
                    !pkg.startsWith("net.fabricmc.") && !pkg.startsWith("net.minecraftforge."), "SDK namespace shadow");
            scan(unit, null);
            edits.sort(Comparator.comparingInt(Edit::start));
            StringBuilder out = new StringBuilder();
            int cursor = 0;
            for (var e : edits) {
                require(e.start() >= cursor, "Overlapping namespace edits");
                out.append(text, cursor, e.start()).append(e.text());
                cursor = e.end();
            }
            return new Unit(out.append(text, cursor, text.length()).toString(), List.copyOf(edits), mixin != null);
        }

        private int start(Tree n) { return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit, n)); }
        private int end(Tree n) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, n)); }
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
            if (e instanceof TypeElement t && binary(source, t).startsWith(MC)) {
                String mapped = javaName(names.type(binary(source, t)));
                if (fromYarn && node instanceof IdentifierTree)
                    mapped = mapped.substring(mapped.lastIndexOf('.') + 1);
                String original = text.substring(start(node), end(node));
                require(!original.contains("<") && !original.contains("@"), "Parameterized or annotated owner");
                edit(start(node), end(node), mapped);
                return true;
            }
            if (!Set.of("this", "super", "class").contains(spelling)) {
                String name = renamed(e);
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
            return reference(n, n.getIdentifier().toString()) ? null : super.visitMemberSelect(n, p);
        }
        @Override public Void visitMemberReference(MemberReferenceTree n, Void p) {
            suffix(n, n.getName().toString(), renamed(trees.getElement(getCurrentPath())));
            return super.visitMemberReference(n, p);
        }
        @Override public Void visitMethod(MethodTree n, Void p) {
            var name = renamed(trees.getElement(getCurrentPath()));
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
