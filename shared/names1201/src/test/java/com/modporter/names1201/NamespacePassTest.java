package com.modporter.names1201;

import com.sun.source.tree.*;
import com.sun.source.util.SourcePositions;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

class NamespacePassTest {
    private static final String PATH = "src/main/java/demo/Child.java";
    private static final String TABLE = """
            tiny 2 0 yarn mojang
            c net/minecraft/test/Base net/minecraft/other/Parent
             f I health hearts
             f I FLAG MARK
             m (I)I read count
             m (Ljava/lang/String;)I read length
             m ([Lnet/minecraft/test/Base;)Lnet/minecraft/test/Base; first head
            """.replace(' ', '\t');

    private static final String CHILD = """
            package demo;
            import net.minecraft.test.Base;
            class Child extends Base {
                String untouched = "Base.read health";
                // read(int) stays in comments
                @Override public int read(int x) { return super.read(x) + this.health; }
                int use(Base b) {
                    int health = 3;
                    java.util.function.IntUnaryOperator f = b::read;
                    return read(health) + b.read("text") + b.health + f.applyAsInt(1);
                }
                net.minecraft.test.Base[] array;
            }
            """;

    private static final String MIXIN = """
            package demo;
            import net.minecraft.test.Base;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.At;
            @Mixin(targets = "net.minecraft.test.Base")
            class Child {
                @Inject(method = {"first([Lnet/minecraft/test/Base;)Lnet/minecraft/test/Base;"},
                    at = @At(value = "INVOKE", target = "Lnet/minecraft/test/Base;read(I)I"))
                void injected() {}
                @Inject(method = "read(I)I", at = @At(value = "FIELD", target = "Lnet/minecraft/test/Base;health:I"))
                void field() {}
            }
            """;

    @TempDir Path temp;
    Path yarn, mojang, table;

    private Path sdk(String pkg, String name, String field, String a, String b, String c) throws Exception {
        Path dir = Files.createDirectory(temp.resolve(name));
        Path classes = Files.createDirectory(dir.resolve("classes"));
        var files = new LinkedHashMap<String, String>();
        files.put(name, "package " + pkg + "; public class " + name + " { public int " + field +
                "; public static int " + (name.equals("Base") ? "FLAG" : "MARK") + "; public int " + a + "(int x){return x;} public int " + b + "(String s){return 1;} public " +
                name + " " + c + "(" + name + "[] xs){return xs[0];} }");
        if (name.equals("Base")) files.put("Text", "package net.minecraft.text; public class Text {}");
        else files.put("Component", "package net.minecraft.network.chat; public class Component {}");
        files.put("Mixin", "package org.spongepowered.asm.mixin; public @interface Mixin { " +
                "Class<?>[] value() default {}; String[] targets() default {}; }");
        files.put("At", "package org.spongepowered.asm.mixin.injection; public @interface At { " +
                "String value(); String target() default \"\"; }");
        files.put("Inject", "package org.spongepowered.asm.mixin.injection; public @interface Inject { " +
                "String[] method(); At at(); }");
        var options = new ArrayList<>(List.of("--release", "17", "-proc:none", "-d", classes.toString()));
        for (var e : files.entrySet())
            options.add(Files.writeString(dir.resolve(e.getKey() + ".java"), e.getValue()).toString());
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, options.toArray(String[]::new)));
        Path jar = dir.resolve("sdk.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar)); var walk = Files.walk(classes)) {
            for (var file : walk.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, out);
                out.closeEntry();
            }
        }
        return jar;
    }

    private String hash(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private void names(String rows, boolean swapped) throws Exception {
        String pair = "1.20.1+build.10\n" + hash(swapped ? mojang : yarn) + "\n" + hash(swapped ? yarn : mojang) + "\n";
        try (var out = new JarOutputStream(Files.newOutputStream(table))) {
            for (var e : Map.of("pair", pair, "names.tiny", rows).entrySet()) {
                out.putNextEntry(new JarEntry(PairedNames.ROOT + e.getKey()));
                out.write(e.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
    }

    @BeforeEach void setup() throws Exception {
        yarn = sdk("net.minecraft.test", "Base", "health", "read", "read", "first");
        mojang = sdk("net.minecraft.other", "Parent", "hearts", "count", "length", "head");
        table = temp.resolve("table.jar");
        names(TABLE, false);
    }

    private String convert(String input, boolean forward) throws IOException {
        var source = List.of(forward ? yarn : mojang, table);
        var target = List.of(forward ? mojang : yarn, table);
        var plan = NamespacePass.plan(Map.of(PATH, input), source, target, forward).get(PATH);
        NamespacePass.verify(Map.of(PATH, plan.text()), target, Map.of(PATH, plan));
        return plan.text();
    }

    @Test void attributedOverloadsFieldsOverridesReferencesAndImportsRoundTrip() throws Exception {
        String mapped = convert(CHILD, true);
        for (String part : List.of("import net.minecraft.other.Parent;", "extends Parent", "int count(int x)",
                "super.count(x) + this.hearts", "b::count", "b.length(\"text\")", "b.hearts",
                "count(health)", "int health = 3", "net.minecraft.other.Parent[]", "\"Base.read health\"",
                "// read(int) stays in comments")) assertTrue(mapped.contains(part), mapped);
        String back = convert(mapped, false);
        for (String part : List.of("extends net.minecraft.test.Base", "int read(int x)", "super.read(x)",
                "b::read", "b.read(\"text\")", "b.health", "read(health)")) assertTrue(back.contains(part), back);
    }

    @Test void mixinTargetsMethodsArraysAndAtFieldsRoundTrip() throws Exception {
        String mapped = convert(MIXIN, true);
        assertTrue(mapped.contains("targets = \"net.minecraft.other.Parent\""));
        assertTrue(mapped.contains("head([Lnet/minecraft/other/Parent;)Lnet/minecraft/other/Parent;"));
        assertTrue(mapped.contains("Lnet/minecraft/other/Parent;count(I)I"));
        assertTrue(mapped.contains("Lnet/minecraft/other/Parent;hearts:I"));
        String back = convert(mapped, false);
        assertTrue(back.contains("Lnet/minecraft/test/Base;read(I)I"));
        assertTrue(back.contains("Lnet/minecraft/test/Base;health:I"));
        assertTrue(convert(MIXIN.replace("targets = \"net.minecraft.test.Base\"", "Base.class"), true)
                .contains("@Mixin(Parent.class)"));
    }

    @Test void importedStaticFieldRequiresUniqueOwnership() throws Exception {
        var code = "package demo; import static net.minecraft.test.Base.FLAG; class Child { int x = FLAG; }";
        var result = convert(code, true);
        assertTrue(result.contains("import static net.minecraft.other.Parent.MARK;"));
        assertTrue(result.contains("int x = MARK;"));
        assertEquals(code, convert(result, false));
        assertThrows(IllegalArgumentException.class, () -> convert(code.replace("Base.FLAG", "Base.*"), true));
    }

    @Test void noBareOverloadsOrInexactDescriptors() {
        for (String selector : List.of("read", "read(J)I", "read(I)V", "*"))
            assertThrows(IllegalArgumentException.class,
                    () -> convert(MIXIN.replace("method = \"read(I)I\"", "method = \"" + selector + "\""), true));
    }

    @Test void missingMismatchedAndConflictingTablesAreFatal() throws Exception {
        var input = Map.of(PATH, CHILD);
        assertThrows(IllegalArgumentException.class, () -> NamespacePass.plan(input, List.of(yarn), List.of(mojang), true));
        Path other = Files.copy(table, temp.resolve("other.jar"));
        assertThrows(IllegalArgumentException.class, () ->
                NamespacePass.plan(input, List.of(yarn, table), List.of(mojang, other), true));
        names(TABLE, true);
        assertThrows(IllegalArgumentException.class, () -> convert(CHILD, true));
        for (var broken : List.of(TABLE.replace("health", "missing"), TABLE.replace("hearts", "absent"),
                TABLE.replace("yarn\tmojang", "mojang\tyarn"), TABLE + "\tm\t(I)I\tread\tother\n",
                TABLE + "\tm\t(I)I\tother\tcount\n", TABLE.replace("net/minecraft/other/Parent", "net/minecraft/other/Missing"))) {
            names(broken, false);
            assertThrows(IllegalArgumentException.class, () -> convert(CHILD, true));
        }
    }

    @Test void reattributionRejectsHidingAccidentalOverridesAndOverloadCapture() {
        for (var body : List.of("int hearts; int use() { return this.health; }",
                "public int count(int x) { return 7; }",
                "int count(byte x) { return 7; } int use() { return this.read((byte)1); }",
                "int count(byte x) { return 7; } interface F { int apply(byte x); } F f = this::read;")) {
            var code = "package demo; class Child extends net.minecraft.test.Base { " + body + " }";
            var error = assertThrows(NamespacePass.Problem.class, () -> convert(code, true));
            assertEquals(PATH, error.path);
            assertTrue(error.getMessage().contains("binding") || error.getMessage().contains("override"));
        }
    }

    @Test void unchangedProjectCallsResistIncomingOverloadsInBothDirections() throws Exception {
        checkIncomingOverload("return this.%s(1);", "return this.%s(1L);");
    }

    @Test void unchangedProjectReferencesResistIncomingOverloadsInBothDirections() throws Exception {
        checkIncomingOverload("java.util.function.IntUnaryOperator f = this::%s; return f.applyAsInt(1);",
                "java.util.function.LongToIntFunction f = this::%s; return f.applyAsInt(1L);");
    }

    @Test void incompleteIntersectionStillChecksCallsAndReferencesInBothDirections() throws Exception {
        String reduced = TABLE.replace("\tm\t(I)I\tread\tcount\n", "")
                .replace("\tm\t(Ljava/lang/String;)I\tread\tlength\n", "");
        assertFalse(reduced.contains("\tread\t"));
        names(reduced, false);
        checkIncomingOverload("return this.%s(1);", "return this.%s(1L);");
        checkIncomingOverload("java.util.function.IntUnaryOperator f = this::%s; return f.applyAsInt(1);",
                "java.util.function.LongToIntFunction f = this::%s; return f.applyAsInt(1L);");
    }

    @Test void incompleteIntersectionStillChecksEnclosingFieldsInBothDirections() throws Exception {
        names(TABLE.replace("\tf\tI\thealth\thearts\n", ""), false);
        for (boolean forward : List.of(true, false)) {
            String base = forward ? "net.minecraft.test.Base" : "net.minecraft.other.Parent";
            String name = forward ? "hearts" : "health";
            String code = "package demo; class Outer { int " + name + "; class Child extends " + base +
                    " { int result() { return %s; } } }";
            var error = assertThrows(NamespacePass.Problem.class, () -> convert(code.formatted(name), forward));
            assertTrue(error.getMessage().contains("member binding"));
            assertTrue(convert(code.formatted("Outer.this." + name), forward).contains("Outer.this." + name));
        }
    }

    @Test void mappedImportCannotCaptureSamePackageProjectType() throws Exception {
        names(TABLE + "c\tnet/minecraft/text/Text\tnet/minecraft/network/chat/Component\n", false);
        String component = "src/main/java/demo/Component.java";
        String helper = "src/main/java/demo/Helper.java";
        String declaration = "package demo; class Component {}";
        String code = """
                package demo;
                import net.minecraft.text.Text;
                class Helper {
                    Text message;
                    Class<?> projectType() { return %s.class; }
                }
                """;
        var target = List.of(mojang, table);
        for (String spelling : List.of("Component", "demo.Component")) {
            var plan = NamespacePass.plan(Map.of(component, declaration, helper, code.formatted(spelling)),
                    List.of(yarn, table), target, true);
            String output = plan.get(helper).text();
            assertTrue(output.contains("import net.minecraft.network.chat.Component;"));
            assertTrue(output.contains("Component message;"));
            for (String text : List.of(output, "\n" + output)) {
                var files = Map.of(component, declaration, helper, text);
                if (spelling.equals("demo.Component")) {
                    NamespacePass.verify(files, target, plan);
                } else {
                    var error = assertThrows(NamespacePass.Problem.class, () -> NamespacePass.verify(files, target, plan));
                    assertEquals(helper, error.path);
                    assertTrue(error.getMessage().contains("type binding"), error.getMessage());
                }
            }
        }
    }

    @Test void provenRelocationStillRejectsSwappedUnrelocatedBindingsAndOverloadCapture() throws Exception {
        String expression = "new Base().read(pick(x))";
        String code = """
                package demo;
                import net.minecraft.test.Base;
                class Child {
                    int left, right;
                    int pick(int x) { return 1; }
                    int pick(long x) { return 2; }
                    int factory(int x) { return %s; }
                    int fields() { return left + right; }
                }
                """.formatted(expression);
        var target = List.of(mojang, table);
        var plan = NamespacePass.plan(Map.of(PATH, code), List.of(yarn, table), target, true).get(PATH);
        String mapped = "new Parent().count(pick(x))";
        String method = "int factory(int x) { return " + mapped + "; }";
        String output = plan.text().replace(method, "");
        output = output.substring(0, output.lastIndexOf('}')) + method + "\n}";
        int start = code.indexOf(expression);
        int destination = output.indexOf(mapped);
        assertTrue(start >= 0 && destination > output.indexOf("left + right"));
        var move = new NamespacePass.Relocation(start, start + expression.length(), destination);
        var moved = Map.of(PATH, plan.withRelocations(List.of(move)));
        var files = Map.of(PATH, output);
        assertThrows(NamespacePass.Problem.class, () -> NamespacePass.verify(files, target, Map.of(PATH, plan)));
        NamespacePass.verify(files, target, moved);
        var swapped = Map.of(PATH, output.replace("left + right", "right + left"));
        var error = assertThrows(NamespacePass.Problem.class, () -> NamespacePass.verify(swapped, target, moved));
        assertTrue(error.getMessage().contains("member binding"), error.getMessage());
        // Same expression at the same offset, but a different overload under target attribution.
        var captured = Map.of(PATH, output.replace("factory(int x) {", "factory(long x){"));
        var rebound = assertThrows(NamespacePass.Problem.class, () -> NamespacePass.verify(captured, target, moved));
        assertTrue(rebound.getMessage().contains("Relocated member binding"), rebound.getMessage());
    }

    @Test void nestedTypeCannotCaptureConstructorArgumentOrReferenceTarget() throws Exception {
        String code = """
                package demo;
                import net.minecraft.test.Base;
                class Child {
                    static class Parent {}
                    int pick(Object x) { return 1; }
                    int pick(Parent x) { return 2; }
                    %s
                }
                """;
        for (String body : List.of("int result() { return pick(new Base()); }",
                "java.util.function.ToIntFunction<Base> f = this::pick;",
                "Base value;")) {
            var plan = NamespacePass.plan(Map.of(PATH, code.formatted(body)),
                    List.of(yarn, table), List.of(mojang, table), true);
            var mapped = plan.get(PATH).text();
            for (String target : List.of(mapped, "\n" + mapped)) {
                var error = assertThrows(NamespacePass.Problem.class, () ->
                        NamespacePass.verify(Map.of(PATH, target), List.of(mojang, table), plan));
                assertEquals(PATH, error.path);
                assertTrue(error.getMessage().contains("type binding"), error.getMessage());
            }
            String qualified = code.formatted(body.replace("Base", "net.minecraft.test.Base"));
            var safe = NamespacePass.plan(Map.of(PATH, qualified), List.of(yarn, table), List.of(mojang, table), true);
            var output = safe.get(PATH).text();
            assertTrue(output.contains(body.replace("Base", "net.minecraft.other.Parent")));
            NamespacePass.verify(Map.of(PATH, output), List.of(mojang, table), safe);
            NamespacePass.verify(Map.of(PATH, "\n" + output), List.of(mojang, table), safe);
        }
    }

    private void checkIncomingOverload(String captured, String safe) throws Exception {
        for (boolean forward : List.of(true, false)) {
            String base = forward ? "net.minecraft.test.Base" : "net.minecraft.other.Parent";
            String name = forward ? "count" : "read";
            String code = "package demo; class Child extends " + base + " { int " + name +
                    "(long value) { return 99; } int result() { %s } }";
            var error = assertThrows(NamespacePass.Problem.class, () ->
                    convert(code.formatted(captured.formatted(name)), forward));
            assertEquals(PATH, error.path);
            assertTrue(error.getMessage().contains("binding"));
            assertTrue(convert(code.formatted(safe.formatted(name)), forward).contains(safe.formatted(name)));
        }
    }

    @Test void renamedOverrideCannotAcquireAnUnrelatedProjectInterface() {
        String code = "package demo; interface Other { default int count(int x) { return 2; } } " +
                "class Child extends net.minecraft.test.Base implements Other { " +
                "public int read(int x) { return 1; } }";
        var error = assertThrows(NamespacePass.Problem.class, () -> convert(code, true));
        assertTrue(error.getMessage().contains("override"));
    }

    @Test void duplicateSpansAreIdempotentAndRealOverlapIsRejected() throws Exception {
        String input = "package demo; import net.minecraft.test.Base; class Child { Base first, second; Base third; }";
        String mapped = convert(input, true);
        assertTrue(mapped.contains("Parent first, second; Parent third;"));
        assertTrue(convert(mapped, false).contains("net.minecraft.test.Base first, second; net.minecraft.test.Base third;"));
        var first = new NamespacePass.Edit(1, 4, "longer");
        var last = new NamespacePass.Edit(5, 8, "x");
        assertEquals(List.of(first, last), NamespacePass.ordered(List.of(last, first, first)));
        for (var other : List.of(new NamespacePass.Edit(1, 4, "conflict"),
                new NamespacePass.Edit(3, 6, "partial"), new NamespacePass.Edit(1, 3, "nested")))
            assertThrows(IllegalArgumentException.class, () -> NamespacePass.ordered(List.of(other, first)));
    }

    @Test void implicitManifestDependenciesCannotEnterEitherCompiler() throws Exception {
        var jar = temp.resolve("implicit.jar");
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Class-Path", "unlocked.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest)) { out.finish(); }
        var input = Map.of(PATH, CHILD);
        for (boolean source : List.of(false, true)) {
            var error = assertThrows(IllegalArgumentException.class, () -> NamespacePass.plan(input,
                    source ? List.of(yarn, table, jar) : List.of(yarn, table),
                    source ? List.of(mojang, table) : List.of(mojang, table, jar), true));
            assertTrue(error.getMessage().contains("Class-Path"));
        }
        assertThrows(IllegalArgumentException.class, () -> NamespacePass.verify(input, List.of(yarn, jar), Map.of()));
    }

    @Test void diagnosticAndMixinUseTheAttributedSourceIdentity() throws Exception {
        var inputs = new LinkedHashMap<String, String>();
        inputs.put(PATH, "package demo;\nclass Child { Missing x; }");
        inputs.put("src/main/java/demo/Z.java", "package demo; class Z {}");
        var error = assertThrows(NamespacePass.Problem.class, () ->
                NamespacePass.plan(inputs, List.of(yarn, table), List.of(mojang, table), true));
        assertEquals(PATH, error.path);
        assertEquals(2, error.line);
        var plan = NamespacePass.plan(Map.of(PATH, MIXIN.replace("class Child", "class Different")),
                List.of(yarn, table), List.of(mojang, table), true);
        assertEquals("demo.Different", plan.get(PATH).mixinClass());
    }

    @Test void rejectDuplicateConfigurationAndUnownedPlugins() throws Exception {
        String config = "{\"required\":true,\"compatibilityLevel\":\"JAVA_17\",\"package\":\"demo\",\"mixins\":[\"Child\"]}";
        assertEquals(Set.of(PATH), MixinConfig.sources(config));
        for (var key : List.of("plugin", "package", "refmap", "client"))
            assertThrows(IllegalArgumentException.class, () -> MixinConfig.sources("{\"" + key + "\":\"x\"," + config.substring(1)));
    }

    @Test void missingParentSpanPreservesSelectorAndStillMapsItsQualifier() throws Exception {
        String code = """
                package demo;
                class Child {
                    int value = net.minecraft.test.Base.FLAG;
                    java.util.function.ToIntBiFunction<net.minecraft.test.Base, String> fn =
                            net.minecraft.test.Base::read;
                }
                """;
        for (boolean missingStart : List.of(true, false)) {
            var plan = NamespacePass.plan(Map.of(PATH, code), List.of(yarn, table), List.of(mojang, table),
                    true, trees -> new SourcePositions() {
                        private boolean parent(Tree node) {
                            return node instanceof MemberSelectTree s && s.getIdentifier().contentEquals("FLAG")
                                    || node instanceof MemberReferenceTree;
                        }
                        @Override public long getStartPosition(CompilationUnitTree unit, Tree node) {
                            return missingStart && parent(node) ? -1 : trees.getSourcePositions().getStartPosition(unit, node);
                        }
                        @Override public long getEndPosition(CompilationUnitTree unit, Tree node) {
                            return !missingStart && parent(node) ? -1 : trees.getSourcePositions().getEndPosition(unit, node);
                        }
                    });
            assertEquals(code.replace("net.minecraft.test.Base", "net.minecraft.other.Parent"), plan.get(PATH).text());
        }
    }

    @Test void inferredLambdaParameterizedMinecraftTypeDoesNotCrash() throws Exception {
        String code = """
                package demo;
                import java.util.List;
                import java.util.function.ToIntFunction;
                import net.minecraft.test.Base;
                class Child {
                    static void accept(ToIntFunction<List<Base>> fn) {}
                    static void wire() {
                        accept(ctx -> ctx.get(0).read(1));
                    }
                }
                """;
        String mapped = convert(code, true);
        assertTrue(mapped.contains("ctx -> ctx.get(0).count(1)"), mapped);
        String back = convert(mapped, false);
        assertTrue(back.contains("ctx -> ctx.get(0).read(1)"), back);
    }
}
