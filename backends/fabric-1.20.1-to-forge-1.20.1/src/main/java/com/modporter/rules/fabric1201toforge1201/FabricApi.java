package com.modporter.rules.fabric1201toforge1201;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.Statement;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.modporter.rules.fabric1201toforge1201.Entrypoints.line;
import static com.modporter.rules.fabric1201toforge1201.Entrypoints.require;

/** Only direct, side-proven initializer registrations and explicit payload operations. */
final class FabricApi {
    private static final String API = "net.fabricmc.fabric.api.";
    private static final String FORGE = "net.minecraftforge.";
    private static final String GAME_BUS = FORGE + "common.MinecraftForge.EVENT_BUS";
    private static final String MOD_BUS = "this.mpModBus";
    private static final String ITEM = "net.minecraft.world.item.Item";
    private static final String KEY = "net.minecraft.client.KeyMapping";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String BUFFER = "net.minecraft.network.FriendlyByteBuf";
    private static final String PLAYER = "net.minecraft.server.level.ServerPlayer";
    private static final String TABS = "net.minecraft.world.item.CreativeModeTabs";
    private static final String ITEMS = "net.minecraft.world.item.Items";
    private static final String COMPONENT = "net.minecraft.network.chat.Component";
    private static final Set<String> OFFICIAL = Set.of(
            ITEM, KEY, LOCATION, BUFFER, PLAYER, TABS, ITEMS, COMPONENT, "net.minecraft.core.Registry",
            "net.minecraft.core.registries.BuiltInRegistries", "net.minecraft.server.MinecraftServer",
            "net.minecraft.client.Minecraft", "net.minecraft.world.item.ItemStack", "net.minecraft.world.item.TooltipFlag");
    private static final Set<String> YARN = Set.of("net.minecraft.registry.Registry", "net.minecraft.registry.Registries",
            "net.minecraft.util.Identifier", "net.minecraft.item.Item", "net.minecraft.item.ItemGroups",
            "net.minecraft.item.Items", "net.minecraft.client.option.KeyBinding", "net.minecraft.text.Text");
    private static final Set<String> FABRIC = Set.of(
            API + "event.lifecycle.v1.ServerLifecycleEvents", API + "event.lifecycle.v1.ServerTickEvents",
            API + "client.event.lifecycle.v1.ClientTickEvents", API + "client.item.v1.ItemTooltipCallback",
            API + "client.keybinding.v1.KeyBindingHelper", API + "itemgroup.v1.ItemGroupEvents",
            API + "networking.v1.ServerPlayNetworking", API + "client.networking.v1.ClientPlayNetworking",
            API + "networking.v1.PacketByteBufs");

    private final JavaParser parser;
    private final ClassOrInterfaceDeclaration clazz;
    private final Map<String, String> imports;
    private final List<Entrypoints.Edit> edits;
    private final boolean client;
    private final boolean yarn;
    private final String id;
    private final Set<String> registeredItems = new HashSet<>();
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
        for (var statement : new ArrayList<>(init.getBody().orElseThrow().getStatements())) {
            require(statement.isExpressionStmt() && statement.asExpressionStmt().getExpression().isMethodCallExpr(),
                    statement, "scope", "Initializer requires direct registrations");
            var call = statement.asExpressionStmt().getExpression().asMethodCallExpr();
            require(call.getTypeArguments().isEmpty(), call, "scope", "Explicit generic registration");
            String scope = call.getScope().map(Object::toString).orElse("");
            if (scope.equals("Registry")) {
                registry(statement, call);
            } else if (scope.equals("KeyBindingHelper")) {
                keybind(statement, call);
            } else if (call.getNameAsString().equals("register") && call.getScope().isPresent()) {
                var event = call.getScope().orElseThrow();
                if (event.isMethodCallExpr()) group(statement, call, event.asMethodCallExpr());
                else callback(statement, call, event);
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
        if ("net.minecraft.core.Registry".equals(imports.get("Registry"))) {
            for (var use : clazz.findAll(NameExpr.class))
                require(!use.getNameAsString().equals("Registry"), use, "registry", "Unhandled registry operation");
            for (var ref : clazz.findAll(MethodReferenceExpr.class))
                require(!ref.getScope().toString().equals("Registry"), ref, "registry", "Registry method reference");
        }
        networking();
    }

    private void owner(Node at, String expected, String rule) {
        String name = expected.substring(expected.lastIndexOf('.') + 1);
        require(expected.equals(imports.get(name)), at, rule, "Expected explicit import " + expected);
    }

    private void replace(Statement statement, String rule, String text) {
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
        String type = event.asFieldAccessExpr().getScope().toString();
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
        require(add.getNameAsString().equals("add") && add.getScope().map(Object::toString).orElse("").equals(lines) &&
                add.getArguments().size() == 1 && add.getArgument(0).isMethodCallExpr(), add, "tooltip", "Expected line addition");
        var text = add.getArgument(0).asMethodCallExpr();
        require(text.getScope().map(Object::toString).orElse("").equals("Text") && text.getNameAsString().equals("literal") &&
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

    private void registry(Statement statement, MethodCallExpr call) {
        String rule = "registry";
        owner(call, yarn ? "net.minecraft.registry.Registry" : "net.minecraft.core.Registry", rule);
        owner(call, yarn ? "net.minecraft.registry.Registries" : "net.minecraft.core.registries.BuiltInRegistries", rule);
        owner(call, yarn ? "net.minecraft.util.Identifier" : LOCATION, rule);
        owner(call, yarn ? "net.minecraft.item.Item" : ITEM, rule);
        require(!client && call.getNameAsString().equals("register") && call.getArguments().size() == 3 &&
                call.getArgument(0).toString().equals(yarn ? "Registries.ITEM" : "BuiltInRegistries.ITEM") &&
                call.getArgument(1).isObjectCreationExpr() &&
                call.getArgument(2).toString().equals(yarn ? "new Item(new Item.Settings())" : "new Item(new Item.Properties())"),
                call, rule, "Only a bare, unconsumed common item registration is supported");
        var key = call.getArgument(1).asObjectCreationExpr();
        require(key.getType().asString().equals(yarn ? "Identifier" : "ResourceLocation") && key.getScope().isEmpty() &&
                key.getArguments().size() == 2 && key.getArgument(0).toString().equals("\"" + id + "\"") &&
                key.getArgument(1).isStringLiteralExpr(), key, rule, "Expected a literal key in the declared namespace");
        String path = key.getArgument(1).asStringLiteralExpr().getValue();
        require(path.matches("[a-z0-9_./-]+") && registeredItems.add(path), key, rule, "Invalid or duplicate item key");
        // A separate block per registration keeps captures local even with several items.
        replace(statement, rule, "{ final var mpKey = " + LOCATION + ".fromNamespaceAndPath(\"" + id +
                "\", \"" + path + "\"); final var mpItem = new " + ITEM + "(new " + ITEM + ".Properties()); " +
                MOD_BUS + ".addListener((" + FORGE + "registries.RegisterEvent mpEvent) -> " +
                "mpEvent.register(net.minecraft.core.registries.Registries.ITEM, mpKey, () -> mpItem)); }");
    }

    private void group(Statement statement, MethodCallExpr call, MethodCallExpr factory) {
        String rule = "item-group";
        owner(call, API + "itemgroup.v1.ItemGroupEvents", rule);
        owner(call, yarn ? "net.minecraft.item.ItemGroups" : TABS, rule);
        owner(call, yarn ? "net.minecraft.item.Items" : ITEMS, rule);
        require(!client && factory.getNameAsString().equals("modifyEntriesEvent") &&
                factory.getScope().map(Object::toString).orElse("").equals("ItemGroupEvents") &&
                factory.getArguments().size() == 1 && factory.getArgument(0).isFieldAccessExpr(),
                factory, rule, "Expected a single common item-group event");
        var tab = factory.getArgument(0).asFieldAccessExpr();
        require(tab.getScope().toString().equals(yarn ? "ItemGroups" : "CreativeModeTabs") &&
                Set.of("INGREDIENTS", "BUILDING_BLOCKS", "NATURAL_BLOCKS", "COMBAT").contains(tab.getNameAsString()),
                tab, rule, "Unverified tab key");
        var fn = lambda(call, 1, rule);
        var add = singleCall(fn, rule);
        require(add.getScope().map(Object::toString).orElse("").equals(fn.getParameter(0).getNameAsString()) &&
                add.getNameAsString().equals(yarn ? "add" : "accept") && add.getArguments().size() == 1 &&
                add.getArgument(0).isFieldAccessExpr() && add.getArgument(0).asFieldAccessExpr().getScope().toString().equals("Items"),
                add, rule, "Expected a single vanilla item append");
        String item = add.getArgument(0).asFieldAccessExpr().getNameAsString();
        require(!yarn || Set.of("DIAMOND", "STICK", "IRON_INGOT", "GOLD_INGOT", "EMERALD").contains(item),
                add, rule, "Yarn item without a reviewed mapping");
        replace(statement, rule, MOD_BUS + ".addListener((" + FORGE + "event.BuildCreativeModeTabContentsEvent mpEvent) -> {" +
                " if (mpEvent.getTabKey() == " + TABS + "." + tab.getNameAsString() + ") mpEvent.accept(" + ITEMS + "." + item + "); });");
    }

    private void keybind(Statement statement, MethodCallExpr call) {
        String rule = "keybind";
        owner(call, API + "client.keybinding.v1.KeyBindingHelper", rule);
        owner(call, yarn ? "net.minecraft.client.option.KeyBinding" : KEY, rule);
        require(client && call.getNameAsString().equals("registerKeyBinding") && call.getArguments().size() == 1 &&
                call.getArgument(0).isObjectCreationExpr(), call, rule, "Expected an unconsumed client key mapping");
        var key = call.getArgument(0).asObjectCreationExpr();
        require(key.getScope().isEmpty() && key.getType().asString().equals(yarn ? "KeyBinding" : "KeyMapping") &&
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
            for (var call : new ArrayList<>(method.findAll(MethodCallExpr.class))) {
                String scope = call.getScope().map(Object::toString).orElse("");
                if (scope.equals("PacketByteBufs")) {
                    owner(call, API + "networking.v1.PacketByteBufs", rule);
                    require(!yarn && call.getNameAsString().equals("create") && call.getArguments().isEmpty() &&
                            call.getTypeArguments().isEmpty(), call, rule, "Unsupported buffer operation");
                    String replacement = "new " + BUFFER + "(io.netty.buffer.Unpooled.buffer())";
                    edits.add(new Entrypoints.Edit(rule, line(call), call.toString(), replacement));
                    require(call.replace(parser.parseExpression(replacement).getResult().orElseThrow()),
                            call, rule, "Detached buffer creation");
                } else if (scope.equals("ServerPlayNetworking") || scope.equals("ClientPlayNetworking")) {
                    owner(call, API + (client ? "client.networking.v1.ClientPlayNetworking" :
                            "networking.v1.ServerPlayNetworking"), rule);
                    require(!yarn && scope.equals(client ? "ClientPlayNetworking" : "ServerPlayNetworking") &&
                            call.getNameAsString().equals("send") && call.getArguments().size() == (client ? 2 : 3) &&
                            call.getTypeArguments().isEmpty() && call.getParentNode().orElseThrow() instanceof ExpressionStmt &&
                            call.getParentNode().orElseThrow().getParentNode().orElseThrow() == method.getBody().orElseThrow(),
                            call, rule, "Only direct sends in a side-specific method are supported");
                    // Arguments must be pure reads of this method's exact Mojang-named parameters.
                    // Do not move a buffer writer, erase a receiver or synthesize a channel protocol.
                    int offset = client ? 0 : 1;
                    String connection = client ? "net.minecraft.client.Minecraft.getInstance().getConnection()"
                            : parameter(call, method, 0, PLAYER) + ".connection";
                    String channel = parameter(call, method, offset, LOCATION);
                    String data = parameter(call, method, offset + 1, BUFFER);
                    String packet = client ? "ServerboundCustomPayloadPacket" : "ClientboundCustomPayloadPacket";
                    replace((Statement) call.getParentNode().orElseThrow(), rule, connection +
                            ".send(new net.minecraft.network.protocol.game." + packet + "(" + channel + ", " + data + "));");
                }
            }
        }
    }

    private String parameter(MethodCallExpr call, MethodDeclaration method, int index, String type) {
        owner(call, type, "networking");
        Expression arg = call.getArgument(index);
        require(arg.isNameExpr() && method.getParameters().stream().filter(p ->
                        p.getNameAsString().equals(arg.asNameExpr().getNameAsString()) && !p.isVarArgs() &&
                        p.getType().asString().equals(type.substring(type.lastIndexOf('.') + 1))).count() == 1,
                arg, "networking", "Expected a parameter of type " + type);
        return arg.asNameExpr().getNameAsString();
    }
}
