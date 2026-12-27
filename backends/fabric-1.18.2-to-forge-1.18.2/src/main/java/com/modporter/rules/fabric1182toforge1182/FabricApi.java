package com.modporter.rules.fabric1182toforge1182;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.Statement;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.modporter.rules.fabric1182toforge1182.Entrypoints.line;
import static com.modporter.rules.fabric1182toforge1182.Entrypoints.require;
import static com.modporter.rules.fabric1182toforge1182.SourceEdits.raw;

/** 1.18.2 only. No post-1.18 RegisterEvent, creative-tab event or key mapping event. */
final class FabricApi {
    static final String API = "net.fabricmc.fabric.api.";
    private static final String FORGE = "net.minecraftforge.";
    private static final String GAME_BUS = FORGE + "common.MinecraftForge.EVENT_BUS";
    private static final String MOD_BUS = FORGE + "fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus()";
    private static final String ITEM = "net.minecraft.world.item.Item";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String ITEMS = "net.minecraft.world.item.Items";
    private static final String TAB = "net.minecraft.world.item.CreativeModeTab";
    private static final String KEY = "net.minecraft.client.KeyMapping";
    private static final String GROUP = API + "client.itemgroup.FabricItemGroupBuilder";
    private static final Set<String> OFFICIAL = Set.of(
            ITEM, KEY, STACK, TAB, ITEMS, Networking.LOCATION, Networking.BUFFER, Networking.PLAYER,
            "net.minecraft.core.Registry", "net.minecraft.server.MinecraftServer", "net.minecraft.client.Minecraft",
            "net.minecraft.network.chat.Component", "net.minecraft.network.chat.TextComponent",
            "net.minecraft.world.item.TooltipFlag");
    private static final Set<String> YARN = Set.of("net.minecraft.util.registry.Registry", "net.minecraft.util.Identifier",
            "net.minecraft.item.Item", "net.minecraft.item.ItemGroup", "net.minecraft.item.ItemStack",
            "net.minecraft.item.Items", "net.minecraft.client.option.KeyBinding", "net.minecraft.text.LiteralText");
    private static final Set<String> FABRIC = Set.of(
            API + "event.lifecycle.v1.ServerLifecycleEvents", API + "event.lifecycle.v1.ServerTickEvents",
            API + "client.event.lifecycle.v1.ClientTickEvents", API + "client.item.v1.ItemTooltipCallback",
            API + "client.keybinding.v1.KeyBindingHelper", GROUP, API + "networking.v1.ServerPlayNetworking",
            API + "client.networking.v1.ClientPlayNetworking", API + "networking.v1.PacketByteBufs");

    private final ClassOrInterfaceDeclaration clazz;
    private final Map<String, String> imports;
    private final SourceEdits edits;
    private final boolean client;
    private final boolean yarn;
    private final String id;
    private final Set<String> registeredItems = new HashSet<>();
    private final Set<String> groupNames = new HashSet<>();
    private final Set<String> groupPaths = new HashSet<>();
    private final Set<String> keys = new HashSet<>();

    FabricApi(ClassOrInterfaceDeclaration clazz, Map<String, String> imports, SourceEdits edits,
              boolean client, boolean yarn, boolean api, String id) {
        this.clazz = clazz;
        this.imports = imports;
        this.edits = edits;
        this.client = client;
        this.yarn = yarn;
        this.id = id;
        for (String owner : imports.values()) {
            if (owner.startsWith("net.fabricmc.")) {
                require(owner.equals("net.fabricmc.api." + (client ? "ClientModInitializer" : "ModInitializer")) ||
                        (api && FABRIC.contains(owner)), clazz, "scope", "Unsupported Fabric owner " + owner);
            } else if (owner.startsWith("net.minecraft.")) {
                require((yarn ? YARN : OFFICIAL).contains(owner) && (client || !owner.startsWith("net.minecraft.client.")),
                        clazz, "scope", "Unsupported mapping or side for " + owner);
            } else {
                require(owner.startsWith("java."), clazz, "scope", "Unproven entrypoint dependency " + owner);
            }
        }
    }

    void transform(MethodDeclaration init) {
        groups();
        for (var statement : init.getBody().orElseThrow().getStatements()) {
            require(statement.isExpressionStmt() && statement.asExpressionStmt().getExpression().isMethodCallExpr(),
                    statement, "scope", "Initializer requires direct registrations");
            var call = statement.asExpressionStmt().getExpression().asMethodCallExpr();
            require(call.getTypeArguments().isEmpty(), call, "scope", "Explicit generic registration");
            String scope = receiver(call);
            if (scope.equals("Registry")) registry(statement, call);
            else if (scope.equals("KeyBindingHelper")) keybind(statement, call);
            else if (call.getNameAsString().equals("register") && call.getScope().isPresent())
                callback(statement, call, call.getScope().orElseThrow());
            else throw new Entrypoints.Refusal("scope", line(call), "Unsupported initializer operation");
        }
        new Networking(imports, edits, client, yarn).transform(clazz);
    }

    static String receiver(MethodCallExpr call) {
        return call.getScope().filter(Expression::isNameExpr).map(e -> e.asNameExpr().getNameAsString()).orElse("");
    }

    private void owner(Node at, String expected, String rule) {
        String name = expected.substring(expected.lastIndexOf('.') + 1);
        require(expected.equals(imports.get(name)), at, rule, "Expected explicit import " + expected);
    }

    private static LambdaExpr lambda(Expression expression, int arity, String rule) {
        require(expression.isLambdaExpr(), expression, rule, "Expected an inline lambda");
        var fn = expression.asLambdaExpr();
        require(fn.getParameters().size() == arity && fn.getParameters().stream().allMatch(p ->
                        p.getType().isUnknownType() && p.getAnnotations().isEmpty() && p.getModifiers().isEmpty()) &&
                        fn.getParameters().stream().map(p -> p.getNameAsString()).distinct().count() == arity &&
                        fn.getBody().findAll(LambdaExpr.class).isEmpty() && fn.getBody().findAll(MethodReferenceExpr.class).isEmpty(),
                fn, rule, "Unproven callback signature or nested callback");
        return fn;
    }

    private void callback(Statement statement, MethodCallExpr call, Expression event) {
        require(event.isFieldAccessExpr() && event.asFieldAccessExpr().getScope().isNameExpr(),
                event, "scope", "Expected an imported event owner");
        String type = event.asFieldAccessExpr().getScope().asNameExpr().getNameAsString();
        String field = event.asFieldAccessExpr().getNameAsString();
        String target;
        String rule;
        List<String> args;
        String guard = "";
        switch (type) {
            case "ServerLifecycleEvents" -> {
                rule = "lifecycle";
                owner(event, API + "event.lifecycle.v1.ServerLifecycleEvents", rule);
                require(!client, event, rule, "Server callback in client initializer");
                target = "event.server." + switch (field) {
                    case "SERVER_STARTING" -> "ServerStartingEvent";
                    case "SERVER_STARTED" -> "ServerStartedEvent";
                    case "SERVER_STOPPING" -> "ServerStoppingEvent";
                    case "SERVER_STOPPED" -> "ServerStoppedEvent";
                    default -> throw new Entrypoints.Refusal(rule, line(event), "Unsupported lifecycle " + field);
                };
                args = List.of("mpEvent.getServer()");
            }
            case "ServerTickEvents", "ClientTickEvents" -> {
                rule = "tick";
                owner(event, API + (client ? "client." : "") + "event.lifecycle.v1." + type, rule);
                String side = client ? "CLIENT" : "SERVER";
                require(type.equals(client ? "ClientTickEvents" : "ServerTickEvents") &&
                        Set.of("START_" + side + "_TICK", "END_" + side + "_TICK").contains(field),
                        event, rule, "Unsupported tick side or phase");
                target = "event.TickEvent." + (client ? "Client" : "Server") + "TickEvent";
                // Forge 40 ServerTickEvent has no getServer().
                args = List.of(client ? "net.minecraft.client.Minecraft.getInstance()" :
                        FORGE + "server.ServerLifecycleHooks.getCurrentServer()");
                guard = "if (mpEvent.phase != " + FORGE + "event.TickEvent.Phase." +
                        field.substring(0, field.indexOf('_')) + ") return; ";
            }
            case "ItemTooltipCallback" -> {
                rule = "tooltip";
                owner(event, API + "client.item.v1.ItemTooltipCallback", rule);
                require(client && field.equals("EVENT"), event, rule, "Unproven tooltip side or phase");
                target = "event.entity.player.ItemTooltipEvent";
                args = List.of("mpEvent.getItemStack()", "mpEvent.getFlags()", "mpEvent.getToolTip()");
            }
            default -> throw new Entrypoints.Refusal("scope", line(event), "Unsupported event " + type);
        }
        require(call.getArguments().size() == 1, call, rule, "Expected one unphased listener");
        var fn = lambda(call.getArgument(0), args.size(), rule);
        StringBuilder bindings = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            String name = fn.getParameter(i).getNameAsString();
            if (yarn && i != 2) {
                require(fn.getBody().findAll(NameExpr.class).stream().noneMatch(n -> n.getNameAsString().equals(name)),
                        fn, rule, "Yarn callback parameter requires member mapping");
            }
            bindings.append("var ").append(name).append(" = ").append(args.get(i)).append("; ");
        }
        String body = fn.getBody().isExpressionStmt()
                ? raw(fn.getBody().asExpressionStmt().getExpression()) + ";" : raw(fn.getBody());
        if (yarn && rule.equals("tooltip")) body = yarnTooltip(fn);
        edits.rewrite(statement, rule, GAME_BUS + ".addListener((" + FORGE + target + " mpEvent) -> { " +
                guard + bindings + body + " });");
    }

    private String yarnTooltip(LambdaExpr fn) {
        owner(fn, "net.minecraft.text.LiteralText", "tooltip");
        Statement body = fn.getBody();
        if (body.isBlockStmt() && body.asBlockStmt().getStatements().size() == 1)
            body = body.asBlockStmt().getStatement(0);
        require(body.isExpressionStmt() && body.asExpressionStmt().getExpression().isMethodCallExpr(),
                body, "tooltip", "Expected a single tooltip line");
        var add = body.asExpressionStmt().getExpression().asMethodCallExpr();
        String lines = fn.getParameter(2).getNameAsString();
        require(add.getNameAsString().equals("add") && receiver(add).equals(lines) &&
                add.getTypeArguments().isEmpty() && add.getArguments().size() == 1, add, "tooltip", "Unproven tooltip list");
        var text = creation(add.getArgument(0), "LiteralText", 1, "tooltip");
        require(text.getArgument(0).isStringLiteralExpr(), text, "tooltip", "Expected LiteralText with one literal");
        return lines + ".add(new net.minecraft.network.chat.TextComponent(" + raw(text.getArgument(0)) + "));";
    }

    private static ObjectCreationExpr creation(Expression expr, String type, int arity, String rule) {
        require(expr.isObjectCreationExpr(), expr, rule, "Expected new " + type);
        var created = expr.asObjectCreationExpr();
        require(created.getScope().isEmpty() && created.getType().asString().equals(type) &&
                created.getType().getAnnotations().isEmpty() && created.getTypeArguments().isEmpty() &&
                created.getArguments().size() == arity, expr, rule, "Unsupported " + type + " constructor");
        return created;
    }

    private String path(Expression expr, String rule) {
        owner(expr, yarn ? "net.minecraft.util.Identifier" : Networking.LOCATION, rule);
        var key = creation(expr, yarn ? "Identifier" : "ResourceLocation", 2, rule);
        require(key.getArgument(0).isStringLiteralExpr() && key.getArgument(0).asStringLiteralExpr().getValue().equals(id) &&
                key.getArgument(1).isStringLiteralExpr(), expr, rule, "Expected a literal key in the declared namespace");
        String path = key.getArgument(1).asStringLiteralExpr().getValue();
        require(path.matches("[a-z0-9_-]+(?:/[a-z0-9_-]+)*"), key, rule, "Unverified resource path");
        return path;
    }

    private void registry(Statement statement, MethodCallExpr call) {
        String rule = "registry";
        owner(call, yarn ? "net.minecraft.util.registry.Registry" : "net.minecraft.core.Registry", rule);
        owner(call, yarn ? "net.minecraft.item.Item" : ITEM, rule);
        require(!client && call.getNameAsString().equals("register") && call.getArguments().size() == 3 &&
                call.getArgument(0).isFieldAccessExpr(), call, rule, "Expected common item registration");
        var registry = call.getArgument(0).asFieldAccessExpr();
        require(registry.getScope().isNameExpr() && registry.getScope().asNameExpr().getNameAsString().equals("Registry") &&
                registry.getNameAsString().equals("ITEM"), registry, rule, "Expected Registry.ITEM");
        String path = path(call.getArgument(1), rule);
        require(registeredItems.add(path), call, rule, "Duplicate item key");
        var item = creation(call.getArgument(2), "Item", 1, rule);
        Expression props = item.getArgument(0);
        String tab = "";
        if (props.isMethodCallExpr()) {
            var builder = props.asMethodCallExpr();
            require(builder.getNameAsString().equals(yarn ? "group" : "tab") && builder.getScope().isPresent() &&
                    builder.getArguments().size() == 1 && builder.getTypeArguments().isEmpty(), builder, "item-group",
                    "Expected one creative tab assignment");
            var group = builder.getArgument(0);
            require(group.isNameExpr() && groupNames.contains(group.asNameExpr().getNameAsString()), group,
                    "item-group", "Expected a proven static item-group field");
            tab = ".tab(" + raw(group) + ")";
            props = builder.getScope().orElseThrow();
        }
        creation(props, yarn ? "Item.Settings" : "Item.Properties", 0, rule);
        // The receiver is the proven static Registry.ITEM. Evaluate the key and
        // item once in source order before installing the typed mod-bus listener.
        String listener = "{ final var mpKey = new " + Networking.LOCATION + "(\"" + id + "\", \"" + path +
                "\"); final var mpItem = new " + ITEM + "(new " + ITEM + ".Properties()" + tab + "); " +
                MOD_BUS + ".addGenericListener(" + ITEM + ".class, (" + FORGE + "event.RegistryEvent.Register<" +
                ITEM + "> mpEvent) -> { mpEvent.getRegistry().register(mpItem.setRegistryName(mpKey)); }); }";
        edits.rewrite(statement, rule, listener);
    }

    private void groups() {
        String rule = "item-group";
        for (var field : clazz.getFields()) {
            for (var v : field.getVariables()) {
                var expr = v.getInitializer().orElse(null);
                if (!(expr instanceof MethodCallExpr factory) || !receiver(factory).equals("FabricItemGroupBuilder")) continue;
                owner(factory, GROUP, rule);
                owner(factory, yarn ? "net.minecraft.item.ItemGroup" : TAB, rule);
                owner(factory, yarn ? "net.minecraft.item.ItemStack" : STACK, rule);
                owner(factory, yarn ? "net.minecraft.item.Items" : ITEMS, rule);
                String name = v.getNameAsString();
                require(!client && field.isStatic() && field.isFinal() && field.getVariables().size() == 1 &&
                        clazz.getFields().stream().flatMap(f -> f.getVariables().stream())
                                .filter(other -> other.getNameAsString().equals(name)).count() == 1 &&
                        v.getType().asString().equals(yarn ? "ItemGroup" : "CreativeModeTab") &&
                        v.getType().getAnnotations().isEmpty() && factory.getNameAsString().equals("build") &&
                        factory.getTypeArguments().isEmpty() && factory.getArguments().size() == 2,
                        factory, rule, "Expected one static final item-group definition");
                String path = path(factory.getArgument(0), rule);
                require(!path.contains("/") && groupPaths.add(path) && groupNames.add(name), factory, rule, "Ambiguous group key");
                var icon = lambda(factory.getArgument(1), 0, rule);
                require(icon.getBody().isExpressionStmt(), icon, rule, "Expected a lazy vanilla icon");
                var stack = creation(icon.getBody().asExpressionStmt().getExpression(), "ItemStack", 1, rule);
                require(stack.getArgument(0).isFieldAccessExpr(), stack, rule, "Expected a vanilla item constant");
                var item = stack.getArgument(0).asFieldAccessExpr();
                require(item.getScope().isNameExpr() && item.getScope().asNameExpr().getNameAsString().equals("Items") &&
                        Set.of("STICK", "DIAMOND", "IRON_INGOT", "GOLD_INGOT", "EMERALD").contains(item.getNameAsString()),
                        stack, rule, "Unverified icon owner or item");
                if (yarn) edits.rewrite(v.getType(), rule, TAB);
                edits.rewrite(factory, rule, "new " + TAB + "(\"" + id + "." + path + "\") { " +
                        "@Override public " + STACK + " makeIcon() { return new " + STACK + "(" + ITEMS +
                        "." + item.getNameAsString() + "); } }");
            }
        }
    }

    private void keybind(Statement statement, MethodCallExpr call) {
        String rule = "keybind";
        owner(call, API + "client.keybinding.v1.KeyBindingHelper", rule);
        owner(call, yarn ? "net.minecraft.client.option.KeyBinding" : KEY, rule);
        require(client && call.getNameAsString().equals("registerKeyBinding") && call.getArguments().size() == 1,
                call, rule, "Expected an unconsumed client key binding");
        var key = creation(call.getArgument(0), yarn ? "KeyBinding" : "KeyMapping", 3, rule);
        require(key.getArgument(0).isStringLiteralExpr() && key.getArgument(1).isIntegerLiteralExpr() &&
                key.getArgument(2).isStringLiteralExpr() &&
                keys.add(key.getArgument(0).asStringLiteralExpr().getValue()), key, rule, "Duplicate or dynamic key mapping");
        edits.rewrite(statement, rule, FORGE + "client.ClientRegistry.registerKeyBinding(new " + KEY + "(" +
                raw(key.getArgument(0)) + ", " + raw(key.getArgument(1)) + ", " + raw(key.getArgument(2)) + "));");
    }
}
