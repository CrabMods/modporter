package com.modporter.rules.forge1182to1192;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.expr.Expression;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Extra read-only linkage checks for an optional external annotation-processor result.
 * The operator supplies a reviewed compiler output, not a class loader or a build script.
 * This checks a descriptor contract; it neither proves origin nor executes the injection.
 */
final class MixinReturnBinding {
    private static final String MIXIN = "org.spongepowered.asm.mixin.Mixin";
    private static final String INJECT = "org.spongepowered.asm.mixin.injection.Inject";
    private static final String AT = "org.spongepowered.asm.mixin.injection.At";
    private static final String CALLBACK = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable";
    private static final String CALLBACK_PATH = CALLBACK.replace('.', '/');
    private static final Map<String,String> BOX = Map.of(
            "Z", "Boolean", "B", "Byte", "C", "Character", "S", "Short",
            "I", "Integer", "J", "Long", "F", "Float", "D", "Double");
    private final String owner, target, selector, box;

    private MixinReturnBinding(String owner, String target, String selector) {
        this.owner = owner;
        this.target = target;
        this.selector = selector;
        this.box = BOX.get(selector.substring(selector.length() - 1));
        require(box != null && !target.contains("$"));
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Unverified return injector linkage");
    }

    private static byte[] pinned(Path path, String pin, int limit) throws Exception {
        byte[] bytes = GeneratedPackArtifacts.read(path, limit);
        require(GeneratedPackArtifacts.sha(bytes).equals(pin));
        return bytes;
    }

    /**
     * The first six fields retain their usual roles. The rest are exported separately
     * by the operator; none is found in the untrusted project's own source or resources.
     */
    static void check(Path root, String[] fields, String owner, byte[] original, String target,
                      String selector, String mapName) throws Exception {
        var check = new MixinReturnBinding(owner, target, selector);
        var source = root.resolve("src/main/java/" + owner + ".java");
        List<Path> seen = new ArrayList<>(List.of(source, Path.of(fields[1]), Path.of(fields[3])));
        for (int index : new int[]{8, 10, 12}) {
            Path file = Path.of(fields[index]);
            require(file.isAbsolute() && file.equals(file.toRealPath()) && !file.startsWith(root));
            for (Path previous : seen) require(!Files.isSameFile(file, previous));
            seen.add(file);
        }

        Path compiled = seen.get(3), referenceMap = seen.get(4), mapping = seen.get(5);
        require(compiled.endsWith(owner + ".class") && referenceMap.getFileName().toString().equals(mapName));
        String method = check.source(GeneratedPackArtifacts.lines(pinned(source, fields[6], 524288)));
        check.bytecode(original, method);
        check.bytecode(pinned(compiled, fields[7], 524288), method);

        // The map may legitimately change between the SDKs. Compare to the target MCP→SRG graph.
        String renamed = check.rename(pinned(mapping, fields[11], 16 * 1024 * 1024));
        var table = Map.of(owner, Map.of(selector, target + renamed + selector.substring(selector.indexOf('('))));
        var generated = HistoricalBiomeStrictJson.parseObject(pinned(referenceMap, fields[9], 131072));
        require(Map.of("mappings", table, "data", Map.of("searge", table)).equals(generated));
    }

    private String rename(byte[] bytes) throws Exception {
        String name = target.substring(1, target.length() - 1);
        String named = selector.replace("(", " (") + " ";
        String result = null;
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes),
                StandardCharsets.UTF_8.newDecoder()))) {
            require("tsrg2 left right".equals(lines.readLine()));
            boolean active = false, found = false;
            String line;
            while ((line = lines.readLine()) != null) {
                if (!line.startsWith("\t")) {
                    active = line.startsWith(name + " ");
                    if (active) {
                        require(!found && line.equals(name + " " + name));
                        found = true;
                    }
                } else if (active && line.startsWith("\t" + named)) {
                    require(result == null);
                    result = line.substring(1 + named.length());
                    require(result.matches("m_[0-9]+_"));
                }
            }
        }
        require(result != null);
        return result;
    }

    private String source(String text) {
        require(!text.contains("\\u"));
        var parsed = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(text);
        require(parsed.isSuccessful());
        var unit = parsed.getResult().orElseThrow();
        int slash = owner.lastIndexOf('/');
        require(unit.getPackageDeclaration().orElseThrow().getNameAsString().equals(
                owner.substring(0, slash).replace('/', '.')));
        require(unit.getTypes().size() == 1);
        var type = unit.getType(0).asClassOrInterfaceDeclaration();
        require(!type.isInterface() && type.isPublic() && type.getNameAsString().equals(owner.substring(slash + 1))
                && type.getTypeParameters().isEmpty() && type.getMembers().size() == 1
                && type.getImplementedTypes().isEmpty() && type.getExtendedTypes().isEmpty());
        String name = target.substring(1, target.length() - 1).replace('/', '.');
        var imports = new HashSet<String>();
        var identifiers = new HashSet<String>(List.of(box, type.getNameAsString()));
        for (var entry : unit.getImports()) {
            require(!entry.isStatic() && !entry.isAsterisk() && imports.add(entry.getNameAsString())
                    && identifiers.add(entry.getName().getIdentifier()));
        }
        require(imports.containsAll(Set.of(name, MIXIN, AT, INJECT, CALLBACK)));
        require(type.getAnnotations().size() == 1);
        var mixin = type.getAnnotation(0).asSingleMemberAnnotationExpr();
        require("Mixin".equals(mixin.getNameAsString())
                && mixin.getMemberValue().asClassExpr().getType().asString().equals(name.substring(name.lastIndexOf('.') + 1)));
        var callback = type.getMember(0).asMethodDeclaration();
        require(callback.getAnnotations().size() == 1 && callback.getModifiers().size() == 1 && callback.isPrivate()
                && callback.getType().isVoidType() && callback.getBody().isPresent() && callback.getTypeParameters().isEmpty()
                && callback.getParameters().size() == 1 && !callback.getParameter(0).isVarArgs()
                && callback.getParameter(0).getType().asString().equals("CallbackInfoReturnable<" + box + ">"));
        var inject = callback.getAnnotation(0).asNormalAnnotationExpr();
        require("Inject".equals(inject.getNameAsString()));
        Map<String, Expression> pairs = new HashMap<>();
        for (var p : inject.getPairs()) require(pairs.putIfAbsent(p.getNameAsString(), p.getValue()) == null);
        require(pairs.keySet().equals(Set.of("method", "at", "cancellable")));
        require(pairs.get("cancellable").asBooleanLiteralExpr().getValue());
        require(selector.equals(pairs.get("method").asStringLiteralExpr().getValue()));
        var at = pairs.get("at").asSingleMemberAnnotationExpr();
        require("At".equals(at.getNameAsString()) && "RETURN".equals(at.getMemberValue().asStringLiteralExpr().getValue()));
        return callback.getNameAsString();
    }

    private static String jvm(String type) {
        return "L" + type.replace('.', '/') + ";";
    }

    private void bytecode(byte[] bytes, String method) {
        var reader = new ClassReader(bytes);
        require(reader.getClassName().equals(owner) && reader.getSuperName().equals("java/lang/Object")
                && reader.getInterfaces().length == 0 && (reader.getAccess() & Opcodes.ACC_PUBLIC) != 0);
        Map<String,Object> annotations = new HashMap<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            private boolean seen;

            @Override public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                require(descriptor.equals(jvm(MIXIN)) && !visible);
                return new Slots(annotations, "mixin");
            }

            @Override public FieldVisitor visitField(int flags, String name, String desc, String sig, Object val) {
                throw new IllegalArgumentException("Unexpected injector fields");
            }

            @Override public MethodVisitor visitMethod(int flags, String name, String desc, String sig, String[] ex) {
                if (name.equals("<init>") && desc.equals("()V")) return null;
                require(!seen && flags == Opcodes.ACC_PRIVATE && method.equals(name)
                        && desc.equals("(L" + CALLBACK_PATH + ";)V")
                        && ("(L" + CALLBACK_PATH + "<Ljava/lang/" + box + ";>;)V").equals(sig));
                seen = true;
                return new MethodVisitor(Opcodes.ASM9) {
                    private boolean body;
                    @Override public void visitInsn(int opcode) {
                        if (opcode == Opcodes.RETURN) body = true;
                    }
                    @Override public void visitEnd() { require(body); }
                    @Override public AnnotationVisitor visitAnnotation(String d, boolean visible) {
                        require(d.equals(jvm(INJECT)) && visible);
                        return new Slots(annotations, "inject");
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        require(annotations.equals(Map.of(
                "mixin", "@", "mixin.value", "[]", "mixin.value[]", Type.getType(target),
                "inject", "@", "inject.method", "[]", "inject.method[]", selector,
                "inject.at", "[]", "inject.at[]", jvm(AT), "inject.at[].value", "RETURN",
                "inject.cancellable", true)));
    }

    /** Scalar and singleton arrays only. Reject doubles, extra members and nested alternatives. */
    private static final class Slots extends AnnotationVisitor {
        private final Map<String,Object> entries;
        private final String path;

        Slots(Map<String,Object> entries, String path) {
            this(entries, path, "@");
        }

        private Slots(Map<String,Object> entries, String path, String kind) {
            super(Opcodes.ASM9);
            this.entries = entries;
            this.path = path;
            require(path.length() < 64 && entries.putIfAbsent(path, kind) == null);
        }

        private String field(String key) {
            if (key == null) return path + "[]";
            require(key.matches("[a-z]+"));
            return path + "." + key;
        }

        @Override public void visit(String key, Object value) {
            require(entries.putIfAbsent(field(key), value) == null);
        }

        @Override public void visitEnum(String key, String desc, String value) {
            throw new IllegalArgumentException("Unexpected enum annotation");
        }

        @Override public AnnotationVisitor visitAnnotation(String key, String desc) {
            return new Slots(entries, field(key), desc);
        }

        @Override public AnnotationVisitor visitArray(String key) {
            return new Slots(entries, field(key), "[]");
        }
    }
}
