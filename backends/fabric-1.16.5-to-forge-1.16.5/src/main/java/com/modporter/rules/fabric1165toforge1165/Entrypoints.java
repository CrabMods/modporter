package com.modporter.rules.fabric1165toforge1165;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A fresh parser and binding table per compilation unit. No ambient symbol solver or classpath. */
final class Entrypoints {
    record Edit(String rule, int line, String before, String after) {}
    record Result(String text, List<Edit> edits) {}

    static final class Refusal extends IllegalArgumentException {
        final String rule;
        final int line;

        Refusal(String rule, int line, String reason) {
            super(reason);
            this.rule = rule;
            this.line = line;
        }
    }

    static int line(Node node) {
        return node.getBegin().map(p -> p.line).orElse(1);
    }

    static void require(boolean proof, Node node, String rule, String reason) {
        if (!proof) throw new Refusal(rule, line(node), reason);
    }

    private static JavaParser parser() {
        return new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8));
    }

    static String forgeEntry(String main, String bridgeName, String id) {
        int split = main.lastIndexOf('.');
        String source = "package " + main.substring(0, split) + ";\n\n" +
                "@net.minecraftforge.fml.common.Mod(\"" + id + "\")\n" +
                "public final class " + bridgeName + " {\n" +
                "    public " + bridgeName + "() {\n" +
                "        new " + main.substring(split + 1) + "().onInitialize();\n" +
                "    }\n}\n";
        parse(parser(), source);
        return source;
    }

    static Result convert(String source, String path, String entry, String clientEntry, String id,
                          boolean api, String bridgeClass) {
        var parser = parser();
        if (source.contains("\\u")) throw new Refusal("scope", 1, "Unicode escapes can change Java token boundaries");
        CompilationUnit cu = parse(parser, source);
        boolean client = entry != null && entry.equals(clientEntry);
        String rule = client ? "client" : "entrypoint";
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        // A new top-level type can capture an unqualified use in its own package.
        String bridgeName = bridgeClass.substring(bridgeClass.lastIndexOf('.') + 1);
        if (bridgeClass.equals(pkg + "." + bridgeName)) {
            require(cu.findAll(SimpleName.class).stream().noneMatch(n -> n.asString().equals(bridgeName)) &&
                    cu.findAll(Name.class).stream().noneMatch(n -> n.getIdentifier().equals(bridgeName)),
                    cu, "entrypoint", "Generated Forge entry name is already in use");
        }
        require(!pkg.equals(bridgeClass) && !pkg.startsWith(bridgeClass + "."),
                cu, "entrypoint", "Generated Forge entry collides with a package");
        require(!platformName(pkg + ".") && !pkg.startsWith("java.") &&
                cu.getPackageDeclaration().map(p -> p.getAnnotations().isEmpty()).orElse(true), cu, "scope", "Project declares a platform package");
        for (var type : cu.getTypes()) {
            require(!Set.of("net", "io", "java", "Override", "System").contains(type.getNameAsString()),
                    type, "scope", "Project type shadows an emitted package or annotation");
        }
        var imports = new HashMap<String, String>();
        for (var imp : cu.getImports()) {
            String name = imp.getNameAsString();
            String simple = name.substring(name.lastIndexOf('.') + 1);
            if (entry == null && !platformName(name + ".")) continue;
            require(!imp.isAsterisk() && !imp.isStatic() && imports.put(simple, name) == null,
                    imp, "scope", "Wildcard, static or competing import " + name);
            require(!name.startsWith("org.spongepowered.") && !name.startsWith("com.llamalad7.mixinextras.") &&
                    !name.startsWith("net.minecraftforge.") && !name.startsWith("net.neoforged."),
                    imp, "scope", "Mixin or mixed-loader import " + name);
        }
        // A qualified use must never slip past an import-based rule. Inspect tokens in the
        // syntax tree, excluding literal text and comments.
        for (var type : cu.getTypes()) {
            for (var n : type.findAll(SimpleName.class)) {
                String s = n.asString();
                require(!s.matches("(class|field|method)_\\d+"), n, "scope", "Intermediary name " + s);
            }
            for (var ref : type.findAll(FieldAccessExpr.class)) {
                // Test the package prefix on the AST. A comment between the
                // identifiers must not hide a qualified platform expression.
                if (ref.getScope().isNameExpr()) {
                    String prefix = ref.getScope().asNameExpr().getNameAsString() + "." + ref.getNameAsString();
                    require(!platformName(prefix + ".") && !prefix.equals("com.llamalad7"),
                            ref, "scope", "Qualified platform expression");
                }
            }
            for (var ref : type.findAll(ClassOrInterfaceType.class))
                require(!platformName(ref.getNameWithScope()), ref, "scope", "Qualified platform type");
            for (var annotation : type.findAll(AnnotationExpr.class)) {
                String name = annotation.getNameAsString();
                require(!platformName(name) && !name.equals("Mixin") && !name.endsWith(".Mixin"),
                        annotation, "scope", "Unsupported annotation " + name);
            }
        }
        if (entry == null) {
            for (var imp : cu.getImports()) {
                require(!platformName(imp.getNameAsString() + "."),
                        imp, "scope", "Platform code outside a declared entrypoint");
            }
            return new Result(source, List.of());
        }

        require(cu.getTypes().size() == 1 && cu.getType(0).isClassOrInterfaceDeclaration() &&
                cu.findAll(TypeDeclaration.class).size() == 1 && cu.findAll(TypeParameter.class).isEmpty() &&
                cu.findAll(ObjectCreationExpr.class).stream().noneMatch(x -> x.getAnonymousClassBody().isPresent()) &&
                cu.findAll(TextBlockLiteralExpr.class).isEmpty(), cu, "scope", "Nested, generic or ambiguous entrypoint");
        var clazz = cu.getType(0).asClassOrInterfaceDeclaration();
        String simple = clazz.getNameAsString();
        String initializer = client ? "ClientModInitializer" : "ModInitializer";
        String methodName = client ? "onInitializeClient" : "onInitialize";
        require(entry.equals(pkg + "." + simple) && path.equals("src/main/java/" + entry.replace('.', '/') + ".java") &&
                clazz.isPublic() && !clazz.isInterface() && !clazz.isAbstract() && clazz.getAnnotations().isEmpty() &&
                clazz.getConstructors().isEmpty() && clazz.getExtendedTypes().isEmpty() &&
                clazz.getMembers().stream().allMatch(m -> m.isFieldDeclaration() || m.isMethodDeclaration()) &&
                clazz.getImplementedTypes().size() == 1 && clazz.getImplementedTypes().get(0).asString().equals(initializer) &&
                ("net.fabricmc.api." + initializer).equals(imports.get(initializer)),
                clazz, rule, "Unproven " + entry + " class or " + initializer + " owner");
        var methods = clazz.getMethodsByName(methodName);
        require(methods.size() == 1, clazz, rule, "Expected one " + methodName);
        var init = methods.get(0);
        require(init.isPublic() && !init.isStatic() && init.getType().isVoidType() && init.getParameters().isEmpty() &&
                init.getBody().isPresent() && init.getThrownExceptions().isEmpty() && init.getReceiverParameter().isEmpty() &&
                init.getAnnotations().size() <= 1 &&
                init.getAnnotations().stream().allMatch(a -> a.isMarkerAnnotationExpr() && a.getNameAsString().equals("Override")),
                init, rule, "Unsupported initializer signature");
        guardBindings(clazz, imports);
        for (var statement : init.getBody().orElseThrow().getStatements()) {
            for (var token : statement.getTokenRange().orElseThrow())
                require(!token.getCategory().isComment(), statement, "scope", "Comment inside a rewritten registration");
        }
        var originalComments = comments(cu);
        var edits = new ArrayList<Edit>();
        // Distinguish original nodes from generated MCP names even when both are
        // spelled Item, ItemGroup or ServerPlayerEntity. Node.equals is structural.
        var original = new IdentityHashMap<SimpleName, Boolean>();
        for (var n : clazz.findAll(SimpleName.class)) original.put(n, true);
        var apiPass = new FabricApi(parser, clazz, imports, edits, client, api, id);
        apiPass.transform(init);

        clazz.getImplementedTypes().clear();
        init.getAnnotations().clear();
        if (client) {
            String mod = "net.minecraftforge.fml.common.Mod";
            String marker = "@" + mod + ".EventBusSubscriber(modid = \"" + id +
                    "\", value = net.minecraftforge.api.distmarker.Dist.CLIENT, bus = " + mod + ".EventBusSubscriber.Bus.MOD)";
            clazz.getAnnotations().add(parser.parseAnnotation(marker).getResult().orElseThrow());
            String bridge = "@net.minecraftforge.eventbus.api.SubscribeEvent public static void mpClientSetup(" +
                    "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent mpEvent) {" +
                    "mpEvent.enqueueWork(() -> new " + simple + "().onInitializeClient()); }";
            clazz.getMembers().add(parser.parseBodyDeclaration(bridge).getResult().orElseThrow());
            edits.add(new Edit(rule, line(clazz), initializer, marker));
        } else {
            // Only Forge's own entry object initializes the mod. Ordinary construction stays inert.
            edits.add(new Edit(rule, line(clazz), initializer, "onInitialize invoked by " + bridgeName));
        }
        Set<String> retired = new HashSet<>();
        for (var imp : new ArrayList<>(cu.getImports())) {
            String name = imp.getNameAsString();
            if (name.startsWith("net.fabricmc.") || name.startsWith("net.minecraft.")) {
                retired.add(name.substring(name.lastIndexOf('.') + 1));
                imp.remove();
            }
        }
        // Unhandled callbacks, side channels, method references or fields block the entire project.
        for (var use : clazz.findAll(SimpleName.class)) {
            require(!original.containsKey(use) || !retired.contains(use.asString()),
                    use, "scope", "Unconsumed Fabric or Yarn symbol " + use);
        }
        // Annotation names are represented by Name, not SimpleName.
        for (var annotation : clazz.findAll(AnnotationExpr.class)) {
            String name = annotation.getNameAsString().split("[.]", 2)[0];
            require(!retired.contains(name), annotation, "scope", "Ambiguous annotation owner");
        }
        var output = cu.toString();
        var checked = parse(parser, output);
        require(originalComments.equals(comments(checked)), clazz, "scope",
                "Conversion would lose or duplicate a comment");
        return new Result(output, edits);
    }

    private static boolean platformName(String value) {
        return value.startsWith("net.fabricmc.") || value.startsWith("net.minecraft.") ||
                value.startsWith("net.minecraftforge.") || value.startsWith("net.neoforged.") ||
                value.startsWith("org.spongepowered.") || value.startsWith("com.llamalad7.mixinextras.");
    }

    private static List<String> comments(CompilationUnit cu) {
        return cu.getAllComments().stream().map(c -> c.getClass().getName() + ":" + c.getContent()).sorted().toList();
    }

    private static CompilationUnit parse(JavaParser parser, String source) {
        var parsed = parser.parse(source);
        if (!parsed.isSuccessful()) throw new Refusal("scope", 1, "Invalid Java 8 compilation unit");
        return parsed.getResult().orElseThrow();
    }

    private static void guardBindings(ClassOrInterfaceDeclaration clazz, Map<String, String> imports) {
        // Reject the entire unit when any source declaration can shadow an owner.
        // This includes fields declared later, catch/foreach variables and lambda parameters.
        var reserved = new HashSet<>(imports.keySet());
        var generated = Set.of("net", "io", "java", "System", "Override", "mpEvent",
                "mpClientSetup", "mpItem", "mpKey", "mpChannel", "mpData", "mpPlayer");
        for (var name : imports.keySet())
            require(!generated.contains(name), clazz, "scope", "Import shadows emitted name " + name);
        reserved.addAll(generated);
        require(!reserved.contains(clazz.getNameAsString()), clazz, "scope", "Ambiguous class binding");
        var fields = new HashSet<String>();
        for (var field : clazz.getFields())
            for (var variable : field.getVariables())
                require(fields.add(variable.getNameAsString()), variable, "scope", "Duplicate field declaration");
        for (var v : clazz.findAll(VariableDeclarator.class))
            require(!reserved.contains(v.getNameAsString()), v, "scope", "Shadowed variable " + v.getNameAsString());
        for (var p : clazz.findAll(Parameter.class))
            require(!reserved.contains(p.getNameAsString()), p, "scope", "Shadowed parameter " + p.getNameAsString());
        for (var m : clazz.getMethods()) {
            require(!reserved.contains(m.getNameAsString()), m, "scope", "Shadowed method " + m.getNameAsString());
            require(m.getParameters().stream().map(Parameter::getNameAsString).distinct().count() == m.getParameters().size(),
                    m, "scope", "Duplicate formal parameter");
        }
        for (var n : clazz.findAll(SimpleName.class))
            require(!n.asString().startsWith("mp") || !generated.contains(n.asString()), n, "scope", "Generated name collision");
    }
}
