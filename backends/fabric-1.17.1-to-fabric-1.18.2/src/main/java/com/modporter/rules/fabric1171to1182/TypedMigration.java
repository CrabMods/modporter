package com.modporter.rules.fabric1171to1182;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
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
            for (var unit : parsed) {
                Path file = Path.of(unit.getSourceFile().toUri());
                String text = Objects.requireNonNull(input.get(file), "Unexpected source unit");
                var visitor = new Visitor(task, unit, text, side.names(), destination);
                visitor.discoverLocals();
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
        private final Set<Tree> vertical = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Tree> verticalDescendants = Collections.newSetFromMap(new IdentityHashMap<>());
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
        private final Map<Element, Vertical> verticalAliases = new HashMap<>();
        private final Set<Tree> literalResults = Collections.newSetFromMap(new IdentityHashMap<>());
        private boolean worldScope;
        private Tree fixedBound;

        Visitor(JavacTask task, CompilationUnitTree unit, String text, YarnNames from, YarnNames to) {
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

        // Index definitions separately from validation: replaying the editing visitor would
        // duplicate bindings and edits. javac symbols distinguish scopes, including shadowed
        // locals, while a captured local still refers to the original declaration.
        private void discoverLocals() {
            Map<Tree, Element> definitions = new IdentityHashMap<>();
            Map<Element, List<TreePath>> uses = new HashMap<>();
            Set<Element> assigned = new HashSet<>();
            Deque<TreePath> pending = new ArrayDeque<>();
            new TreePathScanner<Void, Void>() {
                private void define(Element target, ExpressionTree value, boolean assignment) {
                    if (value == null || !(target instanceof VariableElement) || target.getKind().isField()) return;
                    definitions.put(value, target);
                    if (assignment) assigned.add(target);
                }

                @Override public Void visitVariable(VariableTree node, Void p) {
                    define(trees.getElement(getCurrentPath()), node.getInitializer(), false);
                    return super.visitVariable(node, p);
                }

                @Override public Void visitAssignment(AssignmentTree node, Void p) {
                    define(trees.getElement(new TreePath(getCurrentPath(), node.getVariable())),
                        node.getExpression(), true);
                    return super.visitAssignment(node, p);
                }

                private void read() {
                    TreePath path = getCurrentPath();
                    Element symbol = trees.getElement(path);
                    if (symbol instanceof VariableElement && !symbol.getKind().isField()) {
                        uses.computeIfAbsent(symbol, ignored -> new ArrayList<>()).add(path);
                    } else if (symbol instanceof VariableElement && verticalSource(symbol)) {
                        pending.add(path);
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

                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
                    TreePath path = getCurrentPath();
                    if (trees.getElement(path) instanceof ExecutableElement method) {
                        if (verticalSource(method) && numericResult(trees.getTypeMirror(path))) pending.add(path);
                        else if (returnsLiteral(node, method)) literalResults.add(node);
                    }
                    return super.visitMethodInvocation(node, p);
                }
            }.scan(unit, null);

            // Least fixed point. Each symbol enqueues its uses at most once and each
            // ancestor is expanded once, even for cyclic assignments in nested loops.
            Set<Element> tainted = new HashSet<>();
            Set<Tree> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            while (!pending.isEmpty()) {
                for (TreePath path = pending.removeFirst(); path != null; path = path.getParentPath()) {
                    Tree node = path.getLeaf();
                    if (node instanceof MethodTree || node instanceof ClassTree ||
                            literalResults.contains(node) || !seen.add(node)) break;
                    Element target = definitions.get(node);
                    if (target != null && tainted.add(target)) {
                        pending.addAll(uses.getOrDefault(target, List.of()));
                        // Only mutable aliases need seeding before their first read. A declaration
                        // alone can still supply a proved width and affine form during validation.
                        if (assigned.contains(target) && target.asType().getKind() != TypeKind.BOOLEAN) {
                            verticalAliases.put(target, null);
                        }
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
        private boolean returnsLiteral(MethodInvocationTree call, ExecutableElement method) {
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
            return vertical.contains(tree) || verticalDescendants.contains(tree);
        }

        // Record attributed operands bottom-up. Only bound symbols can introduce vertical data.
        @Override public Void scan(Tree tree, Void p) {
            TreePath parent = getCurrentPath();
            super.scan(tree, p);
            if (parent == null || tree == null) return null;
            TreePath path = new TreePath(parent, tree);
            recordOperand(path);
            // Carry evidence through every AST node, including switch cases and yield statements.
            // An enclosing expression need not itself be a coordinate or have a proved width.
            if (hasVertical(tree) && !literalResults.contains(parent.getLeaf()) &&
                    !(tree instanceof MethodTree || tree instanceof ClassTree)) {
                verticalDescendants.add(parent.getLeaf());
            }
            return null;
        }

        private boolean verticalValue(TreePath target, ExpressionTree value) {
            return vertical.contains(value) ||
                (verticalDescendants.contains(value) && trees.getTypeMirror(target).getKind() != TypeKind.BOOLEAN);
        }

        private void recordOperand(TreePath path) {
            Tree tree = path.getLeaf();
            TreePath parent = path.getParentPath();
            if (tree instanceof VariableTree variable && verticalValue(path, variable.getInitializer())) {
                Element target = trees.getElement(path);
                // Never replace an unproved loop-carried definition with the initializer's form.
                if (!verticalAliases.containsKey(target)) verticalAliases.put(target, forms.get(variable.getInitializer()));
            }
            if (tree instanceof AssignmentTree assignment && verticalValue(path, assignment.getExpression())) {
                // A mutable alias may have different definitions on distinct control-flow paths.
                verticalAliases.put(trees.getElement(new TreePath(path, assignment.getVariable())), null);
                vertical.add(tree);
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
            // A wrapper can erase the box type or return a primitive directly. Retain
            // provenance without assuming that an unknown call preserves the affine form.
            if (verticalDescendants.contains(expr) && (kind == TypeKind.DECLARED ||
                    expr instanceof MethodInvocationTree && kind != TypeKind.BOOLEAN)) {
                vertical.add(expr);
            }
            if (!kind.isPrimitive()) {
                kind = type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement owner
                    ? integralKind(owner) : TypeKind.NONE;
                if (kind == TypeKind.NONE) {
                    // A reference upcast can hide the box's width, but cannot change its value.
                    // Carry only existing provenance through aliases, casts and parentheses.
                    if (!(expr instanceof TypeCastTree || expr instanceof ParenthesizedTree ||
                            (element != null && verticalAliases.containsKey(element)))) return;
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
                boolean leftY = vertical.contains(left), rightY = vertical.contains(right);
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
                if (value == null && !vertical.contains(left) && !vertical.contains(right) &&
                        (limitOperand(left, comparison) || limitOperand(right, comparison)) &&
                        !horizontalRead(path, left) && !horizontalRead(path, right) &&
                        !horizontalArgument(parent, expr)) fixedBound = expr;
            } else if (kind != TypeKind.BOOLEAN && (
                       expr instanceof ParenthesizedTree group && hasVertical(group.getExpression()) ||
                       expr instanceof TypeCastTree cast && hasVertical(cast.getExpression()) ||
                       expr instanceof UnaryTree unary && vertical.contains(unary.getExpression()))) {
                if (expr instanceof ParenthesizedTree nested) {
                    vertical.add(expr);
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
                if (vertical.contains(yes) || vertical.contains(no)) {
                    checkBound(yes, false);
                    checkBound(no, false);
                    vertical.add(expr);
                } else if (value == null && (limitOperand(yes, false) || limitOperand(no, false)) &&
                        !horizontalArgument(parent, expr)) {
                    fixedBound = expr;
                }
            } else if (element != null) {
                ExpressionTree operand = expr instanceof MethodInvocationTree call ? integralOperand(call, element) : null;
                if (operand != null && hasVertical(operand)) {
                    recordVertical(expr, forms.get(operand), kind);
                } else if (verticalAliases.containsKey(element) || verticalSource(element)) {
                    recordVertical(expr, verticalAliases.getOrDefault(element, new Vertical(1, 0, kind, null)), kind);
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
            // Preserve the marker even for mutable aliases and unproved narrow conversions.
            vertical.add(expr);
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
            vertical.add(expr);
            forms.put(expr, form);
        }

        private boolean limitOperand(Tree operand, boolean comparison) {
            Long value = constants.get(operand);
            return value != null && isLimit(value, comparison);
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

        private boolean verticalSource(Element element) {
            if (!(element.getEnclosingElement() instanceof TypeElement owner)) return false;
            String name = element.getSimpleName().toString();
            String type = binary(owner);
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
            if (vertical.contains(operand)) return;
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
