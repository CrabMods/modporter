package com.modporter.rules.fabric1165toforge1165;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.Statement;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.modporter.rules.fabric1165toforge1165.Entrypoints.line;
import static com.modporter.rules.fabric1165toforge1165.Entrypoints.require;

/** Directional Yarn 1.16.5 shapes. All edits are to a private AST. */
final class FabricApi {
    private static final String API = "net.fabricmc.fabric.api.";
    private static final String FORGE = "net.minecraftforge.";
    private static final String GAME_BUS = FORGE + "common.MinecraftForge.EVENT_BUS";
    private static final String MOD_BUS = FORGE + "fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus()";
    private static final String LOCATION = "net.minecraft.util.ResourceLocation";
    private static final String ITEM = "net.minecraft.item.Item";
    private static final String CLIENT = "net.minecraft.client.Minecraft.getInstance()";
    private static final String SERVER = "net.minecraft.server.MinecraftServer";
    private static final String BUFFER = "net.minecraft.network.PacketBuffer";
    private static final String PLAYER = "net.minecraft.entity.player.ServerPlayerEntity";
    private static final String EMPTY_BUFFER = "new " + BUFFER + "(io.netty.buffer.Unpooled.buffer())";
    private static final Set<String> BOTH = Set.of(
            "net.minecraft.util.Identifier", "net.minecraft.network.PacketByteBuf", API + "networking.v1.PacketByteBufs");
    private static final Set<String> COMMON = Set.of(
            "net.minecraft.util.registry.Registry", ITEM, ITEM + "Group", "net.minecraft.item.Items",
            ITEM + "Stack", "net.minecraft.server.network.ServerPlayerEntity",
            API + "event.lifecycle.v1.ServerLifecycleEvents", API + "event.lifecycle.v1.ServerTickEvents",
            API + "networking.v1.ServerPlayNetworking", API + "item.v1.FabricItemSettings",
            API + "client.itemgroup.FabricItemGroupBuilder");
    private static final String KEY_BINDING = "net.minecraft.client.option.KeyBinding";
    private static final String KEY_HELPER = API + "client.keybinding.v1.KeyBindingHelper";
    private static final Set<String> CLIENT_ONLY = Set.of(
            "net.minecraft.text.LiteralText",
            KEY_BINDING,
            KEY_HELPER,
            API + "client.event.lifecycle.v1.ClientTickEvents", API + "client.item.v1.ItemTooltipCallback",
            API + "client.networking.v1.ClientPlayNetworking");

    private final JavaParser parser;
    private final ClassOrInterfaceDeclaration clazz;
    private final Map<String, String> imports;
    private final List<Entrypoints.Edit> edits;
    private final boolean client;
    private final String id;
    private final Set<String> items = new HashSet<>();
    private final Set<String> groupNames = new HashSet<>();
    private final Set<String> groupLabels = new HashSet<>();

    FabricApi(JavaParser parser, ClassOrInterfaceDeclaration clazz, Map<String, String> imports,
              List<Entrypoints.Edit> edits, boolean client, boolean api, String id) {
        this.parser = parser;
        this.clazz = clazz;
        this.imports = imports;
        this.edits = edits;
        this.client = client;
        this.id = id;
        String initializer = "net.fabricmc.api." + (client ? "ClientModInitializer" : "ModInitializer");
        for (String owner : imports.values()) {
            if (owner.startsWith("net.minecraft.") && owner.endsWith(".KeyBinding") && !owner.equals(KEY_BINDING)) {
                throw new Entrypoints.Refusal("keybind", line(clazz),
                        "Expected verified Yarn 1.16.5+build.10 owner " + KEY_BINDING);
            }
            if (!client && (owner.equals(KEY_HELPER) || owner.equals(KEY_BINDING))) {
                throw new Entrypoints.Refusal("keybind", line(clazz),
                        "KeyBinding registration is only valid in a client initializer");
            }
            boolean mapped = BOTH.contains(owner) || (client ? CLIENT_ONLY : COMMON).contains(owner);
            require(owner.equals(initializer) || owner.startsWith("java.") || (mapped && (api || !owner.startsWith(API))),
                    clazz, "scope", "Unsupported mapping, Fabric API dependency or side for " + owner);
        }
    }

    void transform(MethodDeclaration init) {
        itemGroups();
        for (var statement : new ArrayList<>(init.getBody().orElseThrow().getStatements())) {
            require(statement.isExpressionStmt() && statement.asExpressionStmt().getExpression().isMethodCallExpr(),
                    statement, "scope", "Expected a direct initializer registration");
            var call = statement.asExpressionStmt().getExpression().asMethodCallExpr();
            require(call.getTypeArguments().isEmpty(), call, "scope", "Explicit generic registration");
            if (on(call, "Registry")) registry(statement, call);
            else if (on(call, "KeyBindingHelper")) keybind(statement, call);
            else {
                require(call.getNameAsString().equals("register") && call.getScope().isPresent(),
                        call, "scope", "Unsupported initializer call");
                callback(statement, call, call.getScope().orElseThrow());
            }
        }
        networking();
    }

    private void owner(Node at, String expected, String rule) {
        String name = expected.substring(expected.lastIndexOf('.') + 1);
        require(expected.equals(imports.get(name)), at, rule, "Expected explicit import " + expected);
    }

    private static boolean name(Expression expr, String value) {
        return expr.isNameExpr() && expr.asNameExpr().getNameAsString().equals(value);
    }

    private static boolean on(MethodCallExpr call, String receiver) {
        return call.getScope().filter(x -> name(x, receiver)).isPresent();
    }

    private static boolean field(Expression expr, String receiver, String member) {
        return expr.isFieldAccessExpr() && name(expr.asFieldAccessExpr().getScope(), receiver) &&
                expr.asFieldAccessExpr().getNameAsString().equals(member);
    }

    private static ObjectCreationExpr creation(Expression expr, String type, int count, String rule) {
        require(expr.isObjectCreationExpr(), expr, rule, "Expected new " + type);
        var ctor = expr.asObjectCreationExpr();
        require(ctor.getScope().isEmpty() && ctor.getTypeArguments().isEmpty() &&
                ctor.getType().asString().equals(type) && ctor.getArguments().size() == count &&
                ctor.getAnonymousClassBody().isEmpty() && ctor.findAll(AnnotationExpr.class).isEmpty(),
                ctor, rule, "Unproven constructor for " + type);
        return ctor;
    }

    private void replace(Statement statement, String rule, String text) {
        var parsed = parser.parseStatement(text);
        require(parsed.isSuccessful(), statement, rule, "Invalid generated statement");
        edits.add(new Entrypoints.Edit(rule, line(statement), statement.toString(), text));
        require(statement.replace(parsed.getResult().orElseThrow()), statement, rule, "Detached statement");
    }

    private static LambdaExpr lambda(Expression expression, int arity, String rule) {
        require(expression.isLambdaExpr(), expression, rule, "Expected inline lambda");
        var fn = expression.asLambdaExpr();
        require(fn.getParameters().size() == arity && fn.getParameters().stream().allMatch(p ->
                        p.getType().isUnknownType() && p.getAnnotations().isEmpty() && p.getModifiers().isEmpty()) &&
                        fn.getParameters().stream().map(p -> p.getNameAsString()).distinct().count() == arity &&
                        fn.getBody().findAll(LambdaExpr.class).isEmpty() &&
                        fn.getBody().findAll(MethodReferenceExpr.class).isEmpty(),
                fn, rule, "Ambiguous or nested callback");
        return fn;
    }

    private static Expression action(LambdaExpr fn, String rule) {
        Statement body = fn.getBody();
        if (body.isBlockStmt() && body.asBlockStmt().getStatements().size() == 1)
            body = body.asBlockStmt().getStatement(0);
        require(body.isExpressionStmt(), body, rule, "Expected a single expression in the callback");
        return body.asExpressionStmt().getExpression();
    }

    private void callback(Statement statement, MethodCallExpr call, Expression event) {
        require(event.isFieldAccessExpr() && event.asFieldAccessExpr().getScope().isNameExpr(),
                event, "scope", "Expected a direct event owner");
        String type = event.asFieldAccessExpr().getScope().asNameExpr().getNameAsString();
        String field = event.asFieldAccessExpr().getNameAsString();
        String target, rule, argument;
        String guard = "";
        switch (type) {
            case "ServerLifecycleEvents" -> {
                rule = "lifecycle";
                owner(event, API + "event.lifecycle.v1.ServerLifecycleEvents", rule);
                require(!client, event, rule, "Server lifecycle in a client initializer");
                target = "fml.event.server.FML" + switch (field) {
                    case "SERVER_STARTING" -> "ServerAboutToStartEvent";
                    case "SERVER_STARTED" -> "ServerStartedEvent";
                    case "SERVER_STOPPING" -> "ServerStoppingEvent";
                    case "SERVER_STOPPED" -> "ServerStoppedEvent";
                    default -> throw new Entrypoints.Refusal(rule, line(event), "Unsupported lifecycle " + field);
                };
                argument = "mpEvent.getServer()";
            }
            case "ServerTickEvents", "ClientTickEvents" -> {
                rule = "tick";
                owner(event, API + (client ? "client." : "") + "event.lifecycle.v1." + type, rule);
                String side = client ? "CLIENT" : "SERVER";
                require(type.equals(client ? "ClientTickEvents" : "ServerTickEvents") &&
                        Set.of("START_" + side + "_TICK", "END_" + side + "_TICK").contains(field),
                        event, rule, "Unsupported tick side or phase");
                target = "event.TickEvent." + (client ? "Client" : "Server") + "TickEvent";
                argument = client ? CLIENT : FORGE + "fml.server.ServerLifecycleHooks.getCurrentServer()";
                guard = "if (mpEvent.phase != " + FORGE + "event.TickEvent.Phase." +
                        field.substring(0, field.indexOf('_')) + ") return; ";
            }
            case "ItemTooltipCallback" -> {
                tooltip(statement, call, field);
                return;
            }
            default -> throw new Entrypoints.Refusal("scope", line(event), "Unsupported event " + type);
        }
        require(call.getArguments().size() == 1, call, rule, "Expected one unphased registration");
        var fn = lambda(call.getArgument(0), 1, rule);
        String param = fn.getParameter(0).getNameAsString();
        var body = action(fn, rule);
        String binding = "";
        if (body.isUnaryExpr() && body.asUnaryExpr().getExpression().isNameExpr()) {
            String counter = body.asUnaryExpr().getExpression().asNameExpr().getNameAsString();
            require(body.asUnaryExpr().getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT &&
                    !counter.equals(param) && clazz.getFields().stream().filter(f ->
                    !f.isFinal() && f.getVariables().size() == 1 && f.getVariable(0).getNameAsString().equals(counter) &&
                            f.getVariable(0).getType().asString().equals("int")).count() == 1,
                    body, rule, "Expected a declared mutable int field, not a callback parameter");
        } else {
            require(body.isMethodCallExpr(), body, rule, "Unsupported callback expression");
            var invoke = body.asMethodCallExpr();
            require(invoke.getTypeArguments().isEmpty(), invoke, rule, "Explicit callback type arguments");
            if (invoke.getScope().isEmpty()) {
                var methods = clazz.getMethodsByName(invoke.getNameAsString());
                require(invoke.getArguments().isEmpty() && methods.size() == 1 && methods.get(0).getParameters().isEmpty()
                        && methods.get(0).getBody().isPresent() && methods.get(0).getType().isVoidType()
                        && !Set.of("onInitialize", "onInitializeClient").contains(invoke.getNameAsString()),
                        invoke, rule, "Expected an unambiguous local no-argument action");
            } else {
                require(field(invoke.getScope().orElseThrow(), "System", "out") &&
                        invoke.getNameAsString().equals("println") && invoke.getArguments().size() == 1 &&
                        name(invoke.getArgument(0), param), invoke, rule, "Unproven mapped callback member");
                binding = "final " + (client ? "net.minecraft.client.Minecraft" : SERVER) +
                        " " + param + " = " + argument + "; ";
            }
        }
        replace(statement, rule, GAME_BUS + ".addListener((" + FORGE + target + " mpEvent) -> { " +
                guard + binding + body + "; });");
    }

    private void tooltip(Statement statement, MethodCallExpr call, String field) {
        String rule = "tooltip";
        owner(call, API + "client.item.v1.ItemTooltipCallback", rule);
        owner(call, "net.minecraft.text.LiteralText", rule);
        require(client && field.equals("EVENT") && call.getArguments().size() == 1, call, rule, "Invalid tooltip event");
        var fn = lambda(call.getArgument(0), 3, rule);
        var body = action(fn, rule);
        require(body.isMethodCallExpr(), body, rule, "Expected a line append");
        var add = body.asMethodCallExpr();
        require(on(add, fn.getParameter(2).getNameAsString()) && add.getNameAsString().equals("add") &&
                add.getTypeArguments().isEmpty() && add.getArguments().size() == 1, add, rule,
                "Only the third parameter of this tooltip callback owns the lines");
        var text = creation(add.getArgument(0), "LiteralText", 1, rule).getArgument(0);
        require(text.isStringLiteralExpr(), text, rule, "Expected literal tooltip text");
        replace(statement, rule, GAME_BUS + ".addListener((" + FORGE +
                "event.entity.player.ItemTooltipEvent mpEvent) -> { mpEvent.getToolTip().add(" +
                "new net.minecraft.util.text.StringTextComponent(" + text + ")); });");
    }

    private void keybind(Statement statement, MethodCallExpr call) {
        String rule = "keybind";
        owner(call, KEY_HELPER, rule);
        owner(call, KEY_BINDING, rule);
        require(client && call.getNameAsString().equals("registerKeyBinding") && call.getArguments().size() == 1,
                call, rule, "Expected a direct client KeyBindingHelper.registerKeyBinding registration");
        var ctor = creation(call.getArgument(0), "KeyBinding", 3, rule);
        var translationKey = ctor.getArgument(0);
        var keyCode = ctor.getArgument(1);
        var category = ctor.getArgument(2);
        require(translationKey.isStringLiteralExpr() && !translationKey.asStringLiteralExpr().getValue().isBlank(),
                translationKey, rule, "Expected non-blank literal keybinding translation key");
        require(keyCode.isIntegerLiteralExpr(), keyCode, rule, "Expected integer key code literal");
        int code;
        try {
            code = keyCode.asIntegerLiteralExpr().asNumber().intValue();
        } catch (NumberFormatException e) {
            throw new Entrypoints.Refusal(rule, line(keyCode), "Unsupported integer key code literal");
        }
        require(code >= 0, keyCode, rule, "Expected non-negative GLFW key code");
        require(category.isStringLiteralExpr() && !category.asStringLiteralExpr().getValue().isBlank(),
                category, rule, "Expected non-blank literal keybinding category");
        replace(statement, rule,
                FORGE + "fml.client.registry.ClientRegistry.registerKeyBinding(" +
                        "new net.minecraft.client.settings.KeyBinding(" +
                        translationKey + ", " + code + ", " + category + "));");
    }

    private String path(Expression expr, String rule) {
        owner(expr, "net.minecraft.util.Identifier", rule);
        var location = creation(expr, "Identifier", 2, rule);
        require(location.getArgument(0).isStringLiteralExpr() &&
                location.getArgument(0).asStringLiteralExpr().getValue().equals(id) &&
                location.getArgument(1).isStringLiteralExpr(), location, rule, "Expected a literal key in the mod namespace");
        String path = location.getArgument(1).asStringLiteralExpr().getValue();
        require(path.matches("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*"), location, rule, "Invalid resource path");
        return path;
    }

    private void itemGroups() {
        String rule = "item-group";
        for (var field : clazz.getFields()) {
            for (var variable : field.getVariables()) {
                var expr = variable.getInitializer().orElse(null);
                if (!(expr instanceof MethodCallExpr call) || !on(call, "FabricItemGroupBuilder")) continue;
                owner(call, API + "client.itemgroup.FabricItemGroupBuilder", rule);
                owner(call, ITEM + "Group", rule);
                owner(call, ITEM + "Stack", rule);
                owner(call, "net.minecraft.item.Items", rule);
                require(!client && field.isStatic() && field.isFinal() && field.getVariables().size() == 1 &&
                        variable.getType().asString().equals("ItemGroup") && call.getNameAsString().equals("build") &&
                        call.getTypeArguments().isEmpty() && call.getArguments().size() == 2,
                        call, rule, "Expected a static final ItemGroup built from an id and icon supplier");
                String label = id + "." + path(call.getArgument(0), rule);
                var supplier = lambda(call.getArgument(1), 0, rule);
                require(supplier.getBody().isExpressionStmt(), supplier, rule, "Expected an expression icon supplier");
                var icon = creation(action(supplier, rule), "ItemStack", 1, rule).getArgument(0);
                require(icon.isFieldAccessExpr() && name(icon.asFieldAccessExpr().getScope(), "Items") &&
                        Set.of("DIAMOND", "STICK", "IRON_INGOT", "GOLD_INGOT", "EMERALD")
                                .contains(icon.asFieldAccessExpr().getNameAsString()),
                        icon, rule, "Expected a reviewed vanilla icon");
                require(groupLabels.add(label) && groupNames.add(variable.getNameAsString()),
                        variable, rule, "Duplicate group name or label");
                String text = "new " + ITEM + "Group(\"" + label + "\") { " +
                        "@Override public " + ITEM + "Stack createIcon() { return new " + ITEM +
                        "Stack(net.minecraft.item.Items." + icon.asFieldAccessExpr().getNameAsString() + "); } }";
                edits.add(new Entrypoints.Edit(rule, line(call), call.toString(), text));
                variable.setType(parser.parseType(ITEM + "Group").getResult().orElseThrow());
                variable.setInitializer(parser.parseExpression(text).getResult().orElseThrow());
            }
        }
    }

    private void registry(Statement statement, MethodCallExpr call) {
        String rule = "registry";
        owner(call, "net.minecraft.util.registry.Registry", rule);
        owner(call, ITEM, rule);
        require(!client && call.getNameAsString().equals("register") && call.getArguments().size() == 3 &&
                field(call.getArgument(0), "Registry", "ITEM"), call, rule, "Expected an unconsumed common item registration");
        String path = path(call.getArgument(1), rule);
        require(items.add(path), call, rule, "Duplicate item key");
        Expression settings = creation(call.getArgument(2), "Item", 1, rule).getArgument(0);
        String group = "";
        if (settings.isMethodCallExpr()) {
            var select = settings.asMethodCallExpr();
            require(select.getNameAsString().equals("group") && select.getTypeArguments().isEmpty() &&
                    select.getArguments().size() == 1 && select.getScope().isPresent(), select, "item-group",
                    "Expected one explicit item group");
            var arg = select.getArgument(0);
            if (arg.isNameExpr()) {
                String value = arg.asNameExpr().getNameAsString();
                require(groupNames.contains(value), arg, "item-group", "Expected a group field on this class");
                group = ".group(" + value + ")";
            } else {
                owner(arg, ITEM + "Group", "item-group");
                require(arg.isFieldAccessExpr() && name(arg.asFieldAccessExpr().getScope(), "ItemGroup") &&
                        Set.of("MISC", "TOOLS", "COMBAT", "REDSTONE", "FOOD", "BUILDING_BLOCKS")
                                .contains(arg.asFieldAccessExpr().getNameAsString()),
                        arg, "item-group", "Unverified vanilla group");
                group = ".group(" + ITEM + "Group." + arg.asFieldAccessExpr().getNameAsString() + ")";
            }
            edits.add(new Entrypoints.Edit("item-group", line(select), select.toString(), group));
            settings = select.getScope().orElseThrow();
        }
        if (settings.isObjectCreationExpr() && settings.asObjectCreationExpr().getType().asString().equals("FabricItemSettings")) {
            owner(settings, API + "item.v1.FabricItemSettings", rule);
            creation(settings, "FabricItemSettings", 0, rule);
        } else {
            creation(settings, "Item.Settings", 0, rule);
        }
        // Evaluate the key, then the item, once at the original registration site.
        // Only publication is deferred to the Forge registry event.
        replace(statement, rule, "{ final " + LOCATION + " mpKey = new " + LOCATION + "(\"" + id + "\", \"" + path +
                "\"); final " + ITEM + " mpItem = new " + ITEM + "(new " + ITEM + ".Properties()" + group + "); " +
                MOD_BUS + ".addGenericListener(" + ITEM + ".class, (" + FORGE + "event.RegistryEvent.Register<" +
                ITEM + "> mpEvent) -> mpEvent.getRegistry().register(mpItem.setRegistryName(mpKey))); }");
    }

    private void networking() {
        String rule = "networking";
        // Collect only uniquely bound zero-argument factories in this class.
        // Argument and parameter proofs below are local to each sending method.
        var factories = new HashSet<String>();
        for (var method : clazz.getMethods()) {
            if (!method.getType().asString().equals("PacketByteBuf")) continue;
            owner(method, "net.minecraft.network.PacketByteBuf", rule);
            require(method.isStatic() && method.getParameters().isEmpty() && method.getBody().isPresent() &&
                    clazz.getMethodsByName(method.getNameAsString()).size() == 1 && method.getThrownExceptions().isEmpty(),
                    method, rule, "Ambiguous buffer factory");
            var body = method.getBody().orElseThrow();
            require(body.getStatements().size() == 1 && body.getStatement(0).isReturnStmt() &&
                    body.getStatement(0).asReturnStmt().getExpression().isPresent(), body, rule, "Expected one buffer return");
            var expr = body.getStatement(0).asReturnStmt().getExpression().orElseThrow();
            require(expr.isMethodCallExpr(), expr, rule, "Unproven buffer factory");
            emptyBuffer(expr.asMethodCallExpr());
            factories.add(method.getNameAsString());
            edits.add(new Entrypoints.Edit(rule, line(expr), expr.toString(), EMPTY_BUFFER));
            method.setType(parser.parseType(BUFFER).getResult().orElseThrow());
            body.getStatement(0).asReturnStmt().setExpression(parser.parseExpression(EMPTY_BUFFER).getResult().orElseThrow());
        }
        for (var method : clazz.getMethods()) {
            for (var call : new ArrayList<>(method.findAll(MethodCallExpr.class))) {
                if (!on(call, "ServerPlayNetworking") && !on(call, "ClientPlayNetworking")) continue;
                String type = client ? "ClientPlayNetworking" : "ServerPlayNetworking";
                owner(call, API + (client ? "client." : "") + "networking.v1." + type, rule);
                require(on(call, type) && call.getNameAsString().equals("send") && call.getTypeArguments().isEmpty() &&
                        call.getArguments().size() == (client ? 2 : 3) && method.getBody().isPresent() &&
                        method.getType().isVoidType() && method.getBody().orElseThrow().getStatements().size() == 1,
                        call, rule, "Expected one direct, side-specific payload send");
                Statement statement = method.getBody().orElseThrow().getStatement(0);
                require(statement.isExpressionStmt() && statement.asExpressionStmt().getExpression() == call,
                        call, rule, "Nested, conditional or consumed send");
                send(method, statement, call, factories);
            }
        }
    }

    private void emptyBuffer(MethodCallExpr call) {
        owner(call, API + "networking.v1.PacketByteBufs", "networking");
        require(on(call, "PacketByteBufs") && call.getNameAsString().equals("create") &&
                call.getTypeArguments().isEmpty() && call.getArguments().isEmpty(), call, "networking",
                "Unsupported buffer operation");
    }

    private String parameter(MethodDeclaration method, Expression arg, String yarn, String mcp) {
        owner(arg, yarn, "networking");
        require(arg.isNameExpr(), arg, "networking", "Expected a named parameter");
        String name = arg.asNameExpr().getNameAsString();
        var matches = method.getParameters().stream().filter(p -> p.getNameAsString().equals(name)).toList();
        require(matches.size() == 1 && !matches.get(0).isVarArgs() && matches.get(0).getAnnotations().isEmpty() &&
                matches.get(0).getType().asString().equals(yarn.substring(yarn.lastIndexOf('.') + 1)),
                arg, "networking", "Expected a parameter in this method of type " + yarn);
        matches.get(0).setType(parser.parseType(mcp).getResult().orElseThrow());
        return name;
    }

    private void send(MethodDeclaration method, Statement statement, MethodCallExpr call, Set<String> factories) {
        int index = 0;
        StringBuilder block = new StringBuilder("{ ");
        if (!client) {
            String player = parameter(method, call.getArgument(index++), "net.minecraft.server.network.ServerPlayerEntity", PLAYER);
            block.append("final ").append(PLAYER).append(" mpPlayer = ").append(player).append("; ");
        }
        var channel = call.getArgument(index++);
        String location = channel.isObjectCreationExpr()
                ? "new " + LOCATION + "(\"" + id + "\", \"" + path(channel, "networking") + "\")"
                : parameter(method, channel, "net.minecraft.util.Identifier", LOCATION);
        block.append("final ").append(LOCATION).append(" mpChannel = ").append(location).append("; ");
        var data = call.getArgument(index);
        String buffer;
        if (data.isMethodCallExpr()) {
            var factory = data.asMethodCallExpr();
            if (factory.getScope().isPresent()) {
                emptyBuffer(factory);
                buffer = EMPTY_BUFFER;
            } else {
                require(factory.getTypeArguments().isEmpty() && factory.getArguments().isEmpty() &&
                        factories.contains(factory.getNameAsString()), factory, "networking", "Unproven local buffer factory");
                buffer = factory.getNameAsString() + "()";
            }
        } else {
            buffer = parameter(method, data, "net.minecraft.network.PacketByteBuf", BUFFER);
        }
        // In particular, do not read player.connection or Minecraft before
        // evaluating the channel and payload, even if the connection is null.
        block.append("final ").append(BUFFER).append(" mpData = ").append(buffer).append("; ");
        String connection = client ? CLIENT + ".getConnection()" : "mpPlayer.connection";
        String packet = client ? "client.CCustomPayloadPacket" : "server.SCustomPayloadPlayPacket";
        block.append(connection).append(".sendPacket(new net.minecraft.network.play.").append(packet)
                .append("(mpChannel, mpData)); }");
        replace(statement, "networking", block.toString());
    }
}
