package com.modporter.rules.fabric1182toforge1182;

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

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private final JavaParser parser = new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    // Project-wide uniqueness only. Imports, variables and methods never escape their unit.
    private final Set<String> declarations = new HashSet<>();
    private final String main;
    final String bridgeName;

    Entrypoints(String main) {
        this.main = main;
        this.bridgeName = main + "ForgeEntry";
    }

    // Forge constructs a loader-owned object. Constructing the user's class (including
    // through a subclass or constructor reference) must never install listeners.
    String forgeEntry(String id) {
        int dot = main.lastIndexOf('.');
        String simple = main.substring(dot + 1);
        String name = bridgeName.substring(dot + 1);
        String source = "package " + main.substring(0, dot) + ";\n\n" +
                "@net.minecraftforge.fml.common.Mod(\"" + id + "\")\n" +
                "public final class " + name + " {\n" +
                "    public " + name + "() { new " + simple + "().onInitialize(); }\n" +
                "}\n";
        parse(source);
        return source;
    }

    Result convert(String source, String path, String entry, String clientEntry, String id,
                   boolean yarn, boolean api) {
        if (source.contains("\\u")) throw new Refusal("scope", 1, "Unicode escapes can change token boundaries");
        CompilationUnit cu = parse(source);
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        require(!platformName(pkg + ".") && !pkg.startsWith("java.") && !pkg.startsWith("io.netty.") &&
                !pkg.startsWith("com.mojang.") && !pkg.startsWith("cpw.mods.") && cu.getModule().isEmpty(), cu, "scope", "Platform package or module");
        // A package (even a package-info unit without types) occupies each of its prefixes.
        require(!pkg.equals(bridgeName) && !pkg.startsWith(bridgeName + "."), cu, "entrypoint",
                "Generated Forge entry conflicts with a project package");
        for (var type : cu.getTypes()) {
            String qualified = pkg + "." + type.getNameAsString();
            require(!qualified.equalsIgnoreCase(bridgeName), type, "entrypoint", "Generated Forge entry type is occupied");
            require(!Set.of("net", "io", "java", "Override").contains(type.getNameAsString()) &&
                    declarations.add(qualified), type, "scope", "Ambiguous project type");
        }
        var imports = new HashMap<String, String>();
        for (var imp : cu.getImports()) {
            String name = imp.getNameAsString();
            String simple = name.substring(name.lastIndexOf('.') + 1);
            require(!imp.isAsterisk() && !imp.isStatic() && imports.put(simple, name) == null,
                    imp, "scope", "Wildcard, static or competing import " + name);
            require(!name.startsWith("org.spongepowered.") && !name.startsWith("com.llamalad7.") &&
                    !name.startsWith("cpw.mods.") && !name.startsWith("net.minecraftforge.") && !name.startsWith("net.neoforged."),
                    imp, "scope", "Mixin or mixed-loader import " + name);
        }
        // Inspect the root of a qualified expression, even if comments split its dots.
        for (var ref : cu.findAll(FieldAccessExpr.class)) {
            if (ref.getScope().isNameExpr()) {
                String prefix = ref.getScope().asNameExpr().getNameAsString() + "." + ref.getNameAsString() + ".";
                require(!platformName(prefix), ref, "scope", "Qualified platform expression");
            }
        }
        for (var ref : cu.findAll(ClassOrInterfaceType.class))
            require(!platformName(ref.getNameWithScope()), ref, "scope", "Qualified platform type");
        for (var annotation : cu.findAll(AnnotationExpr.class)) {
            String name = annotation.getNameAsString();
            require(!platformName(name) && !name.equals("Mixin") && !name.endsWith(".Mixin"),
                    annotation, "scope", "Unsupported annotation " + name);
        }
        for (var n : cu.findAll(SimpleName.class))
            require(!n.asString().matches("(class|field|method)_\\d+"), n, "scope", "Intermediary symbol");

        if (entry == null) {
            for (var imp : cu.getImports())
                require(!platformName(imp.getNameAsString()), imp, "scope", "Platform code outside an entrypoint");
            return new Result(source, List.of());
        }

        boolean client = entry.equals(clientEntry);
        String rule = client ? "client" : "entrypoint";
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
                clazz.getImplementedTypes().get(0).getAnnotations().isEmpty() &&
                ("net.fabricmc.api." + initializer).equals(imports.get(initializer)),
                clazz, rule, "Unproven " + entry + " class or " + initializer + " owner");
        var methods = clazz.getMethodsByName(methodName);
        require(methods.size() == 1, clazz, rule, "Expected one " + methodName);
        var init = methods.get(0);
        require(init.isPublic() && !init.isStatic() && init.getType().isVoidType() && init.getParameters().isEmpty() &&
                init.getReceiverParameter().isEmpty() && init.getBody().isPresent() && init.getThrownExceptions().isEmpty() &&
                init.getAnnotations().size() <= 1 && init.getAnnotations().stream().allMatch(a ->
                        a.isMarkerAnnotationExpr() && a.getNameAsString().equals("Override")),
                init, rule, "Unsupported initializer signature");
        guardBindings(clazz, imports);
        var edits = new SourceEdits(cu, source);
        new FabricApi(clazz, imports, edits, client, yarn, api, id).transform(init);
        for (var annotation : init.getAnnotations()) edits.rewrite(annotation, rule, "");
        String mod = "net.minecraftforge.fml.common.Mod";
        String marker = client
                ? "@" + mod + ".EventBusSubscriber(modid = \"" + id + "\", value = net.minecraftforge.api.distmarker.Dist.CLIENT, bus = " + mod + ".EventBusSubscriber.Bus.MOD)"
                : "";
        String bridge = client
                ? "@net.minecraftforge.eventbus.api.SubscribeEvent public static void mpClientSetup(" +
                  "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent mpEvent) {" +
                  " mpEvent.enqueueWork(() -> new " + simple + "().onInitializeClient()); }"
                : "";
        edits.entrypoint(clazz, clazz.getImplementedTypes().get(0), rule, marker, bridge);
        var retired = new HashSet<String>();
        for (var imp : cu.getImports()) {
            String name = imp.getNameAsString();
            if (name.startsWith("net.fabricmc.") || (yarn && name.startsWith("net.minecraft.")) ||
                    name.equals("net.minecraft.core.Registry")) {
                retired.add(name.substring(name.lastIndexOf('.') + 1));
                edits.rewrite(imp, "scope", "");
            }
        }
        String output = edits.render();
        var checked = parse(output);
        require(SourceEdits.comments(cu).equals(SourceEdits.comments(checked)), clazz, "scope",
                "Conversion would lose, change or duplicate a comment");
        // Check re-parsed code, never comments or literal contents. The generated
        // qualified Mojang names are the only permitted simple-name overlap with Yarn.
        for (var use : checked.getType(0).findAll(SimpleName.class)) {
            if (!retired.contains(use.asString())) continue;
            Node parent = use.getParentNode().orElseThrow();
            require(yarn && Set.of("net.minecraft.world.item.Item", "net.minecraft.world.item.Items",
                    "net.minecraft.world.item.ItemStack").contains(parent.toString()),
                    use, use.asString().equals("Registry") ? "registry" : "scope", "Unconsumed platform symbol " + use);
        }
        for (var annotation : checked.findAll(AnnotationExpr.class))
            require(!retired.contains(annotation.getName().getIdentifier()), annotation, "scope", "Unconsumed annotation");
        return new Result(output, edits.report);
    }

    private boolean platformName(String name) {
        return name.startsWith("net.fabricmc.") || name.startsWith("net.minecraft.") ||
                name.startsWith("net.minecraftforge.") || name.startsWith("net.neoforged.") ||
                name.startsWith("org.spongepowered.") || name.startsWith("com.llamalad7.");
    }

    private CompilationUnit parse(String source) {
        var parsed = parser.parse(source);
        if (!parsed.isSuccessful()) throw new Refusal("scope", 1, "Invalid Java 17 source");
        return parsed.getResult().orElseThrow();
    }

    private static void guardBindings(ClassOrInterfaceDeclaration clazz, Map<String, String> imports) {
        var reserved = new HashSet<>(imports.keySet());
        reserved.addAll(Set.of("net", "io", "java", "Override"));
        require(!reserved.contains(clazz.getNameAsString()) &&
                imports.keySet().stream().noneMatch(Set.of("net", "io", "java", "Override")::contains),
                clazz, "scope", "Ambiguous class binding");
        for (var v : clazz.findAll(VariableDeclarator.class))
            require(!reserved.contains(v.getNameAsString()), v, "scope", "Shadowed variable " + v.getNameAsString());
        for (var p : clazz.findAll(Parameter.class))
            require(!reserved.contains(p.getNameAsString()), p, "scope", "Shadowed parameter " + p.getNameAsString());
        for (var m : clazz.getMethods())
            require(!reserved.contains(m.getNameAsString()), m, "scope", "Shadowed method " + m.getNameAsString());
        require(clazz.findAll(InstanceOfExpr.class).isEmpty(), clazz, "scope", "Pattern scopes are unsupported");
        for (var n : clazz.findAll(SimpleName.class))
            require(!Set.of("mpEvent", "mpClientSetup", "mpPlayer", "mpChannel", "mpData", "mpKey", "mpItem")
                    .contains(n.asString()), n, "scope", "Generated name collision");
    }
}
