package com.modporter.rules.fabric1171to1182;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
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
                .findFirst().ifPresent(d -> { throw new IllegalArgumentException("Java " + release + ": " + d); });
            var files = new LinkedHashMap<Path,String>();
            var proof = new LinkedHashMap<Path,List<String>>();
            for (var unit : parsed) {
                Path file = Path.of(unit.getSourceFile().toUri());
                String text = Objects.requireNonNull(input.get(file), "Unexpected source unit");
                var visitor = new Visitor(task, unit, text, side.names(), destination);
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
        private static final class HeightScope {
            boolean world;
            boolean fixedBound;
        }
        private HeightScope height = new HeightScope();
        private boolean importing;

        Visitor(JavacTask task, CompilationUnitTree unit, String text, YarnNames from, YarnNames to) {
            this.trees = Trees.instance(task);
            this.types = task.getTypes();
            this.elements = task.getElements();
            this.unit = unit;
            this.text = text;
            this.from = from;
            this.to = to;
            String pkg = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
            if (pkg.equals("net.minecraft") || pkg.startsWith("net.minecraft.") ||
                pkg.startsWith("org.spongepowered.asm.mixin")) {
                throw new IllegalArgumentException("Source shadows a protected SDK namespace: " + pkg);
            }
        }

        private IllegalArgumentException reject(Tree node, String reason) {
            long start = trees.getSourcePositions().getStartPosition(unit, node);
            return new IllegalArgumentException(unit.getSourceFile().getName() + ":" +
                (start < 0 ? "?" : unit.getLineMap().getLineNumber(start)) + " " + reason);
        }

        String render() {
            checkHeight(unit);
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
            if (!importing && (owner.startsWith("net/minecraft/world/") || owner.startsWith("net/minecraft/server/world/") ||
                owner.startsWith("net/minecraft/client/world/") || owner.equals("net/minecraft/util/math/BlockPos") ||
                owner.equals("net/minecraft/util/math/ChunkSectionPos"))) height.world = true;
        }

        private void bind(Tree node, String token) {
            Element symbol = trees.getElement(getCurrentPath());
            if (symbol instanceof VariableElement variable) {
                if (variable.asType() instanceof DeclaredType declared && declared.asElement() instanceof TypeElement type) {
                    guard(node, binary(type));
                }
                if (variable.getConstantValue() instanceof Number value) checkBound(value);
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
            importing = true;
            try {
                return super.visitImport(node, p);
            } finally {
                importing = false;
            }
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
            return super.visitNewClass(node, p);
        }

        @Override public Void visitMethod(MethodTree node, Void p) {
            var outer = height;
            height = new HeightScope();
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
            checkHeight(node);
            height = outer;
            return null;
        }

        @Override public Void visitLiteral(LiteralTree node, Void p) {
            if (node.getValue() instanceof Number number) checkBound(number);
            return super.visitLiteral(node, p);
        }

        private void checkBound(Number number) {
            double n = number.doubleValue();
            Tree parent = getCurrentPath().getParentPath().getLeaf();
            if (n == 255 || n == 256 || n == 319 || n == 320 || n == 384 || n == -64 ||
                (n == 64 && parent.getKind() == Tree.Kind.UNARY_MINUS)) height.fixedBound = true;
            if (n == 0 && parent instanceof BinaryTree binary && switch (binary.getKind()) {
                case LESS_THAN, GREATER_THAN, LESS_THAN_EQUAL, GREATER_THAN_EQUAL -> true;
                default -> false;
            }) height.fixedBound = true;
        }

        private void checkHeight(Tree node) {
            if (height.world && height.fixedBound) throw reject(node, "Fixed vertical bound in a world scope");
        }
    }
}
