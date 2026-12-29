package com.modporter.rules.fabric1171to1182;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Attribute both programs against disjoint locked classpaths. No processors, class generation,
 * source discovery or execution. Match the declaration selected at each use, including overloads.
 */
final class TypedMigration {
    static final class Rejection extends IllegalArgumentException {
        final Path file;
        final int line;
        Rejection(Path file, long line, String reason) {
            super(reason);
            this.file = file;
            this.line = line > 0 && line <= Integer.MAX_VALUE ? (int) line : 1;
        }
    }

    private record Source(Path path, String text) {
        JavaFileObject file() {
            return new SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return text; }
            };
        }
    }
    private record Result(Map<Path,String> files, Map<Path,List<String>> bindings) {}

    static Map<Path,String> migrate(Map<Path,String> sources, YarnNames.Side source, YarnNames.Side target)
            throws IOException {
        if (sources.isEmpty()) throw new IllegalArgumentException("No Java sources under src/main/java");
        var before = analyze(sources, source, target.names(), "16");
        var after = analyze(before.files(), target, target.names(), "17");
        if (!before.bindings().equals(after.bindings()) || !before.files().equals(after.files())) {
            throw new IllegalArgumentException("Target changed an owner, overload, evaluation or binding");
        }
        return before.files();
    }

    private static Result analyze(Map<Path,String> input, YarnNames.Side side, YarnNames destination,
                                  String release) throws IOException {
        JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "Full JDK required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, side.classpath());
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var units = input.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue()).file()).toList();
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                List.of("-proc:none", "--release", release, "-implicit:none"), null, units);
            var parsed = task.parse();
            task.analyze();
            diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .findFirst().ifPresent(d -> {
                    String reason = "Java " + release + " attribution failed";
                    if (d.getSource() == null) throw new IllegalArgumentException(reason);
                    throw new Rejection(Path.of(d.getSource().toUri()), d.getLineNumber(), reason);
                });
            var files = new LinkedHashMap<Path,String>();
            var proof = new LinkedHashMap<Path,List<String>>();
            var flow = new Visitor.VerticalFlow(task);
            flow.scan(parsed, null);
            flow.resolve();
            for (var unit : parsed) {
                Path file = Path.of(unit.getSourceFile().toUri());
                String text = Objects.requireNonNull(input.get(file), "Unexpected source unit");
                var visitor = new Visitor(task, unit, text, side.names(), destination, flow);
                visitor.scan(unit, null);
                files.put(file, visitor.render());
                proof.put(file, visitor.bindings);
            }
            if (!files.keySet().equals(input.keySet())) throw new IllegalArgumentException("Incomplete Java analysis");
            return new Result(files, proof);
        }
    }

    private static final class Visitor extends TreePathScanner<Void, Void> {
        private final Trees trees;
        private final Types types;
        private final Elements elements;
        private final CompilationUnitTree unit;
        private final String text;
        private final YarnNames from, to;
        private final List<String> bindings = new ArrayList<>();
        private final NavigableMap<Integer, Edit> edits = new TreeMap<>();
        private record Edit(int end, String value) {}
        private final Map<Tree, Long> constants = new IdentityHashMap<>();
        private final VerticalFlow flow;
        // Each stage is sign * y + offset modulo its Java width. Widening sign-extends
        // the int result, so keep that stage separate even if a later long offset cancels it.
        private record Vertical(int sign, long offset, TypeKind width, Vertical narrow) {
            long wrap(long value) { return width == TypeKind.INT ? (int) value : value; }

            Vertical transform(int factor, long shift) {
                return new Vertical(factor * sign, wrap(factor * offset + shift), width, narrow);
            }

            long atZero() {
                return narrow == null ? offset : wrap(sign * narrow.atZero() + offset);
            }

            // Invert the signed shift at the operand width, not the promoted comparison width.
            boolean fixedAt(long value) {
                if (width == TypeKind.INT && (int) value != value) return false;
                long bound = wrap(sign * (value - offset));
                return narrow == null ? isLimit(bound, true) : narrow.fixedAt(bound);
            }

            int coefficient() { return sign * (narrow == null ? 1 : narrow.coefficient()); }

            boolean fixedComparison(Tree.Kind op, boolean onLeft, long scalar) {
                if (fixedAt(scalar)) return true;
                if (op == Tree.Kind.EQUAL_TO || op == Tree.Kind.NOT_EQUAL_TO) return false;
                // Put the term on the left. For increasing terms, > and <= split at
                // scalar + 1. For decreasing terms, < and >= split at scalar - 1.
                // Invert that first value on the higher-y side through every width.
                boolean splitAbove = switch (op) {
                    case GREATER_THAN, LESS_THAN_EQUAL -> onLeft;
                    case LESS_THAN, GREATER_THAN_EQUAL -> !onLeft;
                    default -> throw new IllegalArgumentException("Expected comparison");
                };
                if (wrapsAtLimit()) return true;
                int step = coefficient();
                if (splitAbove != (step > 0)) return false;
                // Do not wrap an adjacent comparison point into the opposite extreme.
                if (step > 0 ? scalar == Long.MAX_VALUE : scalar == Long.MIN_VALUE) return false;
                return fixedAt(scalar + step);
            }

            // Ordered comparisons can also change truth at the signed wrap itself.
            boolean wrapsAtLimit() {
                long min = width == TypeKind.INT ? Integer.MIN_VALUE : Long.MIN_VALUE;
                long max = width == TypeKind.INT ? Integer.MAX_VALUE : Long.MAX_VALUE;
                return fixedAt(min) || fixedAt(max) || (narrow != null && narrow.wrapsAtLimit());
            }
        }

        // A marked expression without a form has an unproved definition (e.g. a mutable alias).
        private final Map<Tree, Vertical> forms = new IdentityHashMap<>();
        private final Map<Element, Vertical> aliasForms = new HashMap<>();
        private boolean worldScope;
        private Tree fixedBound;

        Visitor(JavacTask task, CompilationUnitTree unit, String text, YarnNames from, YarnNames to, VerticalFlow flow) {
            this.flow = flow;
            this.trees = Trees.instance(task);
            this.types = task.getTypes();
            this.elements = task.getElements();
            this.unit = unit;
            this.text = text;
            this.from = from;
            this.to = to;
            String pkg = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
            if (protectedNamespace(pkg)) {
                throw new IllegalArgumentException("Source shadows a protected SDK namespace: " + pkg);
            }
        }

        private static boolean protectedNamespace(String name) {
            return List.of("net.minecraft", "org.spongepowered.asm.mixin", "com.llamalad7.mixinextras")
                .stream().anyMatch(prefix -> name.equals(prefix) || name.startsWith(prefix + "."));
        }

        private IllegalArgumentException reject(Tree node, String reason) {
            long start = trees.getSourcePositions().getStartPosition(unit, node);
            return new Rejection(Path.of(unit.getSourceFile().toUri()),
                start < 0 ? 1 : unit.getLineMap().getLineNumber(start), reason);
        }

        String render() {
            checkScope();
            var out = new StringBuilder(text);
            int last = text.length();
            for (var entry : edits.descendingMap().entrySet()) {
                Edit edit = entry.getValue();
                if (edit.end() > last) throw reject(unit, "Overlapping symbol edits");
                out.replace(entry.getKey(), edit.end(), edit.value());
                last = entry.getKey();
            }
            return out.toString();
        }

        // Capture only the terminal identifier. Receiver and argument spans stay in their original
        // lexical context, including nested calls, side effects, lambdas, comments and short circuits.
        private void rename(Tree node, String oldName, String newName) {
            if (oldName.equals(newName)) return;
            int end = Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, node));
            int start = end - oldName.length();
            if (start < 0 || !text.startsWith(oldName, start) ||
                !javax.lang.model.SourceVersion.isIdentifier(newName) ||
                javax.lang.model.SourceVersion.isKeyword(newName) ||
                edits.putIfAbsent(start, new Edit(end, newName)) != null) {
                throw reject(node, "Cannot bind a unique identifier span for " + oldName);
            }
        }

        private String binary(TypeElement type) {
            return elements.getBinaryName(type).toString().replace('.', '/');
        }

        private String descriptor(TypeMirror mirror) {
            TypeMirror erased = types.erasure(mirror);
            return switch (erased.getKind()) {
                case BOOLEAN -> "Z"; case BYTE -> "B"; case CHAR -> "C"; case SHORT -> "S";
                case INT -> "I"; case LONG -> "J"; case FLOAT -> "F"; case DOUBLE -> "D"; case VOID -> "V";
                case ARRAY -> "[" + descriptor(((ArrayType) erased).getComponentType());
                case DECLARED -> "L" + binary((TypeElement) ((DeclaredType) erased).asElement()) + ";";
                default -> throw reject(unit, "Unresolved descriptor " + mirror);
            };
        }

        private String signature(ExecutableElement method) {
            return method.getParameters().stream().map(p -> descriptor(p.asType()))
                .collect(Collectors.joining("", "(", ")")) + descriptor(method.getReturnType());
        }

        private void guard(Tree node, String owner) {
            if (owner.startsWith("org/spongepowered/asm/mixin/") || owner.startsWith("com/llamalad7/mixinextras/")) {
                throw reject(node, "Custom Mixin selectors require manual review");
            }
            if (!owner.startsWith("net/minecraft/")) return;
            if (owner.startsWith("net/minecraft/world/gen/chunk/") ||
                owner.startsWith("net/minecraft/world/gen/noise/") ||
                owner.startsWith("net/minecraft/util/math/noise/") ||
                owner.startsWith("net/minecraft/world/gen/decorator/") ||
                owner.startsWith("net/minecraft/world/gen/densityfunction/") ||
                owner.startsWith("net/minecraft/world/gen/surfacebuilder/") ||
                owner.startsWith("net/minecraft/world/biome/source/") ||
                owner.contains("/NoiseChunkGenerator") || owner.contains("/ChunkGenerator") ||
                owner.contains("/NoiseConfig") || owner.contains("/GenerationShapeConfig")) {
                throw reject(node, "Unverified terrain generator or noise contract: " + owner);
            }
            if (owner.startsWith("net/minecraft/world/") || owner.startsWith("net/minecraft/server/world/") ||
                owner.startsWith("net/minecraft/client/world/") || owner.equals("net/minecraft/util/math/BlockPos") ||
                owner.equals("net/minecraft/util/math/ChunkSectionPos")) worldScope = true;
        }

        private void bind(Tree node, String token) {
            Element symbol = trees.getElement(getCurrentPath());
            if (symbol instanceof VariableElement variable) {
                if (variable.asType() instanceof DeclaredType declared && declared.asElement() instanceof TypeElement type) {
                    guard(node, binary(type));
                }
            }
            if (symbol instanceof TypeElement type) {
                String owner = binary(type);
                guard(node, owner);
                if (!owner.startsWith("net/minecraft/")) return;
                String identity = from.id(owner);
                String target = to.named(identity);
                guard(node, target);
                String simple = type.getSimpleName().toString();
                if (!token.equals(simple) || !owner.endsWith(simple) ||
                    !target.startsWith(owner.substring(0, owner.length() - simple.length()))) {
                    throw reject(node, "Package or enclosing-type move needs a separate contract: " + owner);
                }
                String replacement = target.substring(owner.length() - simple.length());
                if (replacement.contains("/") || replacement.contains("$")) throw reject(node, "Nested type move");
                bindings.add("type " + identity);
                rename(node, token, replacement);
                return;
            }
            if (symbol == null || !(symbol.getEnclosingElement() instanceof TypeElement type)) return;
            String owner = binary(type);
            if (!owner.startsWith("net/minecraft/")) return;
            guard(node, owner);
            String desc;
            if (symbol.getKind() == ElementKind.METHOD && symbol instanceof ExecutableElement method) {
                if (method.isVarArgs()) throw reject(node, "Unverified varargs call");
                desc = signature(method);
            } else if (symbol.getKind().isField() && !token.equals("class")) {
                desc = descriptor(symbol.asType());
            } else {
                return;
            }
            if (!token.contentEquals(symbol.getSimpleName())) throw reject(node, "Unbound member " + token);
            var id = from.identity(owner, token, desc);
            String replacement = to.named(id);
            guard(node, to.named(id.owner()));
            bindings.add(symbol.getKind() + " " + id + " " + symbol.getModifiers().contains(Modifier.STATIC));
            rename(node, token, replacement);
        }

        @Override public Void visitImport(ImportTree node, Void p) {
            String name = node.getQualifiedIdentifier().toString();
            if (name.startsWith("net.minecraft.") && (node.isStatic() || name.endsWith(".*"))) {
                throw reject(node, "Static or wildcard Minecraft import");
            }
            boolean previous = worldScope;
            super.visitImport(node, p);
            worldScope = previous;
            return null;
        }

        @Override public Void visitIdentifier(IdentifierTree node, Void p) {
            bind(node, node.getName().toString());
            return super.visitIdentifier(node, p);
        }

        @Override public Void visitMemberSelect(MemberSelectTree node, Void p) {
            bind(node, node.getIdentifier().toString());
            return super.visitMemberSelect(node, p);
        }

        @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
            Element ref = trees.getElement(getCurrentPath());
            if (ref == null || (ref.getEnclosingElement() instanceof TypeElement type &&
                binary(type).startsWith("net/minecraft/"))) throw reject(node, "Unverified Minecraft method reference");
            return super.visitMemberReference(node, p);
        }

        @Override public Void visitNewClass(NewClassTree node, Void p) {
            Element ref = trees.getElement(getCurrentPath());
            if (ref instanceof ExecutableElement ctor && ctor.getEnclosingElement() instanceof TypeElement type &&
                binary(type).startsWith("net/minecraft/")) {
                guard(node, binary(type));
                bindings.add("new " + from.id(binary(type)) + from.intermediary(signature(ctor)));
            }
            super.visitNewClass(node, p);
            if (ref instanceof ExecutableElement constructor &&
                    constructor.getEnclosingElement() instanceof TypeElement owner &&
                    binary(owner).equals("net/minecraft/util/math/BlockPos") && node.getArguments().size() == 3) {
                checkBound(node.getArguments().get(1), false);
            }
            return null;
        }

        @Override public Void visitMethod(MethodTree node, Void p) {
            boolean outerWorld = worldScope;
            Tree outerBound = fixedBound;
            worldScope = false;
            fixedBound = null;
            Element declaration = trees.getElement(getCurrentPath());
            if (declaration instanceof ExecutableElement method && method.getKind() == ElementKind.METHOD &&
                method.getEnclosingElement() instanceof TypeElement type) {
                for (TypeMirror parent : types.directSupertypes(type.asType())) {
                    if (!(types.asElement(parent) instanceof TypeElement base)) continue;
                    for (Element member : elements.getAllMembers(base)) {
                        if (member instanceof ExecutableElement inherited &&
                            inherited.getSimpleName().equals(method.getSimpleName()) &&
                            inherited.getEnclosingElement() instanceof TypeElement owner &&
                            binary(owner).startsWith("net/minecraft/") && elements.overrides(method, inherited, type)) {
                            throw reject(node, "Custom Minecraft override requires a callback contract");
                        }
                    }
                }
            }
            super.visitMethod(node, p);
            checkScope();
            worldScope = outerWorld;
            fixedBound = outerBound;
            return null;
        }

        private void checkScope() {
            if (worldScope && fixedBound != null) throw reject(fixedBound, "Fixed vertical bound");
        }

        // Index all source units before validating any of them. A field may be read before
        // its declaration or written in a different unit. Never replay edits during discovery.
        private static final class VerticalFlow extends TreePathScanner<Void, Void> {
            private final Trees trees;
            private final Elements elements;
            private final Types types;
            private final Map<Element, TreePath> declarations = new HashMap<>();
            private final Map<ExecutableElement, List<TreePath>> dispatch = new HashMap<>();
            private final Map<Tree, List<TreePath>> factoryReturns = new IdentityHashMap<>();
            private final Map<TreePath, ExecutableElement> numericCalls = new IdentityHashMap<>();
            private final Map<TreePath, ExpressionTree> inlineWrites = new IdentityHashMap<>();
            private final Map<Tree, Closure> closures = new IdentityHashMap<>();
            private final Map<Tree, TreePath> comparisons = new IdentityHashMap<>();
            private final Map<Tree, Set<Element>> definitions = new IdentityHashMap<>();
            private final Map<Tree, Set<Element>> mutations = new IdentityHashMap<>();
            private record CallInput(TreePath path, boolean callback, boolean receiver) {}
            private record CallSite(ExecutableElement method, boolean exact, boolean receiverSam, List<CallInput> inputs) {}
            private final Map<Tree, CallSite> calls = new IdentityHashMap<>();
            private record CallArg(ExecutableElement method, boolean exact, int index, TreePath path) {
                Tree site() { return path.getParentPath().getLeaf(); }
            }
            private final Map<Tree, CallArg> callArgs = new IdentityHashMap<>();
            private final Map<Tree, TreePath> samReceivers = new IdentityHashMap<>();
            private final Map<ExecutableElement, List<TreePath>> samLambdas = new HashMap<>();
            private final Map<ExecutableElement, List<TreePath>> samReferences = new HashMap<>();
            private final Map<Element, Set<CallArg>> paramBindings = new HashMap<>();
            private record OpaqueSam(ExecutableElement method, int index) {}
            private final Map<Tree, Set<OpaqueSam>> opaqueSamTargets = new IdentityHashMap<>();
            private final Set<Tree> opaqueSamCalls = Collections.newSetFromMap(new IdentityHashMap<>());
            private final Map<Element, Set<CallArg>> opaqueArguments = new HashMap<>();
            private final Map<Element, Set<Tree>> verticalSites = new HashMap<>();
            private final Map<Tree, Set<Element>> deferredParams = new IdentityHashMap<>();
            private final Set<ExecutableElement> referencedMethods = new HashSet<>();
            private final List<CallSite> queries = new ArrayList<>();
            private final List<CallSite> callStores = new ArrayList<>();
            private final List<List<TreePath>> stores = new ArrayList<>();
            private final Set<Tree> opaqueScopes = Collections.newSetFromMap(new IdentityHashMap<>());
            private final Map<Element, List<Binding>> bindings = new HashMap<>();
            private final Map<Binding, Set<Binding>> aliases = new HashMap<>();
            private final Map<Binding, Set<TreePath>> callbacks = new HashMap<>();
            private final Map<Element, Set<TreePath>> targets = new HashMap<>();
            private record Binding(Element symbol, TreePath value) {}
            private final Map<Element, List<TreePath>> uses = new HashMap<>();
            private final Map<Element, TreePath> iterables = new HashMap<>();
            private final Map<Element, NewArrayTree> localArrays = new HashMap<>();
            private final Set<Element> assigned = new HashSet<>();
            private final Set<Tree> literalResults = Collections.newSetFromMap(new IdentityHashMap<>());
            // Only values supplied exclusively by one method's formals may
            // restrict that method's callbacks to the supplying call sites.
            private record Origin(ExecutableElement parameterOwner) {}
            private static final Origin INDEPENDENT = new Origin(null);
            private record Pending(TreePath path, Origin origin) {}
            private final Map<Tree, Origin> vertical = new IdentityHashMap<>();
            private final Map<Element, Origin> tainted = new HashMap<>();
            private final Map<Binding, Origin> mutated = new HashMap<>();
            private final Map<CallSite, Origin> reachedCalls = new IdentityHashMap<>();
            private final Deque<Pending> pending = new ArrayDeque<>();
            private final Deque<Element> pendingCallbacks = new ArrayDeque<>();

            VerticalFlow(JavacTask task) {
                trees = Trees.instance(task);
                elements = task.getElements();
                types = task.getTypes();
            }

            private void define(Element target, ExpressionTree value, boolean mutable) {
                if (value == null || !(target instanceof VariableElement)) return;
                definitions.computeIfAbsent(value, ignored -> new HashSet<>()).add(target);
                if (mutable || target.getKind().isField()) assigned.add(target);
            }

            // Subscripts select storage, never the index variable. Stop at the bound field
            // (including this.x), so writes cannot taint every member of the enclosing class.
            private TreePath storage(TreePath path) {
                while (true) {
                    Tree node = path.getLeaf();
                    if (node instanceof ParenthesizedTree group) path = new TreePath(path, group.getExpression());
                    else if (node instanceof TypeCastTree cast) path = new TreePath(path, cast.getExpression());
                    else if (node instanceof ArrayAccessTree array) path = new TreePath(path, array.getExpression());
                    else return path;
                }
            }

            private Element variable(TreePath path) {
                Element symbol = trees.getElement(path);
                if (!(symbol instanceof VariableElement) || symbol.getSimpleName().contentEquals("this") ||
                        symbol.getSimpleName().contentEquals("super")) return null;
                return symbol;
            }

            private void mutate(TreePath destination, ExpressionTree value) {
                TreePath base = storage(destination);
                Element target = variable(base);
                if (target != null) {
                    mutations.computeIfAbsent(value, ignored -> new HashSet<>()).add(target);
                }
                if (base.getLeaf() instanceof MemberSelectTree field && target != null &&
                        !target.getModifiers().contains(Modifier.STATIC)) {
                    mutate(new TreePath(base, field.getExpression()), value);
                } else if (base.getLeaf() instanceof ConditionalExpressionTree choice) {
                    mutate(new TreePath(base, choice.getTrueExpression()), value);
                    mutate(new TreePath(base, choice.getFalseExpression()), value);
                } else if (base.getLeaf() instanceof MethodInvocationTree || base.getLeaf() instanceof NewClassTree) {
                    // Resolve inline views after all source declarations are indexed.
                    inlineWrites.put(base, value);
                }
            }

            @Override public Void visitClass(ClassTree node, Void p) {
                declarations.put(trees.getElement(getCurrentPath()), getCurrentPath());
                return super.visitClass(node, p);
            }

            @Override public Void visitMethod(MethodTree node, Void p) {
                declarations.put(trees.getElement(getCurrentPath()), getCurrentPath());
                return super.visitMethod(node, p);
            }

            @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                TreePath path = getCurrentPath();
                if (trees.getElement(path) instanceof ExecutableElement method) referencedMethods.add(method);
                for (var contract : samContracts(trees.getTypeMirror(path))) {
                    samReferences.computeIfAbsent(contract, ignored -> new ArrayList<>()).add(path);
                }
                return super.visitMemberReference(node, p);
            }

            @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
                TreePath path = getCurrentPath();
                for (var contract : samContracts(trees.getTypeMirror(path))) {
                    samLambdas.computeIfAbsent(contract, ignored -> new ArrayList<>()).add(path);
                }
                return super.visitLambdaExpression(node, p);
            }

            private Set<ExecutableElement> samContracts(TypeMirror type) {
                var contracts = new LinkedHashSet<ExecutableElement>();
                for (TypeElement owner : boundTypes(type)) {
                    if (!elements.isFunctionalInterface(owner)) continue;
                    var methods = ElementFilter.methodsIn(elements.getAllMembers(owner)).stream()
                        .filter(method -> method.getModifiers().contains(Modifier.ABSTRACT) && !objectMethod(method))
                        .toList();
                    contracts.addAll(methods);
                    // getAllMembers hides overridden declarations. A call through a
                    // base interface can still reach a specialized SAM.
                    var seen = new HashSet<TypeElement>();
                    Deque<TypeMirror> parents = new ArrayDeque<>(owner.getInterfaces());
                    while (!parents.isEmpty()) {
                        if (!(types.asElement(parents.removeFirst()) instanceof TypeElement base) || !seen.add(base)) continue;
                        parents.addAll(base.getInterfaces());
                        for (var inherited : ElementFilter.methodsIn(base.getEnclosedElements())) {
                            if (!inherited.getModifiers().contains(Modifier.STATIC) &&
                                    !inherited.getModifiers().contains(Modifier.PRIVATE) && !objectMethod(inherited) &&
                                    methods.stream().anyMatch(method -> elements.overrides(method, inherited, owner))) {
                                contracts.add(inherited);
                            }
                        }
                    }
                }
                return contracts;
            }

            // Only a confined declaration with no indirect entry can rely solely on
            // indexed calls. An override may also be invoked through an external contract.
            private boolean closedCallers(Element parameter) {
                if (!(parameter.getEnclosingElement() instanceof ExecutableElement method) ||
                        !declarations.containsKey(method) || referencedMethods.contains(method)) return false;
                if (method.getModifiers().contains(Modifier.PRIVATE)) return true;
                if (!(method.getEnclosingElement() instanceof TypeElement owner) ||
                        owner.getNestingKind() != NestingKind.LOCAL &&
                        owner.getNestingKind() != NestingKind.ANONYMOUS) return false;
                if (method.getKind() == ElementKind.CONSTRUCTOR || method.getModifiers().contains(Modifier.STATIC)) {
                    return true;
                }
                for (TypeMirror parent : types.directSupertypes(owner.asType())) {
                    if (!(types.asElement(parent) instanceof TypeElement base)) return false;
                    for (var inherited : ElementFilter.methodsIn(elements.getAllMembers(base))) {
                        if (elements.overrides(method, inherited, owner)) return false;
                    }
                }
                return true;
            }

            // Separate bindings of a reassigned local do not themselves share storage.
            // A read through that local can expose any of its possible bindings.
            private void alias(Element target, TreePath value) {
                if (!(target instanceof VariableElement) || target.asType().getKind().isPrimitive()) return;
                bindings.computeIfAbsent(target, ignored -> new ArrayList<>()).add(new Binding(target, value));
            }

            private List<Binding> locations(Element symbol) {
                return bindings.getOrDefault(symbol, List.of(new Binding(symbol, null)));
            }

            private boolean virtual(ExecutableElement method) {
                Set<Modifier> modifiers = method.getModifiers();
                return method.getKind() == ElementKind.METHOD && !modifiers.contains(Modifier.STATIC) &&
                    !modifiers.contains(Modifier.PRIVATE) && !modifiers.contains(Modifier.FINAL);
            }

            private boolean openHierarchy(TypeElement owner) {
                return owner.getNestingKind() != NestingKind.LOCAL && owner.getNestingKind() != NestingKind.ANONYMOUS &&
                    !owner.getModifiers().contains(Modifier.FINAL);
            }

            private boolean openDispatch(ExecutableElement method) {
                return virtual(method) && method.getEnclosingElement() instanceof TypeElement owner && openHierarchy(owner);
            }

            // Local classes have no external subclasses, but another local class
            // can still override the implementation reached through inherited this.
            private List<TypeElement> thisOwners(TypeElement owner) {
                var owners = new ArrayList<TypeElement>();
                owners.add(owner);
                if (!owner.getModifiers().contains(Modifier.FINAL) && owner.getNestingKind() != NestingKind.ANONYMOUS) {
                    TypeMirror base = types.erasure(owner.asType());
                    for (Element element : declarations.keySet()) {
                        if (element instanceof TypeElement sub && !sub.equals(owner) &&
                                types.isSubtype(types.erasure(sub.asType()), base)) owners.add(sub);
                    }
                }
                return owners;
            }

            private static boolean isSuperReceiver(ExpressionTree receiver) {
                return receiver instanceof IdentifierTree id && id.getName().contentEquals("super") ||
                    receiver instanceof MemberSelectTree select && select.getIdentifier().contentEquals("super");
            }

            private static boolean isThis(Tree node) {
                return node instanceof IdentifierTree id && id.getName().contentEquals("this") ||
                    node instanceof MemberSelectTree select && select.getIdentifier().contentEquals("this");
            }

            private static boolean isSuperDispatch(MethodInvocationTree node) {
                return node.getMethodSelect() instanceof MemberSelectTree select && isSuperReceiver(select.getExpression());
            }

            private static boolean isSuperDispatch(MemberReferenceTree node) {
                return isSuperReceiver(node.getQualifierExpression());
            }

            private List<TreePath> declaredBody(ExecutableElement method) {
                TreePath declaration = declarations.get(method);
                return declaration != null && declaration.getLeaf() instanceof MethodTree tree && tree.getBody() != null
                    ? List.of(declaration) : List.of();
            }

            // Resolve only after indexing all units. Explicit super calls must bypass the
            // virtual target cache even when the same declaration is also called virtually.
            private List<TreePath> dispatchTargets(ExecutableElement method, boolean exact) {
                if (exact) return declaredBody(method);
                return dispatch.computeIfAbsent(method, selected -> {
                    var bodies = new LinkedHashSet<>(declaredBody(selected));
                    if (virtual(selected) && selected.getEnclosingElement() instanceof TypeElement base) {
                        TypeMirror erasedBase = types.erasure(base.asType());
                        for (Element element : declarations.keySet()) {
                            if (!(element instanceof TypeElement sub) ||
                                    !types.isSubtype(types.erasure(sub.asType()), erasedBase)) continue;
                            // A subclass can implement an interface with a method inherited
                            // from a parent that has no relationship to that interface.
                            for (Element member : elements.getAllMembers(sub)) {
                                if (!(member instanceof ExecutableElement candidate) ||
                                        !candidate.getSimpleName().equals(selected.getSimpleName())) continue;
                                TreePath source = declarations.get(candidate);
                                if (source != null && source.getLeaf() instanceof MethodTree override &&
                                        override.getBody() != null && elements.overrides(candidate, selected, sub)) {
                                    bodies.add(source);
                                }
                            }
                        }
                    }
                    return List.copyOf(bodies);
                });
            }

            // Resolve against the actual owner, including inherited implementations
            // whose declaring class does not itself implement the interface.
            private List<TreePath> samBodies(TypeElement owner, ExecutableElement method) {
                var bodies = new ArrayList<TreePath>();
                for (var candidate : ElementFilter.methodsIn(elements.getAllMembers(owner))) {
                    if (candidate.getSimpleName().equals(method.getSimpleName()) &&
                            elements.overrides(candidate, method, owner)) bodies.addAll(declaredBody(candidate));
                }
                return bodies;
            }

            // A callback can expose captured storage even when it takes no arguments.
            // Follow source declarations as well as syntax (including recursive factories),
            // but defer tainting executable parameters until the callback is reached.
            private final class Closure extends TreePathScanner<Void, Void> {
                final Set<Element> references = new HashSet<>();
                final Set<Element> parameters = new HashSet<>();
                final List<TreePath> receivers = new ArrayList<>();
                final Set<Tree> scopes = Collections.newSetFromMap(new IdentityHashMap<>());
                final Deque<TreePath> work = new ArrayDeque<>();
                final Set<TypeElement> constructed = new HashSet<>();
                boolean hasCallback;
                boolean opaque;

                boolean mayCarryCallback() { return hasCallback || opaque; }

                Closure(TreePath root) {
                    Set<Tree> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                    if (isThis(root.getLeaf())) {
                        // The attributed type of Outer.this is Outer, even inside an inner class.
                        if (types.asElement(trees.getTypeMirror(root)) instanceof TypeElement owner) {
                            thisOwners(owner).forEach(this::inspectConstruction);
                            opaque |= openHierarchy(owner);
                        }
                        if (!hasCallback) opaque = true;
                    } else work.add(root);
                    while (!work.isEmpty()) {
                        TreePath next = work.removeFirst();
                        if (seen.add(next.getLeaf())) scan(next, null);
                    }
                }

                private void capture() {
                    Element symbol = variable(getCurrentPath());
                    if (symbol != null && !symbol.asType().getKind().isPrimitive()) references.add(symbol);
                }

                @Override public Void visitIdentifier(IdentifierTree node, Void p) {
                    capture();
                    return null;
                }

                @Override public Void visitMemberSelect(MemberSelectTree node, Void p) {
                    capture();
                    return super.visitMemberSelect(node, p);
                }

                @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
                    hasCallback = true;
                    for (VariableTree parameter : node.getParameters()) {
                        parameters.add(trees.getElement(new TreePath(getCurrentPath(), parameter)));
                    }
                    return scan(node.getBody(), p);
                }

                @Override public Void visitMethod(MethodTree node, Void p) {
                    scopes.add(node);
                    if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method) {
                        if (possibleCallable(method.getReturnType())) hasCallback = true;
                        parameters.addAll(method.getParameters());
                    }
                    return scan(node.getBody(), p);
                }

                @Override public Void visitClass(ClassTree node, Void p) {
                    // A local class declaration alone executes none of its members.
                    return null;
                }

                private void inspectConstruction(TypeElement owner) {
                    if (!constructed.add(owner)) return;

                    // A compiled, non-functional interface can itself extend a SAM.
                    // Visit declarations once even through diamonds and generic substitutions.
                    Set<TypeElement> seen = new HashSet<>();
                    Deque<TypeMirror> hierarchy = new ArrayDeque<>();
                    hierarchy.add(owner.asType());
                    while (!hierarchy.isEmpty()) {
                        TypeMirror type = hierarchy.removeFirst();
                        if (type.getKind() != TypeKind.DECLARED || !(types.asElement(type) instanceof TypeElement base)) {
                            throw new IllegalArgumentException("Unresolved callback supertype: " + type);
                        }
                        if (!seen.add(base)) continue;
                        var parents = types.directSupertypes(type);
                        if (parents.isEmpty() && !base.equals(elements.getTypeElement("java.lang.Object"))) {
                            throw new IllegalArgumentException("Incomplete callback hierarchy: " + base);
                        }
                        hierarchy.addAll(parents);
                        if (functional(type)) followSam(owner, base);

                        TreePath source = declarations.get(base);
                        if (source == null || !(source.getLeaf() instanceof ClassTree tree)) continue;
                        for (Tree member : tree.getMembers()) {
                            if (member instanceof BlockTree || member instanceof VariableTree field &&
                                    field.getInitializer() != null) work.add(new TreePath(source, member));
                        }
                    }
                }

                private void followSam(TypeElement owner, TypeElement contract) {
                    hasCallback = true;
                    for (var method : ElementFilter.methodsIn(elements.getAllMembers(contract))) {
                        if (!method.getModifiers().contains(Modifier.ABSTRACT) || objectMethod(method)) continue;
                        var bodies = samBodies(owner, method);
                        work.addAll(bodies);
                        if (bodies.isEmpty()) opaque = true;
                    }
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    // this()/super() and void or primitive helpers can install callbacks.
                    Element selected = trees.getElement(getCurrentPath());
                    boolean exact = isSuperDispatch(node);
                    // Keep the cached closure independent of which caller supplied a SAM.
                    // Resolve its receiver only when the callback is actually reached.
                    TreePath receiver = samReceivers.get(node);
                    TypeMirror result = trees.getTypeMirror(getCurrentPath());
                    if (receiver != null) {
                        receivers.add(receiver);
                        opaque |= opaqueSamCalls.contains(receiver.getLeaf());
                        if (result != null && possibleCallable(result)) hasCallback = true;
                        return super.visitMethodInvocation(node, p);
                    }
                    List<TreePath> targets = selected instanceof ExecutableElement method
                        ? dispatchTargets(method, exact) : List.of();
                    work.addAll(targets);
                    if (result != null && !result.getKind().isPrimitive() && result.getKind() != TypeKind.VOID) {
                        if (possibleCallable(result)) hasCallback = true;
                        if (selected instanceof ExecutableElement method) {
                            // An unknown implementation can expose mutable storage or another
                            // executable. A final JDK value cannot carry either one.
                            if ((targets.isEmpty() || (!exact && openDispatch(method))) &&
                                    !valueType(result, false)) opaque = true;
                        } else opaque = true;
                    }
                    return super.visitMethodInvocation(node, p);
                }

                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    hasCallback = true;
                    Element target = trees.getElement(getCurrentPath());
                    if (target instanceof ExecutableElement method) {
                        boolean exact = isSuperDispatch(node);
                        TreePath qualifier = new TreePath(getCurrentPath(), node.getQualifierExpression());
                        if (!exact && abstractSam(trees.getTypeMirror(qualifier), method) &&
                                !isTypeReferenceQualifier(qualifier)) {
                            receivers.add(qualifier);
                            return scan(node.getQualifierExpression(), p);
                        }
                        List<TreePath> targets = dispatchTargets(method, exact);
                        work.addAll(targets);
                        if (targets.isEmpty() || (!exact && openDispatch(method))) opaque = true;
                        if (method.getKind() == ElementKind.CONSTRUCTOR) {
                            inspectConstruction((TypeElement) method.getEnclosingElement());
                        }
                    } else opaque = true;
                    return scan(node.getQualifierExpression(), p);
                }

                @Override public Void visitNewClass(NewClassTree node, Void p) {
                    if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ctor) {
                        work.addAll(dispatchTargets(ctor, true));
                        inspectConstruction((TypeElement) ctor.getEnclosingElement());
                    } else opaque = true;
                    scan(node.getEnclosingExpression(), p);
                    return scan(node.getArguments(), p);
                }
            }

            private Closure closure(TreePath path) {
                return closures.computeIfAbsent(path.getLeaf(), ignored -> new Closure(path));
            }

            // Primitive computations outside callbacks (length, indices and tests) cannot
            // share storage. Inside a callback even a void call may retain a reference.
            private class Inputs extends TreePathScanner<Void, Void> {
                void reference(Element symbol) {}
                void callback(TreePath path) { closure(path).references.forEach(this::reference); }

                @Override public Void scan(Tree node, Void p) {
                    if (node instanceof ExpressionTree) {
                        TypeMirror type = trees.getTypeMirror(new TreePath(getCurrentPath(), node));
                        if (type != null && type.getKind().isPrimitive()) return null;
                    }
                    return super.scan(node, p);
                }

                private void collect() {
                    Element symbol = variable(getCurrentPath());
                    if (symbol != null && !symbol.asType().getKind().isPrimitive()) reference(symbol);
                }

                @Override public Void visitIdentifier(IdentifierTree node, Void p) {
                    collect();
                    return null;
                }

                @Override public Void visitMemberSelect(MemberSelectTree node, Void p) {
                    collect();
                    return super.visitMemberSelect(node, p);
                }

                @Override public Void visitArrayAccess(ArrayAccessTree node, Void p) {
                    return scan(node.getExpression(), p);
                }

                @Override public Void visitNewArray(NewArrayTree node, Void p) {
                    return scan(node.getInitializers(), p);
                }

                @Override public Void visitConditionalExpression(ConditionalExpressionTree node, Void p) {
                    scan(node.getTrueExpression(), p);
                    return scan(node.getFalseExpression(), p);
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method && query(method)) {
                        // A reference-valued lookup can itself expose mutable storage.
                        if (!Set.of("get", "getOrDefault").contains(method.getSimpleName().toString())) return null;
                        scan(node.getMethodSelect(), p);
                        if (method.getSimpleName().contentEquals("getOrDefault")) scan(node.getArguments().get(1), p);
                        return null;
                    }
                    return super.visitMethodInvocation(node, p);
                }

                @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
                    callback(getCurrentPath());
                    return null;
                }

                @Override public Void visitMemberReference(MemberReferenceTree node, Void p) {
                    callback(getCurrentPath());
                    return null;
                }

                @Override public Void visitClass(ClassTree node, Void p) { return null; }
            }

            private final class References extends Inputs {
                final Set<Element> symbols = new HashSet<>();
                private final Deque<TreePath> returned = new ArrayDeque<>();
                boolean inline;

                References(TreePath path) {
                    if (trees.getTypeMirror(path).getKind().isPrimitive()) return;
                    scan(path, null);
                    // Scan each returned expression from its own declaration path, even
                    // when factories return calls to one another.
                    if (returned.isEmpty()) return;
                    Set<Tree> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                    seen.add(path.getLeaf());
                    while (!returned.isEmpty()) {
                        TreePath value = returned.removeFirst();
                        if (seen.add(value.getLeaf()) && !trees.getTypeMirror(value).getKind().isPrimitive()) {
                            scan(value, null);
                        }
                    }
                }

                @Override void reference(Element symbol) { symbols.add(symbol); }
                @Override void callback(TreePath path) {
                    inline = true;
                    super.callback(path);
                }

                private void include(TreePath target) {
                    Closure body = closure(target);
                    symbols.addAll(body.references);
                    if (body.mayCarryCallback()) inline = true;
                }

                @Override public Void visitNewClass(NewClassTree node, Void p) {
                    include(getCurrentPath());
                    return super.visitNewClass(node, p);
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    // The invocation can produce a callable even if its owner is external
                    // and the result is immediately widened to Object.
                    TypeMirror result = trees.getTypeMirror(getCurrentPath());
                    if (possibleCallable(result)) inline = true;
                    if (!result.getKind().isPrimitive() && result.getKind() != TypeKind.VOID &&
                            trees.getElement(getCurrentPath()) instanceof ExecutableElement method && !query(method)) {
                        // A non-functional wrapper can expose a callback through a field.
                        boolean exact = isSuperDispatch(node);
                        for (TreePath target : dispatchTargets(method, exact)) include(target);
                        // Only returned storage aliases the result of a functional factory.
                        followFactoryContract(method, exact, returned::add, owner -> {}, () -> {});
                    }
                    return super.visitMethodInvocation(node, p);
                }
            }

            private void connect(Binding left, Binding right) {
                if (left.equals(right)) return;
                aliases.computeIfAbsent(left, ignored -> new HashSet<>()).add(right);
                aliases.computeIfAbsent(right, ignored -> new HashSet<>()).add(left);
            }

            // A store changes the contents of existing storage, not its binding. Link the
            // operands only after all possible bindings (including later fields) are known.
            private void linkStore(List<TreePath> operands) {
                Set<Binding> members = new LinkedHashSet<>();
                Set<TreePath> inline = new HashSet<>();
                for (TreePath operand : operands) {
                    References refs = new References(operand);
                    for (Element symbol : refs.symbols) members.addAll(locations(symbol));
                    if (refs.inline) inline.add(operand);
                }
                if (members.isEmpty()) return;
                Binding first = members.iterator().next();
                for (Binding binding : members) connect(first, binding);
                if (!inline.isEmpty()) callbacks.computeIfAbsent(first, ignored -> new HashSet<>()).addAll(inline);
            }

            private void linkCallStore(CallSite site) {
                var references = site.inputs().stream()
                    .filter(input -> !trees.getTypeMirror(input.path()).getKind().isPrimitive()).toList();
                if (references.size() < 2) return;
                // Passing a callback alongside storage to a closed helper does not
                // make them aliases. The body records actual stores between them.
                if (references.stream().anyMatch(CallInput::callback) && closedSource(site)) {
                    var groups = references.stream().collect(Collectors.partitioningBy(CallInput::callback,
                        Collectors.mapping(CallInput::path, Collectors.toList())));
                    for (var group : groups.values()) if (group.size() > 1) linkStore(group);
                } else {
                    linkStore(references.stream().map(CallInput::path).toList());
                }
            }

            private void linkAliases() {
                for (var group : bindings.values()) for (Binding binding : group) {
                    References refs = new References(binding.value());
                    for (Element symbol : refs.symbols) {
                        for (Binding source : locations(symbol)) connect(binding, source);
                    }
                    if (refs.inline) callbacks.computeIfAbsent(binding, ignored -> new HashSet<>()).add(binding.value());
                }
                stores.forEach(this::linkStore);
                callStores.forEach(this::linkCallStore);
                // Preserve the original expression for casts, wrappers and unresolved
                // alternatives. Erasing the variable type cannot erase a callback target.
                Set<Binding> seen = new HashSet<>();
                for (Binding root : callbacks.keySet()) {
                    if (!seen.add(root)) continue;
                    var component = new ArrayList<Binding>();
                    var origins = new HashSet<TreePath>();
                    component.add(root);
                    for (int i = 0; i < component.size(); i++) {
                        Binding current = component.get(i);
                        origins.addAll(callbacks.getOrDefault(current, Set.of()));
                        for (Binding next : aliases.getOrDefault(current, Set.of())) {
                            if (seen.add(next)) component.add(next);
                        }
                    }
                    for (Binding member : component) {
                        targets.computeIfAbsent(member.symbol(), ignored -> new HashSet<>()).addAll(origins);
                    }
                }
            }

            @Override public Void visitVariable(VariableTree node, Void p) {
                Element target = trees.getElement(getCurrentPath());
                define(target, node.getInitializer(), false);
                if (node.getInitializer() instanceof NewArrayTree array && target != null &&
                        target.getKind() == ElementKind.LOCAL_VARIABLE) localArrays.put(target, array);
                if (node.getInitializer() != null) alias(target, new TreePath(getCurrentPath(), node.getInitializer()));
                return super.visitVariable(node, p);
            }

            @Override public Void visitInstanceOf(InstanceOfTree node, Void p) {
                if (node.getPattern() instanceof BindingPatternTree pattern) {
                    TreePath binding = new TreePath(getCurrentPath(), pattern);
                    Element target = trees.getElement(new TreePath(binding, pattern.getVariable()));
                    define(target, node.getExpression(), false);
                    alias(target, new TreePath(getCurrentPath(), node.getExpression()));
                }
                return super.visitInstanceOf(node, p);
            }

            @Override public Void visitAssignment(AssignmentTree node, Void p) {
                TreePath lhs = new TreePath(getCurrentPath(), node.getVariable());
                while (lhs.getLeaf() instanceof ParenthesizedTree group) lhs = new TreePath(lhs, group.getExpression());
                TreePath rhs = new TreePath(getCurrentPath(), node.getExpression());
                if ((lhs.getLeaf() instanceof ArrayAccessTree || lhs.getLeaf() instanceof MemberSelectTree) &&
                        !trees.getTypeMirror(lhs).getKind().isPrimitive() &&
                        !trees.getTypeMirror(rhs).getKind().isPrimitive()) stores.add(List.of(lhs, rhs));
                if (lhs.getLeaf() instanceof ArrayAccessTree) {
                    mutate(lhs, node.getExpression());
                } else {
                    Element target = variable(lhs);
                    define(target, node.getExpression(), true);
                    alias(target, rhs);
                    if (lhs.getLeaf() instanceof MemberSelectTree field && target != null &&
                            !target.getModifiers().contains(Modifier.STATIC)) {
                        mutate(new TreePath(lhs, field.getExpression()), node.getExpression());
                    }
                }
                return super.visitAssignment(node, p);
            }

            @Override public Void visitEnhancedForLoop(EnhancedForLoopTree node, Void p) {
                Element target = trees.getElement(new TreePath(getCurrentPath(), node.getVariable()));
                define(target, node.getExpression(), true);
                TreePath iterable = new TreePath(getCurrentPath(), node.getExpression());
                iterables.put(target, iterable);
                alias(target, iterable);
                return super.visitEnhancedForLoop(node, p);
            }

            private void read() {
                TreePath path = getCurrentPath();
                Element symbol = trees.getElement(path);
                if (symbol instanceof VariableElement) {
                    uses.computeIfAbsent(symbol, ignored -> new ArrayList<>()).add(path);
                    if (verticalSource(symbol, elements)) pending.add(new Pending(path, INDEPENDENT));
                }
            }

            @Override public Void visitIdentifier(IdentifierTree node, Void p) {
                read();
                return super.visitIdentifier(node, p);
            }

            @Override public Void visitMemberSelect(MemberSelectTree node, Void p) {
                read();
                return super.visitMemberSelect(node, p);
            }

            // Trust the selected JDK declaration, never a user method with the same name.
            private boolean query(ExecutableElement method) {
                if (!(method.getEnclosingElement() instanceof TypeElement type)) return false;
                String owner = type.getQualifiedName().toString();
                if (!owner.startsWith("java.util.") && !owner.startsWith("java.lang.")) return false;
                if (!elements.getModuleOf(type).getQualifiedName().contentEquals("java.base")) return false;
                if (method.getModifiers().contains(Modifier.STATIC)) {
                    return switch (owner + "." + method.getSimpleName()) {
                        case "java.util.Objects.equals", "java.util.Objects.deepEquals",
                             "java.util.Arrays.equals", "java.util.Arrays.deepEquals",
                             "java.util.Arrays.binarySearch", "java.util.Arrays.mismatch", "java.util.Arrays.compare",
                             "java.util.Collections.frequency", "java.util.Collections.disjoint",
                             "java.lang.Math.min", "java.lang.Math.max" -> true;
                        default -> false;
                    };
                }
                return switch (method.getSimpleName().toString()) {
                    case "byteValue", "shortValue", "intValue", "longValue" ->
                        integralKind(type) != TypeKind.NONE && method.getParameters().isEmpty();
                    case "contains", "containsAll", "containsKey", "containsValue", "indexOf", "lastIndexOf", "equals",
                         "hashCode", "get", "getOrDefault", "size", "isEmpty", "toString" -> true;
                    default -> false;
                };
            }

            private Set<TypeElement> boundTypes(TypeMirror receiver) {
                Set<TypeElement> result = new LinkedHashSet<>();
                Deque<TypeMirror> work = new ArrayDeque<>();
                work.add(receiver);
                while (!work.isEmpty()) {
                    TypeMirror type = work.removeFirst();
                    if (type instanceof TypeVariable variable) work.add(variable.getUpperBound());
                    else if (type instanceof WildcardType wildcard) {
                        if (wildcard.getExtendsBound() != null) work.add(wildcard.getExtendsBound());
                    } else if (type instanceof IntersectionType intersection) {
                        // Only the combined type may inherit the method and implement
                        // Comparable. Preserve javac's intersection element as well.
                        if (types.asElement(intersection) instanceof TypeElement combined) result.add(combined);
                        work.addAll(intersection.getBounds());
                    } else if (type instanceof DeclaredType declared &&
                            declared.asElement() instanceof TypeElement actual) result.add(actual);
                }
                return result;
            }

            private boolean comparableMethod(ExecutableElement method, TypeMirror receiver) {
                if (!(method.getEnclosingElement() instanceof TypeElement owner)) return false;
                TypeElement comparable = elements.getTypeElement("java.lang.Comparable");
                if (owner.equals(comparable)) return true;
                // The receiver can inherit its implementation from a superclass that
                // does not itself declare Comparable.
                for (TypeElement actual : boundTypes(receiver)) {
                    for (Element member : comparable.getEnclosedElements()) {
                        if (member instanceof ExecutableElement contract &&
                                elements.overrides(method, contract, actual)) return true;
                    }
                }
                return false;
            }

            private boolean indexComparison(MethodInvocationTree node, ExecutableElement method, TreePath receiver) {
                if (method.getModifiers().contains(Modifier.STATIC) ||
                        !method.getSimpleName().contentEquals("compareTo") || method.getParameters().size() != 1) {
                    return false;
                }
                Tree qualifier = receiver == null ? null : receiver.getLeaf();
                boolean superCall = qualifier instanceof IdentifierTree id && id.getName().contentEquals("super") ||
                    qualifier instanceof MemberSelectTree member && member.getIdentifier().contentEquals("super");
                if (receiver != null && !superCall) {
                    if (!comparableMethod(method, trees.getTypeMirror(receiver))) return false;
                    comparisons.put(node, receiver);
                    return true;
                }
                // An unqualified call can bind to an enclosing instance. For super the
                // selected base is not necessarily the Comparable receiver. Neither
                // form supplies an explicit immutable value to prove at resolution.
                for (TreePath at = getCurrentPath(); at != null; at = at.getParentPath()) {
                    if (at.getLeaf() instanceof ClassTree && trees.getElement(at) instanceof TypeElement type &&
                            comparableMethod(method, type.asType())) {
                        comparisons.put(node, null);
                        return true;
                    }
                }
                return false;
            }

            private boolean valueType(TypeMirror type, boolean exact) {
                if (type.getKind().isPrimitive()) return true; // boxing always produces a final JDK wrapper
                if (!(type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement owner) ||
                        !elements.getModuleOf(owner).getQualifiedName().contentEquals("java.base")) return false;
                return switch (owner.getQualifiedName().toString()) {
                    case "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
                         "java.lang.Double", "java.lang.Float", "java.lang.String", "java.lang.Boolean",
                         "java.lang.Character" -> true;
                    // Both classes permit subclasses with overriding comparison methods.
                    case "java.math.BigInteger", "java.math.BigDecimal" -> exact;
                    default -> false;
                };
            }

            private boolean collectValueBindings(Element root, Set<Element> seen, Deque<TreePath> values) {
                Deque<Element> work = new ArrayDeque<>();
                work.add(root);
                while (!work.isEmpty()) {
                    Element symbol = work.removeFirst();
                    if (!seen.add(symbol)) continue;
                    if (targets.containsKey(symbol)) return false;
                    boolean closed = symbol.getKind() == ElementKind.LOCAL_VARIABLE ||
                        symbol.getKind().isField() && symbol.getModifiers().contains(Modifier.FINAL);
                    if (!valueType(symbol.asType(), false) &&
                            (!closed || !bindings.containsKey(symbol) || iterables.containsKey(symbol))) return false;
                    for (Binding binding : locations(symbol)) {
                        if (binding.value() != null) values.add(binding.value());
                        for (Binding alias : aliases.getOrDefault(binding, Set.of())) work.add(alias.symbol());
                    }
                }
                return true;
            }

            // Prove every reaching definition, including assignments through aliases.
            // A cast to Comparable or a generic type argument says nothing about dispatch.
            private boolean immutableReceiver(TreePath receiver) {
                if (receiver == null) return false;
                Deque<TreePath> work = new ArrayDeque<>();
                Set<Element> seen = new HashSet<>();
                work.add(receiver);
                while (!work.isEmpty()) {
                    TreePath path = work.removeFirst();
                    Tree node = path.getLeaf();
                    TypeMirror type = trees.getTypeMirror(path);
                    if (type.getKind().isPrimitive()) continue;
                    if (node instanceof ParenthesizedTree group) work.add(new TreePath(path, group.getExpression()));
                    else if (node instanceof TypeCastTree cast) work.add(new TreePath(path, cast.getExpression()));
                    else if (node instanceof ConditionalExpressionTree choice) {
                        work.add(new TreePath(path, choice.getTrueExpression()));
                        work.add(new TreePath(path, choice.getFalseExpression()));
                    } else if (variable(path) instanceof VariableElement symbol) {
                        if (!collectValueBindings(symbol, seen, work)) return false;
                    } else if (node instanceof NewClassTree creation) {
                        if (creation.getClassBody() != null || !valueType(type, true)) return false;
                    } else if (node instanceof MethodInvocationTree &&
                            trees.getElement(path) instanceof ExecutableElement method &&
                            method.getModifiers().contains(Modifier.STATIC) && method.getSimpleName().contentEquals("valueOf") &&
                            valueType(method.getEnclosingElement().asType(), true)) {
                        if (!valueType(type, true)) return false;
                    } else if (!valueType(type, false)) return false;
                }
                return true;
            }

            private static Tree scope(TreePath path) {
                while (path.getParentPath() != null &&
                        !(path.getLeaf() instanceof MethodTree || path.getLeaf() instanceof ClassTree)) {
                    path = path.getParentPath();
                }
                return path.getLeaf();
            }

            private boolean unwrapCallback(TreePath path, Consumer<TreePath> enqueue) {
                Tree node = path.getLeaf();
                if (node instanceof ParenthesizedTree group) enqueue.accept(new TreePath(path, group.getExpression()));
                else if (node instanceof TypeCastTree cast) enqueue.accept(new TreePath(path, cast.getExpression()));
                else if (node instanceof ConditionalExpressionTree choice) {
                    enqueue.accept(new TreePath(path, choice.getTrueExpression()));
                    enqueue.accept(new TreePath(path, choice.getFalseExpression()));
                } else if (node instanceof MethodInvocationTree call &&
                        trees.getElement(path) instanceof ExecutableElement method &&
                        method.getSimpleName().contentEquals("requireNonNull") &&
                        method.getEnclosingElement() instanceof TypeElement owner &&
                        owner.getQualifiedName().contentEquals("java.util.Objects")) {
                    enqueue.accept(new TreePath(path, call.getArguments().get(0)));
                } else return false;
                return true;
            }

            private boolean enqueueArguments(Element symbol, Consumer<TreePath> enqueue) {
                // Lambda parameters can have the enclosing method as their javac
                // owner, but their arguments come from calls of the lambda itself.
                var sites = verticalSites.get(symbol);
                boolean found = false;
                for (CallArg arg : paramBindings.getOrDefault(symbol, Set.of())) {
                    if (sites == null || sites.contains(arg.site())) {
                        enqueue.accept(arg.path());
                        found = true;
                    } else deferredParams.computeIfAbsent(arg.site(), ignored -> new HashSet<>()).add(symbol);
                }
                return found;
            }

            // Finding a lambda inside a wrapper proves a possible target, not that the
            // wrapper returns it. Follow every candidate but retain any missing proof.
            private final class Callback extends Inputs {
                private final Deque<TreePath> work = new ArrayDeque<>();
                private final Set<Element> seen = new HashSet<>();
                private final Set<Tree> seenPaths = Collections.newSetFromMap(new IdentityHashMap<>());
                private final Set<Tree> targetScopes = Collections.newSetFromMap(new IdentityHashMap<>());
                private boolean resolved, opaque;

                @Override public Void visitNewClass(NewClassTree node, Void p) {
                    if (closure(getCurrentPath()).mayCarryCallback()) callback(getCurrentPath());
                    return super.visitNewClass(node, p);
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    // A source factory can wrap a callback in a non-functional receiver.
                    TypeMirror result = trees.getTypeMirror(getCurrentPath());
                    if (result != null && !result.getKind().isPrimitive() && result.getKind() != TypeKind.VOID &&
                            (possibleCallable(result) ||
                             trees.getElement(getCurrentPath()) instanceof ExecutableElement method &&
                                 !dispatchTargets(method, isSuperDispatch(node)).isEmpty())) {
                        work.add(getCurrentPath());
                        return null;
                    }
                    return super.visitMethodInvocation(node, p);
                }

                @Override void reference(Element symbol) {
                    if (!seen.add(symbol)) return;
                    if (symbol.getKind() == ElementKind.PARAMETER) {
                        if (!enqueueArguments(symbol, work::add) || !closedCallers(symbol)) opaque = true;
                        for (CallArg unknown : opaqueArguments.getOrDefault(symbol, Set.of())) {
                            opaque = true;
                            targetScopes.add(scope(unknown.path()));
                            work.add(unknown.path());
                        }
                    } else if ((symbol.getKind() != ElementKind.LOCAL_VARIABLE &&
                            symbol.getKind() != ElementKind.BINDING_VARIABLE) || !bindings.containsKey(symbol)) {
                        opaque = true;
                    }
                    for (Binding binding : bindings.getOrDefault(symbol, List.of())) work.add(binding.value());
                }

                @Override void callback(TreePath path) {
                    Closure body = closure(path);
                    body.parameters.forEach(VerticalFlow.this::taintParameter);
                    work.addAll(body.receivers);
                    targetScopes.addAll(body.scopes);
                    resolved = true;
                    opaque |= body.opaque;
                    // A bound reference can delegate through a SAM with no source body.
                    if (body.opaque && path.getLeaf() instanceof MemberReferenceTree ref) {
                        work.add(new TreePath(path, ref.getQualifierExpression()));
                    }
                }

                void bind(TreePath argument) {
                    work.add(argument);
                    if (!resolveTarget()) opaqueScopes.add(scope(argument));
                }

                void bind(Element symbol) {
                    reference(symbol);
                    if (!resolveTarget()) {
                        for (TreePath use : uses.getOrDefault(symbol, List.of())) opaqueScopes.add(scope(use));
                        for (Binding binding : bindings.getOrDefault(symbol, List.of())) {
                            opaqueScopes.add(scope(binding.value()));
                        }
                    }
                }

                private boolean resolveTarget() {
                    while (!work.isEmpty()) {
                        TreePath path = work.removeFirst();
                        Tree node = path.getLeaf();
                        if (!seenPaths.add(node)) continue;
                        if (unwrapCallback(path, work::add)) continue;
                        if (isThis(node)) {
                            callback(path);
                        } else if (node instanceof MethodInvocationTree call &&
                                trees.getElement(path) instanceof ExecutableElement method) {
                            if (call.getMethodSelect() instanceof MemberSelectTree select) {
                                scan(new TreePath(new TreePath(path, select), select.getExpression()), null);
                            }
                            for (ExpressionTree argument : call.getArguments()) {
                                TreePath input = new TreePath(path, argument);
                                if (!trees.getTypeMirror(input).getKind().isPrimitive()) scan(input, null);
                            }
                            boolean exact = isSuperDispatch(call);
                            List<TreePath> targets = dispatchTargets(method, exact);
                            for (TreePath target : targets) callback(target);
                            if (targets.isEmpty() || (!exact && openDispatch(method))) opaque = true;
                        } else if (node instanceof IdentifierTree && variable(path) != null) {
                            reference(variable(path));
                        } else if (node instanceof LambdaExpressionTree || node instanceof MemberReferenceTree) {
                            callback(path);
                        } else if (node instanceof NewClassTree && closure(path).mayCarryCallback()) {
                            scan(path, null);
                        } else {
                            opaque = true;
                            scan(path, null);
                        }
                    }
                    // An unresolved alternative can be discovered after a source factory.
                    // Guard all visited bodies as well as the caller recorded by bind().
                    if (opaque) opaqueScopes.addAll(targetScopes);
                    return resolved && !opaque;
                }
            }

            // Redeclarations of public Object methods do not count toward a SAM.
            private boolean objectMethod(ExecutableElement method) {
                TypeElement object = elements.getTypeElement("java.lang.Object");
                for (var member : ElementFilter.methodsIn(object.getEnclosedElements())) {
                    if (member.getModifiers().contains(Modifier.PUBLIC) &&
                            member.getSimpleName().equals(method.getSimpleName()) &&
                            types.isSubsignature((ExecutableType) method.asType(), (ExecutableType) member.asType())) {
                        return true;
                    }
                }
                return false;
            }

            private boolean functional(TypeMirror type) {
                return type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement owner &&
                    elements.isFunctionalInterface(owner);
            }

            private boolean abstractSam(TypeMirror receiverType, ExecutableElement method) {
                return method.getModifiers().contains(Modifier.ABSTRACT) && !objectMethod(method) &&
                    (functional(method.getEnclosingElement().asType()) ||
                        boundTypes(receiverType).stream().anyMatch(elements::isFunctionalInterface));
            }

            private boolean isTypeReferenceQualifier(TreePath qualifier) {
                Tree leaf = qualifier.getLeaf();
                if (leaf instanceof ParameterizedTypeTree || leaf instanceof ArrayTypeTree ||
                        leaf instanceof PrimitiveTypeTree || leaf instanceof AnnotatedTypeTree) return true;
                Element element = trees.getElement(qualifier);
                return element instanceof TypeElement || element instanceof TypeParameterElement;
            }

            private boolean possibleCallable(TypeMirror result) {
                return functional(result) || result.getKind() == TypeKind.TYPEVAR ||
                    result instanceof DeclaredType declared &&
                        declared.asElement().equals(elements.getTypeElement("java.lang.Object"));
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                TreePath path = getCurrentPath();
                if (trees.getElement(path) instanceof ExecutableElement method) {
                    TypeMirror result = trees.getTypeMirror(path);
                    boolean numeric = result != null && numericResult(result);
                    if (numeric && verticalSource(method, elements)) pending.add(new Pending(path, INDEPENDENT));
                    TreePath receiver = !method.getModifiers().contains(Modifier.STATIC) &&
                        node.getMethodSelect() instanceof MemberSelectTree select
                        ? new TreePath(new TreePath(path, select), select.getExpression()) : null;
                    if (!indexComparison(node, method, receiver)) {
                        if (returnsLiteral(node, method, trees)) literalResults.add(node);
                        indexCall(method, isSuperDispatch(node), receiver, node.getArguments());
                    }
                    if (numeric && !literalResults.contains(node)) numericCalls.put(path, method);
                }
                return super.visitMethodInvocation(node, p);
            }

            @Override public Void visitNewClass(NewClassTree node, Void p) {
                TreePath path = getCurrentPath();
                if (trees.getElement(path) instanceof ExecutableElement constructor) {
                    TreePath enclosing = node.getEnclosingExpression() == null ? null :
                        new TreePath(path, node.getEnclosingExpression());
                    indexCall(constructor, true, enclosing, node.getArguments());
                }
                return super.visitNewClass(node, p);
            }

            private void indexCall(ExecutableElement method, boolean exact, TreePath receiver,
                                   List<? extends ExpressionTree> args) {
                var inputs = new ArrayList<CallInput>();
                boolean query = query(method);
                if (receiver != null) {
                    inputs.add(new CallInput(receiver, functional(trees.getTypeMirror(receiver)) ||
                        functional(method.getEnclosingElement().asType()), true));
                }
                var parameters = method.getParameters();
                // A SAM invocation reaches the callback bound to its receiver through
                // propagateCall. Dispatching its arguments globally would taint unrelated
                // implementations, even when the receiver is an exact super reference.
                boolean receiverSam = receiver != null && !exact && abstractSam(trees.getTypeMirror(receiver), method);
                if (receiverSam) samReceivers.put(getCurrentPath().getLeaf(), receiver);
                // Primitive-only SAMs have no callback origins to index. Their
                // vertical inputs are already handled by the receiver in propagateCall.
                boolean bindFormals = !receiverSam || parameters.stream().anyMatch(p -> !p.asType().getKind().isPrimitive());
                for (int i = 0; i < args.size(); i++) {
                    TreePath arg = new TreePath(getCurrentPath(), args.get(i));
                    if (bindFormals) callArgs.put(args.get(i), new CallArg(method, exact, i, arg));
                    int index = Math.min(i, parameters.size() - 1);
                    TypeMirror formal = parameters.get(index).asType();
                    if (method.isVarArgs() && index == parameters.size() - 1 && formal instanceof ArrayType array) {
                        formal = array.getComponentType();
                    }
                    inputs.add(new CallInput(arg, functional(formal) || functional(trees.getTypeMirror(arg)), false));
                }
                var site = new CallSite(method, exact, receiverSam, inputs);
                if (query) {
                    queries.add(site);
                } else {
                    // Stream operations consume callbacks without storing them in the
                    // source collection. Still propagate vertical inputs at invocation.
                    if (inputs.size() > 1 && !streamOperation(method)) callStores.add(site);
                    registerCall(site);
                }
            }

            private boolean streamOperation(ExecutableElement method) {
                return !method.getModifiers().contains(Modifier.STATIC) &&
                    method.getEnclosingElement() instanceof TypeElement owner &&
                    Set.of("java.util.stream.Stream", "java.util.stream.IntStream", "java.util.stream.LongStream",
                        "java.util.stream.DoubleStream").contains(owner.getQualifiedName().toString()) &&
                    elements.getModuleOf(owner).getQualifiedName().contentEquals("java.base");
            }

            private void registerCall(CallSite site) {
                for (CallInput input : site.inputs()) calls.put(input.path().getLeaf(), site);
            }

            private boolean closedSource(CallSite site) {
                return !site.receiverSam() && !dispatchTargets(site.method(), site.exact()).isEmpty() &&
                    (site.exact() || !openDispatch(site.method()));
            }

            private void addFormal(Set<VariableElement> formals, TreePath target, int index) {
                var params = ((ExecutableElement) trees.getElement(target)).getParameters();
                if (index >= 0 && !params.isEmpty()) formals.add(params.get(Math.min(index, params.size() - 1)));
            }

            private void addLambdaFormal(Set<VariableElement> formals, TreePath path, int index, boolean varArgs) {
                var params = ((LambdaExpressionTree) path.getLeaf()).getParameters();
                if (index < 0 || params.isEmpty() || (!varArgs && index >= params.size())) return;
                int target = varArgs ? Math.min(index, params.size() - 1) : index;
                TreePath param = new TreePath(path, params.get(target));
                if (trees.getElement(param) instanceof VariableElement variable) formals.add(variable);
            }

            private List<TreePath> returnedValues(TreePath body) {
                return factoryReturns.computeIfAbsent(body.getLeaf(), ignored -> {
                    var values = new ArrayList<TreePath>();
                    new TreePathScanner<Void, Void>() {
                        @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) { return null; }
                        @Override public Void visitClass(ClassTree node, Void p) { return null; }
                        @Override public Void visitReturn(ReturnTree node, Void p) {
                            if (node.getExpression() != null) values.add(new TreePath(getCurrentPath(), node.getExpression()));
                            return null;
                        }
                    }.scan(body, null);
                    return values;
                });
            }

            private List<TreePath> lambdaReturnedValues(TreePath lambdaPath) {
                Tree body = ((LambdaExpressionTree) lambdaPath.getLeaf()).getBody();
                TreePath path = new TreePath(lambdaPath, body);
                return body instanceof ExpressionTree ? List.of(path) : returnedValues(path);
            }

            // A factory can have both a default body and functional implementations.
            // Follow reference cycles here and leave cycles in returned expressions to the caller.
            private void followFactoryContract(ExecutableElement rootMethod, boolean exact, Consumer<TreePath> follow,
                                               Consumer<TypeElement> onConstructorOwner, Runnable markOpaque) {
                Consumer<List<TreePath>> emit = values -> {
                    if (values.isEmpty()) markOpaque.run();
                    else values.forEach(follow);
                };
                Consumer<TreePath> followBody = body -> emit.accept(returnedValues(body));
                if (exact) {
                    var targets = dispatchTargets(rootMethod, true);
                    if (targets.isEmpty()) markOpaque.run();
                    targets.forEach(followBody);
                    return;
                }
                var work = new ArrayDeque<ExecutableElement>();
                var seen = new HashSet<ExecutableElement>();
                work.add(rootMethod);
                while (!work.isEmpty()) {
                    ExecutableElement current = work.removeFirst();
                    if (!seen.add(current)) continue;
                    if (openDispatch(current)) markOpaque.run();
                    var targets = dispatchTargets(current, false);
                    var lambdas = samLambdas.getOrDefault(current, List.of());
                    var refs = samReferences.getOrDefault(current, List.of());
                    if (targets.isEmpty() && lambdas.isEmpty() && refs.isEmpty()) markOpaque.run();
                    targets.forEach(followBody);
                    for (TreePath lambda : lambdas) emit.accept(lambdaReturnedValues(lambda));
                    for (TreePath refPath : refs) {
                        if (!(trees.getElement(refPath) instanceof ExecutableElement refMethod)) {
                            markOpaque.run();
                            continue;
                        }
                        boolean refExact = isSuperDispatch((MemberReferenceTree) refPath.getLeaf());
                        if (refMethod.getKind() == ElementKind.CONSTRUCTOR) {
                            if (refMethod.getEnclosingElement() instanceof TypeElement owner) onConstructorOwner.accept(owner);
                            else markOpaque.run();
                        } else if (shouldExpandContract(refMethod, refExact)) {
                            work.add(refMethod);
                        } else {
                            var refTargets = dispatchTargets(refMethod, refExact);
                            if (refTargets.isEmpty() || (!refExact && openDispatch(refMethod))) markOpaque.run();
                            refTargets.forEach(followBody);
                        }
                    }
                }
            }

            private boolean hasSamCallbacks(ExecutableElement method) {
                return !samLambdas.getOrDefault(method, List.of()).isEmpty() ||
                    !samReferences.getOrDefault(method, List.of()).isEmpty();
            }

            // A functional subtype can re-abstract an inherited default method.
            private boolean shouldExpandContract(ExecutableElement method, boolean exact) {
                return !exact && !objectMethod(method) &&
                    (method.getModifiers().contains(Modifier.ABSTRACT) || hasSamCallbacks(method));
            }

            private static int normalizeArgIndex(ExecutableElement method, int index) {
                if (index < 0) return -1;
                int count = method.getParameters().size();
                if (count == 0) return -1;
                if (method.isVarArgs()) return Math.min(index, count - 1);
                return index < count ? index : -1;
            }

            // Pack expanded varargs before consuming the receiver of each unbound reference.
            private void expandContract(Set<VariableElement> out, ExecutableElement rootMethod, int rootIndex) {
                if (rootIndex < 0) return;
                var work = new ArrayDeque<OpaqueSam>();
                var seen = new HashSet<OpaqueSam>();
                work.add(new OpaqueSam(rootMethod, rootIndex));
                while (!work.isEmpty()) {
                    OpaqueSam target = work.removeFirst();
                    if (!seen.add(target)) continue;
                    int normalized = normalizeArgIndex(target.method(), target.index());
                    if (normalized < 0) continue;
                    for (TreePath body : dispatchTargets(target.method(), false)) addFormal(out, body, normalized);
                    for (TreePath lambda : samLambdas.getOrDefault(target.method(), List.of())) {
                        addLambdaFormal(out, lambda, normalized, target.method().isVarArgs());
                    }
                    for (TreePath path : samReferences.getOrDefault(target.method(), List.of())) {
                        if (!(trees.getElement(path) instanceof ExecutableElement refMethod)) continue;
                        var ref = (MemberReferenceTree) path.getLeaf();
                        boolean exact = isSuperDispatch(ref);
                        TreePath qualifier = new TreePath(path, ref.getQualifierExpression());
                        boolean unbound = refMethod.getKind() == ElementKind.METHOD &&
                            !refMethod.getModifiers().contains(Modifier.STATIC) &&
                            isTypeReferenceQualifier(qualifier);
                        int nextIndex = normalized - (unbound ? 1 : 0);
                        if (nextIndex < 0) continue;
                        if (shouldExpandContract(refMethod, exact)) {
                            work.add(new OpaqueSam(refMethod, nextIndex));
                        } else {
                            for (TreePath body : dispatchTargets(refMethod, exact)) addFormal(out, body, nextIndex);
                        }
                    }
                }
            }

            // For a known SAM receiver, follow its origins before expanding any contract.
            private Set<VariableElement> formals(CallArg arg) {
                var result = new LinkedHashSet<VariableElement>();
                TreePath receiver = samReceivers.get(arg.site());
                if (receiver == null) {
                    if (arg.exact()) {
                        for (TreePath body : dispatchTargets(arg.method(), true)) addFormal(result, body, arg.index());
                    } else {
                        expandContract(result, arg.method(), arg.index());
                    }
                    return result;
                }
                // Each unbound reference consumes a receiver from the original call.
                record SamStep(TreePath path, ExecutableElement method, int firstArg, int index) {}
                record SamKey(ExecutableElement method, int firstArg, int index) {}
                Deque<SamStep> work = new ArrayDeque<>();
                var seenPaths = new IdentityHashMap<Tree, Set<SamKey>>();
                work.add(new SamStep(receiver, arg.method(), 0, arg.index()));
                while (!work.isEmpty()) {
                    SamStep step = work.removeFirst();
                    TreePath path = step.path();
                    Tree node = path.getLeaf();
                    var key = new SamKey(step.method(), step.firstArg(), step.index());
                    if (!seenPaths.computeIfAbsent(node, ignored -> new HashSet<>()).add(key)) continue;
                    Consumer<TreePath> follow = next ->
                        work.add(new SamStep(next, step.method(), step.firstArg(), step.index()));
                    if (unwrapCallback(path, follow)) continue;
                    // Keep the method and argument position after reference adaptation.
                    Runnable markOpaque = () -> {
                        opaqueSamCalls.add(receiver.getLeaf());
                        opaqueSamTargets.computeIfAbsent(receiver.getLeaf(), ignored -> new LinkedHashSet<>())
                            .add(new OpaqueSam(step.method(), step.index()));
                    };
                    if (node instanceof NewClassTree || isThis(node)) {
                        if (types.asElement(trees.getTypeMirror(path)) instanceof TypeElement owner) {
                            if (isThis(node) && openHierarchy(owner)) markOpaque.run();
                            if (isThis(node) && owner.getKind() == ElementKind.INTERFACE &&
                                    shouldExpandContract(step.method(), false)) {
                                expandContract(result, step.method(), step.index());
                            }
                            for (TypeElement actual : isThis(node) ? thisOwners(owner) : List.of(owner)) {
                                var bodies = samBodies(actual, step.method());
                                if (bodies.isEmpty() && !actual.getModifiers().contains(Modifier.ABSTRACT)) markOpaque.run();
                                for (TreePath body : bodies) addFormal(result, body, step.index());
                            }
                        } else markOpaque.run();
                    } else if (node instanceof MethodInvocationTree call) {
                        if (!(trees.getElement(path) instanceof ExecutableElement method)) {
                            markOpaque.run();
                            continue;
                        }
                        followFactoryContract(method, isSuperDispatch(call), follow, owner -> {
                            var bodies = samBodies(owner, step.method());
                            if (bodies.isEmpty() || openHierarchy(owner)) markOpaque.run();
                            for (TreePath body : bodies) addFormal(result, body, step.index());
                        }, markOpaque);
                    } else if (node instanceof LambdaExpressionTree) {
                        addLambdaFormal(result, path, step.index(), step.method().isVarArgs());
                    } else if (node instanceof MemberReferenceTree ref &&
                            trees.getElement(path) instanceof ExecutableElement method) {
                        int normalized = normalizeArgIndex(step.method(), step.index());
                        if (normalized < 0) continue;
                        TreePath qualifier = new TreePath(path, ref.getQualifierExpression());
                        boolean exact = isSuperDispatch(ref);
                        boolean typeQualifier = isTypeReferenceQualifier(qualifier);
                        boolean unbound = method.getKind() == ElementKind.METHOD &&
                            !method.getModifiers().contains(Modifier.STATIC) && typeQualifier;
                        int index = normalized - (unbound ? 1 : 0);
                        if (!exact && abstractSam(trees.getTypeMirror(qualifier), method)) {
                            if (!typeQualifier) {
                                work.add(new SamStep(qualifier, method, step.firstArg(), normalized));
                                continue;
                            }
                            if (unbound) {
                                TreePath site = arg.path().getParentPath();
                                if (index >= 0 && site.getLeaf() instanceof MethodInvocationTree siteCall &&
                                        step.firstArg() < siteCall.getArguments().size()) {
                                    TreePath actual = new TreePath(site, siteCall.getArguments().get(step.firstArg()));
                                    work.add(new SamStep(actual, method, step.firstArg() + 1, index));
                                } else markOpaque.run();
                                continue;
                            }
                        }
                        var targets = dispatchTargets(method, exact);
                        boolean contract = shouldExpandContract(method, exact);
                        boolean hasCallback = contract && hasSamCallbacks(method);
                        if ((targets.isEmpty() && !hasCallback) || (!exact && openDispatch(method))) markOpaque.run();
                        if (index < 0) continue;
                        if (contract) {
                            expandContract(result, method, index);
                        } else {
                            for (TreePath body : targets) addFormal(result, body, index);
                        }
                    } else if (variable(path) instanceof VariableElement symbol) {
                        var values = bindings.getOrDefault(symbol, List.of());
                        for (Binding binding : values) follow.accept(binding.value());
                        if (symbol.getKind() == ElementKind.PARAMETER) {
                            boolean found = enqueueArguments(symbol, follow);
                            if (!found || !opaqueArguments.getOrDefault(symbol, Set.of()).isEmpty()) markOpaque.run();
                        } else if (values.isEmpty()) markOpaque.run();
                    } else markOpaque.run();
                }
                return result;
            }

            private boolean bindArguments(CallArg arg) {
                boolean changed = false;
                for (var param : formals(arg)) {
                    if (!param.asType().getKind().isPrimitive()) {
                        changed |= paramBindings.computeIfAbsent(param, ignored -> new LinkedHashSet<>()).add(arg);
                    }
                }
                return changed;
            }

            private void indexBindings() {
                var indirect = new ArrayList<CallArg>();
                for (CallArg arg : callArgs.values()) {
                    if (trees.getTypeMirror(arg.path()).getKind().isPrimitive()) continue;
                    if (samReceivers.containsKey(arg.site())) indirect.add(arg);
                    else bindArguments(arg);
                }
                // Both proved and opaque arguments can supply another SAM's receiver.
                // Each pass adds a new edge to one of the two sets or terminates.
                boolean changed;
                do {
                    changed = false;
                    for (CallArg arg : indirect) changed |= bindArguments(arg);
                    changed |= expandOpaqueArguments(indirect);
                } while (changed);
            }

            // Guard possible arguments only when their formal is reached. They
            // must never become proved bindings in paramBindings.
            private boolean expandOpaqueArguments(List<CallArg> indirect) {
                boolean changed = false;
                for (CallArg arg : indirect) {
                    Tree receiver = samReceivers.get(arg.site()).getLeaf();
                    var possible = new LinkedHashSet<VariableElement>();
                    for (OpaqueSam target : opaqueSamTargets.getOrDefault(receiver, Set.of())) {
                        expandContract(possible, target.method(), target.index());
                    }
                    for (var param : possible) {
                        changed |= opaqueArguments.computeIfAbsent(param, ignored -> new LinkedHashSet<>()).add(arg);
                    }
                }
                return changed;
            }

            private void taintArgument(CallArg arg) {
                for (var param : formals(arg)) {
                    Element owner = param.getEnclosingElement();
                    if (owner instanceof ExecutableElement method && method.getParameters().contains(param)) {
                        for (var sibling : method.getParameters()) {
                            Origin reached = tainted.get(sibling);
                            if (paramBindings.containsKey(sibling) &&
                                    (reached == null || method.equals(reached.parameterOwner()))) {
                                verticalSites.computeIfAbsent(sibling, ignored ->
                                    Collections.newSetFromMap(new IdentityHashMap<>())).add(arg.site());
                            }
                        }
                    }
                    taintParameter(param);
                }
                // Another argument can become vertical after the first callback was resolved.
                var deferred = deferredParams.remove(arg.site());
                if (deferred != null) pendingCallbacks.addAll(deferred);
            }

            private boolean hasCallback(CallInput input) {
                if (input.callback()) return true;
                References refs = new References(input.path());
                return refs.inline || refs.symbols.stream().anyMatch(symbol -> targets.containsKey(symbol) ||
                    functional(symbol.asType()) && !bindings.containsKey(symbol));
            }

            // A different origin invalidates the single-owner proof. Each edge
            // can therefore be expanded at most twice, even through cycles.
            private static <K> Origin advance(Map<K, Origin> seen, K key, Origin incoming) {
                Origin previous = seen.putIfAbsent(key, incoming);
                if (previous == null) return incoming;
                if (previous == INDEPENDENT || previous.equals(incoming)) return null;
                seen.put(key, INDEPENDENT);
                return INDEPENDENT;
            }

            private void taintParameter(Element param) {
                taint(param, param.getEnclosingElement() instanceof ExecutableElement method &&
                    method.getParameters().contains(param) ? new Origin(method) : INDEPENDENT);
            }

            // Stored values can reach a callback supplied by a later invocation.
            private static boolean invocationLocal(Element target, Origin origin) {
                return origin.parameterOwner() != null &&
                    (target.getKind() == ElementKind.PARAMETER || target.getKind() == ElementKind.LOCAL_VARIABLE ||
                        target.getKind() == ElementKind.BINDING_VARIABLE) &&
                    Objects.equals(target.getEnclosingElement(), origin.parameterOwner());
            }

            private void taint(Element target, Origin incoming) {
                Origin effective = invocationLocal(target, incoming) ? incoming : INDEPENDENT;
                Origin origin = advance(tainted, target, effective);
                if (origin == null) return;
                boolean retry = false;
                if (target.getKind() == ElementKind.PARAMETER &&
                        !Objects.equals(target.getEnclosingElement(), origin.parameterOwner()) &&
                        verticalSites.remove(target) != null) {
                    // Erased callback parameters also need a replay. A plain
                    // reference with no deferred callback must not become callable.
                    for (CallArg arg : paramBindings.getOrDefault(target, Set.of())) {
                        var deferred = deferredParams.get(arg.site());
                        if (deferred != null) retry |= deferred.remove(target);
                    }
                }
                for (TreePath use : uses.getOrDefault(target, List.of())) pending.add(new Pending(use, origin));
                if (retry || functional(target.asType()) || targets.containsKey(target)) pendingCallbacks.add(target);
            }

            private void propagateMutation(Element root, Origin origin) {
                record Mutation(Binding binding, Origin origin) {}
                Deque<Mutation> work = new ArrayDeque<>();
                for (Binding location : locations(root)) work.add(new Mutation(location, origin));
                // A write through a formal changes the caller's storage, which
                // another helper may read through an entirely different formal.
                var values = new ArrayDeque<TreePath>();
                Set<Tree> seenValues = Collections.newSetFromMap(new IdentityHashMap<>());
                while (!work.isEmpty()) {
                    Mutation next = work.removeFirst();
                    Binding binding = next.binding();
                    Origin reached = advance(mutated, binding, next.origin());
                    if (reached == null) continue;
                    assigned.add(binding.symbol());
                    taint(binding.symbol(), reached);
                    for (Binding alias : aliases.getOrDefault(binding, Set.of())) work.add(new Mutation(alias, reached));
                    if (reached == INDEPENDENT && binding.symbol().getKind() == ElementKind.PARAMETER &&
                            !functional(binding.symbol().asType()) && !valueType(binding.symbol().asType(), false)) {
                        var actuals = new LinkedHashSet<>(paramBindings.getOrDefault(binding.symbol(), Set.of()));
                        actuals.addAll(opaqueArguments.getOrDefault(binding.symbol(), Set.of()));
                        for (CallArg arg : actuals) values.add(arg.path());
                        while (!values.isEmpty()) {
                            TreePath path = values.removeFirst();
                            if (!seenValues.add(path.getLeaf())) continue;
                            for (Element actual : new References(path).symbols) {
                                for (Binding location : locations(actual)) work.add(new Mutation(location, INDEPENDENT));
                            }
                            if (unwrapCallback(path, values::add)) continue;
                            if (path.getLeaf() instanceof MethodInvocationTree call &&
                                    trees.getElement(path) instanceof ExecutableElement factory) {
                                // A constructor reference creates fresh storage, with no caller alias to follow.
                                followFactoryContract(factory, isSuperDispatch(call), values::add,
                                    owner -> {}, () -> opaqueScopes.add(scope(path)));
                            }
                        }
                    }
                }
            }

            private void propagateCall(CallSite site, Origin incoming) {
                Origin origin = advance(reachedCalls, site, incoming);
                if (origin == null) return;
                boolean closedSource = closedSource(site);
                for (CallInput input : site.inputs()) {
                    TreePath path = input.path();
                    if (opaqueSamCalls.contains(path.getLeaf())) opaqueScopes.add(scope(path));
                    if (trees.getTypeMirror(path).getKind().isPrimitive()) continue;
                    References destinations = new References(path);
                    for (Element symbol : destinations.symbols) {
                        // A closed body propagates its own writes back through its formals.
                        boolean callback = input.callback() || functional(symbol.asType());
                        if (closedSource && !input.receiver() && !callback) continue;
                        propagateMutation(symbol, callback ? origin : INDEPENDENT);
                    }
                    // Functional variables (including aliases) are queued by taint.
                    // Inline lambdas, method references and wrappers also need a target.
                    if (destinations.inline || input.callback() &&
                            !(variable(path) instanceof VariableElement v && functional(v.asType()))) {
                        new Callback().bind(path);
                    }
                }
            }

            private void resolve() {
                indexBindings();
                // All declarations and SAM implementations are now indexed. Only a
                // reached return value can carry vertical provenance across a call.
                Map<Tree, List<TreePath>> returnConsumers = new IdentityHashMap<>();
                numericCalls.forEach((callPath, method) ->
                    followFactoryContract(method, isSuperDispatch((MethodInvocationTree) callPath.getLeaf()),
                        value -> returnConsumers.computeIfAbsent(value.getLeaf(), ignored -> new ArrayList<>()).add(callPath),
                        owner -> {}, () -> {}));
                inlineWrites.forEach((path, value) -> mutations.computeIfAbsent(value, ignored -> new HashSet<>())
                    .addAll(new References(path).symbols));
                linkAliases();
                comparisons.entrySet().removeIf(entry -> immutableReceiver(entry.getValue()));
                for (CallSite site : queries) {
                    if (site.inputs().stream().anyMatch(this::hasCallback)) registerCall(site);
                }
                Set<Tree> bound = Collections.newSetFromMap(new IdentityHashMap<>());
                while (!pending.isEmpty() || !pendingCallbacks.isEmpty()) {
                    if (!pendingCallbacks.isEmpty()) {
                        Element symbol = pendingCallbacks.removeFirst();
                        // Captured arrays and boxed parameters share the callback's
                        // origins, but their own initializers are not callable targets.
                        if (!(symbol.asType() instanceof ArrayType) && !valueType(symbol.asType(), false)) {
                            new Callback().bind(symbol);
                        }
                        for (TreePath target : targets.getOrDefault(symbol, Set.of())) {
                            if (bound.add(target.getLeaf())) new Callback().bind(target);
                        }
                        continue;
                    }
                    Pending next = pending.removeFirst();
                    Origin origin = next.origin();
                    for (TreePath path = next.path(); path != null; path = path.getParentPath()) {
                        Tree node = path.getLeaf();
                        if (node instanceof MethodTree || node instanceof ClassTree || literalResults.contains(node)) break;
                        origin = advance(vertical, node, origin);
                        if (origin == null) break;
                        for (TreePath consumer : returnConsumers.getOrDefault(node, List.of())) {
                            pending.add(new Pending(consumer, INDEPENDENT));
                        }
                        for (Element target : mutations.getOrDefault(node, Set.of())) propagateMutation(target, INDEPENDENT);
                        // Record the entering site before resolving any callbacks from
                        // this call. Each argument still reaches its own formal once.
                        CallArg arg = callArgs.remove(node);
                        if (arg != null) taintArgument(arg);
                        CallSite call = calls.get(node);
                        if (call != null) propagateCall(call, origin);
                        for (Element target : definitions.getOrDefault(node, Set.of())) taint(target, origin);
                    }
                }
            }
        }

        private static boolean numericResult(TypeMirror type) {
            if (type.getKind().isPrimitive()) return type.getKind() != TypeKind.BOOLEAN;
            return type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement owner &&
                integralKind(owner) != TypeKind.NONE;
        }

        // Only a statically exact receiver and a single literal return prove that an
        // unrelated local call discards its inputs. A name such as valueOf proves nothing.
        private static boolean returnsLiteral(MethodInvocationTree call, ExecutableElement method, Trees trees) {
            if (!(call.getMethodSelect() instanceof MemberSelectTree select) ||
                    !(select.getExpression() instanceof NewClassTree receiver) || receiver.getClassBody() != null) {
                return false;
            }
            MethodTree declaration = trees.getTree(method);
            BlockTree body = declaration == null ? null : declaration.getBody();
            return body != null && body.getStatements().size() == 1 &&
                body.getStatements().get(0) instanceof ReturnTree result && result.getExpression() instanceof LiteralTree;
        }

        private boolean hasVertical(Tree tree) {
            return flow.vertical.containsKey(tree);
        }

        // Provenance is complete before this pass. Only an immutable, proved value can
        // supply an affine form. A container read never inherits the form of an element.
        @Override public Void scan(Tree tree, Void p) {
            TreePath parent = getCurrentPath();
            super.scan(tree, p);
            if (parent != null && tree != null) recordOperand(new TreePath(parent, tree));
            return null;
        }

        private void recordOperand(TreePath path) {
            Tree tree = path.getLeaf();
            TreePath parent = path.getParentPath();
            if (flow.comparisons.containsKey(tree) && hasVertical(tree)) {
                throw reject(tree, "Unresolved vertical bound");
            }
            if (tree instanceof VariableTree variable && hasVertical(variable.getInitializer())) {
                Element target = trees.getElement(path);
                if (!flow.assigned.contains(target)) aliasForms.put(target, forms.get(variable.getInitializer()));
            }
            // An unknown executable can consume the input anywhere in this scope.
            // Check before integral type filtering: updates can unbox or narrow, and
            // neither side of a shift, arithmetic expression or comparison need be constant.
            if ((tree instanceof CompoundAssignmentTree || tree instanceof UnaryTree ||
                    tree instanceof BinaryTree && tree.getKind() != Tree.Kind.CONDITIONAL_AND &&
                        tree.getKind() != Tree.Kind.CONDITIONAL_OR) &&
                    flow.opaqueScopes.contains(VerticalFlow.scope(path))) {
                throw reject(tree, "Unresolved vertical bound");
            }
            if (tree instanceof CompoundAssignmentTree update &&
                    (hasVertical(update.getVariable()) || hasVertical(update.getExpression()))) {
                throw reject(tree, "Unresolved vertical bound");
            }
            if (!(tree instanceof ExpressionTree expr)) return;
            TypeMirror type = trees.getTypeMirror(path);
            if (type == null) return;
            TypeKind kind = type.getKind();
            Element element = expr instanceof IdentifierTree || expr instanceof MemberSelectTree ||
                expr instanceof MethodInvocationTree ? trees.getElement(path) : null;
            if (!kind.isPrimitive()) {
                kind = type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement owner
                    ? integralKind(owner) : TypeKind.NONE;
                if (kind == TypeKind.NONE) {
                    // A reference upcast can hide the box's width, but cannot change its value.
                    // Carry only existing provenance through aliases, casts and parentheses.
                    if (!(expr instanceof TypeCastTree || expr instanceof ParenthesizedTree ||
                            (element != null && aliasForms.containsKey(element)))) return;
                    kind = TypeKind.DECLARED;
                }
            }
            Long value = type.getKind().isPrimitive() ? constant(expr, path, kind) : null;
            if (expr instanceof BinaryTree binary) {
                ExpressionTree left = binary.getLeftOperand(), right = binary.getRightOperand();
                boolean comparison = switch (binary.getKind()) {
                    case LESS_THAN, GREATER_THAN, LESS_THAN_EQUAL, GREATER_THAN_EQUAL, EQUAL_TO, NOT_EQUAL_TO -> true;
                    default -> false;
                };
                // Boolean connectives combine already checked predicates, not numeric terms.
                boolean numeric = kind != TypeKind.BOOLEAN || comparison &&
                    trees.getTypeMirror(new TreePath(path, left)).getKind() != TypeKind.BOOLEAN;
                boolean leftY = numeric && hasVertical(left), rightY = numeric && hasVertical(right);
                if (leftY || rightY) {
                    // Two reads need not denote the same coordinate, even with identical spelling.
                    if (leftY && rightY) throw reject(expr, "Unresolved vertical bound");
                    ExpressionTree term = leftY ? left : right;
                    ExpressionTree other = leftY ? right : left;
                    checkBound(other, comparison);
                    long scalar = constants.get(other);
                    Vertical form = requireForm(term);
                    if (comparison) {
                        if (form.fixedComparison(binary.getKind(), leftY, scalar)) {
                            throw reject(expr, "Fixed vertical bound");
                        }
                    } else {
                        form = promote(expr, form, kind);
                        Vertical result = switch (binary.getKind()) {
                            case PLUS -> form.transform(1, scalar);
                            case MINUS -> leftY ? form.transform(1, -scalar) : form.transform(-1, scalar);
                            default -> throw reject(expr, "Unresolved vertical bound");
                        };
                        recordForm(expr, result);
                    }
                }
                if (value == null && !leftY && !rightY &&
                        (limitOperand(left, comparison) || limitOperand(right, comparison)) &&
                        !(comparison && (literalArrayRead(path, left) || literalArrayRead(path, right))) &&
                        !horizontalRead(path, left) && !horizontalRead(path, right) &&
                        !horizontalArgument(parent, expr)) fixedBound = expr;
            } else if (kind != TypeKind.BOOLEAN && (
                       expr instanceof ParenthesizedTree group && hasVertical(group.getExpression()) ||
                       expr instanceof TypeCastTree cast && hasVertical(cast.getExpression()) ||
                       expr instanceof UnaryTree unary && hasVertical(unary.getExpression()))) {
                if (expr instanceof ParenthesizedTree nested) {
                    forms.put(expr, forms.get(nested.getExpression()));
                } else if (expr instanceof TypeCastTree conversion) {
                    ExpressionTree input = conversion.getExpression();
                    if (kind == TypeKind.DECLARED) recordVertical(expr, forms.get(input), kind);
                    else recordForm(expr, promote(expr, requireForm(input), kind));
                } else if (expr instanceof UnaryTree op) {
                    Vertical form = promote(expr, requireForm(op.getExpression()), kind);
                    recordForm(expr, switch (op.getKind()) {
                        case UNARY_PLUS -> form;
                        case UNARY_MINUS -> form.transform(-1, 0);
                        default -> throw reject(expr, "Unresolved vertical bound");
                    });
                }
            } else if (expr instanceof ConditionalExpressionTree choice) {
                ExpressionTree yes = choice.getTrueExpression(), no = choice.getFalseExpression();
                if (hasVertical(yes) || hasVertical(no)) {
                    checkBound(yes, false);
                    checkBound(no, false);
                } else if (value == null && (limitOperand(yes, false) || limitOperand(no, false)) &&
                        !horizontalArgument(parent, expr)) {
                    fixedBound = expr;
                }
            } else if (element != null) {
                ExpressionTree operand = expr instanceof MethodInvocationTree call ? integralOperand(call, element) : null;
                if (operand != null && hasVertical(operand)) {
                    recordVertical(expr, forms.get(operand), kind);
                } else if (aliasForms.containsKey(element)) {
                    recordVertical(expr, aliasForms.get(element), kind);
                } else if (verticalSource(element, elements)) {
                    recordVertical(expr, new Vertical(1, 0, kind, null), kind);
                }
            }
            if (value != null) {
                constants.put(expr, value);
                // Keep the existing conservative guard for standalone limits in world code.
                // Test only complete constants; subexpressions may narrow or overflow.
                Tree context = parent.getLeaf();
                if (isLimit(value, false) && !(context instanceof BinaryTree || context instanceof UnaryTree ||
                    context instanceof TypeCastTree || context instanceof ParenthesizedTree ||
                    context instanceof ConditionalExpressionTree || horizontalArgument(parent, expr))) fixedBound = expr;
            }
        }

        private static TypeKind integralKind(TypeElement owner) {
            return switch (owner.getQualifiedName().toString()) {
                case "java.lang.Byte" -> TypeKind.BYTE;
                case "java.lang.Short" -> TypeKind.SHORT;
                case "java.lang.Integer" -> TypeKind.INT;
                case "java.lang.Long" -> TypeKind.LONG;
                case "java.lang.Number" -> TypeKind.DECLARED; // Retain provenance without assuming a width.
                default -> TypeKind.NONE;
            };
        }

        private static ExpressionTree integralOperand(MethodInvocationTree call, Element element) {
            if (!(element instanceof ExecutableElement method) ||
                    !(method.getEnclosingElement() instanceof TypeElement owner)) return null;
            TypeKind width = integralKind(owner);
            if (width == TypeKind.NONE) return null;
            String name = method.getSimpleName().toString();
            if (width.isPrimitive() && name.equals("valueOf") && method.getParameters().size() == 1 &&
                    method.getParameters().get(0).asType().getKind() == width) return call.getArguments().get(0);
            if (call.getArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree select &&
                    Set.of("byteValue", "shortValue", "intValue", "longValue").contains(name)) {
                return select.getExpression();
            }
            return null;
        }

        private void recordVertical(ExpressionTree expr, Vertical form, TypeKind kind) {
            // Unproved narrow conversions retain provenance but have no usable form.
            if (form != null && (kind == TypeKind.INT || kind == TypeKind.LONG)) {
                forms.put(expr, promote(expr, form, kind));
            } else if (kind == TypeKind.DECLARED) {
                forms.put(expr, form);
            }
        }

        private Vertical requireForm(ExpressionTree term) {
            Vertical form = forms.get(term);
            if (form == null) throw reject(term, "Unresolved vertical bound");
            return form;
        }

        private Vertical promote(Tree expr, Vertical form, TypeKind kind) {
            if (form.width() == kind) return form;
            if (form.width() == TypeKind.INT && kind == TypeKind.LONG) {
                return new Vertical(1, 0, kind, form);
            }
            throw reject(expr, "Unresolved vertical bound");
        }

        private void recordForm(ExpressionTree expr, Vertical form) {
            long delta = form.atZero();
            if (isLimit(delta, false) || isLimit(-delta, false)) throw reject(expr, "Fixed vertical bound");
            forms.put(expr, form);
        }

        private boolean limitOperand(Tree operand, boolean comparison) {
            Long value = constants.get(operand);
            return value != null && isLimit(value, comparison);
        }

        private static boolean written(TreePath path) {
            while (path.getParentPath().getLeaf() instanceof ParenthesizedTree) path = path.getParentPath();
            Tree context = path.getParentPath().getLeaf();
            return context instanceof AssignmentTree write && write.getVariable() == path.getLeaf() ||
                context instanceof CompoundAssignmentTree update && update.getVariable() == path.getLeaf() ||
                switch (context.getKind()) {
                    case PREFIX_INCREMENT, POSTFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_DECREMENT -> true;
                    default -> false;
                };
        }

        // The world-scope heuristic also treats zero as a possible boundary. Exempt
        // only direct reads, length and iteration over a closed, literal array. An escape,
        // write or unknown input leaves the conservative check in place.
        private boolean literalArrayRead(TreePath parent, ExpressionTree operand) {
            TreePath path = new TreePath(parent, operand);
            while (operand instanceof ParenthesizedTree group) {
                operand = group.getExpression();
                path = new TreePath(path, operand);
            }
            if (operand instanceof ArrayAccessTree access) {
                path = new TreePath(path, access.getExpression());
            } else if (operand instanceof MemberSelectTree field && field.getIdentifier().contentEquals("length")) {
                path = new TreePath(path, field.getExpression());
            } else if (operand instanceof IdentifierTree) {
                Element variable = trees.getElement(path);
                path = flow.iterables.get(variable);
                if (path == null) return false;
                if (flow.uses.getOrDefault(variable, List.of()).stream().anyMatch(Visitor::written)) return false;
            } else return false;
            while (path.getLeaf() instanceof ParenthesizedTree group) path = new TreePath(path, group.getExpression());
            Tree array = path.getLeaf();
            if (array instanceof IdentifierTree) {
                Element symbol = trees.getElement(path);
                array = flow.localArrays.get(symbol);
                if (array == null) return false;
                for (TreePath use : flow.uses.getOrDefault(symbol, List.of())) {
                    while (use.getParentPath().getLeaf() instanceof ParenthesizedTree) use = use.getParentPath();
                    Tree context = use.getParentPath().getLeaf();
                    if (context instanceof EnhancedForLoopTree loop && loop.getExpression() == use.getLeaf()) continue;
                    if (context instanceof MemberSelectTree field && field.getExpression() == use.getLeaf() &&
                            field.getIdentifier().contentEquals("length")) continue;
                    if (!(context instanceof ArrayAccessTree access) || access.getExpression() != use.getLeaf() ||
                            written(use.getParentPath())) return false;
                }
            }
            return array instanceof NewArrayTree creation && creation.getInitializers() != null &&
                creation.getInitializers().stream().allMatch(item -> item.getKind() == Tree.Kind.INT_LITERAL);
        }

        private boolean horizontalRead(TreePath parent, ExpressionTree operand) {
            TreePath path = new TreePath(parent, operand);
            if (operand instanceof ParenthesizedTree group) return horizontalRead(path, group.getExpression());
            if (operand instanceof TypeCastTree cast) return horizontalRead(path, cast.getExpression());
            Element symbol = trees.getElement(path);
            if (symbol == null || !(symbol.getEnclosingElement() instanceof TypeElement owner)) return false;
            return Set.of("net/minecraft/util/math/Vec3i", "net/minecraft/util/math/BlockPos",
                "net/minecraft/util/math/ChunkSectionPos").contains(binary(owner)) &&
                Set.of("getX", "getZ", "getSectionX", "getSectionZ", "x", "z").contains(symbol.getSimpleName().toString());
        }

        private boolean horizontalArgument(TreePath parent, Tree expr) {
            while (parent.getLeaf() instanceof ParenthesizedTree || parent.getLeaf() instanceof TypeCastTree ||
                    parent.getLeaf() instanceof UnaryTree || parent.getLeaf() instanceof BinaryTree) {
                expr = parent.getLeaf();
                parent = parent.getParentPath();
            }
            if (!(parent.getLeaf() instanceof NewClassTree call) || call.getArguments().size() != 3 ||
                call.getArguments().get(1) == expr) return false;
            return trees.getElement(parent) instanceof ExecutableElement ctor &&
                ctor.getEnclosingElement() instanceof TypeElement owner &&
                binary(owner).equals("net/minecraft/util/math/BlockPos");
        }

        private static boolean verticalSource(Element element, Elements elements) {
            if (!(element.getEnclosingElement() instanceof TypeElement owner)) return false;
            String name = element.getSimpleName().toString();
            String type = elements.getBinaryName(owner).toString().replace('.', '/');
            if (type.equals("net/minecraft/util/math/Vec3i") || type.equals("net/minecraft/util/math/BlockPos") ||
                type.equals("net/minecraft/util/math/ChunkSectionPos")) {
                return name.equals("getY") || name.equals("y") || name.equals("getSectionY");
            }
            if (!(element instanceof ExecutableElement method) || method.getReturnType().getKind() == TypeKind.BOOLEAN ||
                !(type.startsWith("net/minecraft/world/") || type.startsWith("net/minecraft/server/world/") ||
                  type.startsWith("net/minecraft/client/world/"))) return false;
            if (name.equals("getX") || name.equals("getZ")) return false;
            return name.endsWith("Y") || name.contains("Height") ||
                (method.getParameters().isEmpty() && (type.endsWith("/World") || type.endsWith("/ServerWorld") ||
                    type.endsWith("/ClientWorld") || type.endsWith("/HeightLimitView")));
        }

        private void checkBound(ExpressionTree operand, boolean comparison) {
            if (hasVertical(operand)) {
                requireForm(operand);
                return;
            }
            Long value = constants.get(operand);
            if (value == null) throw reject(operand, "Unresolved vertical bound");
            if (isLimit(value, comparison)) throw reject(operand, "Fixed vertical bound");
        }

        private static boolean isLimit(long value, boolean comparison) {
            return value == 255 || value == 256 || value == 319 || value == 320 || value == 384 || value == -64 ||
                (comparison && value == 0);
        }

        // javac supplies the promoted result type at every node. Narrow each intermediate result,
        // including char casts and int overflow, before its parent consumes it. Never execute a call.
        private Long constant(ExpressionTree expr, TreePath path, TypeKind kind) {
            if (kind == TypeKind.FLOAT || kind == TypeKind.DOUBLE) return null;
            Long value;
            if (expr instanceof LiteralTree literal) {
                value = scalar(literal.getValue());
            } else if ((expr instanceof IdentifierTree || expr instanceof MemberSelectTree) &&
                       trees.getElement(path) instanceof VariableElement variable) {
                value = scalar(variable.getConstantValue());
            } else if (expr instanceof ParenthesizedTree group) {
                value = constants.get(group.getExpression());
            } else if (expr instanceof TypeCastTree cast) {
                value = constants.get(cast.getExpression());
            } else if (expr instanceof ConditionalExpressionTree choice) {
                Long test = constants.get(choice.getCondition());
                if (test == null) return null;
                value = constants.get(test != 0 ? choice.getTrueExpression() : choice.getFalseExpression());
            } else if (expr instanceof UnaryTree unary) {
                Long argument = constants.get(unary.getExpression());
                if (argument == null) return null;
                value = switch (expr.getKind()) {
                    case UNARY_PLUS -> argument;
                    case UNARY_MINUS -> -argument;
                    case BITWISE_COMPLEMENT -> ~argument;
                    case LOGICAL_COMPLEMENT -> argument == 0 ? 1L : 0L;
                    default -> null;
                };
            } else if (expr instanceof BinaryTree binary) {
                Long left = constants.get(binary.getLeftOperand()), right = constants.get(binary.getRightOperand());
                if (left == null || right == null) return null;
                value = binaryValue(expr.getKind(), left, right, kind == TypeKind.LONG);
            } else return null;
            if (value == null) return null;
            long n = value;
            return switch (kind) {
                case BYTE -> (long) (byte) n;
                case SHORT -> (long) (short) n;
                case CHAR -> (long) (char) n;
                case INT -> (long) (int) n;
                case LONG, BOOLEAN -> n;
                default -> null;
            };
        }

        private static Long scalar(Object value) {
            if (value instanceof Character c) return (long) c;
            if (value instanceof Boolean b) return b ? 1L : 0L;
            if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
                return ((Number) value).longValue();
            return null;
        }

        private static Long binaryValue(Tree.Kind op, long a, long b, boolean wide) {
            return switch (op) {
                case PLUS -> a + b;
                case MINUS -> a - b;
                case MULTIPLY -> a * b;
                case DIVIDE -> b == 0 ? null : a / b;
                case REMAINDER -> b == 0 ? null : a % b;
                case LEFT_SHIFT -> wide ? a << b : (int) a << b;
                case RIGHT_SHIFT -> wide ? a >> b : (int) a >> b;
                case UNSIGNED_RIGHT_SHIFT -> wide ? a >>> b : (int) a >>> b;
                case AND, CONDITIONAL_AND -> a & b;
                case OR, CONDITIONAL_OR -> a | b;
                case XOR -> a ^ b;
                case EQUAL_TO -> a == b ? 1L : 0L;
                case NOT_EQUAL_TO -> a != b ? 1L : 0L;
                case LESS_THAN -> a < b ? 1L : 0L;
                case GREATER_THAN -> a > b ? 1L : 0L;
                case LESS_THAN_EQUAL -> a <= b ? 1L : 0L;
                case GREATER_THAN_EQUAL -> a >= b ? 1L : 0L;
                default -> null;
            };
        }
    }
}
