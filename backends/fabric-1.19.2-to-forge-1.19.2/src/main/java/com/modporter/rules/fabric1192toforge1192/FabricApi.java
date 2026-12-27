package com.modporter.rules.fabric1192toforge1192;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.Statement;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.modporter.rules.fabric1192toforge1192.Entrypoints.line;
import static com.modporter.rules.fabric1192toforge1192.Entrypoints.require;

/** Only direct, side-proven initializer registrations and explicit payload operations. */
final class FabricApi {
    private static final String API = "net.fabricmc.fabric.api.";
    private static final String FORGE = "net.minecraftforge.";
    private static final String GAME_BUS = FORGE + "common.MinecraftForge.EVENT_BUS";
    private static final String KEY = "net.minecraft.client.KeyMapping";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String BUFFER = "net.minecraft.network.FriendlyByteBuf";
    private static final String PLAYER = "net.minecraft.server.level.ServerPlayer";
    private static final String COMPONENT = "net.minecraft.network.chat.Component";
    private static final Set<String> OFFICIAL = Set.of(
            KEY, LOCATION, BUFFER, PLAYER, COMPONENT, "net.minecraft.core.Registry", "net.minecraft.world.item.Item",
            "net.minecraft.world.item.CreativeModeTab", "net.minecraft.world.item.Items", "net.minecraft.server.MinecraftServer",
            "net.minecraft.client.Minecraft", "net.minecraft.world.item.ItemStack", "net.minecraft.world.item.TooltipFlag");
    private static final Set<String> YARN = Set.of("net.minecraft.util.registry.Registry", "net.minecraft.item.ItemStack",
            "net.minecraft.util.Identifier", "net.minecraft.item.Item", "net.minecraft.item.ItemGroup",
            "net.minecraft.item.Items", "net.minecraft.client.option.KeyBinding", "net.minecraft.text.Text");
    private static final Set<String> FABRIC = Set.of(
            API + "event.lifecycle.v1.ServerLifecycleEvents", API + "event.lifecycle.v1.ServerTickEvents",
            API + "client.event.lifecycle.v1.ClientTickEvents", API + "client.item.v1.ItemTooltipCallback",
            API + "client.keybinding.v1.KeyBindingHelper", API + "client.itemgroup.FabricItemGroupBuilder",
            API + "item.v1.FabricItemSettings",
            API + "networking.v1.ServerPlayNetworking", API + "client.networking.v1.ClientPlayNetworking",
            API + "networking.v1.PacketByteBufs");

    private final JavaParser parser;
    private final ClassOrInterfaceDeclaration clazz;
    private final Map<String, String> imports;
    private final List<Entrypoints.Edit> edits;
    private final boolean client;
    private final boolean yarn;
    private final String id;
    private final List<String> keys = new ArrayList<>();

    FabricApi(JavaParser parser, ClassOrInterfaceDeclaration clazz, Map<String, String> imports,
              List<Entrypoints.Edit> edits, boolean client, boolean yarn, boolean api, String id) {
        this.parser = parser;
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
        var items = new ItemRegistrations(parser, this, yarn, id, edits);
        if (!client) items.groups(clazz);
        for (var statement : new ArrayList<>(init.getBody().orElseThrow().getStatements())) {
            require(statement.isExpressionStmt() && statement.asExpressionStmt().getExpression().isMethodCallExpr(),
                    statement, "scope", "Initializer requires direct registrations");
            var call = statement.asExpressionStmt().getExpression().asMethodCallExpr();
            require(call.getTypeArguments().isEmpty(), call, "scope", "Explicit generic registration");
            String scope = simpleScope(call);
            if (scope.equals("Registry")) {
                require(!client, call, "registry", "Client-only registration");
                items.register(statement, call);
            } else if (scope.equals("KeyBindingHelper")) {
                keybind(statement, call);
            } else if (call.getNameAsString().equals("register") && call.getScope().isPresent()) {
                var event = call.getScope().orElseThrow();
                callback(statement, call, event);
            } else {
                throw new Entrypoints.Refusal("scope", line(call), "Unsupported initialization or callback " + scope);
            }
        }
        if (!keys.isEmpty()) {
            String handler = "@" + FORGE + "eventbus.api.SubscribeEvent public static void mpRegisterKeys(" +
                    FORGE + "client.event.RegisterKeyMappingsEvent mpEvent) {" + String.join("\n", keys) + "}";
            clazz.getMembers().add(parser.parseBodyDeclaration(handler).getResult().orElseThrow());
        }
        // Mojang's Registry import remains valid on Forge. A residual registration
        // would otherwise bypass the retired-import check and run at the wrong time.
        if (imports.containsKey("Registry")) {
            for (var use : clazz.findAll(SimpleName.class))
                require(!use.asString().equals("Registry"), use, "registry", "Unhandled registry operation");
        }
        networking();
    }

    static String simpleScope(MethodCallExpr call) {
        return call.getScope().filter(Expression::isNameExpr).map(e -> e.asNameExpr().getNameAsString()).orElse("");
    }

    void owner(Node at, String expected, String rule) {
        String name = expected.substring(expected.lastIndexOf('.') + 1);
        require(expected.equals(imports.get(name)), at, rule, "Expected explicit import " + expected);
    }

    void replace(Statement statement, String rule, String text) {
        var parsed = parser.parseStatement(text);
        require(parsed.isSuccessful(), statement, rule, "Invalid generated statement");
        edits.add(new Entrypoints.Edit(rule, line(statement), statement.toString(), text));
        require(statement.replace(parsed.getResult().orElseThrow()), statement, rule, "Detached registration");
    }

    private static LambdaExpr lambda(MethodCallExpr call, int arity, String rule) {
        require(call.getArguments().size() == 1 && call.getArgument(0).isLambdaExpr(), call, rule,
                "Expected one unphased inline lambda");
        LambdaExpr fn = call.getArgument(0).asLambdaExpr();
        require(fn.getParameters().size() == arity && fn.getParameters().stream().allMatch(p ->
                        p.getType().isUnknownType() && p.getAnnotations().isEmpty() && p.getModifiers().isEmpty()) &&
                        fn.getParameters().stream().map(p -> p.getNameAsString()).distinct().count() == arity &&
                        fn.getBody().findAll(LambdaExpr.class).isEmpty() &&
                        fn.getBody().findAll(MethodReferenceExpr.class).isEmpty(),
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
                args = List.of(client ? "net.minecraft.client.Minecraft.getInstance()" : "mpEvent.getServer()");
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
        var fn = lambda(call, args.size(), rule);
        // Only this callback's parameters are visible here. Reusing the same name
        // in a different registration does not supply a binding for this body.
        var names = new HashSet<>(imports.keySet());
        names.add("System");
        names.add(clazz.getNameAsString());
        clazz.getFields().forEach(f -> f.getVariables().forEach(v -> names.add(v.getNameAsString())));
        fn.getParameters().forEach(p -> names.add(p.getNameAsString()));
        require(fn.getBody().findAll(VariableDeclarator.class).isEmpty(), fn, rule, "Nested callback declarations");
        for (var use : fn.getBody().findAll(NameExpr.class))
            require(names.contains(use.getNameAsString()), use, rule, "Unbound callback name " + use);
        StringBuilder bindings = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            String name = fn.getParameter(i).getNameAsString();
            // Yarn callback values would require member mapping. Only the list of lines
            // is a loader-independent object with Java List operations.
            if (yarn && i != 2) {
                require(fn.getBody().findAll(NameExpr.class).stream().noneMatch(n -> n.getNameAsString().equals(name)),
                        fn, rule, "Yarn callback member use requires mapping proof");
            }
            bindings.append("var ").append(name).append(" = ").append(args.get(i)).append("; ");
        }
        String body = fn.getBody().isExpressionStmt()
                ? fn.getBody().asExpressionStmt().getExpression() + ";" : fn.getBody().toString();
        if (yarn && rule.equals("tooltip")) body = yarnTooltip(fn);
        replace(statement, rule, GAME_BUS + ".addListener((" + FORGE + target + " mpEvent) -> { " +
                guard + bindings + body + " });");
    }

    private String yarnTooltip(LambdaExpr fn) {
        owner(fn, "net.minecraft.text.Text", "tooltip");
        var add = singleCall(fn, "tooltip");
        String lines = fn.getParameter(2).getNameAsString();
        require(add.getNameAsString().equals("add") && simpleScope(add).equals(lines) && add.getTypeArguments().isEmpty() &&
                add.getArguments().size() == 1 && add.getArgument(0).isMethodCallExpr(), add, "tooltip", "Expected line addition");
        var text = add.getArgument(0).asMethodCallExpr();
        require(simpleScope(text).equals("Text") && text.getNameAsString().equals("literal") && text.getTypeArguments().isEmpty() &&
                text.getArguments().size() == 1 && text.getArgument(0).isStringLiteralExpr(), text, "tooltip", "Expected Text.literal");
        return lines + ".add(" + COMPONENT + ".literal(" + text.getArgument(0) + "));";
    }

    private static MethodCallExpr singleCall(LambdaExpr fn, String rule) {
        Statement body = fn.getBody();
        if (body.isBlockStmt() && body.asBlockStmt().getStatements().size() == 1)
            body = body.asBlockStmt().getStatement(0);
        require(body.isExpressionStmt() && body.asExpressionStmt().getExpression().isMethodCallExpr(),
                body, rule, "Expected exactly one callback operation");
        return body.asExpressionStmt().getExpression().asMethodCallExpr();
    }

    private void keybind(Statement statement, MethodCallExpr call) {
        String rule = "keybind";
        owner(call, API + "client.keybinding.v1.KeyBindingHelper", rule);
        owner(call, yarn ? "net.minecraft.client.option.KeyBinding" : KEY, rule);
        require(client && call.getNameAsString().equals("registerKeyBinding") && call.getArguments().size() == 1 &&
                call.getArgument(0).isObjectCreationExpr(), call, rule, "Expected an unconsumed client key mapping");
        var key = call.getArgument(0).asObjectCreationExpr();
        require(key.getScope().isEmpty() && key.getTypeArguments().isEmpty() && key.findAll(AnnotationExpr.class).isEmpty() &&
                key.getType().asString().equals(yarn ? "KeyBinding" : "KeyMapping") &&
                key.getArguments().size() == 3 && key.getArgument(0).isStringLiteralExpr() &&
                key.getArgument(1).isIntegerLiteralExpr() && key.getArgument(2).isStringLiteralExpr(),
                key, rule, "Expected literal translation, key code and category");
        String registration = "mpEvent.register(new " + KEY + "(" + key.getArgument(0) + ", " +
                key.getArgument(1) + ", " + key.getArgument(2) + "));";
        keys.add(registration);
        edits.add(new Entrypoints.Edit(rule, line(call), call.toString(), registration));
        require(statement.remove(), statement, rule, "Detached key binding");
    }

    private void networking() {
        String rule = "networking";
        for (var method : clazz.getMethods()) {
            // First consume complete send statements. A buffer factory nested inside
            // one of them is owned by that send, never visited a second time.
            for (var call : method.findAll(MethodCallExpr.class)) {
                String scope = simpleScope(call);
                if (!scope.equals("ServerPlayNetworking") && !scope.equals("ClientPlayNetworking")) continue;
                owner(call, API + (client ? "client.networking.v1.ClientPlayNetworking" :
                        "networking.v1.ServerPlayNetworking"), rule);
                require(!yarn && scope.equals(client ? "ClientPlayNetworking" : "ServerPlayNetworking") &&
                        call.getNameAsString().equals("send") && call.getArguments().size() == (client ? 2 : 3) &&
                        call.getTypeArguments().isEmpty() && call.getParentNode().orElseThrow() instanceof ExpressionStmt &&
                        call.getParentNode().orElseThrow().getParentNode().orElseThrow() == method.getBody().orElseThrow(),
                        call, rule, "Only direct sends in a side-specific method are supported");
                // A Java invocation evaluates *all* arguments before touching the connection.
                // Capture each exactly once, in its original scope, before the first dereference.
                String player = client ? "" : "final var mpPlayer = " + argument(call.getArgument(0), method, PLAYER) + "; ";
                String channel = argument(call.getArgument(client ? 0 : 1), method, LOCATION);
                String data = argument(call.getArgument(client ? 1 : 2), method, BUFFER);
                String connection = client ? "net.minecraft.client.Minecraft.getInstance().getConnection()" : "mpPlayer.connection";
                String packet = client ? "ServerboundCustomPayloadPacket" : "ClientboundCustomPayloadPacket";
                replace((Statement) call.getParentNode().orElseThrow(), rule,
                        "{ " + player + "final var mpChannel = " + channel + "; final var mpData = " + data + "; " +
                        connection + ".send(new net.minecraft.network.protocol.game." + packet + "(mpChannel, mpData)); }");
            }
            for (var call : method.findAll(MethodCallExpr.class)) {
                if (!simpleScope(call).equals("PacketByteBufs")) continue;
                String text = buffer(call);
                require(call.replace(parser.parseExpression(text).getResult().orElseThrow()), call, rule, "Detached buffer");
            }
        }
    }

    private String buffer(MethodCallExpr call) {
        owner(call, API + "networking.v1.PacketByteBufs", "networking");
        require(!yarn && call.getNameAsString().equals("create") && call.getArguments().isEmpty() &&
                call.getTypeArguments().isEmpty(), call, "networking", "Unsupported buffer operation");
        String result = "new " + BUFFER + "(io.netty.buffer.Unpooled.buffer())";
        edits.add(new Entrypoints.Edit("networking", line(call), call.toString(), result));
        return result;
    }

    private String argument(Expression arg, MethodDeclaration method, String type) {
        String rule = "networking";
        if (type.equals(BUFFER) && arg instanceof MethodCallExpr factory && simpleScope(factory).equals("PacketByteBufs"))
            return buffer(factory);
        owner(arg, type, rule);
        String simple = type.substring(type.lastIndexOf('.') + 1);
        if (arg.isNameExpr()) {
            String name = arg.asNameExpr().getNameAsString();
            var parameters = method.getParameters().stream().filter(p -> p.getNameAsString().equals(name)).toList();
            require(parameters.size() == 1 && !parameters.get(0).isVarArgs() &&
                    parameters.get(0).getType().asString().equals(simple) &&
                    method.getBody().orElseThrow().findAll(VariableDeclarator.class)
                            .stream().noneMatch(v -> v.getNameAsString().equals(name)),
                    arg, rule, "Expected this method's unshadowed parameter of type " + type);
            return name;
        }
        require(arg.isMethodCallExpr(), arg, rule, "Expected a parameter or local factory");
        var factory = arg.asMethodCallExpr();
        var candidates = clazz.getMethodsByName(factory.getNameAsString());
        require(factory.getScope().isEmpty() && factory.getTypeArguments().isEmpty() && factory.getArguments().isEmpty() &&
                candidates.size() == 1 && candidates.get(0).isStatic() && candidates.get(0).getParameters().isEmpty() &&
                candidates.get(0).getBody().isPresent() && candidates.get(0).getType().asString().equals(simple),
                arg, rule, "Unresolved or overloaded local factory for " + type);
        return factory.toString();
    }
}
