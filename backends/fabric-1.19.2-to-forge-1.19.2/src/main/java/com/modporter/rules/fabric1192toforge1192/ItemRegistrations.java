package com.modporter.rules.fabric1192toforge1192;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.Statement;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.modporter.rules.fabric1192toforge1192.Entrypoints.line;
import static com.modporter.rules.fabric1192toforge1192.Entrypoints.require;
import static com.modporter.rules.fabric1192toforge1192.FabricApi.simpleScope;

/** 1.19.2 still assigns tabs through item properties. There is no contents event. */
final class ItemRegistrations {
    private static final String MOD_BUS = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus()";
    private static final String ITEM = "net.minecraft.world.item.Item";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String ITEMS = "net.minecraft.world.item.Items";
    private static final String TAB = "net.minecraft.world.item.CreativeModeTab";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String GROUP = "item-group";
    private static final String REGISTRY = "registry";
    private static final Map<String, String> TABS = Map.of(
            "TOOLS", "TAB_TOOLS", "COMBAT", "TAB_COMBAT", "BUILDING_BLOCKS", "TAB_BUILDING_BLOCKS",
            "REDSTONE", "TAB_REDSTONE", "BREWING", "TAB_BREWING", "FOOD", "TAB_FOOD");

    private final JavaParser parser;
    private final FabricApi api;
    private final boolean yarn;
    private final String id;
    private final List<Entrypoints.Edit> edits;
    private final Set<String> itemPaths = new HashSet<>();
    private final Set<String> groupPaths = new HashSet<>();
    private final Set<String> groups = new HashSet<>();

    ItemRegistrations(JavaParser parser, FabricApi api, boolean yarn, String id, List<Entrypoints.Edit> edits) {
        this.parser = parser;
        this.api = api;
        this.yarn = yarn;
        this.id = id;
        this.edits = edits;
    }

    private static ObjectCreationExpr creation(Expression arg, String type, int arity, String rule) {
        require(arg.isObjectCreationExpr(), arg, rule, "Expected construction of " + type);
        var obj = arg.asObjectCreationExpr();
        require(obj.getType().asString().equals(type) && obj.getArguments().size() == arity &&
                obj.getScope().isEmpty() && obj.getTypeArguments().isEmpty() && obj.getAnonymousClassBody().isEmpty() &&
                obj.findAll(AnnotationExpr.class).isEmpty(), obj, rule, "Unproven constructor for " + type);
        return obj;
    }

    private String path(Expression arg, String rule, Set<String> seen) {
        api.owner(arg, yarn ? "net.minecraft.util.Identifier" : LOCATION, rule);
        var key = creation(arg, yarn ? "Identifier" : "ResourceLocation", 2, rule);
        require(key.getArgument(0).isStringLiteralExpr() && key.getArgument(0).asStringLiteralExpr().getValue().equals(id) &&
                key.getArgument(1).isStringLiteralExpr(), key, rule, "Expected literal key in declared namespace");
        String path = key.getArgument(1).asStringLiteralExpr().getValue();
        require(path.matches("[a-z0-9_-]+(?:/[a-z0-9_-]+)*") && seen.add(path),
                key, rule, "Invalid or duplicate key " + path);
        return path;
    }

    // The builder owns a static field. Keep its initialization point and defer icon
    // construction until makeIcon. Only a constant vanilla icon can cross the new class scope.
    void groups(ClassOrInterfaceDeclaration clazz) {
        for (var field : clazz.getFields()) {
            for (var variable : field.getVariables()) {
                var initializer = variable.getInitializer().orElse(null);
                if (!(initializer instanceof MethodCallExpr call) || !simpleScope(call).equals("FabricItemGroupBuilder")) continue;
                api.owner(call, "net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder", GROUP);
                api.owner(call, yarn ? "net.minecraft.item.ItemGroup" : TAB, GROUP);
                api.owner(call, yarn ? "net.minecraft.item.ItemStack" : STACK, GROUP);
                api.owner(call, yarn ? "net.minecraft.item.Items" : ITEMS, GROUP);
                String name = variable.getNameAsString();
                require(field.isStatic() && field.isFinal() && field.getVariables().size() == 1 &&
                        field.findAll(AnnotationExpr.class).isEmpty() && groups.add(name) &&
                        variable.getType().asString().equals(yarn ? "ItemGroup" : "CreativeModeTab") &&
                        call.getNameAsString().equals("build") && call.getTypeArguments().isEmpty() &&
                        call.getArguments().size() == 2 && call.getArgument(1).isLambdaExpr(),
                        call, GROUP, "Expected static final group with a direct build call");
                String path = path(call.getArgument(0), GROUP, groupPaths);
                var icon = call.getArgument(1).asLambdaExpr();
                require(icon.getParameters().isEmpty() && icon.getExpressionBody().isPresent(),
                        icon, GROUP, "Expected an inline icon expression");
                var stack = creation(icon.getExpressionBody().orElseThrow(), "ItemStack", 1, GROUP);
                var value = stack.getArgument(0);
                require(value.isFieldAccessExpr() && value.asFieldAccessExpr().getScope().isNameExpr() &&
                        value.asFieldAccessExpr().getScope().asNameExpr().getNameAsString().equals("Items") &&
                        Set.of("STICK", "DIAMOND", "IRON_INGOT", "GOLD_INGOT", "EMERALD")
                                .contains(value.asFieldAccessExpr().getNameAsString()),
                        value, GROUP, "Expected known vanilla icon");
                String text = "new " + TAB + "(\"" + id + "." + path + "\") { @Override public " + STACK +
                        " makeIcon() { return new " + STACK + "(" + ITEMS + "." +
                        value.asFieldAccessExpr().getNameAsString() + "); } }";
                var replacement = parser.parseExpression(text);
                require(replacement.isSuccessful(), call, GROUP, "Invalid generated tab");
                edits.add(new Entrypoints.Edit(GROUP, line(call), call.toString(), text));
                variable.setType(parser.parseType(TAB).getResult().orElseThrow());
                variable.setInitializer(replacement.getResult().orElseThrow());
            }
        }
    }

    void register(Statement statement, MethodCallExpr call) {
        api.owner(call, yarn ? "net.minecraft.util.registry.Registry" : "net.minecraft.core.Registry", REGISTRY);
        api.owner(call, yarn ? "net.minecraft.item.Item" : ITEM, REGISTRY);
        require(Entrypoints.comments(call).isEmpty(), call, "scope", "Cannot relocate comments inside an item registration");
        require(call.getNameAsString().equals("register") && call.getArguments().size() == 3 &&
                call.getArgument(0).isFieldAccessExpr(), call, REGISTRY, "Expected unconsumed item registration");
        var registry = call.getArgument(0).asFieldAccessExpr();
        require(registry.getScope().isNameExpr() && registry.getScope().asNameExpr().getNameAsString().equals("Registry") &&
                registry.getNameAsString().equals("ITEM"), registry, REGISTRY, "Expected Registry.ITEM");
        String key = path(call.getArgument(1), REGISTRY, itemPaths);
        var item = creation(call.getArgument(2), "Item", 1, REGISTRY);
        String properties = properties(item.getArgument(0));
        // Capture both constructor arguments here, in order. RegisterEvent can be
        // posted for multiple registries and must never re-evaluate either argument.
        api.replace(statement, REGISTRY, "{ final var mpItemId = new " + LOCATION + "(\"" + id + "\", \"" + key +
                "\"); final var mpItemValue = new " + ITEM + "(" + properties + "); " + MOD_BUS +
                ".addListener((net.minecraftforge.registries.RegisterEvent mpEvent) -> " +
                "mpEvent.register(net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS, mpItemId, () -> mpItemValue)); }");
    }

    private String properties(Expression expression) {
        String result = "new " + ITEM + ".Properties()";
        Expression base = expression;
        if (expression instanceof MethodCallExpr group) {
            require(group.getNameAsString().equals(yarn ? "group" : "tab") && group.getScope().isPresent() &&
                    group.getTypeArguments().isEmpty() && group.getArguments().size() == 1,
                    group, GROUP, "Unsupported item properties or group chain");
            base = group.getScope().orElseThrow();
            Expression arg = group.getArgument(0);
            String tab;
            if (arg.isNameExpr()) {
                tab = arg.asNameExpr().getNameAsString();
                // The caller is a direct statement in a parameterless initializer
                // whose only admitted statements are registrations. No local can mask this field.
                require(groups.contains(tab), arg, GROUP, "Unbound custom group");
            } else {
                api.owner(arg, yarn ? "net.minecraft.item.ItemGroup" : TAB, GROUP);
                require(arg.isFieldAccessExpr() && arg.asFieldAccessExpr().getScope().isNameExpr() &&
                        arg.asFieldAccessExpr().getScope().asNameExpr().getNameAsString().equals(yarn ? "ItemGroup" : "CreativeModeTab"),
                        arg, GROUP, "Unproven group owner");
                String name = arg.asFieldAccessExpr().getNameAsString();
                require(yarn ? TABS.containsKey(name) : TABS.containsValue(name), arg, GROUP, "Unsupported vanilla group");
                tab = TAB + "." + (yarn ? TABS.get(name) : name);
            }
            result += ".tab(" + tab + ")";
            edits.add(new Entrypoints.Edit(GROUP, line(group), group.toString(), result));
        }
        if (base.isObjectCreationExpr() && base.asObjectCreationExpr().getType().asString().equals("FabricItemSettings")) {
            api.owner(base, "net.fabricmc.fabric.api.item.v1.FabricItemSettings", REGISTRY);
            creation(base, "FabricItemSettings", 0, REGISTRY);
        } else {
            creation(base, yarn ? "Item.Settings" : "Item.Properties", 0, REGISTRY);
        }
        return result;
    }
}
