package com.modporter.rules.fabric1201toforge1201;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A fresh parser and binding table per compilation unit. No ambient symbol solver or classpath. */
final class Entrypoints {
    record Edit(String rule, int line, String before, String after) {}
    record Result(String text, List<Edit> edits, String forgeEntry) {}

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

    static Result convert(String source, String path, String entry, String clientEntry, String id, String generated,
                          boolean yarn, boolean api) {
        var parser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
        if (source.contains("\\u")) throw new Refusal("scope", 1, "Unicode escapes can change Java token boundaries");
        CompilationUnit cu = parse(parser, source);
        boolean client = entry != null && entry.equals(clientEntry);
        String rule = client ? "client" : "entrypoint";
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        require(!platformName(pkg + "."), cu, "scope", "Project declares a platform package");
        for (var type : cu.getTypes()) {
            require(!Set.of("net", "io", "Override").contains(type.getNameAsString()),
                    type, "scope", "Project type shadows an emitted package or annotation");
        }
        require(!pkg.equals(generated) && !pkg.startsWith(generated + "."), cu, "scope",
                "Generated Forge entry collides with a package");
        for (var type : cu.getTypes()) {
            require(!(pkg + "." + type.getNameAsString()).equals(generated), type, "scope",
                    "Generated Forge entry collides with an existing type");
        }
        var imports = new HashMap<String, String>();
        for (var imp : cu.getImports()) {
            String name = imp.getNameAsString();
            String simple = name.substring(name.lastIndexOf('.') + 1);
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
            for (var ref : type.findAll(FieldAccessExpr.class))
                require(!platformName(ref.toString()), ref, "scope", "Qualified platform expression");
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
                String owner = imp.getNameAsString();
                require(!owner.startsWith("net.fabricmc.") && !owner.startsWith("net.minecraft."),
                        imp, "scope", "Platform code outside a declared entrypoint");
            }
            return new Result(source, List.of(), null);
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
                clazz.getImplementedTypes().size() == 1 && clazz.getImplementedTypes().get(0).asString().equals(initializer) &&
                ("net.fabricmc.api." + initializer).equals(imports.get(initializer)),
                clazz, rule, "Unproven " + entry + " class or " + initializer + " owner");
        var methods = clazz.getMethodsByName(methodName);
        require(methods.size() == 1, clazz, rule, "Expected one " + methodName);
        var init = methods.get(0);
        require(init.isPublic() && !init.isStatic() && init.getType().isVoidType() && init.getParameters().isEmpty() &&
                init.getBody().isPresent() && init.getThrownExceptions().isEmpty() &&
                init.getAnnotations().stream().allMatch(a -> a.isMarkerAnnotationExpr() && a.getNameAsString().equals("Override")),
                init, rule, "Unsupported initializer signature");
        guardBindings(clazz, imports);
        var originalComments = comments(cu);
        var edits = new ArrayList<Edit>();
        var apiPass = new FabricApi(parser, clazz, imports, edits, client, yarn, api, id);
        apiPass.transform(init);

        clazz.getImplementedTypes().clear();
        init.getAnnotations().clear();
        String mod = "net.minecraftforge.fml.common.Mod";
        String marker = client
                ? "@" + mod + ".EventBusSubscriber(modid = \"" + id + "\", value = net.minecraftforge.api.distmarker.Dist.CLIENT, bus = " + mod + ".EventBusSubscriber.Bus.MOD)"
                : "@" + mod + "(\"" + id + "\")";
        String forgeEntry = null;
        if (client) {
            clazz.getAnnotations().add(parser.parseAnnotation(marker).getResult().orElseThrow());
            String bridge = "@net.minecraftforge.eventbus.api.SubscribeEvent public static void mpClientSetup(" +
                    "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent mpEvent) {" +
                    "mpEvent.enqueueWork(() -> new " + simple + "().onInitializeClient()); }";
            clazz.getMembers().add(parser.parseBodyDeclaration(bridge).getResult().orElseThrow());
        } else {
            // Keep the source class's implicit no-arg constructor inert. Only Forge constructs the adapter.
            String adapter = simple + "ForgeEntry";
            String parameter = "";
            String inject = "";
            if (edits.stream().anyMatch(e -> e.rule().equals("registry") || e.rule().equals("item-group"))) {
                require(clazz.getFieldByName("mpModBus").isEmpty(), clazz, "scope", "Generated mod bus field collision");
                clazz.getMembers().add(parser.parseBodyDeclaration(
                        "net.minecraftforge.eventbus.api.IEventBus mpModBus;").getResult().orElseThrow());
                parameter = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext mpContext";
                inject = "instance.mpModBus = mpContext.getModEventBus();";
            }
            forgeEntry = parse(parser, "package " + pkg + "; " + marker + " public final class " + adapter +
                    " { public " + adapter + "(" + parameter + ") { " + simple + " instance = new " + simple +
                    "(); " + inject + " instance.onInitialize(); } }").toString();
        }
        edits.add(new Edit(rule, line(clazz), initializer, marker));
        Set<String> retired = new HashSet<>();
        for (var imp : new ArrayList<>(cu.getImports())) {
            String name = imp.getNameAsString();
            if (name.startsWith("net.fabricmc.") || (yarn && name.startsWith("net.minecraft."))) {
                retired.add(name.substring(name.lastIndexOf('.') + 1));
                imp.remove();
            }
        }
        // Unhandled callbacks, side channels, method references or fields block the entire project.
        for (var use : clazz.findAll(SimpleName.class)) {
            if (!retired.contains(use.asString())) continue;
            // These three Yarn simple names also occur in the generated, fully qualified
            // Mojang expressions. The input guard above excludes such qualified input.
            Node parent = use.getParentNode().orElseThrow();
            require(yarn && Set.of("net.minecraft.core.registries.Registries", "net.minecraft.world.item.Item",
                    "net.minecraft.world.item.Items").contains(parent.toString()),
                    use, "scope", "Unconsumed loader or Yarn symbol " + use);
        }
        var output = cu.toString();
        var checked = parse(parser, output);
        require(originalComments.equals(comments(checked)), clazz, "scope",
                "Conversion would lose or duplicate a comment");
        return new Result(output, edits, forgeEntry);
    }

    private static boolean platformName(String value) {
        return value.startsWith("net.fabricmc.") || value.startsWith("net.minecraft.") ||
                value.startsWith("net.minecraftforge.") || value.startsWith("net.neoforged.") ||
                value.startsWith("org.spongepowered.") || value.startsWith("com.llamalad7.mixinextras.");
    }

    private static List<String> comments(CompilationUnit cu) {
        return cu.getAllComments().stream().map(Comment::getContent).sorted().toList();
    }

    private static CompilationUnit parse(JavaParser parser, String source) {
        var parsed = parser.parse(source);
        if (!parsed.isSuccessful()) throw new Refusal("scope", 1, "Invalid Java 17 compilation unit");
        return parsed.getResult().orElseThrow();
    }

    private static void guardBindings(ClassOrInterfaceDeclaration clazz, Map<String, String> imports) {
        // Reject the entire unit when any source declaration can shadow an owner.
        // This includes fields declared later, catch/foreach variables and lambda parameters.
        var reserved = new HashSet<>(imports.keySet());
        reserved.addAll(Set.of("net", "io", "mpEvent", "mpClientSetup", "mpRegisterKeys"));
        require(!reserved.contains(clazz.getNameAsString()) && !imports.containsKey("net") &&
                !imports.containsKey("io") && !imports.containsKey("Override"), clazz, "scope", "Ambiguous class binding");
        for (var v : clazz.findAll(VariableDeclarator.class))
            require(!reserved.contains(v.getNameAsString()), v, "scope", "Shadowed variable " + v.getNameAsString());
        for (var p : clazz.findAll(Parameter.class))
            require(!reserved.contains(p.getNameAsString()), p, "scope", "Shadowed parameter " + p.getNameAsString());
        for (var m : clazz.getMethods())
            require(!reserved.contains(m.getNameAsString()), m, "scope", "Shadowed method " + m.getNameAsString());
        require(clazz.findAll(InstanceOfExpr.class).isEmpty(), clazz, "scope", "Pattern scopes are unsupported");
        for (var n : clazz.findAll(SimpleName.class))
            require(!n.asString().equals("mpEvent"), n, "scope", "Generated name collision");
    }
}
