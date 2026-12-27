package com.modporter.rules.forge1165tofabric1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;

import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import java.util.*;

import static com.modporter.rules.forge1165tofabric1165.JavaMigration.*;

/** Converts class-subscribed static handlers only. Method names never establish event ownership. */
final class SubscriberPass {
    static final String LIFECYCLE = "forge1165.fabric1165.lifecycle", TICK = "forge1165.fabric1165.tick";
    static final String INTERACTION = "forge1165.fabric1165.interaction", COMMAND = "forge1165.fabric1165.command";
    static final String KEY = "forge1165.fabric1165.keybinding", TOOLTIP = "forge1165.fabric1165.tooltip";
    private static final String EVENT = "net.minecraftforge.event.";
    static final String CLIENT_REGISTRY = "net.minecraftforge.fml.client.registry.ClientRegistry";
    private static final String SERVER = "net.minecraftforge.fml.event.server.FML";
    private static final String TICKS = EVENT + "TickEvent.";
    private static final String API_ROOT = "net.fabricmc.fabric.api.";
    private static final String BLOCK = EVENT + "entity.player.PlayerInteractEvent.RightClickBlock";
    private static final String ITEM = EVENT + "entity.player.PlayerInteractEvent.RightClickItem";
    private static final String KEYS = "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent";
    static final String BINDING = "net.minecraft.client.settings.KeyBinding";
    private static final String TOOLTIPS = EVENT + "entity.player.ItemTooltipEvent";
    static final Set<String> EVENTS = Set.of(SERVER + "ServerStartedEvent", SERVER + "ServerStoppingEvent",
            SERVER + "ServerStoppedEvent", TICKS + "ServerTickEvent", TICKS + "ClientTickEvent",
            BLOCK, ITEM, EVENT + "RegisterCommandsEvent", KEYS, TOOLTIPS);

    private final Unit unit;
    private final String bus;
    private final boolean client;
    private final JavaMigration migration;

    SubscriberPass(Unit unit, String bus, boolean client, JavaMigration migration) {
        this.unit = unit;
        this.bus = bus;
        this.client = client;
        this.migration = migration;
    }

    String convert() {
        var output = new StringBuilder();
        int index = 0;
        Set<Element> keyFields = new HashSet<>();
        for (Tree member : unit.type.getMembers()) {
            unit.require(!(member instanceof BlockTree) && (!(member instanceof VariableTree field) ||
                    field.getModifiers().getFlags().contains(Modifier.STATIC)), API, member,
                    "Subscriber construction would change initialization order");
            if (member instanceof VariableTree field && field.getInitializer() != null &&
                    unit.symbol(field) instanceof VariableElement variable && variable.getConstantValue() == null) {
                unit.require(client && bus.equals("MOD") && BINDING.equals(unit.typeName(field.getType())),
                        API, field, "Subscriber field has an unproven initialization effect");
                keyFields.add(variable);
            }
            if (!(member instanceof MethodTree method)) continue;
            if (method.getReturnType() == null) {
                unit.require(unit.end(method) < 0, API, method, "Subscriber constructor would acquire new side effects");
                continue;
            }
            var annotations = method.getModifiers().getAnnotations();
            if (annotations.stream().noneMatch(a -> SUBSCRIBE.equals(unit.typeName(a)))) continue;
            unit.require(annotations.size() == 1 && annotations.get(0).getArguments().isEmpty() &&
                    method.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
                    method.getReturnType().toString().equals("void") && method.getParameters().size() == 1 &&
                    method.getTypeParameters().isEmpty() && method.getThrows().isEmpty() && method.getBody() != null,
                    API, method, "Expected public static void subscriber without priority, cancellation or overload policy");
            var parameter = method.getParameters().get(0);
            String event = unit.typeName(parameter.getType());
            unit.require(EVENTS.contains(event) && parameter.getModifiers().getAnnotations().isEmpty(),
                    API, method, "Unsupported event " + event);
            boolean modBus = event.equals(KEYS);
            boolean clientEvent = modBus || event.equals(TOOLTIPS) ||
                    event.equals(TICKS + "ClientTickEvent");
            unit.require(bus.equals(modBus ? "MOD" : "FORGE") && client == clientEvent, API, method,
                    "Wrong distribution or event bus for " + event);
            unit.require(unit.type.getMembers().stream().noneMatch(other -> other != method &&
                    other instanceof MethodTree m && m.getName().contentEquals(method.getName())), API,
                    method, "Overloaded subscriber method");
            unit.claim(annotations.get(0));
            unit.claim(parameter);
            Registration registration = handler(event, unit.symbol(parameter), method.getBody());
            // Keep the original static lexical context, including ordinary local captures.
            String helper = "_mpRegister" + index++;
            unit.replace(method, "private static void " + helper + "() {\n        " + registration.code + "\n    }", registration.rule);
            output.append("        ").append(helper).append("();\n");
        }
        unit.require(!output.isEmpty(), API, unit.type, "Subscriber has no supported methods");
        unit.require(migration.registeredKeys.containsAll(keyFields), KEY, unit.type, "Unregistered key field");
        return output.toString();
    }

    private record Registration(String rule, String code) {}

    private Registration handler(String event, Element parameter, BlockTree body) {
        String rule, callback, args;
        String phase = "";
        String suffix = "";
        Map<String, String> getters;
        if (event.startsWith(SERVER)) {
            migration.hasServerOnlyHooks = true;
            rule = LIFECYCLE;
            callback = "event.lifecycle.v1.ServerLifecycleEvents." + switch (event) {
                case SERVER + "ServerStartedEvent" -> "SERVER_STARTED";
                case SERVER + "ServerStoppingEvent" -> "SERVER_STOPPING";
                case SERVER + "ServerStoppedEvent" -> "SERVER_STOPPED";
                default -> throw new IllegalStateException(event);
            };
            args = "_mpServer";
            getters = Map.of("getServer", args);
        } else if (event.startsWith(TICKS)) {
            rule = TICK;
            unit.require(body.getStatements().size() == 1 && body.getStatements().get(0) instanceof IfTree,
                    rule, body, "Expected one explicit tick phase guard");
            var branch = (IfTree) body.getStatements().get(0);
            ExpressionTree condition = branch.getCondition();
            while (condition instanceof ParenthesizedTree group) condition = group.getExpression();
            unit.require(branch.getElseStatement() == null && branch.getThenStatement() instanceof BlockTree &&
                    condition instanceof BinaryTree comparison && comparison.getKind() == Tree.Kind.EQUAL_TO &&
                    comparison.getLeftOperand() instanceof MemberSelectTree field &&
                    field.getIdentifier().contentEquals("phase") && field.getExpression() instanceof IdentifierTree &&
                    parameter.equals(unit.symbol(field.getExpression())), rule, branch, "Unproven phase owner or branch");
            unit.claim(condition);
            phase = unit.enumValue(((BinaryTree) condition).getRightOperand(), TICKS + "Phase");
            unit.require(Set.of("START", "END").contains(phase), rule, branch, "Unsupported tick phase");
            body = (BlockTree) branch.getThenStatement();
            if (!client) migration.hasServerOnlyHooks = true;
            callback = client ? "client.event.lifecycle.v1.ClientTickEvents." + phase + "_CLIENT_TICK" :
                    "event.lifecycle.v1.ServerTickEvents." + phase + "_SERVER_TICK";
            args = client ? "_mpClient" : "_mpServer";
            getters = Map.of();
        } else if (event.equals(BLOCK) || event.equals(ITEM)) {
            rule = INTERACTION;
            boolean block = event.equals(BLOCK);
            callback = "event.player." + (block ? "UseBlockCallback" : "UseItemCallback") + ".EVENT";
            args = "_mpPlayer, _mpWorld, _mpHand" + (block ? ", _mpHit" : "");
            getters = new HashMap<>(Map.of("getPlayer", "_mpPlayer", "getWorld", "_mpWorld",
                    "getHand", "_mpHand", "getItemStack", "_mpPlayer.getStackInHand(_mpHand)"));
            if (block) getters.put("getHitVec", "_mpHit");
            suffix = block ? "return net.minecraft.util.ActionResult.PASS;" :
                    "return net.minecraft.util.TypedActionResult.pass(_mpPlayer.getStackInHand(_mpHand));";
        } else if (event.equals(EVENT + "RegisterCommandsEvent")) {
            migration.hasServerOnlyHooks = true;
            rule = COMMAND;
            callback = "command.v1.CommandRegistrationCallback.EVENT";
            args = "_mpDispatcher, _mpDedicated";
            getters = Map.of("getDispatcher", "_mpDispatcher");
        } else if (event.equals(TOOLTIPS)) {
            rule = TOOLTIP;
            callback = "client.item.v1.ItemTooltipCallback.EVENT";
            args = "_mpStack, _mpContext, _mpLines";
            getters = Map.of("getItemStack", "_mpStack", "getFlags", "_mpContext", "getToolTip", "_mpLines");
        } else {
            unit.require(event.equals(KEYS) && migration.events.add(event), KEY, body, "Ambiguous client setup");
            return new Registration(KEY, keys(body));
        }
        unit.require(migration.events.add(event + phase), rule, body, "Ambiguous callback ordering");
        var scanner = new EventUses(parameter, rule, getters);
        scanner.scan(TreePath.getPath(unit.tree, body), null);
        String code = unit.render(body);
        migration.matches.add(rule);
        if (!suffix.isEmpty()) code = code.substring(0, code.length() - 1) + "\n            " + suffix + "\n        }";
        return new Registration(rule, API_ROOT + callback + ".register((" + args + ") -> " + code + ");");
    }

    private String keys(BlockTree body) {
        for (var statement : body.getStatements()) {
            unit.require(statement instanceof ExpressionStatementTree expr &&
                    expr.getExpression() instanceof MethodInvocationTree call && call.getTypeArguments().isEmpty() &&
                    call.getMethodSelect() instanceof MemberSelectTree select &&
                    CLIENT_REGISTRY.equals(unit.typeName(select.getExpression())) &&
                    select.getIdentifier().contentEquals("registerKeyBinding") && call.getArguments().size() == 1 &&
                    call.getArguments().get(0) instanceof IdentifierTree, KEY, statement,
                    "Expected direct ClientRegistry.registerKeyBinding(field)");
            var call = (MethodInvocationTree) ((ExpressionStatementTree) statement).getExpression();
            var field = unit.symbol(call.getArguments().get(0));
            unit.require(field != null && field.getEnclosingElement().equals(unit.symbol(unit.type)) &&
                    field.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL)) &&
                    unit.trees.getTree(field) instanceof VariableTree declaration &&
                    BINDING.equals(unit.typeName(declaration.getType())) &&
                    declaration.getInitializer() instanceof NewClassTree key &&
                    BINDING.equals(unit.typeName(key.getIdentifier())) && key.getArguments().size() == 3 &&
                    key.getArguments().get(0) instanceof LiteralTree keyName && keyName.getValue() instanceof String &&
                    key.getArguments().get(1) instanceof LiteralTree keyCode && keyCode.getValue() instanceof Integer &&
                    key.getArguments().get(2) instanceof LiteralTree category && category.getValue() instanceof String &&
                    migration.registeredKeys.add(field), KEY, statement, "Unproven, duplicate or computed key binding");
            unit.claim(call.getMethodSelect());
            unit.replace(call.getMethodSelect(), API_ROOT + "client.keybinding.v1.KeyBindingHelper.registerKeyBinding", KEY);
            migration.matches.add(KEY);
        }
        unit.require(!body.getStatements().isEmpty(), KEY, body, "Missing key registration");
        return unit.render(body);
    }

    private final class EventUses extends TreePathScanner<Void, Void> {
        final Element parameter;
        final String rule;
        final Map<String, String> getters;
        int lambdas;

        EventUses(Element parameter, String rule, Map<String, String> getters) {
            this.parameter = parameter;
            this.rule = rule;
            this.getters = getters;
        }

        @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
            lambdas++;
            super.visitLambdaExpression(node, p);
            lambdas--;
            return null;
        }

        @Override public Void visitReturn(ReturnTree node, Void p) {
            unit.require(lambdas > 0 || !rule.equals(INTERACTION), rule, node,
                    "Cannot preserve early return across callback boundary");
            return super.visitReturn(node, p);
        }

        @Override public Void visitIdentifier(IdentifierTree node, Void p) {
            unit.require(!parameter.equals(unit.trees.getElement(getCurrentPath())), SCOPE, node,
                    "Event escapes, is captured or has an unmapped use");
            return null;
        }

        @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
            if (node.getMethodSelect() instanceof MemberSelectTree sel &&
                    sel.getExpression() instanceof IdentifierTree receiver && parameter.equals(unit.symbol(receiver))) {
                unit.require(lambdas == 0 && node.getTypeArguments().isEmpty(), SCOPE, node, "Nested event capture");
                String name = sel.getIdentifier().toString();
                unit.require(getters.containsKey(name) && node.getArguments().isEmpty(), rule, node,
                        "Unmapped or cancellable event API " + name);
                unit.replace(node, getters.get(name), rule);
                return null;
            }
            return super.visitMethodInvocation(node, p);
        }
    }
}
