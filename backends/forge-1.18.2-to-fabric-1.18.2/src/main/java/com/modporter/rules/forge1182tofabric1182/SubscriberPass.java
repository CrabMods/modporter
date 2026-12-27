package com.modporter.rules.forge1182tofabric1182;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;

import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import java.util.*;

import static com.modporter.rules.forge1182tofabric1182.JavaMigration.*;

/** Converts class-subscribed static handlers only. Method names never establish event ownership. */
final class SubscriberPass {
    static final String LIFECYCLE = "forge1182.fabric1182.lifecycle", TICK = "forge1182.fabric1182.tick";
    static final String INTERACTION = "forge1182.fabric1182.interaction", COMMAND = "forge1182.fabric1182.command";
    static final String KEY = "forge1182.fabric1182.keybinding", RENDER = "forge1182.fabric1182.render", TOOLTIP = "forge1182.fabric1182.tooltip";
    private static final String EVENT = "net.minecraftforge.event.";
    private static final String CLIENT = "net.minecraftforge.client.event.";
    private static final String SERVER = EVENT + "server.";
    private static final String TICKS = EVENT + "TickEvent.";
    private static final String API_ROOT = "net.fabricmc.fabric.api.";
    private static final String BLOCK = EVENT + "entity.player.PlayerInteractEvent.RightClickBlock";
    private static final String ITEM = EVENT + "entity.player.PlayerInteractEvent.RightClickItem";
    private static final String SETUP = "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent";
    private static final String KEYS = "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent";
    private static final String CLIENT_REGISTRY = "net.minecraftforge.client.ClientRegistry";
    private static final String RENDERERS = CLIENT + "EntityRenderersEvent.RegisterRenderers";
    private static final String OVERLAY = CLIENT + "RenderGameOverlayEvent";
    private static final String HUD = OVERLAY + ".Post";
    private static final String TOOLTIPS = EVENT + "entity.player.ItemTooltipEvent";
    static final Set<String> EVENTS = Set.of(SERVER + "ServerStartedEvent", SERVER + "ServerStoppingEvent",
            SERVER + "ServerStoppedEvent", TICKS + "ServerTickEvent", TICKS + "ClientTickEvent",
            BLOCK, ITEM, EVENT + "RegisterCommandsEvent", SETUP, KEYS, RENDERERS, HUD, TOOLTIPS);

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
        for (Tree member : unit.type.getMembers()) {
            if (!(member instanceof MethodTree method)) {
                unit.require(!(member instanceof BlockTree) && (!(member instanceof VariableTree field) ||
                        field.getModifiers().getFlags().contains(Modifier.STATIC)), API, member,
                        "A subscriber initializer would acquire new side effects");
                continue;
            }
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
            boolean modBus = event.equals(KEYS) || event.equals(RENDERERS) || event.equals(SETUP);
            boolean clientEvent = event.equals(KEYS) || event.equals(RENDERERS) || event.equals(HUD) || event.equals(TOOLTIPS) ||
                    event.equals(TICKS + "ClientTickEvent");
            unit.require(bus.equals(modBus ? "MOD" : "FORGE") && client == clientEvent, API, method,
                    "Wrong distribution or event bus for " + event);
            unit.consume(annotations.get(0));
            unit.consume(parameter);
            var binding = handler(event, unit.symbol(parameter), method.getBody());
            output.append("        ").append(binding.code()).append('\n');
            unit.replace(method, "", binding.rule());
            migration.matches.add(binding.rule());
        }
        unit.require(!output.isEmpty(), API, unit.type, "Subscriber has no supported methods");
        return output.toString();
    }

    private record Binding(String rule, String code) {}

    private Binding handler(String event, Element parameter, BlockTree body) {
        String rule, callback, args;
        String phase = "";
        String suffix = "";
        Map<String, String> getters;
        if (event.equals(KEYS) || event.equals(RENDERERS)) {
            return registrations(event, parameter, body);
        } else if (event.equals(SETUP)) {
            rule = LIFECYCLE;
            callback = args = "";
            getters = Map.of();
        } else if (event.startsWith(SERVER)) {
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
            phase = unit.enumValue(((BinaryTree) condition).getRightOperand(), TICKS + "Phase");
            unit.require(Set.of("START", "END").contains(phase), rule, branch, "Unsupported tick phase");
            unit.consume(condition);
            body = (BlockTree) branch.getThenStatement();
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
                    "return net.minecraft.util.TypedActionResult.pass(net.minecraft.item.ItemStack.EMPTY);";
        } else if (event.equals(EVENT + "RegisterCommandsEvent")) {
            rule = COMMAND;
            callback = "command.v1.CommandRegistrationCallback.EVENT";
            args = "_mpDispatcher, _mpDedicated";
            getters = Map.of("getDispatcher", "_mpDispatcher");
        } else if (event.equals(TOOLTIPS)) {
            rule = TOOLTIP;
            callback = "client.item.v1.ItemTooltipCallback.EVENT";
            args = "_mpStack, _mpContext, _mpLines";
            getters = Map.of("getItemStack", "_mpStack", "getFlags", "_mpContext", "getToolTip", "_mpLines");
        } else if (event.equals(HUD)) {
            rule = RENDER;
            // Forge posts this event for each element as well as the complete HUD.
            unit.require(body.getStatements().size() == 1 && body.getStatements().get(0) instanceof IfTree,
                    rule, body, "Expected one ALL overlay guard");
            var branch = (IfTree) body.getStatements().get(0);
            ExpressionTree condition = branch.getCondition();
            while (condition instanceof ParenthesizedTree group) condition = group.getExpression();
            unit.require(branch.getElseStatement() == null && branch.getThenStatement() instanceof BlockTree &&
                    condition instanceof BinaryTree comparison && comparison.getKind() == Tree.Kind.EQUAL_TO &&
                    comparison.getLeftOperand() instanceof MethodInvocationTree call && call.getArguments().isEmpty() &&
                    call.getMethodSelect() instanceof MemberSelectTree sel && sel.getIdentifier().contentEquals("getType") &&
                    sel.getExpression() instanceof IdentifierTree && parameter.equals(unit.symbol(sel.getExpression())) &&
                    "ALL".equals(unit.enumValue(comparison.getRightOperand(), OVERLAY + ".ElementType")),
                    rule, branch, "Expected the subscribed overlay's ALL guard");
            unit.consume(condition);
            body = (BlockTree) branch.getThenStatement();
            callback = "client.rendering.v1.HudRenderCallback.EVENT";
            args = "_mpGraphics, _mpDelta";
            getters = Map.of("getMatrixStack", "_mpGraphics", "getPartialTicks", "_mpDelta");
        } else {
            throw new IllegalStateException("Unclassified event " + event);
        }
        unit.require(migration.events.add(event + phase), rule, body, "Ambiguous callback ordering");
        var scanner = new EventUses(parameter, rule, getters, event.equals(SETUP));
        scanner.scan(TreePath.getPath(unit.tree, body), null);
        String code = unit.render(body);
        if (event.equals(SETUP)) return new Binding(rule, code);
        if (!suffix.isEmpty()) code = code.substring(0, code.length() - 1) + "\n            " + suffix + "\n        }";
        return new Binding(rule, API_ROOT + callback + ".register((" + args + ") -> " + code + ");");
    }

    /** Preserve the original argument list and evaluation order. Never duplicate a factory expression. */
    private Binding registrations(String event, Element parameter, BlockTree body) {
        boolean key = event.equals(KEYS);
        String rule = key ? KEY : RENDER;
        String target = API_ROOT + (key ? "client.keybinding.v1.KeyBindingHelper.registerKeyBinding" :
                "client.rendering.v1.EntityRendererRegistry.register");
        unit.require(migration.events.add(event) && !body.getStatements().isEmpty(), rule, body,
                "Empty or duplicate client registration handler");
        var uses = new EventUses(parameter, rule, Map.of(), true);
        for (var statement : body.getStatements()) {
            unit.require(statement instanceof ExpressionStatementTree expr &&
                    expr.getExpression() instanceof MethodInvocationTree call && call.getTypeArguments().isEmpty() &&
                    call.getMethodSelect() instanceof MemberSelectTree sel &&
                    (key ? CLIENT_REGISTRY.equals(unit.typeName(sel.getExpression())) &&
                            sel.getIdentifier().contentEquals("registerKeyBinding") && call.getArguments().size() == 1 :
                            sel.getExpression() instanceof IdentifierTree && parameter.equals(unit.symbol(sel.getExpression())) &&
                            sel.getIdentifier().contentEquals("registerEntityRenderer") && call.getArguments().size() == 2),
                    rule, statement, "Expected a direct, owned client registration");
            var call = (MethodInvocationTree) ((ExpressionStatementTree) statement).getExpression();
            for (var arg : call.getArguments()) uses.scan(TreePath.getPath(unit.tree, arg), null);
            unit.consume(call.getMethodSelect());
            unit.replace(call.getMethodSelect(), target, rule);
        }
        return new Binding(rule, unit.render(body));
    }

    private final class EventUses extends TreePathScanner<Void, Void> {
        final Element parameter;
        final String rule;
        final boolean inline;
        final Map<String, String> getters;
        int lambdas;

        EventUses(Element parameter, String rule, Map<String, String> getters, boolean inline) {
            this.parameter = parameter;
            this.rule = rule;
            this.getters = getters;
            this.inline = inline;
        }

        @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
            lambdas++;
            super.visitLambdaExpression(node, p);
            lambdas--;
            return null;
        }

        @Override public Void visitReturn(ReturnTree node, Void p) {
            unit.require(lambdas > 0 || (!rule.equals(INTERACTION) && !inline), rule, node,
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
